"""Package verified local artifacts, with an explicit file list and no device/test credentials."""
from pathlib import Path
import hashlib
import json
import zipfile

root = Path(__file__).resolve().parents[2]
dist = root / "dist"
sample = dist / "capture-0.15.0"
apk = dist / "小爪机-0.15.0.apk"
report = json.loads((sample / "report.json").read_text(encoding="utf-8"))
assert __debug__ and hashlib.sha256(apk.read_bytes()).hexdigest() == report["apk_sha256"]
assert (dist / (apk.name + ".sha256")).read_text(encoding="utf-8").strip() == report["apk_sha256"] + "  " + apk.name
logs = root / "build/capture-avd"
assert "WIRE PASS" in (logs / "wire.log").read_text(encoding="utf-8-sig")
assert "CAPTURE PASS" in (logs / "replay.log").read_text(encoding="utf-8-sig")
sources = [
    apk, dist / (apk.name + ".sha256"), root / "docs/capture.md", root / "docs/capture-results.md",
    logs / "wire.log", logs / "replay.log"
]
sources += [sample / name for name in (
    "android.csv", "camera.csv", "CaptureExample.java", "compression.csv", "desktop.csv",
    "first-screen.png", "index.html", "lines.csv", "long.png", "report.json", "speeds.csv", "tiles.csv"
)]
for tile in report["desktop_sample"]["tiles"]:
    path = sample / ("lines-" + str(int(tile["first"])) + ".png")
    assert hashlib.sha256(path.read_bytes()).hexdigest() == tile["sha256"]
    sources.append(path)
archive = dist / "小爪机-0.15.0-模拟验收包.zip"
with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as package:
    package.writestr("先读我.txt", (
        "小爪机 0.15.0 单文件采集 · 模拟验收\r\n\r\n"
        "解压后打开 dist/capture-0.15.0/index.html，可离线按行核对样本。\r\n"
        "原始计时在同目录 android.csv。完整报告在 docs/capture-results.md。\r\n"
        "手机局域网 MCP 调用方法和限制见 docs/capture.md。模拟成绩只适用于测试条件。\r\n"
        "此包不含 Windows 连接器。查看示例无需安装 APK。\r\n"
    ).encode("utf-8-sig"))
    for path in sources:
        package.write(path, path.relative_to(root).as_posix())
with zipfile.ZipFile(archive) as package:
    assert package.testzip() is None and len(package.namelist()) == len(sources)+1
    for path in sources:
        assert package.read(path.relative_to(root).as_posix()) == path.read_bytes()
digest = hashlib.sha256(archive.read_bytes()).hexdigest()
archive.with_suffix(".zip.sha256").write_text(f"{digest}  {archive.name}\n", encoding="utf-8")
print(f"{archive.name} verified {len(sources)+1} files, {archive.stat().st_size:,} bytes, SHA256 {digest}")
