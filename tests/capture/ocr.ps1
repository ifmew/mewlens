# Windows PowerShell 5.1, offline. Only test crops generated from the sealed synthetic tiles.
param([string]$Directory = "$PSScriptRoot\..\..\build\density")
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null = [Windows.Storage.StorageFile,Windows.Storage,ContentType=WindowsRuntime]
$null = [Windows.Storage.Streams.IRandomAccessStream,Windows.Storage.Streams,ContentType=WindowsRuntime]
$null = [Windows.Graphics.Imaging.BitmapDecoder,Windows.Graphics.Imaging,ContentType=WindowsRuntime]
$null = [Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime]
$null = [Windows.Globalization.Language,Windows.Globalization,ContentType=WindowsRuntime]
$await = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Length -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation' + [char]96 + '1'
} | Select-Object -First 1
function Wait-LensOperation($operation,[Type]$resultType) {
    $task = $await.MakeGenericMethod($resultType).Invoke($null,@($operation))
    $task.GetAwaiter().GetResult()
}
$language = [Windows.Globalization.Language]::new('zh-Hans-CN')
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($language)
if (!$engine) {throw 'Offline Windows zh-Hans-CN recognizer not installed'}
$results = foreach ($crop in Get-ChildItem -LiteralPath $Directory -Filter 'ocr-*.png') {
    if ($crop.Name -notmatch '^ocr-(30|36|40|48)-(std|large|tight)-[012]\.png$') {continue}
    $file = Wait-LensOperation ([Windows.Storage.StorageFile]::GetFileFromPathAsync($crop.FullName)) ([Windows.Storage.StorageFile])
    $stream = Wait-LensOperation ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
    try {
        $decoder = Wait-LensOperation ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
        $bitmap = Wait-LensOperation ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
        try {
            $result = Wait-LensOperation ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
            [PSCustomObject]@{crop=$crop.BaseName;language=$engine.RecognizerLanguage.LanguageTag;lines=@($result.Lines | ForEach-Object {$_.Text})}
        } finally {$bitmap.Dispose()}
    } finally {$stream.Dispose()}
}
if (!$results) {throw 'No synthetic captures'}
ConvertTo-Json -InputObject @($results) -Depth 4 | Set-Content -LiteralPath "$Directory\ocr.json" -Encoding UTF8
Write-Output "Offline OCR completed on $(@($results).Count) crops."
