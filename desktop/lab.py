"""Field Lens desktop client. Single Wi-Fi or USB phone. No connection to the laptop."""
import argparse
from contextlib import contextmanager
from datetime import datetime
from io import BytesIO
from pathlib import Path
import hashlib
import ipaddress
import os
import re
import shutil
import socket
import ssl
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
ENDPOINT = "localabstract:cn.fieldlens.mobile.lab2"
LAN_PORT = 47261
IDENTITY = ROOT / ".local" / "lan"
HOME_NETWORKS = tuple(map(ipaddress.ip_network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))
ERRORS = {
    "PIN": "连接码不符，请在手机上重新开启实验",
    "BOARD": "手机未认出完整测试页。检查焦点、鼠标位置、四角、反光和清晰度",
    "TOPLEFT": "未识别左上粉色方块，请留出边距并避开反光",
    "TOPRIGHT": "未识别右上粉色方块，请留出边距并避开反光",
    "BOTTOMLEFT": "未识别左下粉色方块，请留出边距并避开反光",
    "BOTTOMRIGHT": "未识别右下粉色方块，请留出边距并避开反光",
    "ALIGN": "请正对屏幕，让测试页占画面宽度约八成",
    "STRIPE": "顶部色条不清楚，检查测试页焦点、鼠标位置和屏幕反光",
    "BUTTON": "确认按钮不清楚，请将鼠标停在按钮上，避免遮挡两侧",
    "BORDER": "未识别选项高亮边框，请检查反光和焦点",
    "DIGITS": "数字不清楚，请对焦并调整屏幕亮度",
    "TLS": "未通过手机端的证书校验，请使用配套的客户端和 APK",
    "STALE": "题目或照片已变化，已停止",
    "SELECT": "没有看到预期选项高亮，未点击。检查笔记本的蓝牙键盘和页面焦点",
    "SUBMIT": "没有看到点击后的新画面。检查蓝牙鼠标和指针位置",
    "RESTART": "请在笔记本刷新测试页后重新开始",
    "LIMIT": "本次重拍次数已用完",
    "LINK": "通信中断或等待超时",
    "WIFI": "手机的 Wi-Fi 连接已改变，请重新开始",
    "PEER": "请将两台设备连到同一家庭子网",
}


class LabError(Exception):
    pass


def locate_adb():
    name = "adb.exe" if os.name == "nt" else "adb"
    for base in (ROOT.parent / "android-emulator" / "sdk", ROOT / ".local" / "sdk",
                 os.getenv("ANDROID_HOME"), os.getenv("ANDROID_SDK_ROOT")):
        if base and (Path(base) / "platform-tools" / name).is_file():
            return str(Path(base) / "platform-tools" / name)
    path = shutil.which(name)
    if not path:
        raise LabError("找不到 adb，请将 Android platform-tools 加入 PATH")
    return path


@contextmanager
def forward(adb, server_port, device):
    command = [adb, "-P", str(server_port), *device]

    def run(*args):
        result = subprocess.run([*command, *args], capture_output=True, timeout=15,
                                text=True, encoding="utf-8", errors="replace")
        if result.returncode:
            raise LabError("ADB 连接失败，请检查 USB 数据线、调试授权和设备数量\n" + result.stderr.strip())
        return result.stdout.strip()

    if run("get-state") != "device":
        raise LabError("请解锁手机并确认台式机的 USB 调试授权")
    port = run("forward", "tcp:0", ENDPOINT)
    if not port.isdecimal() or not 1 <= int(port) <= 65535:
        raise LabError("ADB 没有返回有效的本地端口")
    try:
        with socket.create_connection(("127.0.0.1", int(port)), timeout=5) as sock:
            sock.settimeout(40)
            yield sock
    finally:
        try:
            run("forward", "--remove", "tcp:" + port)
        except (LabError, OSError, subprocess.SubprocessError) as exc:
            print("未能确认本次端口转发已清理。", exc, file=sys.stderr)


