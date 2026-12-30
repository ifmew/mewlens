"""Pair a foreground FieldLens app with a local connector on its bound development PC.

The local development APK pins this workstation. Normal APKs keep the phone
confirmation. No HID selection, clipboard, invitation or fingerprint in logs.
"""
import contextlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import time
from xml.etree import ElementTree
from urllib.parse import urlsplit

import update_phone as phone

CONNECTOR = phone.ROOT.parent / "xiaozhuaji-mcp/dist/xiaozhuaji-mcp-0.16.3.exe"


def local_page(address):
    url = urlsplit(address)
    if (url.scheme != "http" or url.hostname != "127.0.0.1" or not url.port or
            url.netloc != "127.0.0.1:" + str(url.port) or url.path != "/" or url.query or
            not re.fullmatch("[a-f0-9]{64}", url.fragment)):
        raise ValueError("连接器未提供有效的本机配对页")
    return url


def receive_invite(run, listener, workstation=None):
    port = run("reverse", "tcp:0", "tcp:" + str(listener.getsockname()[1]))
    if not port.isdigit() or not 1024 <= int(port) <= 65535:
        raise RuntimeError("无法分配临时转发端口")
    try:
        challenge = secrets.token_hex(32)
        flags = ("--ez", "workstation", "true") if workstation else ()
        result = run("shell", "am", "broadcast", "-a", phone.PACKAGE + ".PAIR_DEVELOPER",
                     "-p", phone.PACKAGE, "--ei", "port", port, "--es", "challenge", challenge, *flags)
        if not re.search(r"result=" + ("2" if workstation else "1") + r"\b", result):
            raise RuntimeError("请保持手机解锁、小爪机 0.15.4 以上在前台、选择公共 Tailcat，结束上次共享")
        with listener.accept()[0] as stream, stream.makefile("rb") as rx:
            stream.settimeout(5)
            if workstation and not secrets.compare_digest(rx.readline(66), challenge.encode("ascii") + b"\n"):
                raise RuntimeError("开发机临时通道不匹配")
            stream.sendall(challenge.encode("ascii"))
            invitation = rx.readline(8194)
            if not re.fullmatch(rb"tc[-_a-zA-Z0-9]{16,8189}\n", invitation):
                raise RuntimeError("未收到有效邀请")
            if workstation:
                nonce = rx.readline(46)
                if not re.fullmatch(rb"[A-Za-z0-9+/]{43}=\n", nonce):
                    raise RuntimeError("开发包未提供本次校验值")
                stream.sendall(workstation(invitation.rstrip().decode("ascii"), nonce.rstrip()))
                return None
            return invitation.rstrip().decode("ascii")
    finally:
        run("reverse", "--remove", "tcp:" + port)


def hid_ready(raw, resuming=False):
    """Only the foreground phone's connection controls. Never inspect the finder image."""
    start, end = raw.find("<hierarchy"), raw.find("</hierarchy>")
    if start < 0 or end < start:
        return False
    root = ElementTree.fromstring(raw[start:end+len("</hierarchy>")])
    labels = {node.get("text") for node in root.iter("node")
              if node.get("package") == phone.PACKAGE}
    standby = ("开启 MCP" in labels or any((s or "").startswith("帮助中复制连接信息") for s in labels)
               or resuming and "等待自动重连" in labels)
    return standby and {"Tailcat MCP", "已连接", "断开键鼠"} <= labels


def wait_for_hid(timeout=2700):
    """Hold off starting the one-shot Tailcat invitation during reboot and Bluetooth setup."""
    device = json.loads((phone.QUEUE / "device.json").read_text(encoding="utf-8"))
    until = time.monotonic() + timeout
    print("等待已绑定手机回到小爪机，蓝牙键鼠已连接后再传码。", file=sys.stderr, flush=True)
    while time.monotonic() < until:
        try:
            channel = phone.find_phone(device)
            focus = phone.adb("-t", channel, "shell", "dumpsys window | grep mCurrentFocus || true")
            if phone.PACKAGE + "/" in focus:
                raw = phone.adb("-t", channel, "exec-out", "uiautomator", "dump", "/dev/tty")
                saved = Path(os.environ.get("LOCALAPPDATA","")) / "Xiaozhuaji/MCP/tailcat.bin"
                if hid_ready(raw, saved.is_file()):
                    print("小爪机键鼠已连接，准备传码。", file=sys.stderr, flush=True)
                    return
        except (OSError, RuntimeError, subprocess.TimeoutExpired, ElementTree.ParseError):
            pass  # Wireless debugging temporarily disappears while the phone restarts.
        time.sleep(5)
    raise TimeoutError("等待键鼠就绪超时，尚未请求 Tailcat 配对")


