import asyncio
import base64
import json
import os
import re
import subprocess
import sys
import uuid
import webbrowser
from pathlib import Path
from typing import Any, Dict, List, Optional

import cv2
import numpy as np
import uvicorn
from fastapi import FastAPI, File, Form, HTTPException, Query, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, Response
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

BASE_DIR = Path(__file__).resolve().parent
REPO_ROOT = BASE_DIR.parent.parent
HOTFIX_DIR = REPO_ROOT / "hotfix"
TASKS_DIR = REPO_ROOT / "tasks"
WEB_DIR = BASE_DIR / "web"

sys.path.insert(0, str(BASE_DIR))
sys.path.insert(0, str(HOTFIX_DIR))
sys.path.insert(0, str(REPO_ROOT / "tools" / "studio"))

from annotator_rule_schema import get_schema_payload  # noqa: E402
from assets_extract import extract_module  # noqa: E402
from fgo_oas.vision import VisionEngine  # noqa: E402

FGO_TASKS = [
    ("Main", "主页面"),
    ("ChaldeaGate", "迦勒底之门"),
    ("Interlude", "幕间物语"),
    ("Strengthen", "强化任务"),
    ("Advanced", "进阶关卡"),
    ("Daily", "每日任务"),
    ("Battle", "战斗与结算"),
    ("SupportRefill", "助战与苹果"),
    ("FreeStory", "自由本与主线"),
]
TASK_LABELS = dict(FGO_TASKS)

for _t, _ in FGO_TASKS:
    _res_dir = TASKS_DIR / _t / "res"
    _res_dir.mkdir(parents=True, exist_ok=True)
    for _jf in ("image.json", "ocr.json", "click.json", "swipe.json"):
        _jp = _res_dir / _jf
        if not _jp.exists():
            _jp.write_text("[]", encoding="utf-8")

VISION = VisionEngine(hotfix_dir=str(HOTFIX_DIR))
SESSIONS: Dict[str, Dict[str, Any]] = {}

app = FastAPI(title="Asxian FGO OAS Annotator")
app.mount("/tool/annotator/static", StaticFiles(directory=str(WEB_DIR / "static")), name="annotator_static")


