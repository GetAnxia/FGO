from typing import Optional

from ..device import VirtualDisplayDevice
from ..page import PageRouter
from ..vision import VisionEngine
from .battle import BattleRunner
from .quest_scanner import QuestListScanner


class ChaldeaGateTasks:
    """
    High-level OAS tasks for Chaldea Gate sub-modes:
    - interlude (幕间物语专清)
    - strengthen (强化任务专清)
    - advanced (进阶关卡专清)
    - daily (每日任务)
    """

    def __init__(self, device: VirtualDisplayDevice, vision: VisionEngine, router: PageRouter):
        self.device = device
        self.vision = vision
        self.router = router
        self.scanner = QuestListScanner(device, vision)
        self.battle = BattleRunner(device, vision)

    def run_clear_loop(self, target_page: str, max_runs: int = 10, keyword: Optional[str] = None) -> int:
        completed = 0
        for _ in range(max_runs):
            if not self.router.ui_goto(target_page):
                break

            entered = self.scanner.find_and_enter_playable_row(
                prefer_keywords=[keyword] if keyword else None,
                skip_clear=(keyword is None),
            )
            if not entered:
                # No more playable quests in this category
                break

            # Interlude / Strengthening has a 2-level list (Servant -> Quest section)
            if target_page in ("page_interlude", "page_strengthen"):
                self.scanner.find_and_enter_playable_row(max_swipes=3, skip_clear=True)

            if self.battle.run_until_finished():
                completed += 1
            else:
                break
        return completed
