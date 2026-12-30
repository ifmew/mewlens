"""Test the production help button and stdio EXE on the isolated LensCheck AVD."""
import base64
import http.client
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlsplit

from controls import adb, open_help, tap, ui


def standby():
    for _ in range(14):
        nodes = ui()
        if "Tailcat MCP" in nodes and "关闭 MCP" in nodes and any(
                text.startswith("帮助中复制连接信息") for text in nodes):
            return nodes
        time.sleep(.3)
    raise RuntimeError("Tailcat did not enter standby")


def copy_link():
    guide = open_help(standby())
    tap(guide, "复制给 Agent")
    nodes = ui()
    assert "帮助" in nodes or "使用帮助" in nodes
    # On this disposable emulator only, round-trip the app's own clipboard
    # through its unsaved single-line field. Never print UI or clipboard data.
    tap(nodes, "Tailcat MCP")
    tap(ui(), "选择网络")
    nodes = ui()
    entry = next(name for name, node in nodes.items() if node.get("class") == "android.widget.EditText")
    tap(nodes, entry)
    adb("shell", "input", "keyevent", "KEYCODE_PASTE")
    nodes = ui()
    tap(nodes, "取消")
    message = next((v for v in nodes if "FL1:" in v and "xiaozhuaji-mcp.exe" in v), "")
    assert "devices" in message and "-capture" in message and "phone" in message, "incomplete message"
    match = re.search(r'\{"connection":"FL1:[a-zA-Z0-9.-]{0,253}:tc[-_a-zA-Z0-9]{16,8190}"\}', message)
    assert match, "missing connection argument"
    print("Help -> Copy -> complete devices arguments, no QR or fingerprint prompt", flush=True)
    return json.loads(match[0])


def network_outage(rpc):
    # The read-only LensCheck AVD has two uplinks. Never change the host
    # network, a non-test device, or an AVD with different initial settings.
    assert adb("emu", "avd", "name").splitlines()[0] == "LensCheck"
    for setting, value in [("airplane_mode_on", "0"), ("wifi_on", "1"), ("mobile_data", "1")]:
        assert adb("shell", "settings", "get", "global", setting).strip() == value
    try:
        adb("shell", "cmd connectivity airplane-mode enable; svc wifi disable; svc data disable")
        for _ in range(15):
            if "Active default network: none" in adb("shell", "dumpsys connectivity"):
                break
            time.sleep(1)
        else:
            raise AssertionError("AVD still has a default network")
        cut = time.monotonic()
        print("LensCheck mobile data and Wi-Fi both offline",flush=True)
        failed = rpc("tools/call", name="devices", arguments={}, expect_error=True)
        assert "自动重连" in failed["content"][0]["text"]
        assert len(rpc("tools/list")["tools"]) == 15
        time.sleep(max(0, cut+100-time.monotonic()))
        current = ui()
        assert "等待自动重连" in current and "关闭 MCP" in current and "一致，允许" not in current
        print("No heartbeat for %.1fs, phone still waiting for the same connector" % (time.monotonic()-cut),flush=True)
    finally:
        adb("shell", "cmd connectivity airplane-mode disable; svc data enable; svc wifi enable")
    restored = time.monotonic()
    # Do not call anything through the EXE until the phone observes a new
    # authenticated stream from its background monitor.
    while time.monotonic()-restored < 100:
        current = ui()
        if any(k.startswith(("已直连", "DERP 中继", "已确认，连接中")) for k in current):
            print("Reconnected without tool calls in %.1fs" % (time.monotonic()-restored),flush=True)
            time.sleep(1)
            return
        time.sleep(1)
    raise AssertionError("no automatic recovery")


def status(page):
    assert page.hostname=="127.0.0.1" and len(page.fragment)==64
    con=http.client.HTTPConnection("127.0.0.1",page.port,timeout=5)
    try:
        con.request("POST","/status","{}",{"Content-Type":"application/json",
            "Origin":"http://"+page.netloc,"X-Pair":page.fragment})
        return json.loads(con.getresponse().read())["phase"]
    finally:
        con.close()


