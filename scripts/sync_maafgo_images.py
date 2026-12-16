"""
Recursively scan all MaaFgo v2 pipeline JSONs in FGO-Android assets and copy every
referenced native 1280x720 PNG template from local MaaFgo into app/src/main/assets/maafgo/image/.
"""
import json
import shutil
from pathlib import Path

SRC_IMG_ROOT = Path(r"E:\FGO\MaaFgo-win-x86_64-v2.0.54-MXU\resource\base\image")
PIPELINE_DIR = Path(r"E:\FGO\FGO-Android\app\src\main\assets\maafgo\pipeline")
DST_IMG_ROOT = Path(r"E:\FGO\FGO-Android\app\src\main\assets\maafgo\image")

def walk(obj, refs):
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
                walk(v, refs)
    elif isinstance(obj, list):
        for item in obj:
            walk(item, refs)

def main():
    refs = set()
    for jf in PIPELINE_DIR.glob("*.json"):
        data = json.loads(jf.read_text(encoding="utf-8"))
        walk(data, refs)

    copied = 0
    missing = 0
    for rel in sorted(refs):
        src = SRC_IMG_ROOT / rel
        if src.exists():
            dst = DST_IMG_ROOT / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dst)
            copied += 1
        else:
            missing += 1
    print(f"[DONE] Copied {copied} native 1280x720 MaaFgo templates (missing: {missing}) -> {DST_IMG_ROOT}")

if __name__ == "__main__":
    main()
