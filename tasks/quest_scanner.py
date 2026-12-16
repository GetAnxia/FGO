from typing import List, Optional, Sequence, Tuple

import cv2
import numpy as np

from ..device import VirtualDisplayDevice
from ..vision import VisionEngine


class QuestListScanner:
    """
    Generic right-side quest list scanner for Interlude (幕间物语), Strengthening (强化任务),
    Advanced Quests (进阶关卡), and Daily Quests (每日任务).

    Does NOT require 400+ servant portrait templates:
    - Slices the right-side quest list into candidate rows.
    - Skips dark/dimmed (locked) rows by HSV Value brightness.
    - Skips rows whose OCR contains CLEAR / 已完成 / 已获得 / 未开放.
    - Scrolls down when no playable row is visible on the current screen.
    """

    DEFAULT_LIST_ROI = (650, 125, 1220, 685)
    SKIP_KEYWORDS = ("CLEAR", "已完成", "已获得", "未开放", "条件未达成")

    def __init__(self, device: VirtualDisplayDevice, vision: VisionEngine):
        self.device = device
        self.vision = vision

    def _is_row_bright(self, row_img: np.ndarray, min_v: float = 95.0) -> bool:
        if row_img is None or row_img.size == 0:
            return False
        hsv = cv2.cvtColor(row_img, cv2.COLOR_BGR2HSV)
        mean_v = float(np.mean(hsv[:, :, 2]))
        return mean_v >= min_v

    def find_and_enter_playable_row(
        self,
        max_swipes: int = 8,
        prefer_keywords: Optional[Sequence[str]] = None,
        skip_clear: bool = True,
    ) -> bool:
        x1, y1, x2, y2 = self.DEFAULT_LIST_ROI
        row_h = 112  # Standard FGO 1280x720 quest banner height
        prev_hash = None

        for step in range(max_swipes + 1):
            screen = self.device.screenshot()
            if screen is None:
                return False

            # Detect if list reached bottom (screen unchanged after swipe)
            cur_patch = cv2.resize(screen[y1:y2, x1:x2], (64, 64))
            cur_hash = int(np.mean(cur_patch))
            if prev_hash is not None and abs(cur_hash - prev_hash) < 1 and step > 1:
                return False
            prev_hash = cur_hash

            # If user specified target keywords (e.g. Daily quest name), OCR directly first
            if prefer_keywords:
                box = self.vision.find_ocr_keyword(screen, prefer_keywords, self.DEFAULT_LIST_ROI)
                if box is not None:
                    self.device.click(*box.center, delay=1.3)
                    return True

            # Otherwise scan row by row from top to bottom
            for row_top in range(y1, y2 - row_h + 1, row_h):
                row_bot = min(y2, row_top + row_h)
                row_roi = (x1, row_top, x2, row_bot)
                row_img = screen[row_top:row_bot, x1:x2]

                if not self._is_row_bright(row_img):
                    continue

                if skip_clear:
                    boxes = self.vision.ocr(screen, row_roi)
                    joined = "".join(b.text.replace(" ", "") for b in boxes)
                    if any(kw in joined for kw in self.SKIP_KEYWORDS):
                        continue

                cx = (x1 + x2) // 2
                cy = (row_top + row_bot) // 2
                self.device.click(cx, cy, delay=1.4)
                return True

            if step < max_swipes:
                self.device.swipe(935, 580, 935, 220, duration_ms=420, delay=0.9)

        return False
