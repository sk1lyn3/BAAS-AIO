"""Read, update and sign the shared Core and APK release index."""
import base64
import json
from pathlib import Path
import re
import subprocess
import tempfile

FORMAT = 1
KEYS = Path(__file__).resolve().parents[1] / "app/src/main/res/raw/core_bundle_keys.json"


def sign(key, payload):
    return subprocess.check_output(["openssl", "dgst", "-sha256", "-sign", str(key)], input=payload)


def verify(payload, signature):
    """Use the same set of trusted public keys as the APK, including during rotation."""
    with tempfile.TemporaryDirectory() as directory:
        sig = Path(directory) / "signature"
        sig.write_bytes(signature)
        pem = Path(directory) / "public.pem"
        for key in json.loads(KEYS.read_bytes())["keys"]:
            der = base64.b64decode(key["publicKeyDerBase64"])
            pem.write_bytes(b"-----BEGIN PUBLIC KEY-----\n" + base64.encodebytes(der) + b"-----END PUBLIC KEY-----\n")
            check = subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(pem), "-signature", str(sig)],
                                   input=payload, capture_output=True)
            if check.returncode == 0:
                return
    raise ValueError("Signature not trusted by the app")


def read_index(path):
    body = path.read_bytes()
    verify(body, path.with_suffix(".json.sig").read_bytes())
    index = json.loads(body)
    if index.get("format") != FORMAT or not isinstance(index.get("packages"), list):
        raise ValueError("Unsupported update channel")
    return index


def write_index(path, index, key):
    body = json.dumps(index, ensure_ascii=False, indent=2).encode()
    if len(body) > 1 << 20:
        raise ValueError("Update channel exceeds the app's 1 MiB limit")
    signature = sign(key, body)
    path.write_bytes(body)
    path.with_suffix(".json.sig").write_bytes(signature)


def app_entry(release):
    """Only advertise a published stable release with its matching APK."""
    tag = release["tag_name"]
    if release["draft"] or release["prerelease"] or not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", tag):
        raise ValueError("Expected a published stable app version")
    if not any(asset["state"] == "uploaded" and asset["name"].endswith(".apk")
               and f"-release-{tag[1:]}-" in asset["name"] for asset in release["assets"]):
        raise ValueError("Release APK is missing")
    return {"tag": tag, "notes": release.get("body") or ""}


def update_app(path, release, key):
    index = read_index(path)
    index["app"] = app_entry(release)
    write_index(path, index, key)
    read_index(path)
