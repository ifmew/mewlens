"""Opt-in end-to-end test. Requires a disposable LensCheck AVD with only a
simulated camera. The generated invitation stays in memory. No user phones."""
import argparse
import http.client
import json
import os
import tempfile
from pathlib import Path
import re
import subprocess
import time
from urllib.parse import urlsplit

from controls import adb, ui, tap, ADB

def click(label):
    cur=ui()
    target=next((v for v in cur if v.lower()==label.lower()),None)
    if not target:
        raise AssertionError("missing test control "+label)
    tap(cur,target)

def remove_connection():
    click("Tailcat MCP")
    click("连接管理")
    cur=ui()
    tap(cur,"移除连接" if "移除连接" in cur else "返回")

def invite():
    cur=ui()
    if '拒绝并关闭' in cur:
        tap(cur,'拒绝并关闭')
        cur=ui()
    if '复制配对码' not in cur:
        if 'Tailcat MCP' in cur:
            remove_connection()
            if '关闭 MCP' in cur:
                click('关闭 MCP')
            click('开启 MCP')
            click('Tailcat MCP')
            click('旧版扫码')
        else:
            click('MCP 与相机')
            if "选择网络" in ui() and "TAILCAT" not in ui():
                click('选择网络')
            click('Tailcat')
            click('开启 Tailcat')
            click('Tailcat MCP')
            click('旧版扫码')
        for _ in range(16):
            if '复制配对码' in ui():break
    click('复制配对码')
    # The same app's unsaved IP edit control lets the AVD harness exercise
    # clipboard transfer. Cancel the dialog without saving or changing mode.
    click('Tailcat MCP')
    click('选择网络')
    cur=ui()
    tap(cur,next(t for t,n in cur.items() if n.get("class")=="android.widget.EditText"))
    adb("shell","input","keyevent","KEYCODE_PASTE")
    cur=ui()
    code=next((t for t in cur if re.fullmatch("tc[-_a-zA-Z0-9]+",t)),None)
    tap(cur,"取消")
    if not code:raise RuntimeError("no test invitation in clipboard")
    return code

