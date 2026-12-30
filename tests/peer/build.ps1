# Test-only receiver. Build after tools/build.ps1, with JAVA_HOME and the local test SDK present.
param([string]$Sdk)
$ErrorActionPreference='Stop'
Set-Location (Join-Path $PSScriptRoot '..\..')
if(!$Sdk){$Sdk=(Resolve-Path '.local\sdk').Path}
$jdk=Join-Path $env:JAVA_HOME 'bin'
$bt=Join-Path $Sdk 'build-tools\35.0.0'
$platform=Join-Path $Sdk 'platforms\android-35\android.jar'
$d=Join-Path (Get-Location) 'build\receiver'
New-Item -Path $d -ItemType Directory -Force|Out-Null
function Invoke-FixtureTool([string]$exe){
    & $exe @args
    if($LASTEXITCODE){throw 'Test receiver build failed'}
}
Invoke-FixtureTool "$bt\aapt2.exe" link -I $platform --manifest tests\peer\AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 35 -o "$d\raw.apk"
Invoke-FixtureTool "$jdk\javac.exe" -source 8 -target 8 '-Xlint:-options' -bootclasspath $platform -d $d tests\peer\Receiver.java
Invoke-FixtureTool "$jdk\java.exe" -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 29 --lib $platform --output $d "$d\cn\fieldlens\fixture\Receiver.class"
Invoke-FixtureTool "$jdk\jar.exe" uf "$d\raw.apk" -C $d classes.dex
Invoke-FixtureTool "$bt\zipalign.exe" -f -p 4 "$d\raw.apk" "$d\aligned.apk"
Invoke-FixtureTool "$jdk\java.exe" -jar "$bt\lib\apksigner.jar" sign --ks .local\sign\test.p12 --ks-key-alias lens --ks-pass 'file:.local\sign\test.pass' --v4-signing-enabled false --out "$d\receiver.apk" "$d\aligned.apk"
