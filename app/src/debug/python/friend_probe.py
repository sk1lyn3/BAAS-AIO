"""Read the first page of friend profiles; never run cleanup or confirm deletion."""
import copy
import json
from pathlib import Path
import shutil
from statistics import median
from types import SimpleNamespace


def run(files_dir, bridge, native, gate, cycles=0, task="friend_probe", profile_path=None):
    from core_loader import prepare
    manifest = prepare(files_dir)
    from platform_bindings import install
    install()
    import cv2
    from core.Baas_thread import func_dict
    from core.utils import merge_nearby_coordinates
    from module import friend
    import core_task

    root = Path(files_dir) / "friend-probe"
    profile = root / "profile"
    profile.mkdir(parents=True, exist_ok=True)
    for name in ("config.json", "event.json", "switch.json"):
        source = Path(profile_path) / name
        if source.exists():
            shutil.copyfile(source, profile / name)
    evidence = {"dryRun": True, "deleted": False, "friends": [], "source": manifest["head"]}

    def save_page(engine, page):
        select_page(engine, page)
        engine.update_screenshot_array()
        name = f"{engine.identifier}-{len(evidence['friends']) + 1}-{page}.png"
        cv2.imwrite(str(root / name), engine.latest_img_array)

    def probe(engine):
        engine.to_main_page()
        friend.to_friend_management(engine, True)
        evidence["identifier"] = engine.identifier
        for path in root.glob(engine.identifier + "-*.png"):
            path.unlink()
        clusters = merge_nearby_coordinates(friend.get_possible_friend_positions(engine), 10)
        positions = sorted(((median(p[0] for p in group), median(p[1] for p in group))
                            for group in clusters), key=lambda p: p[1])[:4]
        if not positions:
            raise RuntimeError("No friend rows found; friend information was not verified")
        engine.logger.info(f"Friend info probe: {engine.identifier}; first page, up to 4 profiles; NO deletions")
        settings = engine.config
        engine.config = copy.copy(settings)
        # Read every field without changing the selected profile's cleanup conditions.
        for key in ("clear_friend_level_limit", "clear_friend_last_login_time_days",
                    "clear_friend_last_total_assault_rank_limit"):
            setattr(engine.config, key, 0)
        try:
            for position in positions:
                data = friend.get_friend_data(engine, position)
                if data is False:
                    continue
                matched = friend.judge_need_delete(SimpleNamespace(config=settings, logger=engine.logger), data)
                evidence["friends"].append(dict(data, matchesCleanupConditions=matched))
                engine.logger.info("Friend info (READ ONLY): " + json.dumps(evidence["friends"][-1], ensure_ascii=False))
                if any(value is None for value in data.values()):
                    engine.logger.warning("Some friend fields were not recognized; inspect the saved profile/progress screenshots")
        finally:
            engine.config = settings
        return bool(evidence["friends"])

    original = func_dict["friend"]
    select_page = friend.select_player_info
    try:
        func_dict["friend"] = probe
        friend.select_player_info = save_page
        result = json.loads(core_task.run(files_dir, bridge, native, gate, task="core_task",
                                         profile_path=str(profile), manual_task="friend"))
        result["friendProbe"] = evidence
        (root / "report.json").write_text(json.dumps(result, ensure_ascii=False, indent=2))
        return json.dumps(result, ensure_ascii=False)
    finally:
        func_dict["friend"] = original
        friend.select_player_info = select_page
