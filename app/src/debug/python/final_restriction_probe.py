"""Replay stage 24, then select stage 50 through production region navigation."""
import json

import task_probe


def run(files_dir, bridge, native, gate, cycles=0, task="final_restriction_probe", profile_path=None):
    _, profile, _ = task_probe.prepare_profile(files_dir, profile_path, "final-restriction-probe")
    from module import final_restriction_rls as battle

    evidence = {"route": [24, 50], "battleStage": 24, "selectionOnlyStage": 50}

    def probe(engine):
        battle.to_page_select_stage_menu(engine)
        if battle.get_open_state(engine) != "Open":
            engine.logger.warning("Final Restriction probe: event is closed")
            return False
        highest = battle.get_highest_passed_stage(engine)
        evidence["actualHighestPassedStage"] = highest
        engine.logger.info(
            f"Final Restriction probe: actual highest stage {highest}; "
            "forcing test route 24 -> 50 in an isolated profile"
        )
        if highest < 49:
            engine.logger.warning("Final Restriction probe: stage 50 may still be locked")
        for stage, region in ((24, 0), (50, 2)):
            engine.logger.info(f"Final Restriction probe: target stage {stage}, region index {region}")
            battle.to_page_select_stage(engine, True)
            if not battle.select_stage(engine, region):
                engine.logger.warning(f"Final Restriction probe: region selection failed for stage {stage}")
                return False
            if not battle.select_accurate_stage(engine, stage, region):
                engine.logger.warning(f"Final Restriction probe: stage selection failed for stage {stage}")
                return False
            if stage == 24:
                if not battle.complete_battle(engine):
                    engine.logger.warning("Final Restriction probe: stage 24 was not won; stopping")
                    return False
                engine.logger.info("Final Restriction probe: stage 24 won; selecting stage 50 next")
        engine.logger.info("Final Restriction probe: stage 50 selected; stopping before battle")
        evidence["selectedStage"] = 50
        return True

    result = task_probe.run(files_dir, bridge, native, gate, profile, "final_restriction_rls", probe)
    result["finalRestrictionProbe"] = evidence
    return json.dumps(result, ensure_ascii=False)
