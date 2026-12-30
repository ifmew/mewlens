"""Archive only the release, generated simulations and their local documentation."""
from pathlib import Path
import hashlib
import json
import re
import zipfile
from density import APK, LOG, OUT, ROOT

report=json.loads((OUT/"report.json").read_text(encoding="utf-8"))
assert __debug__ and hashlib.sha256(APK.read_bytes()).hexdigest()==report["apk_sha256"]
assert APK.with_suffix(".apk.sha256").read_text(encoding="utf-8").strip()==report["apk_sha256"]+"  "+APK.name
files=[APK,APK.with_suffix(".apk.sha256"),ROOT/"docs/capture-density.md",ROOT/"docs/capture.md",
       ROOT/"docs/capture-results.md",ROOT/"dist/capture-0.15.0/first-screen.png"]
for key in ("legacy","all","delay","long","large"):
    log=LOG/(key+"-density.log")
    assert "CAPTURE PASS" in log.read_text(encoding="utf-8-sig")
    files.append(log)
for name,flag in (("wire","WIRE PASS"),("fault","FAULTS PASS")):
    log=LOG/(name+"-0151.log")
    assert flag in log.read_text(encoding="utf-8-sig")
    files.append(log)
files.extend(OUT/name for name in ("index.html","report.json","android.csv","batches.csv","quality.csv",
    "holdout.csv","budget.csv","readback.csv","ocr.csv","GridSample.java","stress.txt"))
for item in report["readback"]:
    assert re.fullmatch(r"(stress-)?(30|36|48)-(std|large)-(Consolas|CourierNew)-(dark|light)",item["id"])
    files.append(OUT/("decoded-"+item["id"]+".txt"))
for item in report["ocr"]:
    assert re.fullmatch(r"ocr-(30|36|40|48)-(std|large|tight)-[012]",item["sample"])
    for prefix in ("ocr-","strip-"):
        files.append(OUT/(prefix+item["sample"][4:]+".png"))
assert len(files)==len(set(files))
archive=ROOT/"dist/小爪机-0.15.1-模拟验收包.zip"
with zipfile.ZipFile(archive,"w",compression=zipfile.ZIP_DEFLATED) as pack:
    pack.writestr("先读我.txt",(
        "小爪机 0.15.1 · 换文件和显示密度模拟验收\r\n\r\n"
        "解压后离线打开 dist/capture-0.15.1/index.html，可调整每次额外等待并检查字形。\r\n"
        "报告在 docs/capture-density.md。原始计时和质量明细与计算页同目录。\r\n"
        "所有样本均为模拟。使用计算页无需安装 APK。未验证实体相机与编辑器。\r\n"
        "旧版对照的完整长图和记录见项目内的 0.15.0 模拟验收包。\r\n"
    ).encode("utf-8-sig"))
    for path in files:
        pack.write(path,path.relative_to(ROOT).as_posix())
with zipfile.ZipFile(archive) as pack:
    assert pack.testzip() is None and len(pack.namelist())==len(files)+1
    for path in files:
        assert pack.read(path.relative_to(ROOT).as_posix())==path.read_bytes()
digest=hashlib.sha256(archive.read_bytes()).hexdigest()
archive.with_suffix(".zip.sha256").write_text(f"{digest}  {archive.name}\n",encoding="utf-8")
print(f"{len(files)+1} files verified, {archive.stat().st_size:,} bytes, SHA256 {digest}")
