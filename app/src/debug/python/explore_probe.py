"""Replay one mission or activity story using the original exploration helpers."""
import json
import re

import task_probe


def run(files_dir, bridge, native, gate, cycles=0, task="explore_probe", profile_path=None,
        options_json="{}"):
    options = json.loads(options_json)
    if not isinstance(options, dict) or set(options) != {"mission"}:
        raise ValueError("Specify one mission, for example 24-1, H15-3 or S05")
    mission = str(options["mission"]).strip().upper()
    match = re.fullmatch(r"(H)?([1-9][0-9]*)-([1-5])", mission)
    story = re.fullmatch(r"S0?([1-9][0-9]*)", mission)
    if story is None and (match is None or (match[1] and int(match[3]) > 3)):
        raise ValueError("Invalid mission: " + mission)
    hard = bool(match and match[1])
    stage = f"{match[2]}-{match[3]}" if match else None

    _, profile, _ = task_probe.prepare_profile(files_dir, profile_path, "explore-probe")
    from module.explore_tasks import explore_task
    config_path = profile / "config.json"
    config = json.loads(config_path.read_text())
    if not story:
        key = "explore_hard_task_list" if hard else "explore_normal_task_list"
        config.update({key: stage, "explore_task_use_simple_mode": False})
    config_path.write_text(json.dumps(config, ensure_ascii=False))
    task_name = "explore_activity_story" if story else ("explore_hard_task" if hard else "explore_normal_task")
    explore = explore_task.explore_hard_task if hard else explore_task.explore_normal_task

    def probe(engine):
        engine.logger.info(f"Debug replay {mission}: full route, including completed stages")
        if story:
            return replay_activity_story(engine, int(story[1]))
        ok = explore(engine, force=True)
        if ok:
            engine.to_main_page()
        return ok

    result = task_probe.run(files_dir, bridge, native, gate, profile, task_name, probe)
    result["exploreProbe"] = {"mission": mission, "force": True, "simpleMode": False}
    return json.dumps(result, ensure_ascii=False)


def replay_activity_story(engine, number):
    """Use the production entry, story, battle and settlement navigation helpers."""
    from module.activities import activity_utils as activity

    engine.stage_data = activity.get_stage_data(engine)
    total = engine.stage_data["total_story"]
    if not 1 <= number <= total:
        raise ValueError(f"Activity has {total} story stages; requested {number}")
    activity.prepare_activity_menu_entry(engine)
    activity.to_activity(engine, "story")
    activity.to_story_task_info(engine, number, total)
    result = activity.start_story(engine)
    engine.logger.info(f"Activity story {number:02d} start_story returned: {result}")
    if result == "inadequate_ap":
        return True
    activity.to_activity(engine, "mission", True)
    activity.to_activity(engine, "story", True)
    engine.to_main_page()
    return True