def match_photo(jpeg):
    """Compare the actual four printed glyphs. Refuse an ambiguous image."""
    from PIL import Image, ImageChops, ImageOps, ImageStat
    with Image.open(BytesIO(jpeg)) as image:
        if image.size != (1920, 1080) or image.format != "JPEG":
            raise LabError("照片规格不符")
        frame = image.convert("L")

    def glyphs(cx, cy):
        result = []
        for offset in (-147, -49, 49, 147):
            x = cx + offset
            tile = frame.crop((x - 48, cy - 73, x + 48, cy + 73))
            tile = ImageOps.autocontrast(tile, cutoff=3)
            mask = tile.point(lambda v: 255 if v > 120 else 0)
            bounds = mask.getbbox()
            if bounds is None or bounds[3] - bounds[1] < 52:
                raise LabError("未能分辨数字，请重试取景")
            result.append(mask.crop(bounds).resize((36, 54), Image.Resampling.BOX))
        return result

    target = glyphs(960, 345)
    scores = []
    for index, x in enumerate((416, 960, 1504), 1):
        option = glyphs(x, 655)
        delta = [ImageStat.Stat(ImageChops.difference(a, b)).mean[0] / 255
                 for a, b in zip(target, option)]
        scores.append((sum(delta) / 4, index))
    print("照片差异 " + "  ".join(f"{i}={d:.3f}" for d, i in scores), flush=True)
    (best, pick), (second, _), _ = sorted(scores)
    if best > 0.13 or second - best < 0.023:
        raise LabError("照片匹配没有足够把握，已停止，未提交本题")
    return str(pick)


def ask_agent(path, jpeg):
    return input("看图后选 1 左 / 2 中 / 3 右，r 重拍，q 停止 > ").strip().lower()


def local_entry(prompt, secret=False):
    """Keep the phone owner's pairing input out of chat and command-line arguments."""
    import tkinter as tk
    from tkinter.simpledialog import askstring
    root = tk.Tk()
    root.withdraw()
    root.attributes("-topmost", True)
    try:
        result = askstring("取景台 · 三设备实验", prompt, parent=root, show="*" if secret else "")
        if result is None:
            raise LabError("已取消连接")
        return result.strip()
    finally:
        root.destroy()


def phone_address(text):
    try:
        address = ipaddress.IPv4Address(text.strip())
    except ipaddress.AddressValueError as exc:
        raise LabError("请输入取景台显示的局域网 IPv4 地址，无需端口") from exc
    if not any(address in net for net in HOME_NETWORKS):
        raise LabError("只接受家庭局域网的 IPv4 地址")
    return str(address)


def wrap_phone(raw):
    # Each experiment has a new self-signed identity. Authenticate the retained TLS socket
    # out of band on the two displays before sending any PIN, control data or photos.
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    secure = ctx.wrap_socket(raw)
    secure.settimeout(40)
    return secure


def check_string(secure):
    digest = hashlib.sha256(secure.getpeercert(binary_form=True)).hexdigest()[:16].upper()
    return " ".join(digest[n:n+4] for n in range(0, 16, 4))


def run_wifi(secure, output, decide, window):
    token = check_string(secure)
    prompt = (f"台式机校验串   {token}\n\n"
              "请先核对 K40 上的校验串。\n一致才输入手机上的 6 位连接码，不一致请取消。")
    if window:
        pin = local_entry(prompt, secret=True)
    else:
        from getpass import getpass
        pin = getpass(prompt + " > ").strip()
    return run_lab(secure, pin, output, decide)


def via_wifi(text, output, decide, window):
    if not text:
        prompt = "K40 打开「实验 → 局域网连接」\n请输入手机显示的地址，例如 192.168.1.20"
        text = local_entry(prompt) if window else input(prompt + " > ")
    host = phone_address(text)
    try:
        raw = socket.create_connection((host, LAN_PORT), timeout=8)
    except OSError as exc:
        raise LabError("无法连接 K40，请核对地址、实验倒计时和两端是否在同一局域网") from exc
    with raw, wrap_phone(raw) as secure:
        return run_wifi(secure, output, decide, window)


def open_direct(host, wait):
    deadline = time.monotonic() + wait
    while True:
        try:
            return socket.create_connection((host, LAN_PORT), timeout=8)
        except ConnectionRefusedError as exc:
            left = deadline - time.monotonic()
            if left <= 0:
                raise LabError("手机没有开启实验。请点「开始实验」，旧版点「实验 → 局域网连接」") from exc
            time.sleep(min(2, left))
        except OSError as exc:
            raise LabError(f"无法连接 {host}，请确认家庭网络及手机地址。{exc}") from exc