def _normalize_png(raw: bytes) -> bytes:
    arr = np.frombuffer(raw, dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if img is None:
        return raw
    if img.shape[1] != 1280 or img.shape[0] != 720:
        img = cv2.resize(img, (1280, 720), interpolation=cv2.INTER_AREA)
    ok, buf = cv2.imencode(".png", img)
    return buf.tobytes() if ok else raw


def _get_session(session_id: str) -> Dict[str, Any]:
    if session_id not in SESSIONS:
        SESSIONS[session_id] = {"session_id": session_id, "images": {}, "order": [], "emulator": {"running": False, "serial": ""}}
    return SESSIONS[session_id]


@app.get("/")
def root_redirect():
    return FileResponse(str(WEB_DIR / "index.html"))


@app.get("/tool/annotator")
def annotator_index():
    return FileResponse(str(WEB_DIR / "index.html"))


@app.get("/tool/annotator/api/rules/schema")
def get_rules_schema():
    return {"code": "ok", **get_schema_payload()}


@app.post("/tool/annotator/api/session")
def create_session():
    sid = uuid.uuid4().hex
    _get_session(sid)
    return {"code": "ok", "session_id": sid, "session": {"session_id": sid}}


@app.get("/tool/annotator/api/session/{session_id}")
def get_session(session_id: str):
    s = _get_session(session_id)
    return {"code": "ok", "session": {"session_id": session_id, "image_count": len(s["order"]), "emulator": s["emulator"]}}


@app.delete("/tool/annotator/api/session/{session_id}")
@app.post("/tool/annotator/api/session/{session_id}/close")
def close_session(session_id: str):
    SESSIONS.pop(session_id, None)
    return {"ok": True}


@app.get("/tool/annotator/api/configs")
def get_configs():
    p = subprocess.run(["adb", "devices"], capture_output=True, timeout=5)
    lines = p.stdout.decode("utf-8", errors="ignore").splitlines()[1:]
    online = [ln.split()[0] for ln in lines if ln.strip() and "\tdevice" in ln]
    candidates = ["127.0.0.1:16416", "127.0.0.1:16384", "127.0.0.1:7555", "127.0.0.1:5555"]
    merged = list(dict.fromkeys(online + candidates))
    return {"code": "ok", "configs": merged, "default": merged[0] if merged else "127.0.0.1:16416"}


@app.get("/tool/annotator/api/tasks")
def get_tasks():
    dirs = sorted(d.name for d in TASKS_DIR.iterdir() if d.is_dir() and not d.name.startswith("__"))
    return {"tasks": [{"name": d, "label": f"{TASK_LABELS.get(d, d)} ({d})"} for d in dirs]}


@app.get("/tool/annotator/api/rules/source")
def get_rules_source(dir_path: str = Query(default="")):
    base = TASKS_DIR if not dir_path else (TASKS_DIR / dir_path)
    if not base.exists():
        return {"code": "ok", "base_dir": dir_path, "directories": [], "json_files": []}
    dirs: List[str] = []
    files: List[str] = []
    for p in sorted(base.iterdir(), key=lambda x: x.name.lower()):
        if p.name.startswith("__") or p.name.startswith("."):
            continue
        if p.is_dir():
            dirs.append(p.name)
        elif p.suffix.lower() == ".json":
            files.append(p.name)
    return {"code": "ok", "base_dir": dir_path, "directories": dirs, "json_files": files}


class SourceCreateReq(BaseModel):
    dir_path: str = ""
    file_name: str = ""
    name: str = ""
    rule_type: str = "image"


@app.post("/tool/annotator/api/rules/source/create")
def create_rule_source(req: SourceCreateReq):
    target_dir = TASKS_DIR / req.dir_path if req.dir_path else TASKS_DIR
    target_dir.mkdir(parents=True, exist_ok=True)
    raw_name = (req.file_name or req.name).strip()
    fname = raw_name if raw_name.endswith(".json") else f"{raw_name}.json"
    fpath = target_dir / fname
    if not fpath.exists():
        fpath.write_text("[]", encoding="utf-8")
    rel = str(fpath.relative_to(TASKS_DIR)).replace("\\", "/")
    return {"code": "ok", "base_dir": req.dir_path, "file_name": fname, "file": rel, "path": rel}


class SourceDeleteReq(BaseModel):
    dir_path: str = ""
    file_name: str = ""
    path: str = ""


@app.post("/tool/annotator/api/rules/source/delete")
def delete_rule_source(req: SourceDeleteReq):
    p = (TASKS_DIR / req.path) if req.path else (TASKS_DIR / req.dir_path / req.file_name)
    if p.exists() and p.is_file():
        p.unlink()
    return {"code": "ok"}


@app.get("/tool/annotator/api/rules/load")
def load_rules(task_name: str = Query(default=""), json_relpath: str = Query(default=""), path: str = Query(default="")):
    p = (TASKS_DIR / path) if path else (TASKS_DIR / task_name / json_relpath)
    items = []
    if p.exists():
        try:
            loaded = json.loads(p.read_text(encoding="utf-8"))
            if isinstance(loaded, list):
                items = loaded
        except Exception:
            items = []
    stem = p.stem.lower()
    rtype = "ocr" if "ocr" in stem else ("click" if "click" in stem else ("swipe" if "swipe" in stem else "image"))
    return {"code": "ok", "task_name": task_name, "json_relpath": json_relpath, "rule_type": rtype, "rules": items, "items": items}


@app.post("/tool/annotator/api/rules/save")
def save_rules(body: Dict[str, Any]):
    task_name = str(body.get("task_name", "")).strip()
    json_relpath = str(body.get("json_relpath", "")).strip()
    path = str(body.get("path", "")).strip()
    rules = body.get("rules") if body.get("rules") is not None else body.get("items", [])
    p = (TASKS_DIR / path) if path else (TASKS_DIR / task_name / json_relpath)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(rules, ensure_ascii=False, indent=2), encoding="utf-8")
    try:
        mod_name = task_name or path.replace("\\", "/").split("/")[0]
        if mod_name:
            extract_module(str(TASKS_DIR), mod_name)
    except Exception:
        pass
    return {"code": "ok", "generate_status": "success", "saved_count": len(rules)}


@app.get("/tool/annotator/api/rules/image-preview")
def image_preview(task_name: str = Query(default=""), json_relpath: str = Query(default=""), image_name: str = Query(default=""), path: str = Query(default="")):
    if path:
        p = TASKS_DIR / path
    else:
        base_dir = (TASKS_DIR / task_name / json_relpath).parent
        cand1 = base_dir / image_name
        cand2 = TASKS_DIR / task_name / "res" / image_name
        p = cand1 if cand1.exists() else cand2
    if not p.exists():
        raise HTTPException(status_code=404, detail="Image not found")
    return FileResponse(str(p))