def run(exe,desktop_stop,crash,profile,require_direct=False):
    assert adb("emu","avd","name").splitlines()[0]=="LensCheck"
    config=Path(__file__).resolve().parents[1]/".local/avd/LensCheck.avd/config.ini"
    assert "hw.camera.back = emulated" in config.read_text()
    secret=invite()
    print("Foreground invitation generated",flush=True)
    probe=subprocess.run([ADB,"-P","15045","-s","emulator-5576","shell","toybox nc -w 2 10.0.2.16 47843 < /dev/null"],capture_output=True,timeout=6)
    assert probe.returncode!=0 or b"refused" in probe.stderr
    print("LAN listener disabled",flush=True)
    proc=subprocess.Popen([exe,"-headless"],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,
                          env=dict(os.environ,LOCALAPPDATA=profile))
    try:
        url=urlsplit(proc.stderr.readline().decode().strip())
        assert url.hostname=="127.0.0.1" and len(url.fragment)==64
        def api(name,body={}):
            con=http.client.HTTPConnection("127.0.0.1",url.port,timeout=15)
            con.request("POST","/"+name,json.dumps(body),{"Content-Type":"application/json","Origin":"http://"+url.netloc,"X-Pair":url.fragment})
            response=con.getresponse()
            result=json.loads(response.read())
            con.close()
            if "error" in result:raise RuntimeError(result["error"])
            return result
        def rpc(method,**params):
            msg=dict(jsonrpc="2.0",id=1,method=method,params=params)
            proc.stdin.write(json.dumps(msg).encode()+b"\n")
            proc.stdin.flush()
            data=proc.stdout.readline()
            assert secret.encode() not in data
            return json.loads(data)["result"]
        def call(name,**kw):
            return rpc("tools/call",name=name,arguments=kw)
        assert rpc("initialize",protocolVersion="2025-11-25")["serverInfo"]["name"]=="xiaozhuaji-mcp"
        assert len(rpc("tools/list")["tools"])==9
        assert call("devices").get("isError")
        pending=api("connect",dict(mode="tailcat",address=secret))
        assert pending["phase"]=="pending"
        for i in range(20):
            if any(text.startswith(pending["fingerprint"]) for text in ui()):break
        else:raise AssertionError("phone did not show matching fingerprint")
        assert call("devices").get("isError")
        cur=ui()
        assert "长任务 · 持续到断开" not in cur and any("共享不限时" in label for label in cur)
        click("一致，允许")
        for i in range(60):
            state=api("status")
            if state["phase"]!="pending":break
            time.sleep(.5)
        assert state["phase"]=="ready",state["phase"]
        phone=json.loads(call("devices")["content"][0]["text"])[0]
        assert phone["online"] and phone["camera"] and phone["sharing"] and phone["network"]=="tailcat"
        assert not phone["voice"]["automatic"]
        print("Fingerprint matched, devices ready, manual audio approval",flush=True)
        if require_direct:
            deadline=time.monotonic()+30
            while time.monotonic()<deadline:
                if any(t.startswith("已直连 · ") for t in ui()):
                    break
                time.sleep(.5)
            else:
                raise AssertionError("Tailcat never reported direct UDP")
            print("Phone reports direct Tailcat path",flush=True)
        links=call("live_preview",device_id="phone")["structuredContent"]
        page=urlsplit(links["url"])
        assert page.netloc==url.netloc
        def get(path):
            con=http.client.HTTPConnection("127.0.0.1",url.port,timeout=15)
            con.request("GET",path)
            resp=con.getresponse()
            return con,resp
        con,res=get(page.path)
        assert res.status==200 and b"live.mjpg" in res.read()
        con.close()
        con,res=get(page.path+"live.mjpg")
        assert res.status==200 and res.getheader("X-FieldLens-Voice")
        head=res.read(2048)
        assert b"image/jpeg" in head and b"\xff\xd8" in head
        print("Preview page and MJPEG stream OK",flush=True)
        res.close();con.close()
        time.sleep(1)
        photo=call("take_photo",device_id="phone")
        assert any(v["type"]=="image" and v["data"].startswith("/9j/") for v in photo["content"])
        print("Virtual camera photo OK",flush=True)
        paths=[v for v in ui() if any(t in v for t in ("已直连","DERP 中继","已确认，连接中"))]
        assert paths
        print("Path reported by phone:",paths[0].split(" · ")[0],flush=True)
        assert "剩余" not in paths[0]
        incoming=json.loads(call("call",device_id="phone")["content"][0]["text"])
        assert incoming["state"]=="pending"
        assert not call("hangup",device_id="phone",call_id=incoming["call_id"]).get("isError")
        print("Voice requires pick-up, hangup OK",flush=True)
        if crash:
            proc.kill()  # Only the disposable test process, no graceful /session/end.
            proc.wait(timeout=10)
            time.sleep(95)
            assert "等待自动重连" in ui()
            click("关闭 MCP")
            assert "开启 MCP" in ui()
            print("Lost peer remains pinned until revoked",flush=True)
            return
        if desktop_stop:
            assert api("disconnect")["phase"]=="idle"
            assert "关闭 MCP" in ui()
            click("关闭 MCP")
        else:
            click("关闭 MCP")
        assert call("devices").get("isError")
        if not desktop_stop:
            assert api("status")["phase"]=="suspended"
            assert api("disconnect")["phase"]=="idle"
            assert "开启 MCP" in ui()
        con,res=get(page.path)
        assert res.status==410
        con.close()
        remove_connection()
        print("Stopped sharing, old stream revoked",flush=True)
    finally:
        proc.stdin.close()
        try:proc.wait(timeout=10)
        except subprocess.TimeoutExpired:proc.kill()

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--exe",required=True)
    p.add_argument("--long-task",action="store_true",help="Compatibility flag. All Tailcat sessions are unlimited.")
    p.add_argument("--require-direct",action="store_true",help="Require the phone to report a direct path within 30s on a UDP-capable network")
    stop=p.add_mutually_exclusive_group()
    stop.add_argument("--desktop-stop",action="store_true")
    stop.add_argument("--crash",action="store_true",help="Test exclusive wait after connector failure")
    args=p.parse_args()
    with tempfile.TemporaryDirectory(prefix="fieldlens-legacy-") as profile:
        run(args.exe,args.desktop_stop,args.crash,profile,args.require_direct)
