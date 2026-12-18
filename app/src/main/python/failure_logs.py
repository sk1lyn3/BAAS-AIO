"""Keep bounded workflow context without repeated polling crowding it out."""


def failure_summary(reason):
    """Use one line for retry notices. Java stack frames can follow the actual error."""
    lines = reason.strip().splitlines()
    last = next((line for line in reversed(lines) if line and not line[0].isspace()), "")
    return last if len(last) <= 240 else last[:239] + "…"


def workflow_message(entry):
    if entry.get("level") not in (1, 2):
        return ""
    message = str(entry.get("message", "")).strip()
    return "" if message.startswith(("Traceback", "File ")) else message


def append_workflow_log(logs, entry):
    message = workflow_message(entry)
    if not message:
        return
    if logs and logs[-1]["message"] == message and logs[-1]["level"] == entry["level"]:
        logs[-1]["count"] = logs[-1].get("count", 1) + 1
        logs[-1]["lastTime"] = entry.get("time")
    else:
        logs.append(dict(entry, message=message))
        del logs[:-200]