@app.post("/tool/annotator/api/rules/image/delete")
def delete_rule_image(body: Dict[str, Any]):
    task_name = str(body.get("task_name", "")).strip()
    json_relpath = str(body.get("json_relpath", "")).strip()
    image_name = str(body.get("image_name", "")).strip()
    if image_name:
        base_dir = (TASKS_DIR / task_name / json_relpath).parent
        for cand in (base_dir / image_name, TASKS_DIR / task_name / "res" / image_name):
            if cand.exists() and cand.is_file():
                cand.unlink()
    return {"code": "ok", "image_name": image_name}


@app.post("/tool/annotator/api/images/upload")
async def upload_images(session_id: str = Form(...), files: List[UploadFile] = File(...)):
    s = _get_session(session_id)
    added = []
    for f in files:
        raw = await f.read()
        png = _normalize_png(raw)
        iid = uuid.uuid4().hex[:12]
        s["images"][iid] = {"id": iid, "name": f.filename or f"{iid}.png", "bytes": png}
        s["order"].append(iid)
        added.append({
            "id": iid,
            "image_id": iid,
            "name": s["images"][iid]["name"],
            "url": f"/tool/annotator/api/images/{session_id}/{iid}",
            "width": 1280,
            "height": 720,
        })
    return {"code": "ok", "ok": True, "images": added}


@app.get("/tool/annotator/api/images")
def list_images(session_id: str = Query(...)):
    s = _get_session(session_id)
    res = [
        {
            "id": iid,
            "image_id": iid,
            "name": s["images"][iid]["name"],
            "url": f"/tool/annotator/api/images/{session_id}/{iid}",
            "width": 1280,
            "height": 720,
        }
        for iid in s["order"]
        if iid in s["images"]
    ]
    return {"code": "ok", "session_id": session_id, "images": res}


@app.get("/tool/annotator/api/images/{session_id}/{image_id}")
def get_image(session_id: str, image_id: str):
    s = _get_session(session_id)
    item = s["images"].get(image_id)
    if not item:
        raise HTTPException(status_code=404, detail="Image not found")
    return Response(content=item["bytes"], media_type="image/png")


@app.delete("/tool/annotator/api/images/{session_id}/{image_id}")
def delete_image(session_id: str, image_id: str):
    s = _get_session(session_id)
    s["images"].pop(image_id, None)
    if image_id in s["order"]:
        s["order"].remove(image_id)
    return {"code": "ok"}


class BatchDeleteReq(BaseModel):
    session_id: str
    image_ids: List[str] = []


@app.post("/tool/annotator/api/images/delete-batch")
def delete_images_batch(req: BatchDeleteReq):
    s = _get_session(req.session_id)
    for iid in req.image_ids:
        s["images"].pop(iid, None)
        if iid in s["order"]:
            s["order"].remove(iid)
    return {"code": "ok"}


class ClearReq(BaseModel):
    session_id: str


@app.post("/tool/annotator/api/images/clear")
def clear_images(req: ClearReq):
    s = _get_session(req.session_id)
    s["images"].clear()
    s["order"].clear()
    return {"code": "ok"}


