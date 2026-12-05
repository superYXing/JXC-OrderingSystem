[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string]$BuildTools,
    [Parameter(Mandatory)] [string]$AndroidJar,
    [Parameter(Mandatory)] [string]$JavaHome,
    [Parameter(Mandatory)] [string]$OutputApk
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$web = Join-Path $root 'server/litemall-admin'
$stage = Join-Path ([IO.Path]::GetTempPath()) ('jxc-apk-' + [Guid]::NewGuid().ToString('N'))
$env:JAVA_HOME = (Resolve-Path -LiteralPath $JavaHome).Path
$env:Path = (Join-Path $env:JAVA_HOME 'bin') + ';' + $env:Path

function Invoke-Checked($command, $arguments) {
    & $command @arguments
    if ($LASTEXITCODE -ne 0) { throw "Build step failed: $command ($LASTEXITCODE)" }
}

$keyDirectory = Join-Path $env:LOCALAPPDATA 'JinxiangchuMerchantSigning'
$keyStore = Join-Path $keyDirectory 'merchant.p12'
$protectedPassword = Join-Path $keyDirectory 'merchant-password.dpapi'
New-Item -ItemType Directory -Force $keyDirectory, "$stage/assets/web", "$stage/res/drawable",
    "$stage/classes", "$stage/dex" | Out-Null
if (-not (Test-Path -LiteralPath $protectedPassword)) {
    if (Test-Path -LiteralPath $keyStore) { throw 'Existing signing key needs its original password file.' }
    $password = ([Guid]::NewGuid().ToString('N') + [Guid]::NewGuid().ToString('N'))
    ConvertTo-SecureString $password -AsPlainText -Force | ConvertFrom-SecureString |
        Set-Content -LiteralPath $protectedPassword
}
$keySecret = Get-Content -LiteralPath $protectedPassword | ConvertTo-SecureString
$env:JXC_MERCHANT_SIGNING_PASSWORD = [Net.NetworkCredential]::new('', $keySecret).Password
try {
    if (-not (Test-Path -LiteralPath $keyStore)) {
        Invoke-Checked keytool @('-genkeypair', '-keystore', $keyStore, '-storetype', 'PKCS12',
            '-storepass:env', 'JXC_MERCHANT_SIGNING_PASSWORD', '-alias', 'merchant',
            '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000', '-dname', 'CN=Jinxiangchu Merchant')
    }
    Push-Location $web
    try {
        Invoke-Checked npm @('run', 'build', '--', '--mode', 'android', '--target', 'chrome80',
            '--base', '/__jxc_merchant__/', '--outDir', "$stage/assets/web", '--emptyOutDir')
    } finally {
        Pop-Location
    }
    Copy-Item -LiteralPath (Join-Path $web 'public/brand-logo.jpg') -Destination "$stage/res/drawable/shop_icon.jpg"
    $aapt = Join-Path $BuildTools 'aapt2.exe'
    Invoke-Checked $aapt @('compile', '--dir', "$stage/res", '-o', "$stage/resources.zip")
    Invoke-Checked $aapt @('link', '-o', "$stage/unsigned.apk", '-I', $AndroidJar,
        '--manifest', (Join-Path $PSScriptRoot 'AndroidManifest.xml'), '-A', "$stage/assets", "$stage/resources.zip")
    Invoke-Checked javac @('-encoding', 'UTF-8', '--release', '17', '-classpath', $AndroidJar,
        '-d', "$stage/classes", (Join-Path $PSScriptRoot 'MerchantActivity.java'))
    Invoke-Checked jar @('cf', "$stage/java.jar", '-C', "$stage/classes", '.')
    Invoke-Checked (Join-Path $BuildTools 'd8.bat') @('--release', '--min-api', '26', '--lib', $AndroidJar,
        '--output', "$stage/dex", "$stage/java.jar")
    # Keep local and central ZIP headers consistent before Android alignment and signing.
    $assemble = @'
import sys
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as resources, ZipFile(sys.argv[2], "w") as apk:
    for entry in resources.infolist():
        apk.writestr(entry.filename, resources.read(entry), compress_type=entry.compress_type)
    apk.write(sys.argv[3], "classes.dex")
'@
    $assemblyScript = Join-Path $stage 'assemble.py'
    Set-Content -LiteralPath $assemblyScript -Value $assemble -Encoding ascii
    Invoke-Checked python @($assemblyScript, "$stage/unsigned.apk", "$stage/assembled.apk", "$stage/dex/classes.dex")
    Invoke-Checked (Join-Path $BuildTools 'zipalign.exe') @('-f', '4', "$stage/assembled.apk", "$stage/aligned.apk")
    Invoke-Checked (Join-Path $BuildTools 'apksigner.bat') @('sign', '--ks', $keyStore, '--ks-key-alias', 'merchant',
        '--ks-pass', 'env:JXC_MERCHANT_SIGNING_PASSWORD', '--out', "$stage/merchant.apk", "$stage/aligned.apk")
    Invoke-Checked (Join-Path $BuildTools 'apksigner.bat') @('verify', '--verbose', "$stage/merchant.apk")
    Invoke-Checked $aapt @('dump', 'badging', "$stage/merchant.apk")
    Copy-Item -LiteralPath "$stage/merchant.apk" -Destination $OutputApk -Force
    Get-FileHash -LiteralPath $OutputApk -Algorithm SHA256
} finally {
    Remove-Item Env:JXC_MERCHANT_SIGNING_PASSWORD -ErrorAction SilentlyContinue
    $resolvedStage = (Resolve-Path -LiteralPath $stage).Path
    if ([IO.Path]::GetFileName($resolvedStage) -match '^jxc-apk-[a-f0-9]{32}$' -and
        [IO.Path]::GetDirectoryName($resolvedStage) -eq (Resolve-Path ([IO.Path]::GetTempPath())).Path) {
        Remove-Item -LiteralPath $resolvedStage -Recurse -Force
    }
}
