"""Shared profile isolation and lobby preparation for real-game debug probes."""
import json
from pathlib import Path
import shutil


def prepare_profile(files_dir, profile_path, name):
    from core_loader import prepare
    manifest = prepare(files_dir)
    from platform_bindings import install
    install()

    root = Path(files_dir) / name
    profile = root / "profile"
    profile.mkdir(parents=True, exist_ok=True)
    for filename in ("config.json", "event.json", "switch.json"):
        source = Path(profile_path) / filename
        if source.exists():
            shutil.copyfile(source, profile / filename)
    return root, profile, manifest


def run(files_dir, bridge, native, gate, profile, task_name, probe, timeout_seconds=0):
    from core.Baas_thread import func_dict
    import core_task

    deadline = None

    class ProbeGate:
        def __getattr__(self, name):
            return getattr(gate, name)

        def checkpoint(self, phase):
            if not gate.checkpoint(phase):
                return False
            if deadline is not None and gate.activeSeconds() >= deadline:
                raise TimeoutError(f"Debug {task_name} probe exceeded {timeout_seconds} seconds")
            return True

    def prepared(engine):
        nonlocal deadline
        engine.logger.info("Debug probe: returning to the lobby")
        engine.to_main_page()
        engine.logger.info("Debug probe: lobby ready")
        deadline = gate.activeSeconds() + timeout_seconds if timeout_seconds else None
        try:
            return probe(engine)
        finally:
            deadline = None

    original = func_dict[task_name]
    try:
        func_dict[task_name] = prepared
        return json.loads(core_task.run(files_dir, bridge, native, ProbeGate(), task="core_task",
                                        profile_path=str(profile), manual_task=task_name))
    finally:
        func_dict[task_name] = original
