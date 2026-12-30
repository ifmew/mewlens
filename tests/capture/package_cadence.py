"""Build an offline, allow-listed cadence evidence bundle; includes no emulator or client credentials."""
import hashlib
import json
import zipfile
from cadence import APK,ROOT,OUT,LOG,DESK

report=json.loads((OUT/'report.json').read_text(encoding='utf-8'))
assert __debug__ and report['apk']==hashlib.sha256(APK.read_bytes()).hexdigest()
assert APK.with_suffix('.apk.sha256').read_text(encoding='utf-8').strip()==report['apk']+'  '+APK.name
files=[APK,APK.with_suffix('.apk.sha256'),ROOT/'docs/capture.md',ROOT/'docs/capture-cadence.md',
       ROOT/'dist/capture-0.15.0/first-screen.png']
files.extend(OUT/name for name in ('index.html','report.json','sample.png','batches.csv','android.csv',
    'exposures.csv','timing.csv','stream.csv','projections.csv','holdout.csv','camera.csv'))
files.extend(LOG/name for name in ('cadence-density.log','wire-0152.log','fault-0152.log'))
for trial in ('1','2','3'):
    files.extend(DESK/trial/name for name in ('stream.csv','exposures.csv','timing.csv'))
files.extend(ROOT/'tests/capture'/name for name in ('cadence.py','cadence.html','density.py','StreamTrial.java'))
assert len(set(files))==len(files)
archive=ROOT/'dist/小爪机-0.15.2-模拟验收包.zip'
with zipfile.ZipFile(archive,'w',compression=zipfile.ZIP_DEFLATED) as z:
    z.writestr('先读我.txt',(
        "小爪机 0.15.2 · 1080p 模拟结果\r\n\r\n"
        "解压后打开 dist/capture-0.15.2/index.html 试算帧率、额外等待和预载。完整报告见 docs/capture-cadence.md。\r\n"
        "计算页无需安装 APK。手机采集路线和展示端推演已分列。没有测真实 K40 或实际笔记本。\r\n"
        "原始计时见 build 目录，模型源码见 tests/capture。复现实验需要完整项目。\r\n"
        "docs/capture.md 的历史对照链接对应完整项目内的旧版报告。\r\n"
    ).encode('utf-8-sig'))
    for path in files:
        z.write(path,path.relative_to(ROOT).as_posix())
with zipfile.ZipFile(archive) as z:
    assert z.testzip() is None and len(z.namelist())==len(files)+1
    for path in files:
        assert z.read(path.relative_to(ROOT).as_posix())==path.read_bytes()
digest=hashlib.sha256(archive.read_bytes()).hexdigest()
archive.with_suffix('.zip.sha256').write_text(f'{digest}  {archive.name}\n',encoding='utf-8')
print(f'{len(files)+1} files verified, {archive.stat().st_size:,} bytes. SHA256 {digest}')
