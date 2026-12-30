"""Optional local stdio bridge. No arbitrary server, file path or URL arguments."""
import asyncio
from io import BytesIO
from typing import Any

from .jobs import Job
from .plan import validate


def build_server(factory, directory, *, execute=False):
    from mcp.server.fastmcp import FastMCP, Image

    server = FastMCP("小爪机桌面执行器")

    @server.tool()
    async def screen_view(roi: list[int] | None = None, raw: bool = False, best: bool = False) -> Image:
        """拍摄校正后的屏幕或指定区域 [left,top,right,bottom]。best 对静止小字三帧择优，raw 查看原图。"""
        if raw and roi is not None:
            raise ValueError("raw cannot be combined with roi")
        frame = await asyncio.to_thread(factory().view, roi, raw=raw, best=best)
        data = BytesIO()
        frame.save(data, "PNG")
        return Image(data=data.getvalue(), format="png")

    @server.tool()
    async def run_steps(job: str, steps: list[dict], resume: bool = False,
                        dry_run: bool = False) -> dict[str, Any]:
        """按顺序执行 1 至 64 步，出错即停。支持 assert/wait/text/key/scroll/calibrate/point/click。
        每步使用 op 和 target，wait 用 until。text 输入到空框，key/scroll/click 还需 after。
        dry_run 仅验证。显式 resume 需要原计划，review 时禁止盲目重发。"""
        Job(directory, job)
        runner = factory()
        if dry_run or not execute:
            return {**validate(steps, runner.size), "executed": False}
        task = asyncio.create_task(asyncio.to_thread(runner.run, job, steps, resume=resume))
        try:
            return await asyncio.shield(task)
        except asyncio.CancelledError:
            Job(directory, job).cancel()
            raise

    @server.tool()
    def job_status(job: str) -> dict[str, Any]:
        """查询本地进度。step 为已确认的完整步骤数，offset 为当前步骤确认的字符数。"""
        return Job(directory, job).status()

    @server.tool()
    def stop_job(job: str) -> dict[str, Any]:
        """请求停止任务，已交给手机的一段最多 48 个字符，务必核对后再恢复。"""
        return Job(directory, job).cancel()

    return server
