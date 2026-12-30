"""Optional real MCP SDK over stdio, with no device or model connection."""
import os
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest


@unittest.skipUnless(os.getenv("PILOT_STDIO") == "1", "requires MCP Python SDK")
class StdioTests(unittest.IsolatedAsyncioTestCase):
    async def test_dry_run_status_and_cancel(self):
        from mcp import ClientSession, StdioServerParameters
        from mcp.client.stdio import stdio_client

        with TemporaryDirectory() as directory:
            params = StdioServerParameters(
                command=sys.executable,
                args=["-B", "-X", "utf8", "-m", "desktop.pilot", "--directory", directory,
                      "serve", "192.168.1.5"],
                env={"PYTHONPATH": os.environ.get("PYTHONPATH", "")},
                cwd=str(Path(__file__).resolve().parents[1]))
            async with stdio_client(params) as (reader, writer), ClientSession(reader, writer) as client:
                await client.initialize()
                tools = await client.list_tools()
                self.assertEqual({t.name for t in tools.tools},
                                 {"screen_view", "run_steps", "job_status", "stop_job"})
                args = {"job": "trial", "steps": [{"op": "text", "target": "Demo", "text": "Lens42"}]}
                report = await client.call_tool("run_steps", args)
                self.assertFalse(report.isError, report)
                self.assertEqual(report.structuredContent, dict(status="valid", steps=1, executed=False))
                for name in ("job_status", "stop_job"):
                    result = await client.call_tool(name, {"job": "trial"})
                    self.assertEqual(result.structuredContent, dict(status="missing"))
                self.assertFalse(list(Path(directory).iterdir()))
