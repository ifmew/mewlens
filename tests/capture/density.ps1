# Desktop only. Requires JDK 21, Consolas, Courier New and Microsoft YaHei.
param([switch]$ImagesOnly)
$ErrorActionPreference='Stop'
Set-Location (Join-Path $PSScriptRoot '..\..')
$src='app\src\main\java\cn\fieldlens\mobile'
$classes='build\density-classes'
$out='build\density'
New-Item -ItemType Directory -Force $out,$classes | Out-Null
javac '-Xlint:all,-options' --release 8 -encoding UTF-8 -d $classes "$src\FinderRate.java" "$src\CaptureRun.java" "$src\CaptureBook.java" "$src\CodeRows.java" tests\CaptureReplay.java tests\capture\DensityReplay.java tests\capture\CodeReadback.java
if($LASTEXITCODE){throw 'Compile failed'}
function Invoke-DensityReplay([string]$entry) {
    java -ea -Xmx1536m '-Djava.awt.headless=true' -cp $classes "cn.fieldlens.mobile.$entry" $out @args
    if($LASTEXITCODE){throw "$entry failed"}
}
Invoke-DensityReplay DensityReplay
Invoke-DensityReplay DensityReplay holdout
if (!$ImagesOnly) {
    Invoke-DensityReplay CodeReadback
    javac '-Xlint:-options' --release 8 -encoding UTF-8 -d $classes "$out\GridSample.java"
    if($LASTEXITCODE){throw 'Invalid reference program'}
}
