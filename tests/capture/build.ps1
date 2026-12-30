# Test-only instrumentation. No fixture classes or assets are included in the distributed APK.
param([string]$Build)
$ErrorActionPreference='Stop'
Set-Location (Join-Path $PSScriptRoot '..\..')
if (!$Build) {
    $Build=(Get-ChildItem build -Directory -Filter 'run-*' | Where-Object {Test-Path "$($_.FullName)\release.apk"} | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
}
if (!$Build) { throw 'Build the release first' }
$bt="$pwd\.local\sdk\build-tools\35.0.0"
$platform="$pwd\.local\sdk\platforms\android-35\android.jar"
$d="$pwd\build\capture-avd"
New-Item -Path $d -ItemType Directory -Force | Out-Null
function Invoke-CaptureTool([string]$exe) {
    & $exe @args
    if($LASTEXITCODE){throw 'Capture instrumentation build failed'}
}
Invoke-CaptureTool "$bt\aapt2.exe" link -I $platform --manifest tests\capture\AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 35 -o "$d\raw.apk"
Invoke-CaptureTool javac -encoding UTF-8 -source 8 -target 8 '-Xlint:-options' -bootclasspath "$platform;$bt\core-lambda-stubs.jar" -classpath "$Build\classes.jar" -d $d tests\capture\CaptureInstrument.java tests\capture\DensityInstrument.java
Invoke-CaptureTool jar cf "$d\test.jar" -C $d cn
Invoke-CaptureTool java -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 29 --lib $platform --classpath "$Build\classes.jar" --output $d "$d\test.jar"
Invoke-CaptureTool jar uf "$d\raw.apk" -C $d classes.dex
Invoke-CaptureTool "$bt\zipalign.exe" -f -p 4 "$d\raw.apk" "$d\aligned.apk"
Invoke-CaptureTool java -jar "$bt\lib\apksigner.jar" sign --ks .local\sign\test.p12 --ks-key-alias lens --ks-pass 'file:.local\sign\test.pass' --v4-signing-enabled false --out "$d\capture-test.apk" "$d\aligned.apk"
