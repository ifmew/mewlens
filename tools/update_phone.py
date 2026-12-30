"""Install queued FieldLens builds on this workstation's paired Android phone."""
import hashlib
import json
import msvcrt
import re
import shutil
import subprocess
import sys
import tempfile
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
QUEUE = ROOT / ".local/phone-update"
ANDROID = ROOT.parent / "android-emulator"
ADB = ANDROID / "sdk/platform-tools/adb.exe"
BUILD_TOOLS = ROOT / ".local/sdk/build-tools/35.0.0"
PACKAGE = "cn.fieldlens.mobile"


def run(*args, timeout=15):
    result = subprocess.run(args, capture_output=True, timeout=timeout, encoding="utf-8",
                            errors="replace", creationflags=subprocess.CREATE_NO_WINDOW)
    if result.returncode:
        raise RuntimeError((result.stderr or result.stdout).strip()[:400])
    return result.stdout.strip()


def adb(*args, timeout=15):
    return run(ADB, "-P", "15045", *args, timeout=timeout)


def find_phone(device):
    def connected():
        for line in adb("devices", "-l").splitlines():
            match = re.fullmatch(r"(\S+)\s+device\s+.*transport_id:(\d+)", line)
            if not match:
                continue
            name, transport = match.groups()
            if not (name in (device["serial"], device["address"]) or
                    name.startswith(device["guid"] + ".") or name in discovered):
                continue
            if adb("-t", transport, "shell", "getprop", "ro.serialno") == device["serial"]:
                return transport
        return None

    discovered = []
    transport = connected()
    if transport:
        return transport
    for line in adb("mdns", "services").splitlines():
        fields = line.split()
        if len(fields) == 3 and fields[:2] == [device["guid"], "_adb-tls-connect._tcp"]:
            discovered.append(fields[2])
    for address in dict.fromkeys([*discovered, device["address"]]):
        adb("connect", address)
        transport = connected()
        if transport:
            return transport
    raise RuntimeError("K40 离线或无线调试未连接，等待重试")


def verify(apk, code, digest, signer):
    if hashlib.sha256(apk.read_bytes()).hexdigest() != digest:
        raise ValueError("APK 校验不符")
    java = next((ANDROID / "java").glob("jdk-*/bin/java.exe"))
    certs = run(java, "-jar", BUILD_TOOLS / "lib/apksigner.jar", "verify", "--print-certs", apk)
    if re.findall(r"certificate SHA-256 digest: ([a-f0-9]+)", certs) != [signer]:
        raise ValueError("APK 签名与绑定的小爪机不符")
    manifest = run(BUILD_TOOLS / "aapt2.exe", "dump", "badging", apk)
    if not manifest.startswith(f"package: name='{PACKAGE}' versionCode='{code}' "):
        raise ValueError("APK 包名或版本号不符")


def update(device, queued):
    code, digest, source = max(queued)
    with tempfile.TemporaryDirectory(dir=QUEUE) as staging:
        apk = Path(staging) / "release.apk"
        shutil.copyfile(source, apk)
        verify(apk, code, digest, device["signer"])
        transport = find_phone(device)

        def phone(*args):
            return adb("-t", transport, *args, timeout=90)

        def installed():
            info = phone("shell", "pm", "list", "packages", "--show-versioncode", PACKAGE)
            match = re.search(rf"(?m)^package:{re.escape(PACKAGE)} versionCode:(\d+)$", info)
            if not match:
                raise RuntimeError("目标手机未安装小爪机，停止覆盖更新")
            return int(match[1])

        current = installed()
        if current < code:
            active = f"{PACKAGE}/" in phone("shell", "dumpsys window | grep mCurrentFocus")
            result = phone("install", "-r", apk)
            if "Success" not in result or installed() != code:
                raise RuntimeError("安装未完成 " + result)
            if active:
                phone("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
        if current <= code:
            path = phone("shell", "pm", "path", PACKAGE).removeprefix("package:")
            if not re.fullmatch(r"/data/app/[\w=./~-]+/base\.apk", path):
                raise ValueError("无法识别已安装的小爪机路径")
            if not phone("shell", "sha256sum", path).startswith(digest + " "):
                raise ValueError("同版本内容不同，请递增 versionCode 后重新构建")
        for _, _, file in queued:
            file.unlink(missing_ok=True)
        return f"K40 versionCode {current} -> {max(code, current)}，" + (
            "覆盖更新成功" if current < code else "无需更新")


def main():
    config = QUEUE / "device.json"
    if not config.exists() or not any(QUEUE.glob("*.apk")):
        return 0
    with (QUEUE / "update.lock").open("a+b") as lock:
        try:
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError:
            return 0
        try:
            queued = [(int(m[1]), m[2], path) for path in QUEUE.glob("*.apk")
                      if (m := re.fullmatch(r"(\d+)-([a-f0-9]{64})\.apk", path.name))]
            if not queued:
                return 0
            message = update(json.loads(config.read_text(encoding="utf-8")), queued)
            status = 0
        except (OSError, subprocess.TimeoutExpired, RuntimeError, ValueError, KeyError) as exc:
            message = f"待更新 · {exc}"
            status = 1
        line = f"{datetime.now():%Y-%m-%d %H:%M:%S} {message}"
        (QUEUE / "status.txt").write_text(line + "\n", encoding="utf-8")
        if sys.stdout:
            print(line)
        return status


if __name__ == "__main__":
    sys.exit(main())