def submit(page, invite):
    with contextlib.closing(http.client.HTTPConnection("127.0.0.1", page.port, timeout=10)) as client:
        client.request("POST", "/connect", json.dumps({"mode": "tailcat", "address": invite}),
                       {"Content-Type": "application/json", "Origin": "http://" + page.netloc,
                        "X-Pair": page.fragment})
        response = client.getresponse()
        if response.status != 200:
            raise RuntimeError("本机连接器无法提交邀请，请重新生成")
        data = json.loads(response.read())
        if data.get("phase") != "pending" or data.get("mode") != "tailcat":
            raise RuntimeError("请检查本机 Tailcat 连接器状态")
        return data.get("fingerprint")


def sign(nonce, code):
    if not isinstance(code, str) or not re.fullmatch(r"[A-F0-9]{4}(-[A-F0-9]{4}){2}", code):
        raise RuntimeError("本机连接器未返回有效指纹")
    java = next((phone.ANDROID / "java").glob("jdk-*/bin/java.exe"))
    response = subprocess.run([java, phone.ROOT / "tools/DeveloperHost.java", phone.ROOT / ".local/sign"],
                              input=nonce + b"\n" + code.encode("ascii") + b"\n",
                              capture_output=True, timeout=8, creationflags=subprocess.CREATE_NO_WINDOW)
    if response.returncode or not re.fullmatch(rb"[A-Za-z0-9+/]{512}", response.stdout):
        raise RuntimeError("开发机签名失败，请检查本机开发密钥")
    return code.encode("ascii") + b" " + response.stdout


def connector_phase(page):
    with contextlib.closing(http.client.HTTPConnection("127.0.0.1", page.port, timeout=5)) as client:
        client.request("POST", "/status", "{}", {"Content-Type":"application/json",
                       "Origin":"http://"+page.netloc,"X-Pair":page.fragment})
        result=client.getresponse()
        if result.status!=200:
            raise RuntimeError("无法读取本机连接状态")
        return json.loads(result.read())["phase"]


def pair(process, hands_free=False, manual=False):
    address = process.stderr.readline().decode("ascii").strip()
    page = local_page(address)
    phase=connector_phase(page)
    if phase in ("ready","restoring","reconnecting","busy"):
        deadline=time.monotonic()+16
        while phase=="restoring" and time.monotonic()<deadline:
            time.sleep(.4)
            phase=connector_phase(page)
        if phase in ("ready","reconnecting","busy"):
            print("正在复用本机已保存的 Tailcat 配对。", file=sys.stderr, flush=True)
            return True
        # Only issue a fresh development invite for the bound phone when
        # it is in the foreground and visibly waiting for a new handoff.
        try:
            known=json.loads((phone.QUEUE / "device.json").read_text(encoding="utf-8"))
            channel=phone.find_phone(known)
            if phone.PACKAGE+"/" not in phone.adb("-t",channel,"shell","dumpsys window | grep mCurrentFocus || true"):
                return True
            raw=phone.adb("-t",channel,"exec-out","uiautomator","dump","/dev/tty")
            if "帮助中复制连接信息" not in raw:
                return True
        except (OSError, RuntimeError, subprocess.TimeoutExpired):
            return True
    device = json.loads((phone.QUEUE / "device.json").read_text(encoding="utf-8"))
    transport = phone.find_phone(device)

    def run(*args):
        return phone.adb("-t", transport, *args, timeout=20)

    build = run("shell", "dumpsys package " + phone.PACKAGE + " | grep versionName")
    pinned = not manual and bool(re.fullmatch(r"\s*versionName=[0-9.]+-dev\s*", build))
    if hands_free and not pinned:
        raise RuntimeError("当前手机未安装绑定开发包，本次未发起配对")
    if pinned and not all((phone.ROOT / ".local/sign" / name).is_file()
                          for name in ("workstation.p12", "workstation.pass")):
        raise RuntimeError("找不到本机开发密钥，本次未发起配对")

    def authorize(invite, nonce):
        return sign(nonce, submit(page, invite))

    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        listener.settimeout(48)
        invite = receive_invite(run, listener, authorize if pinned else None)
    if pinned:
        print("已撤掉临时转发，等待手机核验本机签名和本次 Tailcat 指纹。", file=sys.stderr, flush=True)
        return True
    submit(page, invite)
    try:
        os.startfile(address)
    except OSError:
        raise RuntimeError("未能打开本机配对窗口，请检查默认浏览器") from None
    print("临时转发已撤掉。请核对电脑和手机指纹，一致后在手机点允许。", file=sys.stderr, flush=True)
    return False


def main():
    # Optional stdio MCP entry. The child owns stdin and stdout for its whole lifetime.
    with subprocess.Popen([CONNECTOR, "-headless", "-capture", "-developer"], stderr=subprocess.PIPE) as proc:
        try:
            pair(proc)
            return proc.wait()
        finally:
            if proc.poll() is None:
                proc.terminate()


if __name__ == "__main__":
    sys.exit(main())
