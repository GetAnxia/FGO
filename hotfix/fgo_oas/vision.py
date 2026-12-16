import os
from dataclasses import dataclass
from typing import Callable, List, Optional, Sequence, Tuple

import cv2
import numpy as np


@dataclass
class MatchResult:
    found: bool
    score: float
    x: int
    y: int
    w: int
    h: int

    @property
    def center(self) -> Tuple[int, int]:
        return (self.x + self.w // 2, self.y + self.h // 2)


@dataclass
class OcrBox:
    text: str
    score: float
    box: Tuple[int, int, int, int]  # (x1, y1, x2, y2)

    @property
    def center(self) -> Tuple[int, int]:
        x1, y1, x2, y2 = self.box
        return ((x1 + x2) // 2, (y1 + y2) // 2)


class VisionEngine:
    """
    OAS-style vision wrapper: OpenCV template matching + pluggable Chinese OCR backend.
    """

    def __init__(
        self,
        hotfix_dir: str,
        ocr_provider: Optional[Callable[[np.ndarray, Optional[Tuple[int, int, int, int]]], List[OcrBox]]] = None,
    ):
        self.hotfix_dir = hotfix_dir
        self._template_cache = {}
        self._ocr_provider = ocr_provider or self._build_default_ocr_provider()

    @staticmethod
    def _build_default_ocr_provider():
        try:
            from rapidocr_onnxruntime import RapidOCR

            engine = RapidOCR()

            def _run(screen: np.ndarray, roi: Optional[Tuple[int, int, int, int]]) -> List[OcrBox]:
                ox, oy = 0, 0
                crop = screen
                if roi:
                    x1, y1, x2, y2 = roi
                    ox, oy = max(0, x1), max(0, y1)
                    crop = screen[oy:min(screen.shape[0], y2), ox:min(screen.shape[1], x2)]
                result, _ = engine(crop)
                boxes: List[OcrBox] = []
                if result:
                    for poly, text, score in result:
                        xs = [int(p[0]) + ox for p in poly]
                        ys = [int(p[1]) + oy for p in poly]
                        boxes.append(OcrBox(str(text), float(score), (min(xs), min(ys), max(xs), max(ys))))
                return boxes

            return _run
        except Exception:
            return None

    def _load_template(self, rel_path: str) -> Optional[np.ndarray]:
        if rel_path in self._template_cache:
            return self._template_cache[rel_path]
        full_path = os.path.join(self.hotfix_dir, rel_path)
        if not os.path.exists(full_path):
            return None
        data = np.fromfile(full_path, dtype=np.uint8)
        img = cv2.imdecode(data, cv2.IMREAD_COLOR)
        if img is not None:
            self._template_cache[rel_path] = img
        return img

    def match_template(
        self,
        screen: np.ndarray,
        rel_path: str,
        roi: Optional[Sequence[int]] = None,
        threshold: float = 0.80,
    ) -> MatchResult:
        tpl = self._load_template(rel_path)
        if tpl is None or screen is None:
            return MatchResult(False, 0.0, 0, 0, 0, 0)

        ox, oy = 0, 0
        search_img = screen
        if roi and len(roi) == 4:
            x1, y1, x2, y2 = [int(v) for v in roi]
            ox, oy = max(0, x1), max(0, y1)
            search_img = screen[oy:min(screen.shape[0], y2), ox:min(screen.shape[1], x2)]

        th, tw = tpl.shape[:2]
        if search_img.shape[0] < th or search_img.shape[1] < tw:
            return MatchResult(False, 0.0, 0, 0, 0, 0)

        res = cv2.matchTemplate(search_img, tpl, cv2.TM_CCOEFF_NORMED)
        _, max_val, _, max_loc = cv2.minMaxLoc(res)
        found = float(max_val) >= threshold
        return MatchResult(found, float(max_val), ox + max_loc[0], oy + max_loc[1], tw, th)

    def ocr(self, screen: np.ndarray, roi: Optional[Sequence[int]] = None) -> List[OcrBox]:
        if self._ocr_provider is None or screen is None:
            return []
        roi_tuple = tuple(int(v) for v in roi) if (roi and len(roi) == 4) else None
        return self._ocr_provider(screen, roi_tuple)

    def find_ocr_keyword(
        self,
        screen: np.ndarray,
        keywords: Sequence[str],
        roi: Optional[Sequence[int]] = None,
    ) -> Optional[OcrBox]:
        boxes = self.ocr(screen, roi)
        for box in boxes:
            clean = box.text.replace(" ", "")
            for kw in keywords:
                if kw in clean:
                    return box
        return None
