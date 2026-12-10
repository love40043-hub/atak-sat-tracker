<#
  用发行版密钥库给 APK 签名（适用于 TPP 云端编译产出的未签名/调试签名 APK）。

  用法：
    pwsh -File tools\sign-release.ps1 -InputApk D:\path\to\ATAK-Plugin-Email-...-release-unsigned.apk
    pwsh -File tools\sign-release.ps1 -InputApk <apk> -OutApk D:\Doubao\out\Email-0.1.0.apk

  口令与密钥库路径从仓库根 keystore.properties 读取（该文件不入库）。
#>
param(
    [Parameter(Mandatory = $true)][string]$InputApk,
    [string]$OutApk = ''
)

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent (Split-Path -Parent $PSCommandPath)
$propsPath = Join-Path $repoRoot 'keystore.properties'
if (-not (Test-Path -LiteralPath $propsPath)) {
    throw "找不到 keystore.properties（仓库根）。发行版签名需要它：storeFile / storePassword / keyAlias / keyPassword。"
}

$props = @{}
Get-Content -LiteralPath $propsPath | ForEach-Object {
    if ($_ -match '^\s*([^#=]+)=(.+)$') { $props[$matches[1].Trim()] = $matches[2].Trim() }
}
$storeFile = $props['storeFile']
$storePass = $props['storePassword']
$keyAlias  = $props['keyAlias']
$keyPass   = if ($props['keyPassword']) { $props['keyPassword'] } else { $storePass }
if (-not (Test-Path -LiteralPath $storeFile)) { throw "密钥库不存在：$storeFile" }

$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (-not $sdk) { $sdk = 'D:\Android\sdk' }
$btRoot = Join-Path $sdk 'build-tools'
$bt = Get-ChildItem -LiteralPath $btRoot -Directory | Sort-Object { [version]($_.Name) } -Descending |
      Where-Object { Test-Path (Join-Path $_.FullName 'apksigner.bat') } | Select-Object -First 1
if (-not $bt) { throw "在 $btRoot 下找不到 apksigner" }

$inApk = (Resolve-Path -LiteralPath $InputApk).Path
if (-not $OutApk) { $OutApk = $inApk -replace '\.apk$', '-signed.apk' }

$alignedTmp = [IO.Path]::Combine($env:TEMP, "email-aligned-$([guid]::NewGuid().ToString('N').Substring(0,8)).apk")
& (Join-Path $bt.FullName 'zipalign.exe') -p -f 4 $inApk $alignedTmp
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败（EXIT=$LASTEXITCODE）" }

& (Join-Path $bt.FullName 'apksigner.bat') sign `
    --ks $storeFile --ks-type PKCS12 --ks-key-alias $keyAlias `
    --ks-pass "pass:$storePass" --key-pass "pass:$keyPass" `
    --v1-signing-enabled true --v2-signing-enabled true `
    --v3-signing-enabled false --v4-signing-enabled false `
    --out $OutApk $alignedTmp
if ($LASTEXITCODE -ne 0) { throw "apksigner 签名失败（EXIT=$LASTEXITCODE）" }
Remove-Item -LiteralPath $alignedTmp -Force -ErrorAction SilentlyContinue

& (Join-Path $bt.FullName 'apksigner.bat') verify --print-certs $OutApk
if ($LASTEXITCODE -ne 0) { throw "签名校验失败" }

"`n已签名输出：$OutApk"
