# Build the Android JNI library. Go, NDK and module caches can all be local.
param([Parameter(Mandatory)][string]$OutputDir,[string]$Ndk=$env:ANDROID_NDK_HOME,
    [string[]]$Architectures=@('arm64-v8a','x86_64','armeabi-v7a','x86'))
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
if (!$Ndk) { $Ndk="$root\.local\android-ndk-r28c" }
$clang="$Ndk\toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe"
if(!(Test-Path $clang)){throw 'Install NDK r28c and set ANDROID_NDK_HOME'}
$spec=@{'arm64-v8a'='arm64,aarch64';'x86_64'='amd64,x86_64';'armeabi-v7a'='arm,armv7a';x86='386,i686'}
if(Test-Path "$root\.local\go\bin\go.exe"){
    $env:PATH="$root\.local\go\bin;"+$env:PATH
    $env:GOCACHE="$root\.local\gocache"
    $env:GOPATH="$root\.local\gopath"
    $env:GOMODCACHE="$root\.local\modules"
}
$env:GOOS='android'
$env:CGO_ENABLED='1'
$tags=(Get-Content -Raw "$root\native\build-tags.txt").Trim()
Push-Location "$root\native"
try {
    foreach($abi in $Architectures){
        $arch,$target=$spec[$abi].Split(',')
        $env:GOARCH=$arch
        $env:CC='"'+$clang+'" --target='+$target+'-linux-android'+$(if($arch -eq 'arm'){'eabi'})+'29'
        $dest="$OutputDir\$abi"
        New-Item -ItemType Directory -Force -Path $dest | Out-Null
        Write-Output "Tailcat $abi"
        go build -mod=readonly -buildvcs=false -tags $tags -buildmode=c-shared -trimpath -ldflags '-s -w -extldflags=-Wl,-z,max-page-size=16384' -o "$dest\libfieldtail.so" .
        if($LASTEXITCODE){throw "Go build failed for $abi"}
        Remove-Item -LiteralPath "$dest\libfieldtail.h"
    }
} finally { Pop-Location }
