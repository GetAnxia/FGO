import time
from typing import Optional

from ..device import VirtualDisplayDevice
from ..vision import VisionEngine


class BattleRunner:
    """
    Calibrated 1280x720 CN FGO battle loop:
    Support selection -> Party start -> Turn skill/NP/card loop -> Result & Next.
    """

    # Calibrated 1280x720 coordinates
    ATTACK_BTN = (1135, 600)
    START_QUEST_BTN = (1185, 675)
    SUPPORT_FIRST_ROW = (640, 260)
    SKIP_STORY_BTN = (1195, 45)
    SKIP_CONFIRM_BTN = (835, 560)
    CARD_SLOTS = [(130, 510), (385, 510), (640, 510), (895, 510), (1150, 510)]
    NP_SLOTS = [(410, 200), (640, 200), (870, 200)]

    def __init__(self, device: VirtualDisplayDevice, vision: VisionEngine):
        self.device = device
        self.vision = vision

    def run_until_finished(self, max_seconds: int = 420) -> bool:
        deadline = time.time() + max_seconds
        while time.time() < deadline:
            screen = self.device.screenshot()
            if screen is None:
                time.sleep(1.0)
                continue

            # 1) Story skip (common in Interlude / Main Story)
            if self.vision.find_ocr_keyword(screen, ["跳过", "SKIP"], (1100, 0, 1280, 90)):
                self.device.click(*self.SKIP_STORY_BTN, delay=0.8)
                self.device.click(*self.SKIP_CONFIRM_BTN, delay=1.2)
                continue

            # 2) Support selection screen
            if self.vision.find_ocr_keyword(screen, ["助战选择"], (900, 0, 1280, 90)):
                self.device.click(*self.SUPPORT_FIRST_ROW, delay=1.4)
                continue

            # 3) Party confirmation screen
            if self.vision.find_ocr_keyword(screen, ["开始任务"], (1050, 610, 1280, 720)):
                self.device.click(*self.START_QUEST_BTN, delay=2.5)
                continue

            # 4) Battle Attack button
            if self.vision.find_ocr_keyword(screen, ["Attack", "攻击"], (1030, 510, 1250, 690)):
                self.device.click(*self.ATTACK_BTN, delay=1.1)
                # Tap all 3 NP slots (safe no-op if not charged) + first 3 normal cards
                for nx, ny in self.NP_SLOTS:
                    self.device.click(nx, ny, delay=0.25)
                for cx, cy in self.CARD_SLOTS[:3]:
                    self.device.click(cx, cy, delay=0.25)
                time.sleep(3.0)
                continue

            # 5) Battle result / Next button
            next_box = self.vision.find_ocr_keyword(screen, ["下一步", "关闭", "确定"], (900, 580, 1280, 720))
            if next_box is not None:
                self.device.click(*next_box.center, delay=1.2)
                continue

            # 6) Returned to quest list or main page -> battle finished
            if self.vision.find_ocr_keyword(screen, ["通知", "幕间物语", "强化任务", "进阶关卡", "每日任务", "迦勒底之门"], (60, 0, 1260, 95)):
                return True

            # Neutral tap to advance bond/exp animations
            self.device.click(640, 360, delay=1.0)

        return False
