from typing import List, Optional

from ..device import VirtualDisplayDevice
from ..page import PageRouter
from ..vision import VisionEngine
from .battle import BattleRunner
from .quest_scanner import QuestListScanner
from .refill import AppleQuota


class FreeAndStoryTasks:
    """
    Free Quest continuous farming & Main Story progression (OAS-style).
    """

    def __init__(
        self,
        device: VirtualDisplayDevice,
        vision: VisionEngine,
        router: PageRouter,
        script_turns: Optional[List[str]] = None,
        apple_quota: Optional[AppleQuota] = None,
    ):
        self.device = device
        self.vision = vision
        self.router = router
        self.scanner = QuestListScanner(device, vision)
        self.battle = BattleRunner(device, vision, script_turns=script_turns, apple_quota=apple_quota)

    def run_free_quest_loop(self, max_runs: int = 10) -> int:
        """Assumes user is on or enters target Free Quest, then loops via 连续出击."""
        completed = 0
        for i in range(max_runs):
            ok = self.battle.run_until_finished(continuous=(i < max_runs - 1))
            if not ok:
                break
            completed += 1
        return completed

    def run_main_story(self, chapter_keyword: Optional[str] = None, max_runs: int = 10) -> int:
        """Navigate from page_main to NEXT / chapter keyword, auto-skip story & clear battles."""
        completed = 0
        for _ in range(max_runs):
            if not self.router.ui_goto("page_main"):
                break
            kws = [chapter_keyword] if chapter_keyword else ["下一个", "NEXT", "主线"]
            if not self.router.scroll_find_entry(ocr_keywords=kws, max_swipes=6):
                break
            if self.battle.run_until_finished(continuous=False):
                completed += 1
            else:
                break
        return completed
