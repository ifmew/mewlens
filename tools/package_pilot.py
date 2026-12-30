"""Package the already signed Android app and the standalone optical controller."""
from hashlib import sha256
import os
from pathlib import Path
import re
from tempfile import NamedTemporaryFile
from zipfile import ZipFile, ZIP_DEFLATED


ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"


def checksum(path):
    return f"{sha256(path.read_bytes()).hexdigest()}  {path.name}\n"


def pack(name, files):
    target = DIST / (name + ".zip")
    with NamedTemporaryFile(dir=DIST, delete=False) as tmp:
        path = Path(tmp.name)
    try:
        with ZipFile(path, "w", ZIP_DEFLATED) as archive:
            for source, destination in files:
                archive.write(source, destination)
        with ZipFile(path, "r") as archive:
            if archive.testzip() or len(archive.namelist()) != len(files):
                raise ValueError("invalid archive")
            for source, destination in files:
                if archive.read(destination) != source.read_bytes():
                    raise ValueError("content mismatch")
        os.replace(path, target)
        target.with_suffix(".zip.sha256").write_text(checksum(target), encoding="utf-8")
        print(target.name, target.stat().st_size, "bytes", len(files), "files")
    finally:
        path.unlink(missing_ok=True)


def main():
    gradle = (ROOT/"app/build.gradle").read_text(encoding="utf-8")
    version = re.search(r"""versionName\s+['"]([0-9.]+)['"]""", gradle)[1]
    base = "小爪机-" + version
    app = DIST / (base + ".apk")
    signature = app.with_suffix(".apk.sha256")
    if signature.read_text(encoding="utf-8-sig").strip().split() != checksum(app).split():
        raise ValueError("APK checksum mismatch")
    pack(base + "-试用包", [(item, item.name) for item in
                           (app, signature, ROOT/"docs/小爪机试用说明.txt")])
    files = [
        "desktop/pilot/" + module for module in (
            "__init__.py", "__main__.py", "bridge.py", "check_camera.py", "detail.py", "eyes.py", "jobs.py", "phone.py",
            "plan.py", "runner.py", "screen.py", "requirements.txt")
    ]
    files += ["docs/pilot.md", "docs/pilot-eyes.md", "docs/pilot-screen.md",
              "examples/pilot-draft.json", "examples/pilot-inventory.json",
              "tests/pilot_browser.cjs", "examples/screen-check.html"]
    files += ["tests/test_pilot_" + name + ".py" for name in
              ("bridge", "browser", "camera", "detail", "eyes", "live", "rows", "runner", "screen")]
    pack(base + "-桌面执行器", [(ROOT / name, name) for name in files])


if __name__ == "__main__":
    main()
