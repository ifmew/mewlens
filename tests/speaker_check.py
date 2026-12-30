"""Opt-in speaker check for a paired test phone whose microphone is NOT authorized.
Generate a quiet 120 ms test signal surrounded by silence. Never save or request microphone data on an authorized device.
"""
import asyncio
import base64
import io
import json
import math
import struct
import sys
import time
import wave

import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client


def probe():
    # A short, soft tone followed by silence, long enough to test a request over 64 KiB.
    n = 1920
    tone = [round(420*math.sin(2*math.pi*520*i/16000)*math.sin(math.pi*i/n)**2) for i in range(n)]
    data = io.BytesIO()
    with wave.open(data, "wb") as out:
        out.setparams((1, 2, 16000, 0, "NONE", "not compressed"))
        out.writeframes(bytes(8000)+struct.pack("<1920h", *tone)+bytes(64000-8000-2*n))
    return base64.b64encode(data.getvalue()).decode()


async def check(url):
    async with httpx.AsyncClient(trust_env=False, timeout=20) as http:
        async with streamable_http_client(url, http_client=http) as (reader, writer, _):
            async with ClientSession(reader, writer) as client:
                await client.initialize()
                async def run(name, **kw):
                    return await client.call_tool(name, {"device_id":"phone", **kw})

                async def voice():
                    state=await client.call_tool("devices", {})
                    return json.loads(state.content[0].text)[0]["voice"]

                state=await voice()
                if not (state["automatic"] and state["microphone"]=="permission_required"
                        and state["speaker"]=="on" and state["call"]=="idle"):
                    raise RuntimeError("Requires a trusted, idle phone with playback on and microphone permission denied")
                started=time.monotonic()
                r=await run("speak",wav=probe())
                elapsed=round((time.monotonic()-started)*1000)
                assert not r.isError,r.content[0].text[:120]
                assert r.structuredContent=={"state":"spoken","duration_ms":2000} and elapsed>=1900
                print("WAV 2000 ms, reply after",elapsed,"ms")
                raw=base64.b64encode(bytes(3200)).decode()
                r=await run("speak",pcm16=raw)
                assert not r.isError and r.structuredContent["duration_ms"]==100
                print("PCM16 100 ms OK")
                assert (await voice())["microphone"]=="permission_required"
                r=await run("listen",seconds=1,format="audio")
                assert r.isError and not any(block.type=="audio" for block in r.content)
                print("listen denied, no audio")
                info=(await run("call")).structuredContent
                assert info["state"]=="connected"
                token=info["call_id"]
                try:
                    r=await run("call",call_id=token,pcm16=raw,receive=True)
                    assert not r.isError and r.structuredContent["pcm16"]==""
                    print("call connected, no microphone bytes")
                    await asyncio.sleep(.18)
                finally:
                    assert (await run("hangup",call_id=token)).structuredContent["state"]=="ended"
                assert (await voice())["call"]=="idle"
                print("hangup OK")

if __name__=="__main__":
    asyncio.run(check(sys.argv[1]))
