"""Adapt desktop IO imports, never rewrite BAAS business source for Android."""
import sys
import types


_notification_handler = None


def _notify(title=None, body=None, **extra):
    # Keep imported references valid across self-checks and successive task runs.
    if _notification_handler is not None:
        return _notification_handler(title=title, body=body, **extra)


class RawConfigValues:
    @staticmethod
    def tr(context, value): return value
    @staticmethod
    def undo(value): return value


class DesktopOnly:
    def __init__(self, *args, **kwargs):
        raise RuntimeError("Desktop IO is unavailable; use the Android device binding")
    @staticmethod
    def get_instance(*args, **kwargs):
        raise RuntimeError("Desktop IO is unavailable; use the Android device binding")


def install(notify=None):
    global _notification_handler
    if notify is not None:
        _notification_handler = notify
    boundaries = {
        "core.notification": {"notify": _notify, "toast": _notify},
        "core.device.Control": {"Control": DesktopOnly},
        "core.device.Screenshot": {"Screenshot": DesktopOnly},
        "core.device.connection": {"Connection": DesktopOnly},
        "core.device.uiautomator2_client": {"U2Client": DesktopOnly, "BAAS_U2_Initer": DesktopOnly, "__atx_agent_version__": "android-local"},
        "gui.util.translator": {"baasTranslator": RawConfigValues()},
        "gui.util.customized_ui": {"BoundComponent": DesktopOnly},
        "multiprocessing.shared_memory": {"SharedMemory": DesktopOnly},
    }
    for name, exports in boundaries.items():
        module = types.ModuleType(name); module.__dict__.update(exports)
        sys.modules[name] = module
