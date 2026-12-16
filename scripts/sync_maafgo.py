"""
Fetch core MaaFgo pipeline JSON files from xlxyvergil/MaaFgo into
app/src/main/assets/maafgo/pipeline/ for offline execution in FGO-Android.
"""
import json
import urllib.request
from pathlib import Path

DST_DIR = Path(r"E:\FGO\FGO-Android\app\src\main\assets\maafgo\pipeline")
DST_DIR.mkdir(parents=True, exist_ok=True)

BASE_RAW = "https://raw.githubusercontent.com/xlxyvergil/MaaFgo/main/assets/resource/base/pipeline/"
PIPELINES = [
    "助战选择.json",
    "助战刷新.json",
    "原生自动战斗.json",
    "原生自动战斗调度.json",
    "友情召唤.json",
    "主线剧情选项.json",
    "剧情通用选项.json",
    "主线地图定位.json",
    "主线公告弹窗.json",
    "回主界面.json",
]

def main():
    ok = 0
    for name in PIPELINES:
        url = BASE_RAW + urllib.parse.quote(name)
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "FGO-Android-Sync"})
            with urllib.request.urlopen(req, timeout=20) as resp:
                raw = resp.read().decode("utf-8")
            # Validate JSON before saving
            json.loads(raw)
            out = DST_DIR / name
            out.write_text(raw, encoding="utf-8")
            print(f"[OK] {name} ({len(raw)} bytes)")
            ok += 1
        except Exception as e:
            print(f"[WARN] Skip {name}: {e}")
    print(f"[DONE] Synced {ok}/{len(PIPELINES)} MaaFgo pipelines -> {DST_DIR}")

if __name__ == "__main__":
    import urllib.parse
    main()
