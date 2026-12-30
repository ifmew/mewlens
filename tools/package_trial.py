"""Combine already-built releases. No access to the signing or pairing store."""
import argparse
import hashlib
from pathlib import Path
import re
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def digest(data):
    return hashlib.sha256(data).hexdigest()


def checked(artifact):
    checksum = artifact.with_name(artifact.name + ".sha256")
    data = artifact.read_bytes()
    expected = digest(data) + "  " + artifact.name
    if expected != checksum.read_text("utf-8").strip():
        raise ValueError(f"Check the SHA-256 file for {artifact.name}")
    return {artifact.name: data, checksum.name: (expected + "\n").encode()}


def package(connector):
    source = (ROOT / "app/build.gradle").read_text("utf-8")
    version = re.search(r"versionName '([0-9.]+)'", source)[1]
    dist = ROOT / "dist"
    name = f"小爪机-{version}"
    files = checked(dist / (name + ".apk"))
    files.update(checked(connector))
    guide = ROOT / "docs/小爪机试用说明.txt"
    files[guide.name] = guide.read_bytes()
    archive = dist / (name + "-试用包.zip")
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as bundle:
        for entry, content in files.items():
            bundle.writestr(entry, content)
    with zipfile.ZipFile(archive) as bundle:
        if set(bundle.namelist()) != set(files) or any(
                bundle.read(entry) != content for entry, content in files.items()):
            raise ValueError("Trial package verification failed")
    sha = digest(archive.read_bytes())
    archive.with_suffix(".zip.sha256").write_text(
        f"{sha}  {archive.name}\n", encoding="utf-8")
    print(f"{archive.name} · {len(files)} files · SHA256 {sha}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--connector", type=Path, required=True)
    args = parser.parse_args()
    if args.connector.name != "xiaozhuaji-mcp.exe":
        parser.error("Expected an already-built xiaozhuaji-mcp.exe")
    package(args.connector)
