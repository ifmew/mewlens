# Desktop-only deterministic replay and report. Never connects to a device.
# The Android input comes from the isolated DensityInstrument -e mode cadence run.
$ErrorActionPreference='Stop'
Set-Location (Join-Path $PSScriptRoot '..\..')
$src='app\src\main\java\cn\fieldlens\mobile'
$classes='build\cadence-classes'
$log='build\capture-avd\cadence-density.log'
if (!(Select-String -Path $log -Pattern 'CAPTURE PASS' -Quiet)) {throw 'Missing Android cadence baseline'}
New-Item -ItemType Directory -Force $classes | Out-Null
javac '-Xlint:all,-options' --release 8 -encoding UTF-8 -d $classes "$src\FinderRate.java" "$src\CaptureRun.java" "$src\CaptureBook.java" "$src\CodeRows.java" tests\CaptureReplay.java tests\capture\DensityReplay.java tests\capture\CodeReadback.java tests\capture\StreamTrial.java
if($LASTEXITCODE){throw 'Compile failed'}
function Invoke-CadenceTrial([string]$entry) {
    java -Xmx2400m '-Djava.awt.headless=true' -ea -cp $classes "cn.fieldlens.mobile.$entry" @args
    if($LASTEXITCODE){throw "$entry failed"}
}
Invoke-CadenceTrial CaptureReplay build\cadence-camera camera
Invoke-CadenceTrial DensityReplay build\cadence-holdout holdout
Invoke-CadenceTrial StreamTrial build\cadence-final\1 $log
foreach($i in 2,3){Invoke-CadenceTrial StreamTrial "build\cadence-final\$i" $log repeat}
python -B tests\capture\cadence.py
if($LASTEXITCODE){throw 'Report failed'}
