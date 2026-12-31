"""Check the phone's Streamable HTTP endpoint using the Python MCP SDK."""
import asyncio
import base64
import json
import sys
import time
from urllib.parse import urlsplit

import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client


async def preview(http, client, url, host):
    bad = await client.call_tool("live_preview", {"device_id": "unknown"})
    assert bad.isError
    result = await client.call_tool("live_preview", {"device_id": "phone"})
    assert not result.isError, result.content
    links = result.structuredContent
    assert links == json.loads(result.content[0].text)
    assert links["url"].startswith(f"http://{host}/preview/")
    assert links["mjpeg_url"] == links["url"] + "live.mjpg"
    page = url.replace("/mcp", urlsplit(links["url"]).path)
    assert "<title>MewLens · 实时取景</title>" in (await http.get(page)).text
    stream = page + "live.mjpg"
    assert (await http.get(stream, headers={"Origin": "https://example.org"})).status_code == 403
    async with http.stream("GET", stream) as response:
        assert response.status_code == 200
        assert response.headers["content-type"].startswith("multipart/x-mixed-replace")
        assert (await http.get(stream)).status_code == 409
        assert not (await client.call_tool("devices", {})).isError
        frames = 0
        buffer = b""
        start = time.monotonic()
        async for chunk in response.aiter_bytes():
            buffer += chunk
            while b"\r\n\r\n" in buffer:
                header, body = buffer.split(b"\r\n\r\n", 1)
                assert header.startswith(b"--lens\r\nContent-Type: image/jpeg")
                meta = json.loads(header.split(b"X-Frame: ")[1].split(b"\r\n")[0])
                assert meta["time_ms"] > 0 and meta["frame_id"] > 0
                assert len(header) < 8192
                for line in header.split(b"\r\n"):
                    if line.startswith(b"X-Screen: "):
                        values = [int(v) for v in line[10:].split(b",")]
                        assert len(values) == 9 and values[8] in (0, 1)
                        assert all(0 <= x < 960 for x in values[:8:2])
                        assert all(0 <= y < 540 for y in values[1:8:2])
                size = int(header.split(b"Content-Length: ")[1])
                if len(body) < size + 2:
                    break
                if frames:
                    assert meta["frame_id"] > last_frame
                last_frame = meta["frame_id"]
                assert body.startswith(b"\xff\xd8") and body[size-2:size+2] == b"\xff\xd9\r\n"
                buffer = body[size+2:]
                frames += 1
                if frames == 25:
                    print(links["url"], frames, "frames in", round(time.monotonic()-start, 2), "s")
                    return
        raise AssertionError("video ended early")


