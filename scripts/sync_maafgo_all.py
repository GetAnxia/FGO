"""
Comprehensive sync from local E:\FGO\MaaFgo-win-x86_64-v2.0.54-MXU into FGO-Android assets:
1. Core CN pipelines (interlude, strengthening, free quest, Chaldea Gate, login, gift box, CE bomb, Ordeal Call, etc.)
2. All referenced native 1280x720 lossless PNG templates (CN + JP)
3. FGO-tuned ONNX OCR models if present
"""
import json
import shutil
from pathlib import Path

MAAFGO = Path(r"E:\FGO\MaaFgo-win-x86_64-v2.0.54-MXU")
ASSETS = Path(r"E:\FGO\FGO-Android\app\src\main\assets")

SRC_CN_PIPE = MAAFGO / "resource" / "base" / "pipeline"
SRC_CN_IMG = MAAFGO / "resource" / "base" / "image"
SRC_JP_IMG = MAAFGO / "resource" / "jp" / "image"
SRC_OCR = MAAFGO / "resource" / "model" / "ocr"

DST_PIPE = ASSETS / "maafgo" / "pipeline"
DST_CN_IMG = ASSETS / "maafgo" / "image"
DST_JP_IMG = ASSETS / "maafgo" / "jp" / "image"
DST_OCR = ASSETS / "ocr"

def walk_templates(obj, refs):
    if isinstance(obj, dict):
        for k, v in obj.items():
            if k == "template":
                if isinstance(v, str) and v.endswith(".png"):
                    refs.add(v)
                elif isinstance(v, list):
                    for item in v:
                        if isinstance(item, str) and item.endswith(".png"):
                            refs.add(item)
            else:
                walk_templates(v, refs)
    elif isinstance(obj, list):
        for item in obj:
            walk_templates(item, refs)

def main():
    DST_PIPE.mkdir(parents=True, exist_ok=True)
    # 1. Copy all CN pipeline JSONs
    pipe_count = 0
    refs = set()
    for jf in SRC_CN_PIPE.glob("*.json"):
        shutil.copy2(jf, DST_PIPE / jf.name)
        pipe_count += 1
        try:
            data = json.loads(jf.read_text(encoding="utf-8"))
            walk_templates(data, refs)
        except Exception:
            pass

    # 2. Copy all referenced CN native 1280x720 templates + matching JP templates
    cn_copied = 0
    jp_copied = 0
    for rel in sorted(refs):
        src_cn = SRC_CN_IMG / rel
        if src_cn.exists():
            dst = DST_CN_IMG / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src_cn, dst)
            cn_copied += 1
        src_jp = SRC_JP_IMG / rel
        if src_jp.exists():
            dst_j = DST_JP_IMG / rel
            dst_j.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src_jp, dst_j)
            jp_copied += 1

    # 3. Check FGO-tuned ONNX OCR models
    ocr_copied = 0
    if SRC_OCR.exists():
        for mf in SRC_OCR.rglob("*.onnx"):
            DST_OCR.mkdir(parents=True, exist_ok=True)
            shutil.copy2(mf, DST_OCR / mf.name)
            ocr_copied += 1

    print(f"[DONE] Pipelines: {pipe_count}, CN 1280x720 PNGs: {cn_copied}, JP 1280x720 PNGs: {jp_copied}, OCR ONNX: {ocr_copied}")

if __name__ == "__main__":
    main()