def via_direct(text, output, decide, wait=0, identity=IDENTITY, *, align=False):
    """Only this desktop's client certificate is accepted by the matching APK."""
    address = identity / "phone-ip.txt"
    if not text:
        text = (address.read_text(encoding="ascii") if address.exists()
                else local_entry("请输入取景台显示的手机局域网地址。首次请在可信的家庭网络连接。"))
    host = phone_address(text)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.check_hostname = False  # the stable phone identity is its certificate, not a DHCP name
    try:
        ctx.load_cert_chain(identity / "public" / "desktop.cer", identity / "desktop.key")
    except OSError as exc:
        raise LabError("缺少配套台式机证书或私钥，已停止。请检查 .local/lan") from exc
    record = identity / "phone.der"
    expected = record.read_bytes() if record.exists() else None
    if expected is None:
        # First use on the owner's chosen LAN. Commit only after mutual TLS and READY.
        ctx.verify_mode = ssl.CERT_NONE
    else:
        ctx.load_verify_locations(cadata=expected)
    print(f"等待取景台 {host}，请在手机开启实验", flush=True)
    with open_direct(host, wait) as raw:
        try:
            secure = ctx.wrap_socket(raw)
        except ssl.SSLCertVerificationError as exc:
            raise LabError("手机证书变化或失效，已停止，请核对手机身份") from exc
        except ssl.SSLError as exc:
            raise LabError("证书验证失败，请使用配套的 APK 和台式机客户端") from exc
        with secure:
            actual = secure.getpeercert(binary_form=True)
            if not actual or (expected is not None and expected != actual):
                raise LabError("手机证书不匹配，已停止")
            secure.settimeout(40)

            def remember():
                if expected is None:
                    with record.open("xb") as new:
                        new.write(actual)
                address.write_text(host, encoding="ascii")
                print("已接入取景台，等待第一张照片", flush=True)

            return run_lab(secure, None, output, decide, verified_lan=remember, align=align)


def run_lab(sock, pin, output, decide, *, verified_lan=None, align=False):
    """decide(path, bytes) is called on the desktop only, once per open question."""
    def send(message):
        sock.sendall((message + "\n").encode("ascii"))

    def read():
        raw = stream.readline(81)
        if not raw or not raw.endswith(b"\n") or len(raw) > 80:
            raise LabError("手机连接已关闭，请确认「实验」仍在前台并重新开始")
        line = raw[:-1].decode("ascii")
        if line.startswith("ERROR "):
            code = line[6:]
            raise LabError(ERRORS.get(code, "手机停止实验") + " (" + code + ")")
        return line

    if align and verified_lan is None:
        raise LabError("自动校准仅支持已验证的局域网实验")
    if verified_lan is None and not re.fullmatch(r"[0-9]{6}", pin or ""):
        raise LabError("连接码应为手机显示的 6 位数字")
    output.mkdir(parents=True, exist_ok=False)
    print(f"本轮照片保存在 {output}", flush=True)
    serial = 0
    expected_round = 1
    expected = {"OPEN"}
    checks = 0
    adjustments = 0
    with sock.makefile("rb") as stream:
        if verified_lan is not None:
            send("LENS3 ALIGN" if align else "LENS3")
        else:
            send("LENS2 " + pin)
        if read() != "READY":
            raise LabError("手机协议版本不匹配")
        if verified_lan is not None:
            verified_lan()
        send("LOOK")
        while True:
            msg = read()
            calibration = re.fullmatch(r"ALIGN ([A-Z]{2,12}) ([0-9]|1[0-5])", msg)
            if calibration and align and not serial and adjustments < 29:
                code, mask = calibration.groups()
                missing = [p for i, p in enumerate(("左上", "右上", "左下", "右下")) if int(mask) & 1 << i]
                detail = ("未识别角标 " + "、".join(missing) if missing else ERRORS.get(code, "取景未通过"))
                adjustments += 1
                print(f"校准 {adjustments}/30  {detail}，3 秒后重拍", flush=True)
                time.sleep(3)
                send("LOOK")
                continue
            if re.fullmatch(r"CHECK [0-9a-f]{1,8}", msg) and expected == {"SELECTED"} and checks < 2:
                checks += 1
                send("ACK " + msg[6:])
                continue
            m = re.fullmatch(r"PHOTO ([1-9][0-9]?) ([123]) (OPEN|SELECTED|PASS|WRONG) ([0-9]{3,7})", msg)
            if not m:
                raise LabError("收到无法识别的取景台响应")
            n, rnd, phase, size = m.groups()
            serial += 1
            if (serial != int(n) or serial > 10 or phase not in expected or int(size) > 4_194_304
                    or int(rnd) != expected_round + (phase == "OPEN" and "WRONG" in expected)
                    or (phase == "SELECTED" and checks != 2)):
                raise LabError("照片序号、状态或长度异常")
            jpeg = stream.read(int(size))
            if len(jpeg) != int(size) or not jpeg.startswith(b"\xff\xd8") or not jpeg.endswith(b"\xff\xd9"):
                raise LabError("照片不完整，实验中止")
            path = output / f"{serial:02d}-round{rnd}-{phase.lower()}.jpg"
            path.write_bytes(jpeg)
            print(f"第 {rnd} 轮  {phase}  {path.name}  {size} B", flush=True)
            if phase in ("PASS", "WRONG"):
                if read() != "END " + phase:
                    raise LabError("未收到结束确认，请检查最后一张照片")
                return phase
            if phase == "SELECTED":
                expected = {"WRONG", "OPEN" if rnd != "3" else "PASS"}
                continue
            expected_round = int(rnd)
            try:
                answer = decide(path, jpeg)
            except (Exception, KeyboardInterrupt):
                send("QUIT")
                raise
            if answer == "q":
                send("QUIT")
                if read() != "END STOP":
                    raise LabError("手机尚未确认停止")
                return "STOP"
            if answer == "r":
                expected = {"OPEN"}
                send("LOOK")
            elif answer in ("1", "2", "3"):
                print(f"选择 {answer}，等待回拍", flush=True)
                expected = {"SELECTED"}
                checks = 0
                send(f"PICK {serial} {answer}")
            else:
                send("QUIT")
                raise LabError("仅支持选择本题的 1、2、3，或输入 r、q")


