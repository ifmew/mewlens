"""Foreground controls on the paired LensCheck/LensPeer test AVDs. No input sent to the peer."""
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

ADB = Path(__file__).resolve().parents[2] / "android-emulator/sdk/platform-tools/adb.exe"
PACKAGE = "cn.fieldlens.mobile"


def adb(*args, port=5576):
    return subprocess.check_output(
        [ADB, "-P", "15045", "-s", f"emulator-{port}", *args], timeout=18
    ).decode("utf-8", errors="replace")


def ui():
    dump = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    tree = ET.fromstring(dump[dump.index("<hierarchy"):dump.index("</hierarchy>")+12])
    return {node.get("text"): node for node in tree.iter("node")
            if node.get("package") == PACKAGE and node.get("text")}


def tap(nodes, name):
    button = nodes[name]
    assert button.get("enabled") == "true", name
    x, y, right, bottom = map(int, re.findall(r"\d+", button.get("bounds")))
    adb("shell", "input", "tap", str((x+right)//2), str((y+bottom)//2))
    time.sleep(0.45)


def verify(host, *labels, camera=True, mcp=True):
    nodes = ui()
    assert set(labels) <= nodes.keys(), (labels, list(nodes))
    state = adb("shell", "dumpsys media.camera")
    assert (f"Client Package Name: {PACKAGE}," in state) == camera, labels
    reply = adb("shell", f"printf 'GET / HTTP/1.1\\r\\nHost: {host}:47843\\r\\n\\r\\n' | toybox nc -w 2 {host} 47843 2>&1 || true").strip()
    expected = reply.startswith("HTTP/1.") if mcp else "refused" in reply.lower()
    assert expected, (labels, reply[:100])
    print("OK", *labels, "camera", camera, "MCP", mcp, flush=True)
    return nodes


def app_title(nodes):
    names = {"小爪机", "MewLens"}.intersection(nodes)
    assert len(names) == 1, names
    return names.pop()


def open_help(current):
    tap(current, "使用帮助" if "使用帮助" in current else "帮助")
    guide = ui()
    assert {app_title(current) + "使用帮助", "快速上手", "复制给 Agent", "连接设置"} <= guide.keys()
    return guide


def check_prompt(current, host):
    guide = open_help(current)
    prompt = next(text for text in guide if "Streamable HTTP" in text)
    for part in (app_title(current), "fieldlens", f"http://{host}:47843/mcp", "devices()", "phone",
                 "online", "sharing", "camera", "pointer", "keyboard"):
        assert part in prompt, part
    tap(guide, "复制给 Agent")
    current = verify(host, app_title(current), "关闭 MCP", "拍照")
    # Paste into a local text field and cancel, without saving any peer changes.
    tap(current, "MCP 与相机")
    menu = ui()
    assert "复制地址" in menu and any("codex" in t.lower() for t in menu)
    tap(menu, "选择网络")
    network = ui()
    tap(network, next(t for t, node in network.items() if node.get("class") == "android.widget.EditText"))
    adb("shell", "input", "keyevent", "KEYCODE_PASTE")
    pasted = ui()
    assert prompt.replace("\n", " ") in pasted
    tap(pasted, "取消")
    print("OK Agent prompt matches clipboard and current MCP URL", flush=True)


def main():
    if (adb("emu", "avd", "name").splitlines()[0] != "LensCheck" or
            adb("emu", "avd", "name", port=5578).splitlines()[0] != "LensPeer"):
        raise RuntimeError("Requires dedicated LensCheck and LensPeer emulators")
    current = ui()
    assert "断开键鼠" in current and "关闭 MCP" in current and "停止" not in current
    host = next(re.fullmatch(r"http://(10\.0\.2\.\d+):47843/mcp", text)[1]
                for text in current if re.fullmatch(r"http://10\.0\.2\.\d+:47843/mcp", text))
    tap(current, "关闭 MCP")
    current = verify(host, "仅本机取景", "开启 MCP", "断开键鼠", camera=False, mcp=False)
    guide = open_help(current)
    assert guide["复制给 Agent"].get("enabled") == "false"
    assert any("开启 MCP" in t for t in guide) and not any(host in t for t in guide)
    tap(guide, "完成")
    current = ui()
    tap(current, "仅本机取景")
    current = verify(host, "拍照", "关闭相机", "仅本机", "断开键鼠", mcp=False)
    tap(current, "关闭相机")
    current = verify(host, "仅本机取景", "断开键鼠", camera=False, mcp=False)
    tap(current, "开启 MCP")
    current = verify(host, "拍照", "关闭 MCP", "断开键鼠")
    tap(current, "断开键鼠")
    current = verify(host, "拍照", "关闭 MCP", "重连", "换电脑")
    tap(current, "重连")
    time.sleep(3)
    current = verify(host, "拍照", "关闭 MCP", "断开键鼠")
    current = open_help(current)
    tap(current, "镜头与对讲")
    current = ui()
    assert "切换镜头" in current and "收听与对讲" in current
    tap(current, "拍照与键鼠")
    current = ui()
    assert "拍照和保存" in current
    tap(current, "停止与排查")
    current = ui()
    assert "关闭 MCP" in current and "断开键鼠" in current
    tap(current, "完成")
    current = verify(host, "拍照", "关闭 MCP", "断开键鼠")
    check_prompt(current, host)
    current = ui()
    tap(current, "拍照")
    current = verify(host, "保存到相册", "已暂停")
    tap(current, "关闭 MCP")
    current = verify(host, "保存到相册", "返回取景", "断开键鼠", camera=False, mcp=False)
    tap(current, "返回取景")
    current = verify(host, "仅本机取景", "开启 MCP", camera=False, mcp=False)
    tap(current, "开启 MCP")
    verify(host, "拍照", "关闭 MCP", "断开键鼠")
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(1)
    verify(host, camera=False, mcp=False)
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    time.sleep(4)
    verify(host, "拍照", "关闭 MCP", "断开键鼠")


if __name__ == "__main__":
    main()
