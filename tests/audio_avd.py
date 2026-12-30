"""Only the read-only LensCheck AVD. Start with -no-audio. No audio or credentials are logged."""
import base64, json, re, io, time, wave, subprocess, concurrent.futures
from controls import ADB, adb, ui, tap

def request(host,name,**args):
    body=json.dumps({"jsonrpc":"2.0","id":1,"method":"tools/call",
                     "params":{"name":name,"arguments":({"device_id":"phone",**args} if name!="devices" else {})}},
                    separators=(',',':')).encode()
    head=(f"POST /mcp HTTP/1.1\r\nHost: {host}:47843\r\nContent-Type: application/json\r\n"
          f"Content-Length: {len(body)}\r\n\r\n").encode()
    # Use the emulator's own virtual Wi-Fi, never the workstation microphone or its LAN.
    cmd=[ADB,"-P","15045","-s","emulator-5576","shell","-T","toybox","nc","-w","15",host,"47843"]
    with subprocess.Popen(cmd,stdin=subprocess.PIPE,stdout=subprocess.PIPE) as p:
        p.stdin.write(head+body)
        p.stdin.flush()
        header=p.stdout.readline()
        assert b"200 OK" in header,header[:80]
        length=0
        while True:
            line=p.stdout.readline()
            if not line.strip():break
            if line.lower().startswith(b'content-length:'):length=int(line.split(b':')[1])
        data=p.stdout.read(length)
        p.stdin.close()
        p.wait(timeout=16)
        return json.loads(data)["result"]

def endpoint():
    assert adb("emu","avd","name").splitlines()[0]=="LensCheck"
    return next(re.fullmatch(r"http://(10\.0\.2\.\d+):47843/mcp",key)[1]
                for key in ui() if key.startswith("http://10.0.2."))

def call(host,name,**args):
    result=request(host,name,**args)
    if result.get('isError'):
        raise RuntimeError(result['content'][0]['text'][:100])
    return result

def run():
    host=endpoint()
    state=json.loads(call(host,"devices")["content"][0]["text"])[0]["voice"]
    assert state["microphone"]=="ready" and state["call"]=="idle" and state["speaker"]=="on", state
    for name in ("ask","move_pointer","click_pointer","scroll_pointer","drag_pointer","wiggle_pointer","move_pointer_right"):
        assert request(host,name).get("isError"),name
    if not state["automatic"]:
        assert request(host,"listen",format="audio",seconds=1).get("isError")
    info=call(host,"call")["structuredContent"]
    token={"call_id":info["call_id"]}
    def invoke(name,**args):
        return call(host,name,**token,**args)
    def checked_error(name,**args):
        assert request(host,name,**token,**args).get("isError"),name
    try:
        if info["state"]=="pending":
            checked_error("listen",format="audio",seconds=1)
            checked_error("call",receive=True)
            tap(ui(),"接听")
        assert invoke("call")["structuredContent"]["state"]=="connected"
        for params in ({"wav":"QQ=="},{"pcm16":"AAA=","text":"a"},{"pcm16":"!!!"},{"pcm16":"QQ=="}):
            checked_error("speak",**params)
        checked_error("call",pcm16=base64.b64encode(bytes(8002)).decode())
        sound=invoke("listen",seconds=1,format="audio")
        block=next(b for b in sound["content"] if b["type"]=="audio")
        assert block["mimeType"]=="audio/wav"
        with wave.open(io.BytesIO(base64.b64decode(block["data"],validate=True))) as wav:
            assert (wav.getframerate(),wav.getnchannels(),wav.getsampwidth())==(16000,1,2)
            duration=wav.getnframes()//16
            assert 650<=duration<=1000 and duration==sound["structuredContent"]["duration_ms"],duration
        start=time.monotonic()
        played=invoke("speak",wav=block["data"])["structuredContent"]
        elapsed=round(1000*(time.monotonic()-start))
        assert played["state"]=="spoken" and played["duration_ms"]==duration and elapsed>=duration-100
        print("WAV round trip",duration,"ms, playback request",elapsed,"ms",flush=True)
        del sound,block
        payload=base64.b64encode(bytes(3200)).decode()
        sizes=[]
        for i in range(5):
            time.sleep(.06)
            status=invoke("call",pcm16=payload,receive=True)["structuredContent"]
            size=len(base64.b64decode(status["pcm16"],validate=True))
            assert status["microphone"]=="on" and size%2==0 and size<=8000
            sizes.append(size)
        print("duplex reply lengths",sizes,flush=True)
        assert sum(bool(v) for v in sizes)>=4
        tap(ui(),"闭麦")
        checked_error("listen",seconds=1,format="audio")
        assert invoke("call",receive=True)["structuredContent"]["pcm16"]==""
        tap(ui(),"开麦")
        tap(ui(),"静音")
        checked_error("speak",pcm16=payload)
        tap(ui(),"开声")
        assert invoke("speak",pcm16=payload)["structuredContent"]["duration_ms"]==100
        print("manual mute and resume OK",flush=True)
        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as worker:
            pending=worker.submit(request,host,"speak",**token,pcm16=base64.b64encode(bytes(384000)).decode())
            for _ in range(15):
                time.sleep(.10)
                if invoke("call")["structuredContent"]["busy"]:break
                assert not pending.done()
            else: raise AssertionError("long playback didn't start")
            checked_error("speak",pcm16=payload)
            assert invoke("hangup")["structuredContent"]["state"]=="ended"
            assert pending.result(timeout=3).get("isError")
        checked_error("call",receive=True)
        print("12 second request, busy, cancellation and stale call rejection OK",flush=True)
    finally:
        request(host,"hangup",**token)
    assert json.loads(call(host,"devices")["content"][0]["text"])[0]["voice"]["call"]=="idle"

if __name__=="__main__":
    run()
