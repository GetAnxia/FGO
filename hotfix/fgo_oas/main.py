import os
import sys

from .device import VirtualDisplayDevice
from .page import PageRouter
from .tasks.chaldea_gate import ChaldeaGateTasks
from .tasks.free_and_story import FreeAndStoryTasks
from .tasks.refill import AppleQuota
from .vision import VisionEngine


TASK_TO_PAGE = {
    "interlude": "page_interlude",
    "strengthen": "page_strengthen",
    "advanced": "page_advanced",
    "daily": "page_daily",
}


def main():
    hotfix_dir = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    task = os.environ.get("ASIAN_TASK", "interlude").strip().lower()
    keyword = os.environ.get("ASIAN_KEYWORD", "").strip() or None
    max_runs = int(os.environ.get("ASIAN_MAX_RUNS", "10"))
    raw_script = os.environ.get("ASIAN_SCRIPT", "").strip()
    script_turns = [t.strip() for t in raw_script.split("|") if t.strip()] if raw_script else []
    quota = AppleQuota(
        blue=int(os.environ.get("ASIAN_APPLE_BLUE", "0")),
        copper=int(os.environ.get("ASIAN_APPLE_COPPER", "0")),
        silver=int(os.environ.get("ASIAN_APPLE_SILVER", "0")),
        gold=int(os.environ.get("ASIAN_APPLE_GOLD", "0")),
    )

    device = VirtualDisplayDevice()
    vision = VisionEngine(hotfix_dir=hotfix_dir)
    router = PageRouter(device=device, vision=vision, hotfix_dir=hotfix_dir)

    print(f"[Asxian-OAS] Starting task={task}, max_runs={max_runs}, vd_port={device.port}", flush=True)

    if task in TASK_TO_PAGE:
        gate_tasks = ChaldeaGateTasks(device=device, vision=vision, router=router)
        gate_tasks.battle.script_turns = script_turns
        gate_tasks.battle.refill.quota = quota
        done = gate_tasks.run_clear_loop(TASK_TO_PAGE[task], max_runs=max_runs, keyword=keyword)
        print(f"[Asxian-OAS] Task {task} finished, completed={done}", flush=True)
        sys.exit(0)

    if task in ("free", "free_quest"):
        fs = FreeAndStoryTasks(device, vision, router, script_turns=script_turns, apple_quota=quota)
        done = fs.run_free_quest_loop(max_runs=max_runs)
        print(f"[Asxian-OAS] Free quest finished, completed={done}", flush=True)
        sys.exit(0)

    if task in ("story", "main_story"):
        fs = FreeAndStoryTasks(device, vision, router, script_turns=script_turns, apple_quota=quota)
        done = fs.run_main_story(chapter_keyword=keyword, max_runs=max_runs)
        print(f"[Asxian-OAS] Main story finished, completed={done}", flush=True)
        sys.exit(0)

    ok = router.ui_goto(task)
    print(f"[Asxian-OAS] ui_goto({task}) -> {ok}", flush=True)
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
