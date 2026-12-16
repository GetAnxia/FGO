import os
import socket
import struct
import time
from typing import Optional, Tuple

import cv2
import numpy as np


class VirtualDisplayDevice:
    """
    Connects to Asxian's OAS-style UID 2000 60 FPS headless VirtualDisplay bridge
    (127.0.0.1:18945) for zero-flicker 1280x720 screenshots and touch injection.
    """

    def __init__(self, host: str = "127.0.0.1", port: Optional[int] = None):
        self.host = host
        self.port = port or int(os.environ.get("ASIAN_VD_PORT", "18945"))
        self.width = 1280
        self.height = 720

    def screenshot(self) -> Optional[np.ndarray]:
        """Fetch latest 1280x720 BGR frame from VirtualDisplay socket."""
        try:
            with socket.create_connection((self.host, self.port), timeout=2.0) as sock:
                sock.sendall(b"SHOT\n")
                header = self._recv_exact(sock, 4)
                if not header:
                    return None
                (length,) = struct.unpack(">I", header)
                if length <= 0 or length > 10 * 1024 * 1024:
                    return None
                payload = self._recv_exact(sock, length)
                if not payload:
                    return None
                arr = np.frombuffer(payload, dtype=np.uint8)
                img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
                if img is not None and (img.shape[1] != 1280 or img.shape[0] != 720):
                    img = cv2.resize(img, (1280, 720), interpolation=cv2.INTER_AREA)
                return img
        except Exception:
            return None

    def click(self, x: int, y: int, delay: float = 0.6) -> bool:
        ok = self._send_cmd(f"TAP {int(x)} {int(y)}\n")
        if delay > 0:
            time.sleep(delay)
        return ok

    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 350, delay: float = 0.8) -> bool:
        ok = self._send_cmd(f"SWIPE {int(x1)} {int(y1)} {int(x2)} {int(y2)} {int(duration_ms)}\n")
        if delay > 0:
            time.sleep(delay)
        return ok

    def _send_cmd(self, cmd: str) -> bool:
        try:
            with socket.create_connection((self.host, self.port), timeout=2.0) as sock:
                sock.sendall(cmd.encode("utf-8"))
                return True
        except Exception:
            return False

    @staticmethod
    def _recv_exact(sock: socket.socket, n: int) -> Optional[bytes]:
        buf = bytearray()
        while len(buf) < n:
            chunk = sock.recv(n - len(buf))
            if not chunk:
                return None
            buf.extend(chunk)
        return bytes(buf)