def main():
    parser = argparse.ArgumentParser(description="取景台三设备实验，支持局域网直连和 USB")
    parser.add_argument("--lan", nargs="?", const="", metavar="IP", help="使用局域网直连，不需要 ADB")
    parser.add_argument("--adb", help="adb 程序路径")
    parser.add_argument("--port", type=int, default=15045, help="本机 adb 服务端口")
    parser.add_argument("--auto", action="store_true", help="用本地图像匹配连续完成三轮，依赖 Pillow")
    parser.add_argument("--window-pin", action="store_true", help="USB 或 0.4.0 及更早的局域网版，弹窗输入连接码")
    parser.add_argument("--legacy-pin", action="store_true", help="使用旧版局域网终端连接码")
    parser.add_argument("--align", action="store_true", help="0.4.2 起，首题取景失败时自动校准，最多 30 张")
    parser.add_argument("--wait", type=int, default=0, metavar="秒", help="只在免输码版端口尚未开启时等待，最多 180 秒")
    opts = parser.parse_args()
    if not 0 <= opts.wait <= 180:
        parser.error("--wait 须在 0 至 180 之间")
    if (opts.wait or opts.align) and (opts.lan is None or opts.window_pin or opts.legacy_pin):
        parser.error("--wait 和 --align 仅用于免输码版 --lan")
    if opts.auto:
        try:
            import PIL.Image
        except ImportError as exc:
            raise LabError("自动匹配需要 Pillow，交互模式可以直接运行") from exc
    out = ROOT / ".local" / "runs" / datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    decide = (lambda path, data: match_photo(data)) if opts.auto else ask_agent
    if opts.lan is not None:
        if opts.window_pin or opts.legacy_pin:
            status = via_wifi(opts.lan, out, decide, opts.window_pin)
        else:
            status = via_direct(opts.lan, out, decide, opts.wait, align=opts.align)
    else:
        adb = opts.adb or locate_adb()
        pin = (local_entry("在 K40 的「实验 → USB 调试」中查看并输入 6 位连接码", secret=True)
               if opts.window_pin else input("输入手机「实验」中的 6 位连接码 > ").strip())
        if not re.fullmatch("[0-9]{6}", pin):
            raise LabError("连接码应为手机显示的 6 位数字")
        with forward(adb, opts.port, ["-d"]) as sock:
            status = run_lab(sock, pin, out, decide)
    print({"PASS": "三轮全部通过", "WRONG": "答案不符，已停止", "STOP": "实验已停止"}[status])
    return 0 if status == "PASS" else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (LabError, OSError, subprocess.SubprocessError, ValueError, KeyboardInterrupt, EOFError) as error:
        print("实验中止。", error, file=sys.stderr)
        sys.exit(2)
