import base64
import json
import os
import re
import subprocess
import sys
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

import cv2
import numpy as np

STUDIO_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(os.path.dirname(STUDIO_DIR))
HOTFIX_DIR = os.path.join(REPO_ROOT, "hotfix")
TASKS_DIR = os.path.join(HOTFIX_DIR, "fgo_oas", "tasks")
CN_IMG_DIR = os.path.join(HOTFIX_DIR, "images", "cn")
os.makedirs(CN_IMG_DIR, exist_ok=True)
os.makedirs(TASKS_DIR, exist_ok=True)

DEFAULT_MODULES = [
    ("main", "主页面"),
    ("chaldea_gate", "迦勒底之门"),
    ("interlude", "幕间物语"),
    ("strengthen", "强化任务"),
    ("advanced", "进阶关卡"),
    ("daily", "每日任务"),
    ("battle", "战斗与结算"),
    ("support_refill", "助战与苹果"),
    ("free_story", "自由本与主线"),
]
MODULE_LABELS = dict(DEFAULT_MODULES)
for _m, _ in DEFAULT_MODULES:
    os.makedirs(os.path.join(TASKS_DIR, _m, "assets", "res"), exist_ok=True)

sys.path.insert(0, HOTFIX_DIR)
sys.path.insert(0, STUDIO_DIR)
from fgo_oas.vision import VisionEngine  # noqa: E402
from assets_extract import extract_all, extract_module  # noqa: E402

VISION = VisionEngine(hotfix_dir=HOTFIX_DIR)
STATE = {"device": "", "frame_bgr": None}


def run_adb(args, timeout=10):
    cmd = ["adb"]
    if STATE["device"] and args[0] not in ("devices", "connect"):
        cmd += ["-s", STATE["device"]]
    cmd += args
    return subprocess.run(cmd, capture_output=True, timeout=timeout)


def normalize_1280x720(img_bgr):
    if img_bgr is None:
        return None
    if img_bgr.shape[1] != 1280 or img_bgr.shape[0] != 720:
        return cv2.resize(img_bgr, (1280, 720), interpolation=cv2.INTER_AREA)
    return img_bgr


def bgr_to_data_url(img_bgr):
    ok, buf = cv2.imencode(".png", img_bgr)
    if not ok:
        return ""
    return "data:image/png;base64," + base64.b64encode(buf.tobytes()).decode("ascii")


def safe_mod_name(raw: str) -> str:
    return re.sub(r"[^0-9a-zA-Z_]+", "_", raw.strip()).strip("_").lower() or "main"


def load_json_list(path: str):
    if not os.path.exists(path):
        return []
    with open(path, "r", encoding="utf-8") as f:
        data = json.load(f)
        return data if isinstance(data, list) else []


def save_json_list(path: str, items):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(items, f, ensure_ascii=False, indent=2)


class StudioHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def _send_json(self, obj, status=200):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _read_json(self):
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0:
            return {}
        return json.loads(self.rfile.read(length).decode("utf-8"))

    def do_GET(self):
        parsed = urlparse(self.path)
        if parsed.path in ("/", "/index.html"):
            with open(os.path.join(STUDIO_DIR, "index.html"), "rb") as f:
                body = f.read()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return

        if parsed.path == "/api/devices":
            try:
                p = run_adb(["devices"])
                lines = p.stdout.decode("utf-8", errors="ignore").splitlines()[1:]
                devs = [ln.split()[0] for ln in lines if ln.strip() and "\tdevice" in ln]
                self._send_json({"ok": True, "devices": devs, "current": STATE["device"]})
            except Exception as e:
                self._send_json({"ok": False, "error": str(e), "devices": []})
            return

        if parsed.path == "/api/modules":
            mods = sorted(
                d for d in os.listdir(TASKS_DIR)
                if os.path.isdir(os.path.join(TASKS_DIR, d, "assets"))
            )
            labeled = [{"id": m, "label": f"{MODULE_LABELS.get(m, m)} ({m})"} for m in mods]
            self._send_json({"ok": True, "modules": labeled})
            return

        if parsed.path == "/api/module_assets":
            qs = parse_qs(parsed.query)
            mod = safe_mod_name(qs.get("module", ["main"])[0])
            adir = os.path.join(TASKS_DIR, mod, "assets")
            py_path = os.path.join(TASKS_DIR, mod, "assets.py")
            py_code = ""
            if os.path.exists(py_path):
                with open(py_path, "r", encoding="utf-8") as f:
                    py_code = f.read()
            self._send_json({
                "ok": True,
                "module": mod,
                "image": load_json_list(os.path.join(adir, "image.json")),
                "ocr": load_json_list(os.path.join(adir, "ocr.json")),
                "click": load_json_list(os.path.join(adir, "click.json")),
                "swipe": load_json_list(os.path.join(adir, "swipe.json")),
                "assets_py": py_code,
            })
            return

        self.send_error(404)

    def do_POST(self):
        parsed = urlparse(self.path)
        body = self._read_json()

        if parsed.path == "/api/connect":
            addr = str(body.get("address", "")).strip()
            if not addr:
                self._send_json({"ok": False, "error": "请输入模拟器地址，例如 127.0.0.1:16384"})
                return
            try:
                p = run_adb(["connect", addr])
                out = (p.stdout + p.stderr).decode("utf-8", errors="ignore").strip()
                STATE["device"] = addr
                self._send_json({"ok": True, "message": out, "device": addr})
            except Exception as e:
                self._send_json({"ok": False, "error": str(e)})
            return

        if parsed.path == "/api/screenshot":
            if body.get("device"):
                STATE["device"] = str(body["device"]).strip()
            try:
                p = run_adb(["exec-out", "screencap", "-p"], timeout=12)
                arr = np.frombuffer(p.stdout, dtype=np.uint8)
                img = normalize_1280x720(cv2.imdecode(arr, cv2.IMREAD_COLOR))
                if img is None:
                    self._send_json({"ok": False, "error": "ADB 截屏失败，请检查模拟器连接"})
                    return
                STATE["frame_bgr"] = img
                self._send_json({"ok": True, "image": bgr_to_data_url(img)})
            except Exception as e:
                self._send_json({"ok": False, "error": str(e)})
            return

        if parsed.path == "/api/upload":
            b64 = str(body.get("image", ""))
            if "," in b64:
                b64 = b64.split(",", 1)[1]
            try:
                raw = base64.b64decode(b64)
                arr = np.frombuffer(raw, dtype=np.uint8)
                img = normalize_1280x720(cv2.imdecode(arr, cv2.IMREAD_COLOR))
                if img is None:
                    self._send_json({"ok": False, "error": "无法解析图片"})
                    return
                STATE["frame_bgr"] = img
                self._send_json({"ok": True, "image": bgr_to_data_url(img)})
            except Exception as e:
                self._send_json({"ok": False, "error": str(e)})
            return

        if parsed.path == "/api/save_asset":
            mod = safe_mod_name(str(body.get("module", "main")))
            kind = str(body.get("kind", "image")).strip().lower()
            name = str(body.get("name", "")).strip()
            desc = str(body.get("description", "")).strip()
            if not name:
                self._send_json({"ok": False, "error": "请填写资产名称（如 main_notice）"})
                return

            adir = os.path.join(TASKS_DIR, mod, "assets")
            res_dir = os.path.join(adir, "res")
            os.makedirs(res_dir, exist_ok=True)
            jpath = os.path.join(adir, f"{kind}.json")
            items = [it for it in load_json_list(jpath) if it.get("name") != name]

            if kind == "image":
                img = STATE["frame_bgr"]
                roi = body.get("roi", [])
                if img is None or len(roi) != 4:
                    self._send_json({"ok": False, "error": "请先加载画面并框选 Image 区域"})
                    return
                x1, y1, x2, y2 = [max(0, int(v)) for v in roi]
                x2, y2 = min(1280, x2), min(720, y2)
                w, h = x2 - x1, y2 - y1
                if w <= 2 or h <= 2:
                    self._send_json({"ok": False, "error": "框选区域过小"})
                    return
                fname = name if name.lower().endswith(".png") else f"{name}.png"
                out_png = os.path.join(res_dir, fname)
                ok, buf = cv2.imencode(".png", img[y1:y2, x1:x2])
                if ok:
                    with open(out_png, "wb") as f:
                        f.write(buf.tobytes())
                rel_file = f"fgo_oas/tasks/{mod}/assets/res/{fname}"
                bx1, by1 = max(0, x1 - 20), max(0, y1 - 20)
                bx2, by2 = min(1280, x2 + 20), min(720, y2 + 20)
                items.append({
                    "name": name,
                    "file": rel_file,
                    "roi_front": [x1, y1, w, h],
                    "roi_back": [bx1, by1, bx2 - bx1, by2 - by1],
                    "threshold": float(body.get("threshold", 0.80)),
                    "description": desc,
                })
            elif kind == "ocr":
                roi = body.get("roi", [])
                if len(roi) != 4:
                    self._send_json({"ok": False, "error": "请框选 OCR 区域"})
                    return
                x1, y1, x2, y2 = [int(v) for v in roi]
                items.append({
                    "name": name,
                    "roi": [x1, y1, x2 - x1, y2 - y1],
                    "keyword": str(body.get("keyword", "")).strip(),
                    "description": desc,
                })
            elif kind == "click":
                roi = body.get("roi", [])
                if len(roi) != 4:
                    self._send_json({"ok": False, "error": "请框选 Click 点击区域"})
                    return
                x1, y1, x2, y2 = [int(v) for v in roi]
                items.append({
                    "name": name,
                    "roi_front": [x1, y1, x2 - x1, y2 - y1],
                    "description": desc,
                })
            elif kind == "swipe":
                pt1 = body.get("start", [])
                pt2 = body.get("end", [])
                if len(pt1) != 2 or len(pt2) != 2:
                    self._send_json({"ok": False, "error": "请在画布上拖拽画出滑动起点到终点"})
                    return
                items.append({
                    "name": name,
                    "roi_front": [max(0, int(pt1[0]) - 20), max(0, int(pt1[1]) - 20), 40, 40],
                    "roi_back": [max(0, int(pt2[0]) - 20), max(0, int(pt2[1]) - 20), 40, 40],
                    "description": desc,
                })
            else:
                self._send_json({"ok": False, "error": f"未知类型: {kind}"})
                return

            save_json_list(jpath, items)
            VISION._template_cache.clear()
            py_path = extract_module(TASKS_DIR, mod)
            with open(py_path, "r", encoding="utf-8") as f:
                py_code = f.read()
            self._send_json({"ok": True, "module": mod, "kind": kind, "assets_py": py_code})
            return

        if parsed.path == "/api/extract_all":
            res = extract_all(HOTFIX_DIR)
            self._send_json({"ok": True, "generated": res})
            return

        if parsed.path == "/api/test_ocr":
            img = STATE["frame_bgr"]
            roi = body.get("roi")
            if img is None:
                self._send_json({"ok": False, "error": "请先截屏或上传一张游戏截图"})
                return
            if VISION._ocr_provider is None:
                self._send_json({"ok": False, "error": "未安装 rapidocr-onnxruntime，可执行: pip install rapidocr-onnxruntime"})
                return
            boxes = VISION.ocr(img, roi if roi and len(roi) == 4 else None)
            self._send_json({
                "ok": True,
                "results": [{"text": b.text, "score": round(b.score, 3), "box": list(b.box)} for b in boxes],
            })
            return

        self.send_error(404)


def main():
    port = int(os.environ.get("STUDIO_PORT", "8765"))
    server = ThreadingHTTPServer(("127.0.0.1", port), StudioHandler)
    url = f"http://127.0.0.1:{port}"
    print(f"[Asxian OAS Studio] Running at {url}", flush=True)
    webbrowser.open(url)
    server.serve_forever()


if __name__ == "__main__":
    main()
