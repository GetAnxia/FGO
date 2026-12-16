from dataclasses import dataclass
from typing import Tuple


@dataclass(frozen=True)
class RuleImage:
    roi_front: Tuple[int, int, int, int]  # (x, y, w, h)
    roi_back: Tuple[int, int, int, int]   # (x, y, w, h) search area
    threshold: float
    file: str
    description: str = ""

    @property
    def roi_xyxy(self) -> Tuple[int, int, int, int]:
        x, y, w, h = self.roi_back
        return (x, y, x + w, y + h)


@dataclass(frozen=True)
class RuleOcr:
    roi: Tuple[int, int, int, int]        # (x, y, w, h)
    keyword: str
    description: str = ""

    @property
    def roi_xyxy(self) -> Tuple[int, int, int, int]:
        x, y, w, h = self.roi
        return (x, y, x + w, y + h)


@dataclass(frozen=True)
class RuleClick:
    roi_front: Tuple[int, int, int, int]  # (x, y, w, h)
    description: str = ""

    @property
    def center(self) -> Tuple[int, int]:
        x, y, w, h = self.roi_front
        return (x + w // 2, y + h // 2)


@dataclass(frozen=True)
class RuleSwipe:
    roi_front: Tuple[int, int, int, int]  # start (x, y, w, h)
    roi_back: Tuple[int, int, int, int]   # end (x, y, w, h)
    description: str = ""

    @property
    def start_center(self) -> Tuple[int, int]:
        x, y, w, h = self.roi_front
        return (x + w // 2, y + h // 2)

    @property
    def end_center(self) -> Tuple[int, int]:
        x, y, w, h = self.roi_back
        return (x + w // 2, y + h // 2)
