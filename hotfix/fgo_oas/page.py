import json
import os
import time
from collections import deque
from typing import Dict, List, Optional, Sequence

import numpy as np

from .device import VirtualDisplayDevice
from .vision import VisionEngine


class PageRouter:
    """
    OAS-style global page router driven by hotfix/pages.json.
    - page_main detection: top-left '通知' OR expanded menu with gray '终端'.
    - One-step return to page_main: open bottom-right '菜单' -> tap active white '终端'.
    - Dynamic right-side banners (迦勒底之门 / 幕间物语 / 强化任务 / 每日任务 / 主线):
      scroll + Chinese OCR keyword search with template fallback.
    """

    def __init__(self, device: VirtualDisplayDevice, vision: VisionEngine, hotfix_dir: str):
        self.device = device
        self.vision = vision
        self.hotfix_dir = hotfix_dir
        with open(os.path.join(hotfix_dir, "pages.json"), "r", encoding="utf-8") as f:
            self.schema = json.load(f)
        self.pages: Dict[str, dict] = self.schema.get("pages", {})

    def check_page(self, screen: np.ndarray, page_id: str) -> bool:
        cfg = self.pages.get(page_id)
        if not cfg:
            return False
        for rule in cfg.get("check", []):
            rtype = rule.get("type")
            roi = rule.get("roi")
            if rtype == "template":
                m = self.vision.match_template(screen, rule["template"], roi, rule.get("threshold", 0.80))
                if m.found:
                    return True
            elif rtype == "ocr":
                if self.vision.find_ocr_keyword(screen, rule.get("keywords", []), roi) is not None:
                    return True
        return False

    def ui_get_current_page(self, screen: Optional[np.ndarray] = None) -> Optional[str]:
        img = screen if screen is not None else self.device.screenshot()
        if img is None:
            return None
        # Check expanded menu first, then main, then specific sub-pages
        order = ["page_menu", "page_main"] + [p for p in self.pages if p not in ("page_menu", "page_main")]
        for pid in order:
            if self.check_page(img, pid):
                return pid
        return None

    def menu_to_main(self) -> bool:
        """
        Universal one-step return to page_main:
        1) If already page_main (top-left '通知'), done.
        2) Open bottom-right '菜单' if not already open.
        3) If '终端' is gray -> already on page_main, close menu.
        4) If '终端' is active (white) -> tap '终端' to jump straight to page_main.
        """
        screen = self.device.screenshot()
        if screen is None:
            return False
        if self.check_page(screen, "page_main"):
            return True

        if not self.check_page(screen, "page_menu"):
            m_btn = self.vision.match_template(screen, "images/cn/menu_btn.png", [1040, 600, 1240, 710], 0.75)
            cx, cy = m_btn.center if m_btn.found else (1140, 658)
            self.device.click(cx, cy, delay=0.9)
            screen = self.device.screenshot()
            if screen is None:
                return False

        menu_cfg = self.pages.get("page_menu", {})
        gray_cfg = menu_cfg.get("terminal_gray", {})
        active_cfg = menu_cfg.get("terminal_active", {})

        m_gray = self.vision.match_template(
            screen, gray_cfg.get("template", "images/cn/menu_terminal_gray.png"), gray_cfg.get("roi"), 0.78
        )
        m_active = self.vision.match_template(
            screen, active_cfg.get("template", "images/cn/menu_terminal_active.png"), active_cfg.get("roi"), 0.78
        )

        if m_gray.found and m_gray.score >= m_active.score:
            # Already on main page, close menu
            m_close = self.vision.match_template(screen, "images/cn/menu_close.png", [1040, 420, 1240, 520], 0.75)
            cx, cy = m_close.center if m_close.found else (1140, 470)
            self.device.click(cx, cy, delay=0.8)
            return True

        # Tap active white '终端' to jump directly to main page
        tx, ty = m_active.center if m_active.found else (242, 598)
        self.device.click(tx, ty, delay=1.8)
        return True

    def scroll_find_entry(
        self,
        ocr_keywords: Sequence[str],
        roi: Sequence[int] = (690, 110, 1190, 695),
        fallback_template: Optional[str] = None,
        max_swipes: int = 6,
    ) -> bool:
        """
        Scroll the right-side banner list and locate target entry by Chinese OCR
        (with optional template fallback), then tap it.
        """
        for step in range(max_swipes + 1):
            screen = self.device.screenshot()
            if screen is None:
                return False

            box = self.vision.find_ocr_keyword(screen, ocr_keywords, roi)
            if box is not None:
                self.device.click(*box.center, delay=1.4)
                return True

            if fallback_template:
                m = self.vision.match_template(screen, fallback_template, roi, 0.78)
                if m.found:
                    self.device.click(*m.center, delay=1.4)
                    return True

            if step < max_swipes:
                # Swipe up on right banner list to reveal lower entries
                self.device.swipe(940, 560, 940, 220, duration_ms=400, delay=0.9)
        return False

    def ui_goto(self, target_page: str, max_hops: int = 6) -> bool:
        """BFS route from current page to target_page."""
        for _ in range(max_hops):
            cur = self.ui_get_current_page()
            if cur == target_page:
                return True
            if cur is None:
                # Unknown page -> try universal menu_to_main recovery
                self.menu_to_main()
                continue

            path = self._bfs_path(cur, target_page)
            if not path or len(path) < 2:
                self.menu_to_main()
                continue

            nxt = path[1]
            link = self.pages.get(cur, {}).get("links", {}).get(nxt, {})
            action = link.get("action")
            if action == "menu_to_main":
                self.menu_to_main()
            elif action == "scroll_find_entry":
                self.scroll_find_entry(
                    ocr_keywords=link.get("ocr_keywords", []),
                    roi=link.get("roi", [690, 110, 1190, 695]),
                    fallback_template=link.get("fallback_template"),
                    max_swipes=link.get("max_swipes", 6),
                )
            elif action == "click_template":
                screen = self.device.screenshot()
                if screen is not None:
                    m = self.vision.match_template(screen, link["template"], link.get("roi"), 0.75)
                    pt = m.center if m.found else tuple(link.get("fallback_point", [1140, 658]))
                    self.device.click(pt[0], pt[1], delay=1.0)
            time.sleep(0.5)
        return self.ui_get_current_page() == target_page

    def _bfs_path(self, start: str, goal: str) -> List[str]:
        q = deque([[start]])
        visited = {start}
        while q:
            path = q.popleft()
            node = path[-1]
            if node == goal:
                return path
            for nxt in self.pages.get(node, {}).get("links", {}):
                if nxt not in visited:
                    visited.add(nxt)
                    q.append(path + [nxt])
        return []