def wait_phase(page, want, allowed, timeout=70):
    start=time.monotonic()
    while time.monotonic()-start < timeout:
        phase=status(page)
        if phase==want:
            print("Observed %s in %.2fs without tool calls"%(phase,time.monotonic()-start),flush=True)
            return
        assert phase in allowed, (phase,want)
        time.sleep(.25)
    raise AssertionError("no automatic transition to "+want)


def remove_connection():
    tap(open_help(ui()),"连接管理")
    tap(ui(),"移除连接")


def exercise(exe, profile, args=None, outage=False, kill=False, before="ready", after=None, old=None):
    env=dict(os.environ,LOCALAPPDATA=profile)
    with subprocess.Popen([exe,"-capture","-headless"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, env=env, creationflags=subprocess.CREATE_NO_WINDOW) as proc:
        try:
            page=urlsplit(proc.stderr.readline().decode("ascii").strip())
            if args is None:
                # No connection argument and no MCP requests until the new
                # process's own background monitor has completed the handshake.
                wait_phase(page,before,("restoring","reconnecting"))

            def rpc(method, expect_error=False, **params):
                request = dict(jsonrpc="2.0", id=1, method=method, params=params)
                proc.stdin.write(json.dumps(request).encode()+b"\n")
                proc.stdin.flush()
                response = proc.stdout.readline()
                assert not re.search(rb"FL1:[a-zA-Z0-9.-]*:tc[-_a-zA-Z0-9]{16,}",response), "echoed invitation"
                assert not args or args["connection"].split(":")[-1].encode() not in response, "echoed invitation"
                result = json.loads(response)["result"]
                if expect_error:
                    assert result.get("isError"), "offline request was not rejected"
                    return result
                if result.get("isError"):
                    raise RuntimeError(result["content"][0]["text"][:120])
                return result

            def call(name, **kw):
                return rpc("tools/call", name=name, arguments=kw)

            def denied(why):
                for name in ("devices","take_photo","act_and_observe","call","capture_status"):
                    result=rpc("tools/call",name=name,arguments={},expect_error=True)
                    assert why in result["content"][0]["text"]

            def check_removed():
                denied("已移除连接")
                assert not Path(profile,"Xiaozhuaji","MCP","tailcat.bin").exists()
                if old:
                    rejected=rpc("tools/call",name="devices",arguments=old,expect_error=True)
                    assert "已移除连接" in rejected["content"][0]["text"]
                assert status(page)=="removed"
                standby()
                tap(open_help(ui()),"连接管理")
                nodes=ui()
                assert "移除连接" not in nodes and any("没有已保存" in text for text in nodes)
                tap(nodes,"返回")
                print("Removal acknowledged, no local credentials or stale retries",flush=True)

            print("Connector", rpc("initialize", protocolVersion="2025-11-25")["serverInfo"]["version"],flush=True)
            if before=="removed":
                check_removed()
                return
            if before=="suspended":
                denied("已关闭 MCP")
                tap(ui(),"开启 MCP")
                wait_phase(page,"ready",("suspended","reconnecting"))
            tools = rpc("tools/list")["tools"]
            assert len(tools)==(9 if args else 15) and "connection" in tools[0]["inputSchema"]["properties"]
            t=time.monotonic()
            state = json.loads(call("devices", **(args or {}))["content"][0]["text"])[0]
            assert state["online"] and state["network"] == "tailcat" and state["voice"]["automatic"]
            print("First call connected in %.2fs, automatic voice enabled" % (time.monotonic()-t),flush=True)
            phone = json.loads(call("devices")["content"][0]["text"])[0]
            assert phone["camera"] and phone["sharing"]
            assert len(rpc("tools/list")["tools"]) == 15
            if outage:
                network_outage(rpc)
                phone = json.loads(call("devices")["content"][0]["text"])[0]
                assert phone["camera"] and phone["online"] and phone["sharing"] and phone["voice"]["automatic"]
                assert len(rpc("tools/list")["tools"]) == 15
            photo = call("take_photo", device_id="phone")
            data = next(item["data"] for item in photo["content"] if item["type"]=="image")
            assert base64.b64decode(data,validate=True).startswith(b"\xff\xd8")
            voice=call("call",device_id="phone")
            info=voice.get("structuredContent") or json.loads(voice["content"][0]["text"])
            assert info["state"]=="connected"
            call("hangup",device_id="phone",call_id=info["call_id"])
            assert "一致，允许" not in ui()
            print("devices(), 15 tools, camera JPEG, connected call and hangup verified",flush=True)
            if after=="pause":
                tap(ui(),"关闭 MCP")
                assert "开启 MCP" in ui()
                assert "Client Package Name: cn.fieldlens.mobile," not in adb("shell","dumpsys media.camera")
                wait_phase(page,"suspended",("ready","reconnecting"))
                denied("已关闭 MCP")
                assert Path(profile,"Xiaozhuaji","MCP","tailcat.bin").exists()
            if after=="remove":
                remove_connection()
                wait_phase(page,"removed",("ready","reconnecting"))
                check_removed()
            if kill:
                proc.kill()
                proc.wait(timeout=10)
                print("Killed EXE without shutdown",flush=True)
        finally:
            proc.stdin.close()
            proc.wait(timeout=12)
            assert not args or args["connection"].split(":")[-1].encode() not in proc.stderr.read()


if __name__ == "__main__":
    assert adb("emu","avd","name").splitlines()[0]=="LensCheck"
    config=Path(__file__).resolve().parents[1]/".local/avd/LensCheck.avd/config.ini"
    assert "hw.camera.back = emulated" in config.read_text()
    with tempfile.TemporaryDirectory(prefix="fieldlens-restart-") as profile:
        link=copy_link()
        adb("shell","input","keyevent","KEYCODE_HOME")
        time.sleep(1)
        assert "Client Package Name: cn.fieldlens.mobile," not in adb("shell","dumpsys media.camera")
        adb("shell","am","start","-W","-n","cn.fieldlens.mobile/.MainActivity")
        for _ in range(15):
            if "等待智能体接入" in ui(): break
        else: raise AssertionError("pending handoff was lost on returning to the foreground")
        print("Foreground return preserved the original unconsumed invitation",flush=True)
        exercise(sys.argv[1],profile,link,"--outage" in sys.argv,kill=True)
        blob=Path(profile,"Xiaozhuaji","MCP","tailcat.bin").read_bytes()
        assert link["connection"].split(":")[-1].encode() not in blob
        exercise(sys.argv[1],profile,after="pause",kill=True)
        exercise(sys.argv[1],profile,before="suspended")
        print("Normal EOF, restarting phone app and EXE",flush=True)
        adb("shell","am","force-stop","cn.fieldlens.mobile")
        adb("shell","am","start","-W","-n","cn.fieldlens.mobile/.MainActivity")
        exercise(sys.argv[1],profile)
        print("Remove while desktop is offline and phone MCP is off, then restart phone",flush=True)
        tap(ui(),"关闭 MCP")
        remove_connection()
        assert "开启 MCP" in ui()
        adb("shell","am","force-stop","cn.fieldlens.mobile")
        adb("shell","am","start","-W","-n","cn.fieldlens.mobile/.MainActivity")
        standby()
        exercise(sys.argv[1],profile,before="removed",old=link)
        exercise(sys.argv[1],profile,before="removed",old=link)
        print("Fresh pairing and live removal",flush=True)
        fresh=copy_link()
        assert fresh!=link
        exercise(sys.argv[1],profile,fresh,after="remove",old=fresh)
        print("Crash recovery, phone close, EXE restart, Android restart, offline and live removal passed")
