import base64
import json
import os
import subprocess
import sys
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

import cv2
import numpy as np

STUDIO_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(os.path.dirname(STUDIO_DIR))
HOTFIX_DIR = os.path.join(REPO_ROOT, "hotfix")
CN_IMG_DIR = os.path.join(HOTFIX_DIR, "images", "cn")
os.makedirs(CN_IMG_DIR, exist_ok=True)

sys.path.insert(0, HOTFIX_DIR)
from fgo_oas.vision import VisionEngine  # noqa: E402

VISION = VisionEngine(hotfix_dir=HOTFIX_DIR)
STATE = {
    "device": "",
    "frame_bgr": None,
}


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
            html_path = os.path.join(STUDIO_DIR, "index.html")
            with open(html_path, "rb") as f:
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

        if parsed.path == "/api/templates":
            files = sorted(f for f in os.listdir(CN_IMG_DIR) if f.lower().endswith(".png"))
            self._send_json({"ok": True, "templates": files})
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

        if parsed.path == "/api/crop":
            img = STATE["frame_bgr"]
            if img is None:
                self._send_json({"ok": False, "error": "请先截屏或上传一张游戏截图"})
                return
            name = str(body.get("name", "")).strip()
            roi = body.get("roi", [])
            if not name or len(roi) != 4:
                self._send_json({"ok": False, "error": "请填写模板文件名并框选区域"})
                return
            if not name.lower().endswith(".png"):
                name += ".png"
            x1, y1, x2, y2 = [max(0, int(v)) for v in roi]
            x2, y2 = min(1280, x2), min(720, y2)
            if x2 <= x1 or y2 <= y1:
                self._send_json({"ok": False, "error": "框选区域无效"})
                return
            out_path = os.path.join(CN_IMG_DIR, name)
            crop = img[y1:y2, x1:x2]
            ok, buf = cv2.imencode(".png", crop)
            if ok:
                with open(out_path, "wb") as f:
                    f.write(buf.tobytes())
            VISION._template_cache.clear()
            snippet = {
                "type": "template",
                "template": f"images/cn/{name}",
                "roi": [max(0, x1 - 15), max(0, y1 - 15), min(1280, x2 + 15), min(720, y2 + 15)],
                "threshold": 0.80,
            }
            self._send_json({"ok": True, "saved": out_path, "snippet": snippet})
            return

        if parsed.path == "/api/test_match":
            img = STATE["frame_bgr"]
            tpl = str(body.get("template", "")).strip()
            roi = body.get("roi")
            if img is None or not tpl:
                self._send_json({"ok": False, "error": "缺少画面或模板"})
                return
            m = VISION.match_template(img, f"images/cn/{tpl}", roi if roi and len(roi) == 4 else None, 0.75)
            self._send_json({
                "ok": True,
                "found": m.found,
                "score": round(m.score, 4),
                "box": [m.x, m.y, m.x + m.w, m.y + m.h],
            })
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
    print(f"[Asxian Studio] Running at {url} (hotfix={HOTFIX_DIR})", flush=True)
    webbrowser.open(url)
    server.serve_forever()


if __name__ == "__main__":
    main()
