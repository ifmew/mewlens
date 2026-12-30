"""Run with python -B -m desktop.pilot --help."""
import argparse
from http.client import HTTPException
import json
from pathlib import Path

from PIL import Image

from .eyes import LocalEyes
from .jobs import Job
from .phone import Phone, Stop
from .plan import validate
from .runner import Runner


def main():
    parser = argparse.ArgumentParser(description="小爪机光学任务执行器。默认仅校验，--execute 才允许执行。")
    parser.add_argument("--directory", type=Path, default=Path(".local/pilot"))
    sub = parser.add_subparsers(dest="cmd", required=True)
    for command in ("status", "cancel"):
        sub.add_parser(command).add_argument("job")
    for command in ("view", "check", "run", "serve"):
        cmd = sub.add_parser(command)
        if command != "check":
            cmd.add_argument("phone", help="手机显示的私网 IPv4")
            cmd.add_argument("--corners", type=float, nargs=8, metavar="XY")
            cmd.add_argument("--hd", action="store_true", help="相机支持时拍摄 3840×2160")
            cmd.add_argument("--zoom", type=lambda v: v if v == "auto" else float(v),
                             help="单次拍照的相机数字变焦，1 到 2 或 auto")
        cmd.add_argument("--size", type=int, nargs=2, metavar=("WIDTH", "HEIGHT"), default=(1920, 1080))
        if command == "view":
            cmd.add_argument("out", type=Path, help="新建的 PNG，不覆盖已有文件")
            cmd.add_argument("--focus-at", type=int, nargs=2, help="按 1920×1080 取景坐标重新对焦")
            cmd.add_argument("--best", action="store_true", help="对静止文字框尝试三个焦点，选择笔画较清楚的一帧")
            mode = cmd.add_mutually_exclusive_group()
            mode.add_argument("--raw", action="store_true")
            mode.add_argument("--roi", type=int, nargs=4)
        if command in ("run", "check"):
            cmd.add_argument("plan", type=Path)
        if command == "run":
            cmd.add_argument("--job", required=True)
            cmd.add_argument("--resume", action="store_true")
            cmd.add_argument("--confirm-after", action="store_true",
                             help="人工确认过有回执的动作后，恢复时只复核画面，不重发")
        if command in ("run", "serve"):
            cmd.add_argument("--execute", action="store_true")
            cmd.add_argument("--port", type=int, default=18097, help="本地 Qwen4 服务端口")
            cmd.add_argument("--ime-roi", nargs=4, type=int, help="校正屏幕上任务栏输入法指示范围")
            cmd.add_argument("--cursor", type=Path, help="已校准的光标模板 PNG")
            cmd.add_argument("--hotspot", nargs=2, type=int, default=(0, 0))
            cmd.add_argument("--gain", nargs=2, type=float, default=(1, 1))
    a = parser.parse_args()
    if a.cmd in ("status", "cancel"):
        job = Job(a.directory, a.job)
        return job.status() if a.cmd == "status" else job.cancel()
    if a.cmd in ("run", "check"):
        steps = json.loads(a.plan.read_text(encoding="utf-8-sig"))
        result = validate(steps, a.size)
        if a.cmd == "check" or not a.execute:
            return {**result, "executed": False}
    phone = Phone(a.phone, hd=a.hd, zoom=a.zoom)
    if a.cmd == "view":
        viewer = Runner(phone, None, a.directory, size=a.size, corners=a.corners)
        image = viewer.view(a.roi, raw=a.raw, focus=a.focus_at, best=a.best)
        with a.out.open("xb") as out:
            image.save(out, "PNG")
        return {"status": "saved", "size": image.size, **viewer.view_info}

    template = None
    if a.cursor:
        with Image.open(a.cursor, formats=("PNG",)) as cursor:
            if max(cursor.size) > 128:
                raise ValueError("cursor too large")
            template = cursor.convert("RGBA")

    def factory():
        return Runner(phone, LocalEyes(port=a.port, ime_roi=a.ime_roi), a.directory, size=a.size, corners=a.corners,
                      template=template, hotspot=a.hotspot, gain=a.gain)

    if a.cmd == "serve":
        from .bridge import build_server
        build_server(factory, a.directory, execute=a.execute).run(transport="stdio")
        return None
    return factory().run(a.job, steps, resume=a.resume, confirm_after=a.confirm_after)


if __name__ == "__main__":
    try:
        reply = main()
    except Stop as error:
        reply = {"status": "refused", "reason": str(error)}
    except (ValueError, OSError, HTTPException, KeyError, TypeError, IndexError) as error:
        reply = {"status": "invalid", "reason": type(error).__name__}
    if reply is not None:
        print(json.dumps(reply, ensure_ascii=False))
        if reply["status"] not in ("completed", "valid", "saved", "stop_requested"):
            raise SystemExit(1)
