import os
import sys

from .device import VirtualDisplayDevice
from .page import PageRouter
from .vision import VisionEngine


def main():
    hotfix_dir = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    task = os.environ.get("ASIAN_TASK", "page_chaldea_gate")
    device = VirtualDisplayDevice()
    vision = VisionEngine(hotfix_dir=hotfix_dir)
    router = PageRouter(device=device, vision=vision, hotfix_dir=hotfix_dir)

    print(f"[Asxian-OAS] Starting task={task}, vd_port={device.port}", flush=True)
    ok = router.ui_goto(task)
    print(f"[Asxian-OAS] ui_goto({task}) -> {ok}", flush=True)
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
