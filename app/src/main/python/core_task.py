"""Run the original BAAS entry points with Android device/output bindings."""
import json
import importlib.util
import sys
from pathlib import Path
import threading
import time
import traceback
from types import SimpleNamespace

from java import jclass
from companion_device import CompanionCommandException, CompanionDevice
from core_loader import prepare
from android_bindings import AndroidOcr, bind_schedule_file, bind_task_progress
from failure_logs import append_workflow_log
from managed_schedule import next_allowed


def run(files_dir, bridge, native, gate, cycles=0, task="core_managed", profile_path=None,
        manual_task=None, options_json="{}"):
    store = jclass("moe.baas.aio.ProfileStore")
    store.beginConfigUse(str(profile_path))
    try:
        gate.logProfile(str(profile_path), manual_task or "restart")
        return _run(files_dir, bridge, native, gate, cycles, task, profile_path, manual_task, options_json)
    finally:
        store.endConfigUse()


def idle_schedule(scheduler, task):
    enabled = (e for e in scheduler._event_config if e["enabled"])
    if task != "core_profile":
        return {"nextWakeAt": min((e["next_tick"] for e in enabled), default=None)}

    # Preview the running profile's own schedule, even if the user is browsing another one.
    now = time.time()
    candidates = []
    for event in enabled:
        tick = max(now, event["next_tick"])
        if event["disabled_time_range"]:
            tick = next_allowed(event, tick, scheduler)
        if tick is not None:
            candidates.append((tick, event))
    # BAAS runs simultaneous tasks in priority order, preserving file order for equal priorities.
    tick, event = min(candidates, key=lambda item: (item[0], item[1]["priority"]), default=(None, None))
    return {"nextWakeAt": tick, "nextTaskName": event["event_name"] if event else ""}


