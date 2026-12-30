# The historical LAN lab uses a separate desktop certificate.
$ErrorActionPreference = 'Stop'
$dirName = '.local\lan'
$store = Join-Path (Split-Path -Parent $PSScriptRoot) $dirName
$key = Join-Path $store 'desktop.key'
$cert = Join-Path $store 'public\desktop.cer'
if ((Test-Path -LiteralPath $key) -or (Test-Path -LiteralPath $cert)) {
    if (!(Test-Path -LiteralPath $key) -or !(Test-Path -LiteralPath $cert)) {
        throw "Incomplete identity in $dirName. Restore the matching files before rebuilding."
    }
    return
}
New-Item -ItemType Directory -Path "$store\public" -Force | Out-Null
$ec = [System.Security.Cryptography.ECDsa]::Create([System.Security.Cryptography.ECCurve+NamedCurves]::nistP256)
try {
    $request = [System.Security.Cryptography.X509Certificates.CertificateRequest]::new(
        'CN=Field Lens Desktop', $ec, [System.Security.Cryptography.HashAlgorithmName]::SHA256)
    $request.CertificateExtensions.Add([System.Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($false,$false,0,$true))
    $request.CertificateExtensions.Add([System.Security.Cryptography.X509Certificates.X509KeyUsageExtension]::new(
        [System.Security.Cryptography.X509Certificates.X509KeyUsageFlags]::DigitalSignature,$true))
    $uses = [System.Security.Cryptography.OidCollection]::new()
    $purpose = '1.3.6.1.5.5.7.3.2'
    [void]$uses.Add([System.Security.Cryptography.Oid]::new($purpose))
    $request.CertificateExtensions.Add([System.Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]::new($uses,$false))
    $now = [DateTimeOffset]::UtcNow
    $leaf = $request.CreateSelfSigned($now.AddDays(-1),$now.AddYears(5))
    try {
        # Create the file before writing private data so a pre-existing key cannot be overwritten.
        New-Item -ItemType File -Path $key | Out-Null
        if ($IsWindows) {
            $acl = Get-Acl -LiteralPath $key
            $acl.SetAccessRuleProtection($true,$false)
            $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
                [System.Security.Principal.WindowsIdentity]::GetCurrent().User,'FullControl','Allow'))
            Set-Acl -LiteralPath $key -AclObject $acl
        } else {
            [IO.File]::SetUnixFileMode($key,[IO.UnixFileMode]'UserRead,UserWrite')
        }
        [IO.File]::WriteAllText($key,$ec.ExportPkcs8PrivateKeyPem(),[Text.Encoding]::ASCII)
        [IO.File]::WriteAllText($cert,$leaf.ExportCertificatePem(),[Text.Encoding]::ASCII)
    } finally { $leaf.Dispose() }
} finally { $ec.Dispose() }
