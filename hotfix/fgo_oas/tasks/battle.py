import re
import time
from typing import List, Optional, Tuple

from ..device import VirtualDisplayDevice
from ..vision import VisionEngine
from .refill import AppleQuota, RefillHandler


class BattleRunner:
    """
    Full 1280x720 CN FGO battle loop:
    - Story skip (跳过 / SKIP)
    - AP refill popup (RefillHandler)
    - Support selection & Party start
    - 3T skill script (s1..s9, optional target t1..t3, m1..m3, swapXY, np1..np3)
    - Default auto NP + normal card fallback
    - Result / Bond / Next / Continuous sortie (连续出击)
    """

    ATTACK_BTN = (1135, 600)
    START_QUEST_BTN = (1185, 675)
    SUPPORT_FIRST_ROW = (640, 260)
    SKIP_STORY_BTN = (1195, 45)
    SKIP_CONFIRM_BTN = (835, 560)

    # Calibrated 1280x720 servant skills s1..s9
    SKILL_COORDS = {
        1: (70, 575), 2: (162, 575), 3: (254, 575),
        4: (386, 575), 5: (478, 575), 6: (570, 575),
        7: (702, 575), 8: (794, 575), 9: (886, 575),
    }
    TARGET_COORDS = {1: (320, 430), 2: (640, 430), 3: (960, 430)}
    MASTER_BTN = (1195, 315)
    MASTER_SKILL_COORDS = {1: (905, 315), 2: (995, 315), 3: (1085, 315)}
    SWAP_SLOTS = {
        1: (135, 355), 2: (335, 355), 3: (535, 355),
        4: (735, 355), 5: (935, 355), 6: (1135, 355),
    }
    SWAP_CONFIRM = (640, 625)

    CARD_SLOTS = [(130, 510), (385, 510), (640, 510), (895, 510), (1150, 510)]
    NP_SLOTS = {1: (410, 200), 2: (640, 200), 3: (870, 200)}

    def __init__(
        self,
        device: VirtualDisplayDevice,
        vision: VisionEngine,
        script_turns: Optional[List[str]] = None,
        apple_quota: Optional[AppleQuota] = None,
    ):
        self.device = device
        self.vision = vision
        self.script_turns = script_turns or []
        self.refill = RefillHandler(device, vision, apple_quota or AppleQuota())

    def _exec_turn_script(self, turn_cmd: str) -> List[int]:
        """Execute skills/master/swap tokens for one turn and return NP indices to press."""
        nps: List[int] = []
        for raw in re.split(r"[\s,;]+", turn_cmd.strip().lower()):
            if not raw:
                continue
            m_skill = re.fullmatch(r"s([1-9])(?:t([1-3]))?", raw)
            if m_skill:
                sid = int(m_skill.group(1))
                tid = int(m_skill.group(2)) if m_skill.group(2) else None
                self.device.click(*self.SKILL_COORDS[sid], delay=0.9)
                if tid:
                    self.device.click(*self.TARGET_COORDS[tid], delay=0.8)
                time.sleep(1.2)
                continue

            m_master = re.fullmatch(r"m([1-3])(?:t([1-3]))?", raw)
            if m_master:
                mid = int(m_master.group(1))
                tid = int(m_master.group(2)) if m_master.group(2) else None
                self.device.click(*self.MASTER_BTN, delay=0.6)
                self.device.click(*self.MASTER_SKILL_COORDS[mid], delay=0.9)
                if tid:
                    self.device.click(*self.TARGET_COORDS[tid], delay=0.8)
                time.sleep(1.2)
                continue

            m_swap = re.fullmatch(r"swap([1-3])([4-6])", raw)
            if m_swap:
                a, b = int(m_swap.group(1)), int(m_swap.group(2))
                self.device.click(*self.MASTER_BTN, delay=0.6)
                self.device.click(*self.MASTER_SKILL_COORDS[3], delay=0.9)
                self.device.click(*self.SWAP_SLOTS[a], delay=0.5)
                self.device.click(*self.SWAP_SLOTS[b], delay=0.5)
                self.device.click(*self.SWAP_CONFIRM, delay=2.5)
                continue

            m_np = re.fullmatch(r"np([1-3])", raw)
            if m_np:
                nps.append(int(m_np.group(1)))
        return nps

    def run_until_finished(self, max_seconds: int = 420, continuous: bool = False) -> bool:
        deadline = time.time() + max_seconds
        turn_idx = 0

        while time.time() < deadline:
            screen = self.device.screenshot()
            if screen is None:
                time.sleep(1.0)
                continue

            # 1) AP refill dialog
            if self.refill.try_refill(screen):
                continue

            # 2) Story skip
            if self.vision.find_ocr_keyword(screen, ["跳过", "SKIP"], (1100, 0, 1280, 90)):
                self.device.click(*self.SKIP_STORY_BTN, delay=0.8)
                self.device.click(*self.SKIP_CONFIRM_BTN, delay=1.2)
                continue

            # 3) Support selection
            if self.vision.find_ocr_keyword(screen, ["助战选择"], (900, 0, 1280, 90)):
                self.device.click(*self.SUPPORT_FIRST_ROW, delay=1.4)
                continue

            # 4) Party start
            if self.vision.find_ocr_keyword(screen, ["开始任务"], (1050, 610, 1280, 720)):
                self.device.click(*self.START_QUEST_BTN, delay=2.5)
                continue

            # 5) Battle Attack turn
            if self.vision.find_ocr_keyword(screen, ["Attack", "攻击"], (1030, 510, 1250, 690)):
                nps: List[int] = [1, 2, 3]
                if turn_idx < len(self.script_turns):
                    parsed_nps = self._exec_turn_script(self.script_turns[turn_idx])
                    if parsed_nps:
                        nps = parsed_nps
                turn_idx += 1

                self.device.click(*self.ATTACK_BTN, delay=1.1)
                for nid in nps:
                    self.device.click(*self.NP_SLOTS[nid], delay=0.25)
                for cx, cy in self.CARD_SLOTS[:3]:
                    self.device.click(cx, cy, delay=0.25)
                time.sleep(3.2)
                continue

            # 6) Continuous sortie prompt (连续出击)
            if continuous:
                cont_btn = self.vision.find_ocr_keyword(screen, ["连续出击"], (640, 480, 1080, 640))
                if cont_btn is not None:
                    self.device.click(*cont_btn.center, delay=1.4)
                    return True

            # 7) Result / Next / Close
            next_box = self.vision.find_ocr_keyword(screen, ["下一步", "关闭", "确定"], (900, 580, 1280, 720))
            if next_box is not None:
                self.device.click(*next_box.center, delay=1.2)
                continue

            # 8) Returned to quest list or main page
            if self.vision.find_ocr_keyword(
                screen, ["通知", "幕间物语", "强化任务", "进阶关卡", "每日任务", "迦勒底之门"], (60, 0, 1260, 95)
            ):
                return True

            self.device.click(640, 360, delay=1.0)

        return False