async def check(url, host):
    async with httpx.AsyncClient(trust_env=False, headers={"Host": host}, timeout=16) as http:
        probe = await http.post(url, json={}, headers={"Origin": "https://example.org"})
        assert probe.status_code == 403
        async with streamable_http_client(url, http_client=http) as (read, write, _):
            async with ClientSession(read, write) as client:
                info = await client.initialize()
                assert info.serverInfo.name == "FieldLens LAN" and info.serverInfo.title in ("小爪机", "MewLens")
                print(info.serverInfo.name, info.serverInfo.version, info.protocolVersion)
                tools = await client.list_tools()
                schema = {t.name:t.inputSchema for t in tools.tools}
                assert len(tools.tools) == 15 and set(schema) == {
                    "call", "hangup", "speak", "listen", "switch_camera",
                    "devices", "live_preview", "take_photo", "act_and_observe",
                    "capture_file", "capture_status", "capture_result", "capture_range", "capture_retry", "capture_cancel",
                }, list(schema)
                assert {"frame_id", "confirmed_view", "input_guard", "editor", "identity_roi"} <= set(schema["capture_file"]["required"])
                for name in schema:
                    if name.startswith("capture_"):
                        assert (await client.call_tool(name, {"device_id":"phone"})).isError
                assert (await client.call_tool("capture_range", {"device_id":"phone", "job_id":"missing", "start_line":1, "end_line":2})).isError
                print("MCP tools", len(schema), list(schema))
                assert set(schema["act_and_observe"]["properties"]["detail"]["enum"]) == {"none","preview","photo"}
                inputs = schema["act_and_observe"]["properties"]
                assert "default" not in inputs["detail"]
                assert schema["take_photo"]["properties"]["roi"]["maxItems"] == 4
                assert {"key", "text", "click_pointer", "drag_pointer"} <= set(inputs["action"]["enum"])
                for t in tools.tools:
                    if t.name in {"devices", "act_and_observe"}:
                        assert "可信电脑" not in t.description
                assert set(inputs["modifiers"]["items"]["enum"]) == {"ctrl", "shift", "alt", "meta"}
                assert inputs["text"]["maxLength"] == 48
                assert inputs["speed"]["enum"] == ["normal", "fast", "turbo"]
                assert inputs["input_guard"]["type"] == "string"
                assert {"text", "wav", "pcm16"} <= schema["speak"]["properties"].keys()
                state = json.loads((await client.call_tool("devices", {})).content[0].text)[0]
                print(state)
                assert state["online"] and state["sharing"] and state["camera"]
                assert {"busy","finder_1080p","yuv_1080p","yuv_min_frame_ns","yuv_stall_ns"} <= state["capture_file"].keys()
                assert {"ae_fps_ranges","requested_fps","high_speed_1080p_ranges","texture_min_frame_ns","jpeg_min_frame_ns","finder_fps_2s"} <= state["capture_file"].keys()
                assert "reuse_reference" in schema["capture_file"]["properties"]
                assert state["keyboard_allowed"] and state["keyboard"] == state["pointer"]
                assert state["text_speeds"] == inputs["speed"]["enum"]
                await preview(http, client, url, host)
                bad = await client.call_tool("take_photo", {"device_id": "unknown"})
                assert bad.isError
                for tool, invalid in [
                    ("take_photo", {"roi":[0,0,20]}),
                    ("take_photo", {"roi":[0,0,20,1081]}),
                    ("take_photo", {"roi":[0,0,20,20],"hd":False}),
                    ("switch_camera", {"facing":"sideways"}),
                    ("speak", {"call_id":"unapproved", "text":"测试"}),
                    ("speak", {"wav":"AA=="}),
                    ("speak", {"pcm16":"AA=="}),
                    ("speak", {"pcm16":"AA==","text":"测试"}),
                    ("speak", {}),
                    ("listen", {"call_id":"unapproved"}),
                    ("hangup", {"call_id":"unapproved"}),
                    ("call", {"call_id":"unapproved", "receive":True}),
                    ("act_and_observe", {"action": "move_pointer", "dx": 0, "dy": 0}),
                    ("act_and_observe", {"action": "move_pointer", "dx": 0, "dy": 0, "detail": "bad"}),
                    ("act_and_observe", {"action": "click_pointer", "button": "left", "ticks": 1}),
                    ("act_and_observe", {"action": "take_photo"}),
                    ("act_and_observe", {"action": "key", "key": "Ctrl+F"}),
                    ("act_and_observe", {"action": "key", "key": "A", "modifiers": ["ctrl","ctrl"]}),
                    ("act_and_observe", {"action": "key", "key": "A", "modifiers": "ctrl"}),
                    ("act_and_observe", {"action": "key", "key": "A", "modifiers": ["bad"]}),
                    ("act_and_observe", {"action": "key", "key": 4}),
                    ("act_and_observe", {"action": "key", "key": "Tab", "dx": 1}),
                    ("act_and_observe", {"action": "text", "text": "abc\n"}),
                    ("act_and_observe", {"action": "text", "text": "x"*49}),
                    ("act_and_observe", {"action": "text", "text": "a", "key":"Enter"}),
                    ("act_and_observe", {"action": "scroll_pointer", "ticks": 128}),
                    ("act_and_observe", {"action": "drag_pointer", "dx": -4097, "dy": 1}),
                    ("act_and_observe", {}),
                    ("act_and_observe", {"action":"move_pointer","detail":"none","dx": 4097, "dy": 0}),
                    ("act_and_observe", {"action":"move_pointer","dx": "1", "dy": 0}),
                    ("act_and_observe", {"action":"drag_pointer","dx": 0, "dy": 0}),
                    ("act_and_observe", {"action":"click_pointer","button": "missing"}),
                    ("act_and_observe", {"action":"click_pointer","button": "left", "count": 3}),
                    ("act_and_observe", {"action":"scroll_pointer","ticks": 0}),
                ]:
                    assert (await client.call_tool(tool, {"device_id": "phone", **invalid})).isError
                if not state["pointer"]:
                    assert (await client.call_tool("act_and_observe", {"device_id": "phone", "action": "wiggle_pointer"})).isError
                    assert (await client.call_tool("act_and_observe", {"device_id":"phone","action":"wiggle_pointer","detail":"none"})).isError
                result = await client.call_tool("take_photo", {"device_id": "phone"})
                assert not result.isError, result.content[0].text
                photo = result.content[0]
                meta = result.structuredContent
                assert meta["frame_id"] > 0 and meta["time_ms"] > 0 and meta["clock"] in ("sensor", "sample")
                assert isinstance(meta["input_guard"], str) and 0 < len(meta["input_guard"]) <= 96
                assert photo.type == "image" and photo.mimeType == "image/jpeg"
                jpeg = base64.b64decode(photo.data, validate=True)
                assert jpeg.startswith(b"\xff\xd8") and jpeg.endswith(b"\xff\xd9")
                print("JPEG", len(jpeg))
                result = await client.call_tool("take_photo", {"device_id":"phone", "roi":[800,450,1120,630]})
                assert not result.isError
                meta = result.structuredContent
                scale = meta["full_width"] // 1920
                assert scale in (1, 2) and meta["crop"] == [n*scale for n in [800,450,1120,630]]
                assert [meta["width"],meta["height"]] == [320*scale,180*scale]


if __name__ == "__main__":
    url = sys.argv[1]
    asyncio.run(check(url, sys.argv[2] if len(sys.argv) > 2 else urlsplit(url).netloc))
