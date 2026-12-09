"""Verify both shop refresh dialogs; never purchase or confirm a refresh."""
import json

import task_probe


def run(files_dir, bridge, native, gate, cycles=0, task="shop_refresh_probe", profile_path=None):
    root, profile, _ = task_probe.prepare_profile(files_dir, profile_path, "shop-refresh-probe")
    from core import picture
    from module.shop import common_shop, tactical_challenge_shop
    from module.shop.shop_utils import goto_shop_by_name
    evidence = {"dryRun": True, "purchased": False, "refreshConfirmed": False, "shops": []}

    def probe(engine):
        import cv2

        def wait_for(feature):
            picture.co_detect(engine, img_ends=feature, time_out=12)

        evidence["identifier"] = engine.identifier
        tactical_index = 6 if engine.server == "JP" else 5
        for name, index, shop in (("common_shop", 0, common_shop),
                                  ("tactical_challenge_shop", tactical_index, tactical_challenge_shop)):
            entry = {"shop": name, "recognized": False, "returnedToShop": False}
            evidence["shops"].append(entry)
            common_shop.to_common_shop(engine, True)
            if name == "tactical_challenge_shop":
                goto_shop_by_name(engine, index)
            wait_for("shop_menu")
            shop.to_refresh(engine)
            wait_for("shop_refresh-notice")
            screenshot = root / (name + "-refresh-dialog.png")
            cv2.imwrite(str(screenshot), engine.latest_img_array)
            entry.update(recognized=True, screenshot=str(screenshot))
            engine.logger.info(name + " refresh dialog recognized; cancel without spending currency")
            engine.click(511, 480, wait_over=True)
            wait_for("shop_menu")
            entry["returnedToShop"] = True
            engine.to_main_page()
        return True

    result = task_probe.run(files_dir, bridge, native, gate, profile, "common_shop", probe,
                            timeout_seconds=180)
    result["shopRefreshProbe"] = evidence
    return json.dumps(result, ensure_ascii=False)
