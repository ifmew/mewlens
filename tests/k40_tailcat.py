"""Physical Tailcat-only test. Optional workstation pairing. HID selection stays manual."""
import argparse
import base64
import json
import hashlib
import os
import re
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "build/k40-tailcat"
sys.path.insert(0, str(ROOT / "tools"))
import tailcat_dev
EXE = tailcat_dev.CONNECTOR
PHONE = {"device_id": "phone"}


class Bench:
    def __init__(self, local_window=True):
        self.client = subprocess.Popen(
            [EXE, "-capture"] + ([] if local_window else ["-headless", "-developer"]),
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=None if local_window else subprocess.PIPE,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        self.seq = 0
        self.last = {}
        self.samples = []
        self.batch = time.strftime("%Y%m%d-%H%M%S")
        self.tools = set()
        self.job = None
        self.phase = "initial"
        self.started = None
        self.current_image = None
        OUT.mkdir(parents=True, exist_ok=True)

    def rpc(self, method, params):
        self.seq += 1
        line = json.dumps(dict(jsonrpc="2.0", id=self.seq, method=method, params=params))
        start = time.perf_counter_ns()
        self.client.stdin.write(line.encode() + b"\n")
        self.client.stdin.flush()
        raw = self.client.stdout.readline()
        dt = round((time.perf_counter_ns() - start) / 1e6, 2)
        reply = json.loads(raw)
        if reply.get("id") != self.seq or "result" not in reply:
            raise RuntimeError("Unexpected MCP response")
        return reply["result"], dt, len(raw)

    def discover(self):
        raw, _, _ = self.rpc("tools/list", {})
        self.tools = {x["name"] for x in raw["tools"]}
        return "capture_file" in self.tools

    def call(self, name, args):
        if self.started is None and name == "take_photo":
            self.started = time.monotonic()
        at = time.monotonic()
        result, ms, size = self.rpc("tools/call", dict(name=name, arguments=args))
        payload = result.get("content", [])
        if result.get("isError"):
            raise RuntimeError(payload[0]["text"][:140] if payload else "MCP failed")
        data = result.get("structuredContent")
        if data is None:
            data = json.loads(payload[0]["text"])
        sample = dict(tool=name, rpc_ms=ms, stdio_bytes=size, timestamp=time.time())
        if self.started is not None:
            sample.update(phase=self.phase, started_ms=round(1000*(at-self.started),2))
        if name=="act_and_observe":
            sample["action"]=args["action"]
            sample["input_state"]=data.get("input",{}).get("state",data.get("state"))
            if "observation" in data:
                sample["observation"]=data["observation"]
            sample["intervened"]=data.get("intervened",False)
        if name == "devices":
            data = data[0]
            if data["network"] != "tailcat" or not data["online"]:
                raise RuntimeError("Must use Tailcat")
            sample.update({k: data.get(k) for k in (
                "network", "camera", "pointer", "keyboard", "facing", "prefocus", "capture_file")})
        for item in payload:
            if item["type"] == "image":
                image = base64.b64decode(item["data"], validate=True)
                suffix = "png" if item["mimeType"] == "image/png" else "jpg"
                path = OUT / f"last.{suffix}"
                path.write_bytes(image)
                self.current_image = path
                sample["image_bytes"] = len(image)
                if suffix == "jpg":
                    self.last = data
                    for k, v in data.items():
                        if k.endswith("_ms") or k in ("frame_id", "width", "height", "zoom", "preview_zoom", "focus", "detail"):
                            sample[k] = v
                    sample["guard_available"] = bool(data.get("input_guard"))
        self.samples.append(sample)
        (OUT / f"measurements-{self.batch}.json").write_text(json.dumps(self.samples, indent=2), encoding="utf-8")
        return data, sample

    def status(self):
        data, sample = self.call("devices", {})
        print("devices", sample["rpc_ms"], "ms", {k: data.get(k) for k in
              ("network", "sharing", "camera", "keyboard", "pointer", "facing", "prefocus", "capture_file")})
        return data

    def wait_ready(self, developer=False, hands_free=False, manual=False):
        signed = False
        if developer:
            signed = tailcat_dev.pair(self.client, hands_free, manual)
        else:
            try:
                self.status()
            except RuntimeError as error:
                print(error)
        until = time.monotonic() + (50 if signed else 735 if developer else 1200)
        while time.monotonic() < until:
            if self.discover():
                print("Tailcat capture tools", len(self.tools))
                self.status()
                return
            time.sleep(2)
        raise RuntimeError("Pairing timeout")

    def command(self, cmd):
        if cmd.startswith("phase "):
            stage=cmd[6:]
            if not re.fullmatch(r"[A-Za-z0-9_-]{1,32}",stage):
                raise ValueError("use a short stage label")
            self.phase=stage
            print("stage",stage)
            return
        if cmd=="keep":
            if not self.current_image:
                raise ValueError("no frame in this session")
            dest=OUT / self.batch
            dest.mkdir(exist_ok=True)
            data=self.current_image.read_bytes()
            file=dest / (str(self.seq)+"-"+self.phase+self.current_image.suffix)
            file.write_bytes(data)
            print(file.name,hashlib.sha256(data).hexdigest())
            return
        if cmd.startswith("search "):
            value=cmd[7:]
            if not re.fullmatch(r"[A-Za-z0-9_. /\\*:-]{1,48}",value) or ".." in value or "://" in value:
                raise ValueError("short search text only")
            self.navigate(dict(action="text",text=value,speed="normal",detail="photo"))
            return
        if cmd in ("card A", "card B"):
            # Only when a fresh photograph shows the address bar of a blank
            # private test tab focused. Static markup, no script or resources.
            # Leave Enter to the operator after checking the typed address.
            tag=cmd[-1]
            markup=("data:text/html,<title>Test"+tag+"</title><style>"
                    "body{margin:0;font:1.32vh/2vh monospace}b{display:block;height:4vh;background:silver}"
                    "ol{margin:0;padding-left:5em}li{height:2vh}li:after{content:'sample_"+tag+
                    "' counter(list-item) '  =  (x != 0)  //  code';white-space:pre}"
                    "</style><b>Test"+tag+" ---- 120 lines</b><ol>"+"<li>"*120+"</ol>")
            for i in range(0,len(markup),48):
                guard=self.last.get("input_guard")
                if not guard:
                    raise ValueError("missing guard")
                self.last={}
                frame,s=self.call("act_and_observe",dict(PHONE,action="text",detail="preview",
                                   speed="fast",text=markup[i:i+48],input_guard=guard))
                if frame.get("intervened") or frame.get("input",{}).get("state")!="sent":
                    raise RuntimeError("Check the latest frame before continuing")
                print("test URL",i,s["rpc_ms"])
            return
        if cmd == "preview":
            links,_=self.call("live_preview",PHONE)
            url=links["url"]
            if not re.fullmatch(r"http://127\.0\.0\.1:\d+/preview/[a-f0-9-]{36}/", url):
                raise ValueError("not a local preview")
            try:
                os.startfile(url)
            except OSError:
                raise RuntimeError("Unable to open local video window") from None
            print("Tailcat live preview opened")
            return
        if cmd.startswith("view "):
            data, s = self.call("take_photo", dict(PHONE, **json.loads(cmd[5:])))
            print(s)
            return
        if cmd.startswith("nav "):
            arg = json.loads(cmd[4:])
            if arg.get("action") not in ("key","scroll_pointer","move_pointer","wiggle_pointer","click_pointer"):
                raise ValueError("navigation only")
            if arg["action"] == "key" and arg["key"].lower() not in (
                    "home", "end", "pageup", "pagedown", "up", "down", "left", "right", "tab",
                    "meta","shift","alt","ctrl","space","backspace","menu","f3","f4","f10","f12",
                    "a","e","f","g","o","p","b","z","k","h","d","m","j","0","4","5",
                    "+","-","=","\\","`",
                    "esc", "escape", "f11", "f6", "n", "l", "t", "w", "enter", "1", "2", "3"):
                raise ValueError("navigation keys only")
            arg.setdefault("detail","photo")
            self.navigate(arg)
            return
        if cmd.startswith("capture "):
            args = json.loads(cmd[8:])
            if args.get("confirmed_view") is not True or not self.last.get("input_guard"):
                raise ValueError("Need confirmed photo and guard")
            args.update(PHONE, frame_id=self.last["frame_id"], input_guard=self.last["input_guard"],
                        request_id=f"trial-{time.time_ns()}")
            data, s = self.call("capture_file", args)
            self.job = data["job_id"]
            self.last = {}
            print("capture_file", s["rpc_ms"], data["phase"])
            return
        if cmd in ("progress","result","cancel") or cmd.startswith("range "):
            name = {"progress":"status"}.get(cmd.split()[0],cmd.split()[0])
            if not self.job:
                raise ValueError("missing task")
            args = dict(PHONE, job_id=self.job)
            if name == "range":
                args.update(start_line=int(cmd.split()[1]),end_line=int(cmd.split()[2]))
            data, s = self.call("capture_"+name, args)
            (OUT / f"{self.batch}-{self.seq}-{name}.json").write_text(json.dumps(data,indent=2),encoding="utf-8")
            print(s, {k: v for k,v in data.items() if not isinstance(v,(list,dict)) and k not in ("expected_file","project","revision","job_id","request_id")})
            if name == "range":
                digest = hashlib.sha256((OUT/"last.png").read_bytes()).hexdigest()
                print("range verified", digest == data.get("sha256"))
            return
        if cmd == "status":
            self.status()
        elif cmd == "fps":
            for i in range(12):
                if i:
                    time.sleep(1)
                data, s = self.call("devices", {})
                print(i, s["rpc_ms"], data["capture_file"].get("finder_fps_2s"))
        elif cmd in ("photo", "burst"):
            for _ in range(1 if cmd == "photo" else 10):
                _, s = self.call("take_photo", PHONE)
                print(s)
        else:
            print("status, fps, photo, burst, quit")

    def navigate(self,arg):
        guard=self.last.get("input_guard")
        if not guard:
            raise ValueError("take_photo required")
        self.last={}
        _, s=self.call("act_and_observe", dict(arg, **PHONE, input_guard=guard))
        print(s)
        if s["intervened"] or s["input_state"]!="sent":
            self.last={}
            raise RuntimeError("check a fresh photo before any further input")

    def close(self):
        self.client.stdin.close()
        self.client.wait(timeout=15)


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--developer", action="store_true", help="绑定开发包自动核对，普通版在手机确认")
    pairing=parser.add_mutually_exclusive_group()
    pairing.add_argument("--hands-free", action="store_true", help="仅连接本机绑定开发包，不弹手机确认")
    pairing.add_argument("--phone-confirm", action="store_true", help="保留旧版手机指纹确认")
    parser.add_argument("--preview", action="store_true", help="配对后自动在本机打开实时预览")
    parser.add_argument("--wait-hid", action="store_true", help="等小爪机的蓝牙键鼠连接后再发起开发机配对")
    args=parser.parse_args()
    if args.hands_free or args.phone_confirm:
        args.developer=True
    if args.wait_hid:
        if not args.developer:
            parser.error("--wait-hid requires --developer")
        tailcat_dev.wait_for_hid()
    b = Bench(local_window=not args.developer)
    try:
        b.rpc("initialize", {"protocolVersion": "2025-11-25"})
        b.wait_ready(args.developer,args.hands_free,args.phone_confirm)
        if args.preview:
            try:
                b.command("preview")
            except (ValueError, RuntimeError, OSError) as err:
                print("Preview error", err)
        for line in sys.stdin:
            cmd = line.strip()
            if cmd == "quit":
                break
            try:
                b.command(cmd)
            except (ValueError, RuntimeError, KeyError, TypeError, IndexError) as error:
                print("Stopped:", error)
    finally:
        b.close()
