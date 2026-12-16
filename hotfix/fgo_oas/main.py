import os
import sys

from .device import VirtualDisplayDevice
from .page import PageRouter
from .tasks.chaldea_gate import ChaldeaGateTasks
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

    device = VirtualDisplayDevice()
    vision = VisionEngine(hotfix_dir=hotfix_dir)
    router = PageRouter(device=device, vision=vision, hotfix_dir=hotfix_dir)
    gate_tasks = ChaldeaGateTasks(device=device, vision=vision, router=router)

    print(f"[Asxian-OAS] Starting task={task}, max_runs={max_runs}, vd_port={device.port}", flush=True)

    if task in TASK_TO_PAGE:
        done = gate_tasks.run_clear_loop(TASK_TO_PAGE[task], max_runs=max_runs, keyword=keyword)
        print(f"[Asxian-OAS] Task {task} finished, completed={done}", flush=True)
        sys.exit(0)

    ok = router.ui_goto(task)
    print(f"[Asxian-OAS] ui_goto({task}) -> {ok}", flush=True)
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
