"""
Asxian VirtualDisplay Custom Controller Bridge for MaaFgo Python Agent.
Connects MaaFramework's CustomController callbacks (screencap / click / swipe)
directly to Asxian's UID 2000 60 FPS headless VirtualDisplay daemon on 127.0.0.1:18945.
"""
import os
import socket
import struct

VD_HOST = "127.0.0.1"
VD_PORT = int(os.environ.get("ASIAN_VD_PORT", "18945"))


def _write_utf(sock: socket.socket, text: str) -> None:
    raw = text.encode("utf-8")
    sock.sendall(struct.pack(">H", len(raw)) + raw)


def _recv_exact(sock: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            break
        buf.extend(chunk)
    return bytes(buf)


class AsxianVirtualDisplayController:
    """Drop-in 1280x720 screencap/touch backend for MaaFgo on Android VirtualDisplay."""

    def screencap_jpeg(self) -> bytes:
        with socket.create_connection((VD_HOST, VD_PORT), timeout=2.0) as s:
            _write_utf(s, "FRAME")
            hdr = _recv_exact(s, 4)
            if len(hdr) < 4:
                return b""
            size = struct.unpack(">i", hdr)[0]
            return _recv_exact(s, size) if size > 0 else b""

    def click(self, x: int, y: int) -> bool:
        with socket.create_connection((VD_HOST, VD_PORT), timeout=2.0) as s:
            _write_utf(s, "TAP")
            s.sendall(struct.pack(">ff", float(x), float(y)))
            res = _recv_exact(s, 4)
            return len(res) == 4 and struct.unpack(">i", res)[0] == 0

    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300) -> bool:
        with socket.create_connection((VD_HOST, VD_PORT), timeout=3.0) as s:
            _write_utf(s, "SWIPE")
            s.sendall(struct.pack(">ffffi", float(x1), float(y1), float(x2), float(y2), int(duration_ms)))
            res = _recv_exact(s, 4)
            return len(res) == 4 and struct.unpack(">i", res)[0] == 0
