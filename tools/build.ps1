# PowerShell 7. The offline build does not access Gradle, Maven or Google Play.
param([string]$JavaHome, [string]$Sdk, [switch]$TestOnly, [switch]$NoDeploy, [string]$VoicePair, [switch]$Developer, [switch]$Unsigned)
if ($Unsigned -and ($Developer -or $VoicePair -or !$NoDeploy)) {
    throw 'Unsigned builds require -NoDeploy and cannot include device settings'
}
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Set-Location (Split-Path -Parent $PSScriptRoot)
$root=(Get-Location).Path
if (!$JavaHome) {
    if($env:JAVA_HOME) { $JavaHome=$env:JAVA_HOME }
    else { $JavaHome=(Get-ChildItem '..\android-emulator\java' -Directory -Filter 'jdk-*' | Sort-Object Name -Descending | Select-Object -First 1).FullName }
}
if (!$Sdk) {
    if(Test-Path '.local\sdk\platforms\android-35\android.jar') { $Sdk="$root\.local\sdk" }
    else { $Sdk=$env:ANDROID_HOME }
}
$jdk = Join-Path $JavaHome 'bin'
$bt = Join-Path $Sdk 'build-tools\35.0.0'
$platform=Join-Path $Sdk 'platforms\android-35\android.jar'
$package='cn.fieldlens.mobile'
$source='app\src\main'
$java="$source\java\cn\fieldlens\mobile"
$dir=Join-Path "$root\build" ("run-"+[guid]::NewGuid().ToString("N").Substring(0,10))
New-Item -ItemType Directory -Force -Path "$dir\test","$dir\classes","$dir\dex",'dist' | Out-Null
if (!$Unsigned) {New-Item -ItemType Directory -Force -Path '.local\sign' | Out-Null}
function Invoke-BuildStep([string]$executable) {
    & $executable @args
    if($LASTEXITCODE -ne 0){throw "$executable failed with exit code $LASTEXITCODE"}
}
Invoke-BuildStep "$jdk\javac.exe" '-J-Duser.language=en' --release 8 -encoding UTF-8 '-Xlint:all,-options' -d "$dir\test" "$java\InputReports.java" "$java\FrameMath.java" "$java\ScreenDetail.java" "$java\InputGesture.java" "$java\ScreenTracker.java" "$java\ActionLog.java" "$java\FrameWatch.java" "$java\VoiceSession.java" "$java\AudioClip.java" "$java\DirectAccess.java" 'tests\LogicTest.java'
Invoke-BuildStep "$jdk\java.exe" -ea -cp "$dir\test" cn.fieldlens.mobile.LogicTest
Invoke-BuildStep "$jdk\javac.exe" --release 8 -encoding UTF-8 '-Xlint:all,-options' -d "$dir\test" "$java\WorkstationProof.java" 'tests\WorkstationProofTest.java' 'tools\DeveloperHost.java'
Invoke-BuildStep "$jdk\java.exe" -ea -cp "$dir\test" cn.fieldlens.mobile.WorkstationProofTest
Invoke-BuildStep "$jdk\javac.exe" '-J-Duser.language=en' --release 8 -encoding UTF-8 '-Xlint:all,-options' -d "$dir\test" "$java\FinderRate.java" "$java\CodeRows.java" "$java\OpticalRows.java" "$java\CaptureBook.java" "$java\CaptureRun.java" "$java\PageScan.java" "$java\TextPng.java" 'tests\CaptureReplay.java' 'tests\capture\OpticalReplay.java' 'tests\capture\TextPngTest.java' 'tests\capture\PageScanTest.java'
Invoke-BuildStep "$jdk\java.exe" -ea '-Djava.awt.headless=true' -cp "$dir\test" cn.fieldlens.mobile.PageScanTest "$dir\page-scan"
Invoke-BuildStep "$jdk\java.exe" -ea '-Djava.awt.headless=true' -cp "$dir\test" cn.fieldlens.mobile.TextPngTest
Invoke-BuildStep "$jdk\java.exe" -ea '-Djava.awt.headless=true' '-Xmx1536m' -cp "$dir\test" cn.fieldlens.mobile.CaptureReplay "$dir\capture-replay"
Invoke-BuildStep "$jdk\java.exe" -ea '-Djava.awt.headless=true' -cp "$dir\test" cn.fieldlens.mobile.OpticalReplay
if($TestOnly) {return}
if(!(Test-Path -LiteralPath $platform)){throw "Missing Android SDK 35 in $Sdk"}
# Optional one-time seed for a paired installation. User settings always take precedence.
New-Item -ItemType Directory -Path "$dir\assets" | Out-Null
Copy-Item -LiteralPath "$source\assets\THIRD_PARTY.txt" -Destination "$dir\assets"
if($VoicePair){
    $pair=$VoicePair.Split(',')
    if($pair.Length -ne 2 -or $pair[0] -eq $pair[1]){throw 'Expected distinct local phone,computer IPs'}
    foreach($ip in $pair){
        if([net.ipaddress]::Parse($ip).IPAddressToString -ne $ip -or $ip -notmatch '^(10\.|172\.(1[6-9]|2\d|3[01])\.|192\.168\.)'){
            throw 'VoicePair requires two private IPv4 addresses'
        }
    }
    Set-Content -LiteralPath "$dir\assets\voice-pair" -Value $VoicePair -Encoding ascii
}
[xml]$manifest=Get-Content -Raw -Encoding UTF8 -LiteralPath "$source\AndroidManifest.xml"
$manifest.DocumentElement.SetAttribute('package',$package)
$manifest.Save("$dir\AndroidManifest.xml")
$gradle = Get-Content -LiteralPath 'app\build.gradle' -Raw
$version=[regex]::Match($gradle,"versionName '([0-9.]+)'").Groups[1].Value
$destination="$root\dist"
if($Developer){
    $version+='-dev'
    $destination="$root\.local\development"
    New-Item -ItemType Directory -Force -Path $destination | Out-Null
    # This is a dedicated deployment key. Never use the APK signing key for pairing.
    $hostKey="$root\.local\sign\workstation.p12"
    $hostPass="$root\.local\sign\workstation.pass"
    if(!(Test-Path -LiteralPath $hostKey)){
        $random=[byte[]]::new(32)
        [Security.Cryptography.RandomNumberGenerator]::Fill($random)
        [IO.File]::WriteAllText($hostPass,[Convert]::ToBase64String($random),[Text.Encoding]::ASCII)
        Invoke-BuildStep "$jdk\keytool.exe" '-J-Duser.language=en' -genkeypair -keystore $hostKey -storetype PKCS12 '-storepass:file' $hostPass -alias workstation -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=FieldLens Local Development Host'
    }
    Invoke-BuildStep "$jdk\keytool.exe" '-J-Duser.language=en' -exportcert -keystore $hostKey '-storepass:file' $hostPass -alias workstation -file "$dir\assets\workstation.cer"
}
$number=[regex]::Match($gradle,'versionCode\s+([0-9]+)').Groups[1].Value
$target=[regex]::Match($gradle,'targetSdk\s+([0-9]+)').Groups[1].Value
$minimum=[regex]::Match($gradle,'minSdk\s+([0-9]+)').Groups[1].Value
Invoke-BuildStep "$bt\aapt2.exe" compile --dir "$source\res" -o "$dir\res.zip"
Invoke-BuildStep "$bt\aapt2.exe" link -I $platform -A "$dir\assets" --manifest "$dir\AndroidManifest.xml" --java "$dir\generated" --min-sdk-version $minimum --target-sdk-version $target --version-name $version --version-code $number -o "$dir\raw.apk" "$dir\res.zip"
$files=(Get-ChildItem "$source\java","$dir\generated" -Recurse -Filter '*.java').FullName
Invoke-BuildStep "$jdk\javac.exe" '-J-Duser.language=en' -encoding UTF-8 -source 8 -target 8 '-Xlint:all,-options' -bootclasspath "$platform;$bt\core-lambda-stubs.jar" -d "$dir\classes" @files
Invoke-BuildStep "$jdk\jar.exe" cf "$dir\classes.jar" -C "$dir\classes" .
Invoke-BuildStep "$jdk\java.exe" -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --release --min-api $minimum --lib $platform --output "$dir\dex" "$dir\classes.jar"
Invoke-BuildStep "$jdk\jar.exe" uf "$dir\raw.apk" -C "$dir\dex" classes.dex
Invoke-BuildStep 'pwsh' -NoProfile -File "$PSScriptRoot\native.ps1" -OutputDir "$dir\lib"
Invoke-BuildStep "$jdk\jar.exe" uf "$dir\raw.apk" -C "$dir" lib
Invoke-BuildStep "$bt\zipalign.exe" -f -P 16 4 "$dir\raw.apk" "$dir\aligned.apk"
$apk="$dir\aligned.apk"
if (!$Unsigned) {
    # Separate per-workspace test certificate. Neither the key nor the password file is distributed.
    $ks="$root\.local\sign\test.p12"
    $pw="$root\.local\sign\test.pass"
    if(!(Test-Path -LiteralPath $ks)){
        $bytes=[byte[]]::new(32)
        [Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
        [IO.File]::WriteAllText($pw,[Convert]::ToBase64String($bytes),[Text.Encoding]::ASCII)
        Invoke-BuildStep "$jdk\keytool.exe" '-J-Duser.language=en' -genkeypair -keystore $ks -storetype PKCS12 '-storepass:file' $pw -alias lens -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=Field Lens Local Test'
    }
    $apk="$dir\release.apk"
    Invoke-BuildStep "$jdk\java.exe" -jar "$bt\lib\apksigner.jar" sign --ks $ks --ks-key-alias lens --ks-pass "file:$pw" --v4-signing-enabled false --out $apk "$dir\aligned.apk"
}
Invoke-BuildStep "$bt\zipalign.exe" -c -P 16 4 $apk
if (!$Unsigned) {
    Invoke-BuildStep "$jdk\java.exe" -jar "$bt\lib\apksigner.jar" verify --verbose --print-certs $apk
}
$permissions=& "$bt\aapt2.exe" dump permissions $apk
if($LASTEXITCODE -ne 0){throw 'Cannot inspect APK permissions'}
$permissions
$expected=@('CAMERA','RECORD_AUDIO','INTERNET','ACCESS_NETWORK_STATE','BLUETOOTH','BLUETOOTH_ADMIN','BLUETOOTH_CONNECT','BLUETOOTH_SCAN','ACCESS_FINE_LOCATION','BLUETOOTH_ADVERTISE')
$declared=@($permissions | ForEach-Object {
    if($_ -match "uses-permission[^:]*: name='([^']+)'"){ $Matches[1] }
})
$diff=Compare-Object ($expected | ForEach-Object { "android.permission.$_" }) $declared
if($diff){throw "Unexpected APK permission list: $($diff.InputObject -join ', ')"}
[xml]$values=Get-Content -Raw -Encoding UTF8 -LiteralPath "$source\res\values\theme.xml"
$appName=$values.SelectSingleNode('/resources/string[@name="app_name"]').InnerText
$leaf=if ($Unsigned) {"xiaozhuaji-$version-unsigned.apk"} else {"$appName-$version.apk"}
$entries=& "$jdk\jar.exe" tf $apk
if($LASTEXITCODE -ne 0 -or ($entries -contains 'assets/workstation.cer') -ne [bool]$Developer -or
        ($entries -match '\.(p12|pass|jks|pk8)$')){throw 'Unexpected developer key material in APK'}
if ($Unsigned) {
    if ($entries -match '^(META-INF/.*\.(SF|RSA|DSA|EC)|assets/voice-pair)$') {throw 'Unexpected signature or pairing data'}
    foreach ($abi in 'arm64-v8a','armeabi-v7a','x86_64','x86') {
        if ($entries -notcontains "lib/$abi/libfieldtail.so") {throw "Missing ABI $abi"}
    }
}
Copy-Item -LiteralPath $apk -Destination "$destination\$leaf" -Force
$hash=(Get-FileHash -LiteralPath "$destination\$leaf" -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  $leaf" | Set-Content -Encoding utf8NoBOM -LiteralPath "$destination\$leaf.sha256"
Write-Output "APK $leaf SHA256 $hash"

# Only this workstation's enrolled phone receives successful release builds.
$queue = Join-Path $root '.local\phone-update'
if (!$NoDeploy -and (Test-Path -LiteralPath "$queue\device.json")) {
    $staged = Join-Path $queue "$([guid]::NewGuid()).tmp"
    Copy-Item -LiteralPath $apk -Destination $staged
    [IO.File]::Move($staged, "$queue\$number-$hash.apk", $true)
    Write-Output "Queued $appName $version ($number) for the paired phone"
    & python -B "$PSScriptRoot\update_phone.py"
    if ($LASTEXITCODE -ne 0) { Write-Warning 'Phone update pending. See .local\phone-update\status.txt' }
}
