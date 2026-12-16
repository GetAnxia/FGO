import time
from dataclasses import dataclass
from typing import Dict

from ..device import VirtualDisplayDevice
from ..vision import VisionEngine


@dataclass
class AppleQuota:
    copper: int = 0
    silver: int = 0
    gold: int = 0
    blue: int = 0


class RefillHandler:
    """
    Handles CN FGO AP refill popup (行动力不足 / AP回复) with independent apple quotas.
    """

    APPLE_KEYWORDS = [
        ("blue", ["青铜树苗", "蓝苹果"]),
        ("copper", ["赤铜果实", "铜苹果"]),
        ("silver", ["白银果实", "银苹果"]),
        ("gold", ["黄金果实", "金苹果"]),
    ]

    def __init__(self, device: VirtualDisplayDevice, vision: VisionEngine, quota: AppleQuota):
        self.device = device
        self.vision = vision
        self.quota = quota
        self.used: Dict[str, int] = {"blue": 0, "copper": 0, "silver": 0, "gold": 0}

    def _remaining(self, kind: str) -> int:
        return getattr(self.quota, kind, 0) - self.used.get(kind, 0)

    def try_refill(self, screen) -> bool:
        """Returns True if AP refill dialog was detected and handled (or False if not on dialog / out of quota)."""
        if not self.vision.find_ocr_keyword(screen, ["行动力回复", "AP回复", "恢复行动力"], (360, 40, 920, 160)):
            return False

        for kind, kws in self.APPLE_KEYWORDS:
            if self._remaining(kind) <= 0:
                continue
            box = self.vision.find_ocr_keyword(screen, kws, (250, 140, 1030, 580))
            if box is not None:
                self.device.click(*box.center, delay=0.9)
                confirm_screen = self.device.screenshot()
                if confirm_screen is not None:
                    ok_btn = self.vision.find_ocr_keyword(confirm_screen, ["决定", "确定"], (640, 460, 1040, 640))
                    if ok_btn is not None:
                        self.device.click(*ok_btn.center, delay=1.4)
                    else:
                        self.device.click(835, 560, delay=1.4)
                self.used[kind] = self.used.get(kind, 0) + 1
                time.sleep(0.8)
                return True

        # Out of quota -> close popup
        close_btn = self.vision.find_ocr_keyword(screen, ["关闭", "取消"], (240, 520, 640, 680))
        if close_btn is not None:
            self.device.click(*close_btn.center, delay=0.8)
        return False