def _run(files_dir, bridge, native, gate, cycles=0, task="core_managed", profile_path=None,
        manual_task=None, options_json="{}"):
    report = {"state": "failed", "entrypoint": "Baas_thread.init_all_data + thread_starter",
              "profile": profile_path, "tasks": [], "log": [], "workflowLog": [], "idleEntries": 0}
    device = None
    ocr = None
    engine = None
    owned = False
    stopping = False
    generation = gate.generation()
    worker = threading.current_thread()
    def task_time():
        return gate.activeSeconds()

    task_counts = {}
    run_started = time.monotonic()
    task_started = None
    failure_frame = None
    task_deadline = None
    task_timeout_seconds = 0
    resource_refresh = manual_task == "refresh_resources"

    def record_failure():
        report.setdefault("failedAt", time.time())
        report.setdefault("elapsedSeconds", time.monotonic() - run_started)

    def progress(value):
        gate.progress(json.dumps(dict(value, **task_counts)))
    try:
        manifest = prepare(files_dir)
        report["source"] = {"head": manifest["head"], "files": len(manifest["files"])}
        from platform_bindings import install
        install(notify=lambda title=None, body=None, **extra: gate.log(2, str(body or title or "")))
        from core.Baas_thread import Baas_thread, func_dict
        from core.config.config_set import ConfigSet
        from core.exception import RequestHumanTakeOver, PackageIncorrect
        from core import position
        from core.device.swipe_compat import apply
        import android_bindings
        if not getattr(android_bindings, "core_bindings_installed", False):
            apply()
            android_bindings.bind_task_logger()
            android_bindings.core_bindings_installed = True
        config = ConfigSet(profile_path)
        if task == "core_once" and importlib.util.find_spec("debug_timeouts") is not None:
            from debug_timeouts import managed_task_timeout
            task_timeout_seconds = managed_task_timeout(files_dir)
            gate.log(1, f"Debug managed task time limit: {task_timeout_seconds}s (0 disables)")
        options = json.loads(options_json)
        if task == "core_task" or resource_refresh:
            if manual_task not in func_dict and not resource_refresh:
                raise ValueError("Unknown upstream task: " + str(manual_task))
            allowed = {"activity_use_generic_entry", "activity_generic_start_at_menu", "activity_generic_total_story"}
            if not isinstance(options, dict) or set(options) - allowed:
                raise ValueError("Unsupported task options")
            report.update(entrypoint="Baas_thread.init_all_data + solve", manualTask=manual_task, taskOptions=options)
        elif options:
            raise ValueError("Options are only supported for explicit tasks")

        class AndroidTaskStopped(RequestHumanTakeOver):
            """Intentional cancellation at an Android checkpoint."""

        def checkpoint(phase):
            nonlocal stopping, generation
            if not gate.checkpoint(phase):
                if not stopping:
                    output(1, "任务已停止")
                stopping = True
                if engine is not None:
                    engine.flag_run = False
                raise AndroidTaskStopped("Stopped from Android")
            if task_deadline is not None and threading.current_thread() == worker:
                if task_time() >= task_deadline:
                    raise TimeoutError(f"Debug managed task time limit reached: {task_timeout_seconds}s")
            if gate.generation() != generation:
                bridge.reconnect()
                generation = gate.generation()

        def output(level, message):
            line = str(message)
            # Upstream logs every escaped exception as ERROR, including cancellation.
            if (stopping and level >= 3 and isinstance(sys.exc_info()[1], AndroidTaskStopped)
                    and line == traceback.format_exc()):
                return
            line = line.rstrip("\r\n")
            if not line.strip():
                return
            entry = {"level": level, "message": line, "time": time.time()}
            report["log"].append(entry)
            append_workflow_log(report["workflowLog"], entry)
            del report["log"][:-200]
            gate.log(level, line)

        class Device(CompanionDevice):
            frame_generation = None
            def _input(self, command, **args):
                checkpoint("Input: " + command)
                if (threading.current_thread() == worker and command != "launch" and
                        self.frame_generation != generation):
                    raise PackageIncorrect("Recheck game after manual control")
                result = super()._input(command, **args)
                # CN can stop rendering for over a minute between launch and the lobby.
                if command == "launch" and config.server_mode == "CN":
                    self.fresh_frame_timeout = 120
                return result
            def screenshot(self):
                checkpoint("Capture")
                image = super().screenshot()
                if threading.current_thread() == worker:
                    self.frame_generation = generation
                return image

        device = Device(bridge)
        if task == "core_task" and manual_task == "de_clothes":
            if config.server_mode != "CN":
                raise ValueError("一键反和谐仅支持官服和B服")
            checkpoint("Writing LocalizeConfig")
            task_counts.update(completedTasks=0, totalTasks=1)
            progress({"phase": "executing", "profile": profile_path, "currentTask": manual_task})
            # Reuse the upstream file-only function without game/display/OCR initialization.
            context = SimpleNamespace(
                server=config.server_mode,
                package_name=config.static_config.package_name[config.config.server],
                u2=device,
                logger=SimpleNamespace(info=lambda message: output(1, message),
                                       error=lambda message: output(3, message)))
            ok = func_dict[manual_task](context)
            report["state"] = "completed" if ok else "failed"
            report["entrypoint"] = "module.de_clothes.implement"
            report["tasks"].append({"task": manual_task, "state": report["state"]})
            return json.dumps(report, ensure_ascii=False, indent=2)
        state = device.command("status")["state"]
        if not state["alive"]:
            device.display_id = device.command("start", width=1280, height=720, dpi=240)["displayId"]
            owned = True
        elif (state["width"], state["height"]) != (1280, 720):
            raise ValueError("Companion display must be 1280x720")
        report.update(displayId=device.display_id, createdDisplay=owned)
        ocr = AndroidOcr(files_dir, native)

        class Capture:
            interval = .3
            last = 0
            def set_screenshot_interval(self, value):
                self.interval = max(.3, float(value))
                return self.interval
            def screenshot(self):
                remaining = self.interval - (time.monotonic() - self.last)
                if remaining > 0 and not gate.waitForNext(round(remaining * 1000)):
                    checkpoint("Capture")
                image = device.screenshot()
                self.last = time.monotonic()
                return image

        class AndroidBaas(Baas_thread):
            active = False
            current = None
            home_rechecks = 0

            def recognition_time(self):
                return task_time()

            def to_main_page(self, skip_first_screenshot=False):
                self.home_rechecks = 2
                try:
                    return super().to_main_page(skip_first_screenshot)
                finally:
                    self.home_rechecks = 0
                    device.fresh_frame_timeout = CompanionDevice.fresh_frame_timeout

            def click(self, x, y, count=1, *args, **kwargs):
                try:
                    return super().click(x, y, count, *args, **kwargs)
                except CompanionCommandException as error:
                    # Home navigation observes the screen after each tap. Keep its
                    # timeout and duplicate suppression, and never replay coordinates.
                    if (not self.home_rechecks or count != 1 or not self.flag_run
                            or threading.current_thread() != worker
                            or not device.recheck_rejected_down(error, self.package_name)):
                        raise
                    self.home_rechecks -= 1
                    device.frame_generation = None
                    output(2, "返回主页时按下被系统拒绝，等待新画面重新识别")

            def genScheduleLog(self, task):
                parts = [str(task["current_task"])]
                for key in ("pre_task", "post_task"):
                    if task.get(key):
                        parts.append(f"{key}={task[key]}")
                self.logger.info("Scheduler: " + " · ".join(parts))

            def push_and_log_error_msg(self, title, message):
                # Core's desktop traceback formatter emits a separate error every 50 characters.
                self.send("stop")
                if not stopping:
                    self.logger.error(f"{title}\n{message}")

            def init_config(self):
                ok = super().init_config()
                if ok:
                    self.config.control_method = self.config.screenshot_method = "android_companion"
                    self.config.push_after_error = self.config.push_after_completion = False
                    if task == "core_task":
                        for key, value in options.items():
                            setattr(self, key, value)
                return ok
            def init_device(self):
                self.is_android_device = True
                self.server = self.identifier = self.config_set.server_mode
                self.package_name = self.static_config.package_name[self.config.server]
                self.activity_name = self.static_config.activity_name[self.config.server]
                if self.server == "Global":
                    options = Path(files_dir) / "global-device-option.json"
                    options.write_text(str(bridge.gameOptions(self.package_name)))
                    self._read_DeviceOption_ocr_language(str(options))
                    self.identifier += "_" + self.ocr_language
                else:
                    self.ocr_language = "ja-jp" if self.server == "JP" else "zh-cn"
                self.current_game_activity = self.static_config.current_game_activity[self.server]
                self.serial = "android-local"
                self.control = self.u2 = device
                self.screenshot = Capture()
                self.connection = SimpleNamespace(
                    get_current_package=lambda: str(bridge.currentPackage()),
                    close_current_app=device.app_stop)
                self.ratio, self.resolution = 1, (1280, 720)
                self.ocr_img_pass_method, self.shared_memory_name = 1, ""
                self.set_screenshot_interval(self.config.screenshot_interval)
                self.last_refresh_u2_time = time.time()
                position.initialized_image[self.identifier] = False
                position.image_dic[self.identifier] = {}; position.image_x_y_range[self.identifier] = {}
                return True
            def u2_get_screenshot(self):
                return device.screenshot()
            def pinch(self, cx, cy, start, end, steps=30):
                return device.pinch(cx, cy, start, end, steps)
            def freeze_recovery_context(self):
                nonlocal failure_frame
                if task == "core_once" and not stopping and "failureLog" not in report:
                    try:
                        error = sys.exc_info()[1]
                        reason = f"{type(error).__name__}: {error}" if error else "Task recovery"
                        report["failureCause"] = reason
                        started = report["tasks"][-1]["startedAt"] if report["tasks"] else 0
                        logs = [dict(entry) for entry in report["workflowLog"] if entry["time"] >= started]
                        report["failureLog"] = logs[-20:] + [
                            {"level": 2, "message": "Recovery triggered: " + reason, "time": time.time()}]
                        from failure_frame import freeze_failure_frame
                        failure_frame = freeze_failure_frame(device)
                    except Exception:
                        # Diagnostic failures must never interrupt BAAS recovery.
                        pass
            def deal_with_func_call_timeout(self):
                self.freeze_recovery_context()
                return super().deal_with_func_call_timeout()
            def deal_with_package_incorrect(self, curr_pkg):
                if curr_pkg != "Recheck game after manual control":
                    self.freeze_recovery_context()
                return super().deal_with_package_incorrect(curr_pkg)
            def solve(self, activity):
                nonlocal task_started, failure_frame, task_deadline
                task_deadline = None
                failure_frame = None
                report.pop("failureLog", None)
                report.pop("failureCause", None)
                report["workflowLog"].clear()
                gate.logTask(activity)
                checkpoint("Core: " + activity)
                if activity not in func_dict and activity != "refresh_resources":
                    # A task added by a newer core stays in event.json after rolling back; keep it but skip it.
                    output(2, "当前 core 不支持任务 " + activity + "，已跳过")
                    report["tasks"].append({"task": activity, "state": "skipped", "startedAt": time.time()})
                    return True
                task_started = time.monotonic()
                timeout = 120 if activity == "refresh_resources" else task_timeout_seconds
                task_deadline = task_time() + timeout if timeout else None
                entry = {"task": activity, "state": "running", "startedAt": time.time()}
                report["tasks"].append(entry); del report["tasks"][:-200]
                self.current = activity
                if not self.active:
                    progress({"phase": "restoring", "profile": profile_path,
                              "currentTask": activity, "tasks": report["tasks"]})
                    bridge.reconnect()
                    self.ocr = ocr.start([self.ocr_language], logger=self.logger)
                    self.active = True
                    report.setdefault("ocrSessions", []).append(ocr.info)
                    del report["ocrSessions"][:-20]
                    if activity not in ("restart", "refresh_resources") and not super().solve("restart"):
                        entry["state"] = "stopped" if stopping else "failed"
                        entry["elapsedSeconds"] = time.monotonic() - task_started
                        record_failure()
                        report["failurePhase"] = "restoring"
                        report["state"] = "failed"; self.flag_run = False
                        return False
                progress({"phase": "executing", "profile": profile_path,
                          "currentTask": activity, "tasks": report["tasks"]})
                if activity == "refresh_resources":
                    from resource_refresh import run as refresh
                    refresh(self)
                    ok = True
                else:
                    ok = super().solve(activity)
                task_deadline = None
                entry["state"] = "stopped" if stopping else ("completed" if ok else "failed")
                entry["elapsedSeconds"] = time.monotonic() - task_started
                if not ok:
                    record_failure()
                    report["state"] = "failed"
                else:
                    failure_frame = None
                    report.pop("failureLog", None)
                    report.pop("failureCause", None)
                return ok
            def handle_then(self):
                # Android owns idle resources; upstream owns when a task is due.
                checkpoint("Core: waiting for tasks")
                if self.active and task == "core_managed":
                    bridge.stopGame(self.package_name)
                    ocr.stop(); bridge.close(); self.active = False
                report["idleEntries"] += 1
                task_counts.clear()
                progress({"phase": "idle", "profile": profile_path,
                          "currentTask": None, "idleEntries": report["idleEntries"],
                          **idle_schedule(self.scheduler, task)})
                if task == "core_once" or (cycles and report.get("scheduledTasks", 0) >= cycles):
                    report["state"] = "completed"; self.flag_run = False

        engine = AndroidBaas(config, logger_signal=android_bindings.TaskLogSignal(output),
                             update_signal=SimpleNamespace(emit=lambda value: gate.queue(json.dumps(value))))
        checkpoint("Core: initializing")
        if not engine.init_all_data():
            raise RuntimeError("Original BAAS initialization failed")
        def committed(current):
            report["scheduledTasks"] = report.get("scheduledTasks", 0) + 1
        if not resource_refresh:
            bind_schedule_file(engine.scheduler, committed)
        def update_counts(completed, total):
            task_counts.update(completedTasks=completed, totalTasks=total)
            progress({"phase": "executing", "profile": profile_path,
                      "currentTask": engine.current, "tasks": report["tasks"]})
        bind_task_progress(engine.scheduler, update_counts)
        # These two methods are the upstream implementation, never reimplemented here.
        report["upstreamEntryUnchanged"] = AndroidBaas.thread_starter is Baas_thread.thread_starter
        if task == "core_task" or resource_refresh:
            task_counts.update(completedTasks=0, totalTasks=1)
            report["state"] = "completed" if engine.solve(manual_task) else "failed"
            if report["state"] == "completed":
                update_counts(1, 1)
        else:
            engine.thread_starter()
        if stopping:
            report["state"] = "stopped"
    except Exception:
        if stopping:
            report["state"] = "stopped"
        else:
            record_failure()
            # Initialization can fail before the engine and its output callback exist.
            report["error"] = traceback.format_exc().rstrip("\r\n")
            gate.log(3, report["error"])
            if report["tasks"] and report["tasks"][-1]["state"] == "running":
                entry = report["tasks"][-1]
                entry["state"] = "failed"
                entry["elapsedSeconds"] = time.monotonic() - task_started
    finally:
        if report["state"] == "failed":
            record_failure()
            if task == "core_once" and not resource_refresh:
                from failure_frame import save_failure_frame
                report["frame"] = save_failure_frame(files_dir, failure_frame or device)
        if engine is not None:
            engine.flag_run = False
        cleanup = []
        if task not in ("core_profile", "core_task") and engine is not None and engine.package_name:
            cleanup.append(lambda: bridge.stopGame(engine.package_name))
        if ocr is not None:
            cleanup.append(ocr.stop)
        def release_display():
            bridge.reconnect()
            if device.command("status")["displayId"] == device.display_id:
                device.command("stop")
                report["displayReleased"] = True
        if owned and task not in ("core_profile", "core_task"):
            cleanup.append(release_display)
        for action in cleanup:
            try:
                action()
            except Exception:
                report.setdefault("cleanupErrors", []).append(traceback.format_exc())
                report["state"] = "failed"
    return json.dumps(report, ensure_ascii=False, indent=2)
