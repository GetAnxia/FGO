"""
Convert FGO_AI 1600x900 assets (YAML config + PNG templates + data + ONNX OCR models)
into 1280x720 (exact 0.8x scale) Android assets for FGO-Android.
"""
import json
import os
import shutil
import sys
from pathlib import Path

# Allow importing yaml / PIL from the bundled FGO_AI app if not in system Python
SRC_APP = Path(r"E:\FGO\FGO_AI-main\FGO_AI-main\app")
if str(SRC_APP) not in sys.path:
    sys.path.insert(0, str(SRC_APP))

import yaml
from PIL import Image

DST_ASSETS = Path(r"E:\FGO\FGO-Android\app\src\main\assets")
SCALE = 0.8  # 1600x900 -> 1280x720

# Keys whose [x, y] or [x1, y1, x2, y2] or list-of-rois/points should be scaled by 0.8
COORD_LIST_KEYS = {
    "default", "allowed", "story_advance_point", "story_choice_scan_roi",
    "map_next_quest_tap_point", "map_node_roi", "free_quest_header_roi",
    "free_quest_body_roi", "free_quest_close_roi", "free_quest_close_point",
    "restricted_party_auto_formation_point", "restricted_party_start_point",
    "candidate_roi", "refresh_point", "friend_request_end_point",
    "stage_count_region", "defeat_retreat_point", "defeat_retreat_confirm_point",
    "battle_turn_region", "ok_point", "close_point", "point",
    "enemy_class_region", "roster_region", "formation_slots",
    "ocr_search_roi", "card_roi", "card_tap_point", "reward_roi",
    "main_record_point", "back_to_chapters_point", "search_roi",
    "tap_point", "offset", "swipe_start", "swipe_end", "region", "roi",
    "attack_point", "skill_points", "np_points", "card_points",
    "target_points", "master_skill_point", "master_skill_points",
    "enemy_hp_regions", "enemy_charge_regions", "servant_np_regions",
    "servant_hp_regions", "card_regions", "card_affinity_regions",
    "card_crit_regions", "support_scroll_start", "support_scroll_end",
    "sq", "gold_apple", "silver_apple", "bronze_apple", "copper_apple",
}

COORD_SCALAR_KEYS = {
    "base_width", "base_height",
    "story_choice_text_gap", "story_choice_min_height", "story_choice_max_height",
    "story_choice_min_center_gap",
    "restricted_party_filled_portrait_half_width",
    "restricted_party_filled_portrait_top",
    "restricted_party_filled_portrait_bottom_gap",
    "roster_card_width",
    "chapter_scroll_distance", "chapter_scroll_x", "chapter_scroll_start_y",
    "card_list_swipe_distance", "map_swipe_distance",
    "same_rule_center_change_threshold",
}


def scale_num(v):
    if isinstance(v, bool):
        return v
    if isinstance(v, int):
        return int(round(v * SCALE))
    if isinstance(v, float):
        return round(v * SCALE, 2)
    return v


def is_num_list(val):
    return isinstance(val, list) and len(val) in (2, 4) and all(
        isinstance(x, (int, float)) and not isinstance(x, bool) for x in val
    )


def scale_value(key, val):
    if val is None:
        return None
    if key in COORD_SCALAR_KEYS and isinstance(val, (int, float)) and not isinstance(val, bool):
        return scale_num(val)
    if key in COORD_LIST_KEYS:
        if is_num_list(val):
            return [scale_num(x) for x in val]
        if isinstance(val, list) and all(is_num_list(item) for item in val):
            return [[scale_num(x) for x in item] for item in val]
        if isinstance(val, dict):
            return {k: scale_value(k, v) for k, v in val.items()}
    if isinstance(val, dict):
        return {k: scale_value(k, v) for k, v in val.items()}
    if isinstance(val, list):
        return [scale_value("", item) for item in val]
    return val


def convert_config():
    src_yaml = SRC_APP / "profiles" / "fgo_cn_1600x900.yaml"
    with open(src_yaml, "r", encoding="utf-8") as f:
        data = yaml.safe_load(f)

    # Remove unused remote AI advisor and desktop-only device keys
    data.pop("model_advisor", None)
    data.pop("agent_bridge", None)

    scaled = scale_value("", data)
    scaled["screen"] = {"base_width": 1280, "base_height": 720}

    dst_json = DST_ASSETS / "profiles" / "fgo_cn_1280x720.json"
    dst_json.parent.mkdir(parents=True, exist_ok=True)
    with open(dst_json, "w", encoding="utf-8") as f:
        json.dump(scaled, f, ensure_ascii=False, indent=2)
    print(f"[OK] Config converted -> {dst_json} ({dst_json.stat().st_size} bytes)")


def convert_templates():
    src_dir = SRC_APP / "profiles" / "templates"
    dst_dir = DST_ASSETS / "profiles" / "templates"
    count = 0
    for src_file in src_dir.rglob("*.png"):
        rel = src_file.relative_to(src_dir)
        dst_file = dst_dir / rel
        dst_file.parent.mkdir(parents=True, exist_ok=True)
        with Image.open(src_file) as img:
            w, h = img.size
            nw = max(1, int(round(w * SCALE)))
            nh = max(1, int(round(h * SCALE)))
            resized = img.resize((nw, nh), Image.Resampling.LANCZOS)
            resized.save(dst_file, format="PNG")
        count += 1
    print(f"[OK] Resized {count} template PNGs (0.8x) -> {dst_dir}")


def copy_data_and_ocr():
    # Copy JSON metadata (servants, craft essences, mystic codes, wiki titles)
    src_data = SRC_APP / "data"
    dst_data = DST_ASSETS / "data"
    dst_data.mkdir(parents=True, exist_ok=True)
    json_count = 0
    for jf in src_data.glob("*.json"):
        shutil.copy2(jf, dst_data / jf.name)
        json_count += 1
    # Copy ort_class_icons
    src_ort = src_data / "ort_class_icons"
    if src_ort.exists():
        shutil.copytree(src_ort, dst_data / "ort_class_icons", dirs_exist_ok=True)
    print(f"[OK] Copied {json_count} data JSONs + ort_class_icons -> {dst_data}")

    # Copy PaddleOCR v4 ONNX models
    src_ocr = SRC_APP / "rapidocr_onnxruntime"
    dst_ocr = DST_ASSETS / "ocr"
    dst_ocr.mkdir(parents=True, exist_ok=True)
    ocr_count = 0
    for mf in src_ocr.rglob("*.onnx"):
        shutil.copy2(mf, dst_ocr / mf.name)
        ocr_count += 1
    print(f"[OK] Copied {ocr_count} ONNX OCR models -> {dst_ocr}")


if __name__ == "__main__":
    convert_config()
    convert_templates()
    copy_data_and_ocr()
    print("[DONE] All assets converted to 1280x720.")