@app.post("/tool/annotator/api/images/crop-save")
def crop_save(body: Dict[str, Any]):
    sid = str(body.get("session_id", ""))
    iid = str(body.get("image_id", ""))
    raw_roi = body.get("roi", [])
    if isinstance(raw_roi, str):
        roi = [int(float(v.strip())) for v in raw_roi.split(",") if v.strip()]
    elif isinstance(raw_roi, list):
        roi = [int(float(v)) for v in raw_roi]
    else:
        roi = []
    s = _get_session(sid)
    item = s["images"].get(iid)
    if not item or len(roi) != 4:
        raise HTTPException(status_code=400, detail="Invalid image or roi")
    arr = np.frombuffer(item["bytes"], dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    x, y, w, h = roi
    crop = img[max(0, y):min(720, y + h), max(0, x):min(1280, x + w)]
    task_name = str(body.get("task_name", "")).strip()
    image_name = str(body.get("image_name", "")).strip()
    save_path = str(body.get("save_path", "")).strip()
    if save_path:
        out_p = TASKS_DIR / save_path
    else:
        if not image_name.lower().endswith(".png"):
            image_name += ".png"
        out_p = TASKS_DIR / task_name / "res" / image_name
    out_p.parent.mkdir(parents=True, exist_ok=True)
    ok, buf = cv2.imencode(".png", crop)
    if ok:
        out_p.write_bytes(buf.tobytes())
    return {"code": "ok", "image_name": out_p.name, "file": str(out_p.relative_to(TASKS_DIR)).replace("\\", "/")}


def _detect_adb_serial(preferred: str = "") -> str:
    if preferred:
        subprocess.run(["adb", "connect", preferred], capture_output=True, timeout=5)
    p = subprocess.run(["adb", "devices"], capture_output=True, timeout=5)
    lines = p.stdout.decode("utf-8", errors="ignore").splitlines()[1:]
    devs = [ln.split()[0] for ln in lines if ln.strip() and "\tdevice" in ln]
    if devs:
        return devs[0]
    for port in ("127.0.0.1:16384", "127.0.0.1:5555", "127.0.0.1:7555", "127.0.0.1:16416"):
        subprocess.run(["adb", "connect", port], capture_output=True, timeout=3)
    p2 = subprocess.run(["adb", "devices"], capture_output=True, timeout=5)
    lines2 = p2.stdout.decode("utf-8", errors="ignore").splitlines()[1:]
    devs2 = [ln.split()[0] for ln in lines2 if ln.strip() and "\tdevice" in ln]
    return devs2[0] if devs2 else ""


def _capture_jpeg_1280x720(serial: str) -> Optional[bytes]:
    cmd = ["adb"]
    if serial:
        cmd += ["-s", serial]
    cmd += ["exec-out", "screencap", "-p"]
    p = subprocess.run(cmd, capture_output=True, timeout=8)
    if not p.stdout:
        return None
    arr = np.frombuffer(p.stdout, dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if img is None:
        return None
    if img.shape[1] != 1280 or img.shape[0] != 720:
        img = cv2.resize(img, (1280, 720), interpolation=cv2.INTER_AREA)
    ok, buf = cv2.imencode(".jpg", img, [int(cv2.IMWRITE_JPEG_QUALITY), 85])
    return buf.tobytes() if ok else None


@app.get("/tool/annotator/api/emulator/status")
def emulator_status(session_id: str = Query(...)):
    s = _get_session(session_id)
    em = s["emulator"]
    payload = {
        "state": "running" if em.get("running") else "stopped",
        "running": bool(em.get("running")),
        "serial": em.get("serial", ""),
        "frame_rate": em.get("frame_rate", 2),
    }
    return {"code": "ok", "session_id": session_id, "emulator": payload, **payload}


@app.post("/tool/annotator/api/emulator/start")
def emulator_start(body: Dict[str, Any]):
    sid = str(body.get("session_id", ""))
    req_serial = str(body.get("serial") or body.get("config_name") or "").strip()
    if req_serial and (":" in req_serial or req_serial.startswith("emulator-")):
        subprocess.run(["adb", "connect", req_serial], capture_output=True, timeout=5)
        serial = req_serial
    else:
        serial = _detect_adb_serial("")
    fps = max(1, min(10, int(body.get("frame_rate", 2))))
    s = _get_session(sid)
    if not serial:
        raise HTTPException(status_code=400, detail="未检测到在线模拟器，请确认模拟器已启动并开启 ADB 调试")
    s["emulator"] = {"running": True, "serial": serial, "frame_rate": fps}
    payload = {"state": "running", "running": True, "serial": serial, "frame_rate": fps}
    return {"code": "ok", "emulator": payload, **payload}


@app.post("/tool/annotator/api/emulator/stop")
def emulator_stop(body: Dict[str, Any]):
    sid = str(body.get("session_id", ""))
    s = _get_session(sid)
    s["emulator"]["running"] = False
    payload = {"state": "stopped", "running": False, "serial": s["emulator"].get("serial", "")}
    return {"code": "ok", "emulator": payload, **payload}


@app.post("/tool/annotator/api/emulator/capture")
def emulator_capture(body: Dict[str, Any]):
    sid = str(body.get("session_id", ""))
    s = _get_session(sid)
    cmd = ["adb"]
    if s["emulator"].get("serial"):
        cmd += ["-s", s["emulator"]["serial"]]
    cmd += ["exec-out", "screencap", "-p"]
    p = subprocess.run(cmd, capture_output=True, timeout=12)
    if not p.stdout:
        raise HTTPException(status_code=500, detail="ADB capture failed")
    png = _normalize_png(p.stdout)
    iid = uuid.uuid4().hex[:12]
    name = f"capture_{len(s['order'])+1}.png"
    s["images"][iid] = {"id": iid, "name": name, "bytes": png}
    s["order"].append(iid)
    img_obj = {
        "id": iid,
        "image_id": iid,
        "name": name,
        "url": f"/tool/annotator/api/images/{sid}/{iid}",
        "width": 1280,
        "height": 720,
    }
    return {"code": "ok", "ok": True, "image": img_obj, **img_obj}


def _parse_roi(val, default=(0, 0, 1280, 720)):
    if isinstance(val, str):
        parts = [int(float(v.strip())) for v in val.split(",") if v.strip()]
        if len(parts) == 4:
            return parts
    elif isinstance(val, list) and len(val) == 4:
        return [int(float(v)) for v in val]
    return list(default)


@app.post("/tool/annotator/api/rules/test")
def test_rule(body: Dict[str, Any]):
    sid = str(body.get("session_id", ""))
    iid = str(body.get("image_id", ""))
    s = _get_session(sid)
    item = s["images"].get(iid)
    if not item:
        return {"code": "ok", "result": {"matched": False, "message": "未选择图片"}}
    arr = np.frombuffer(item["bytes"], dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    rtype = str(body.get("rule_type", "image")).lower()
    rule = body.get("rule") or {}
    task_name = str(body.get("task_name", "")).strip()
    json_relpath = str(body.get("json_relpath", "")).strip()

    rf = _parse_roi(rule.get("roiFront") or body.get("roi_front"), (0, 0, 1280, 720))
    rb = _parse_roi(rule.get("roiBack") or body.get("roi_back"), (0, 0, 1280, 720))

    if rtype == "image":
        image_name = str(rule.get("imageName", "")).strip()
        threshold = float(rule.get("threshold", 0.80))
        base_dir = (TASKS_DIR / task_name / json_relpath).parent if task_name else TASKS_DIR
        tpl_path = base_dir / image_name
        if not tpl_path.exists():
            tpl_path = TASKS_DIR / task_name / "res" / image_name
        if not tpl_path.exists():
            return {"code": "ok", "result": {"matched": False, "message": f"未找到模板图片: {image_name}"}}
        tpl = cv2.imdecode(np.fromfile(str(tpl_path), dtype=np.uint8), cv2.IMREAD_COLOR)
        bx, by, bw, bh = rb
        ox, oy = max(0, bx), max(0, by)
        search = img[oy:min(720, by + bh), ox:min(1280, bx + bw)]
        if tpl is None or search.shape[0] < tpl.shape[0] or search.shape[1] < tpl.shape[1]:
            return {"code": "ok", "result": {"matched": False, "message": "roiBack 搜索区域小于模板尺寸"}}
        res = cv2.matchTemplate(search, tpl, cv2.TM_CCOEFF_NORMED)
        _, max_val, _, max_loc = cv2.minMaxLoc(res)
        matched = float(max_val) >= threshold
        hit_roi = f"{ox + max_loc[0]},{oy + max_loc[1]},{tpl.shape[1]},{tpl.shape[0]}"
        return {
            "code": "ok",
            "result": {
                "matched": matched,
                "score": round(float(max_val), 4),
                "threshold": threshold,
                "roiFront": hit_roi,
                "roiBack": f"{bx},{by},{bw},{bh}",
            },
        }

    if rtype == "ocr":
        x, y, w, h = rf
        boxes = VISION.ocr(img, (x, y, x + w, y + h))
        texts = [b.text for b in boxes]
        kw = str(rule.get("keyword", "")).strip()
        matched = any(kw in t for t in texts) if kw else bool(texts)
        return {
            "code": "ok",
            "result": {
                "matched": matched,
                "keyword": kw,
                "texts": texts,
                "roiFront": f"{x},{y},{w},{h}",
                "roiBack": f"{rb[0]},{rb[1]},{rb[2]},{rb[3]}",
            },
        }

    return {
        "code": "ok",
        "result": {
            "matched": True,
            "roiFront": f"{rf[0]},{rf[1]},{rf[2]},{rf[3]}",
            "roiBack": f"{rb[0]},{rb[1]},{rb[2]},{rb[3]}",
        },
    }


@app.websocket("/tool/annotator/ws/{session_id}")
async def ws_endpoint(websocket: WebSocket, session_id: str):
    await websocket.accept()
    s = _get_session(session_id)
    try:
        while True:
            if s["emulator"].get("running"):
                serial = s["emulator"].get("serial", "")
                fps = max(1, min(10, int(s["emulator"].get("frame_rate", 2))))
                frame = await asyncio.to_thread(_capture_jpeg_1280x720, serial)
                if frame:
                    await websocket.send_bytes(frame)
                await asyncio.sleep(1.0 / fps)
            else:
                await asyncio.sleep(0.4)
    except (WebSocketDisconnect, RuntimeError):
        pass


if __name__ == "__main__":
    port = int(os.environ.get("ASIAN_ANNOTATOR_PORT", "22258"))
    url = f"http://127.0.0.1:{port}/tool/annotator"
    print(f"[Asxian FGO OAS Annotator] {url}", flush=True)
    webbrowser.open(url)
    uvicorn.run(app, host="127.0.0.1", port=port, log_level="warning")
