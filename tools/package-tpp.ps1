<#
  打包 TPP 源码干净归档（source-clean.zip）—— ATAK-SatTracker。

  按 TPP 源码包要求从仓库根复制一份源码树再压缩：
  - zip 根目录名 = rootProject.name = ATAK-SatTracker，无空格、无中文
  - 排除 .git / build / .gradle / .takdev / IDE 文件
  - 排除签名材料：signing\、keystore.properties*、local.properties
  - 排除本地 SDK：app\libs\atak-civ\（main.jar、android_keystore 由 TPP 构建机自备）
  - 排除产物：*.apk / *.zip / *.bak / *.log / *.iml
  - 保留 gradle wrapper 与 gradle\takdev\atak-gradle-takdev.jar
  - gradlew 打上 0755 权限位，Linux 构建机可直接执行

  用法：
    pwsh -File tools\package-tpp.ps1 -OutZip D:\path\ATAK-SatTracker-1.1.22-5.6.0-source-clean.zip
#>
param(
    [string]$OutZip = ''
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSCommandPath)
$rootName = 'ATAK-SatTracker'

if (-not $OutZip) {
    $OutZip = Join-Path $repoRoot ("$rootName-source-clean.zip")
}

$excludePrefix = @(
    '.git\', '.gradle\', 'build\', 'app\build\', '.idea\', '.vscode\',
    'signing\',
    'app\libs\',
    '.takdev\',
    'submission\'
)
$excludeFile = @(
    'keystore.properties', 'keystore.properties.bak', 'keystore.properties.aprs.bak',
    'keystore.properties.atak-cn.bak',
    'local.properties', 'plugin.properties',
    'Thumbs.db'
)
$excludeExt = @('.apk', '.zip', '.bak', '.iml', '.log', '.class', '.ap_', '.jks', '.keystore')

$stage = Join-Path $env:TEMP ("sattracker-tpp-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$stageRoot = Join-Path $stage $rootName
New-Item -ItemType Directory -Force -Path $stageRoot | Out-Null

$count = 0
Get-ChildItem -LiteralPath $repoRoot -Recurse -File -Force | ForEach-Object {
    $rel = $_.FullName.Substring($repoRoot.Length + 1)
    $relNorm = $rel -replace '/', '\'

    $skip = $false
    foreach ($p in $excludePrefix) {
        if ($relNorm.StartsWith($p, [StringComparison]::OrdinalIgnoreCase)) { $skip = $true; break }
    }
    if (-not $skip -and ($_.Name -like 'keystore.properties*')) { $skip = $true }
    if (-not $skip -and ($excludeFile -contains $_.Name)) { $skip = $true }
    if (-not $skip -and ($excludeExt -contains $_.Extension.ToLowerInvariant())) { $skip = $true }
    # 图标预览图属于本机素材，不进源码包
    if (-not $skip -and $_.Name -match '^icon_\d+_\d+\.png$|^icon_preview\.png$') { $skip = $true }
    if ($skip) { return }

    $dest = Join-Path $stageRoot $relNorm
    $destDir = Split-Path -Parent $dest
    New-Item -ItemType Directory -Force -Path $destDir | Out-Null
    Copy-Item -LiteralPath $_.FullName -Destination $dest -Force
    $count++
}

if (Test-Path -LiteralPath $OutZip) { Remove-Item -LiteralPath $OutZip -Force }
Add-Type -AssemblyName System.IO.Compression.FileSystem

# 自己写 zip：保证根目录名恰好是 ATAK-SatTracker，并给 gradlew 打 0100755 权限位
$zip = [System.IO.Compression.ZipFile]::Open($OutZip, 'Create')
try {
    Get-ChildItem -LiteralPath $stageRoot -Recurse -File -Force | ForEach-Object {
        $rel = $_.FullName.Substring($stageRoot.Length + 1) -replace '\\', '/'
        $entryName = "$rootName/$rel"
        $entry = $zip.CreateEntry($entryName, [System.IO.Compression.CompressionLevel]::Optimal)
        $mode = if ($rel -eq 'gradlew') { 0x81ED } else { 0x81A4 }   # 0100755 / 0100644
        $entry.ExternalAttributes = $mode -shl 16
        $in = [System.IO.File]::OpenRead($_.FullName)
        try {
            $out = $entry.Open()
            try { $in.CopyTo($out) } finally { $out.Dispose() }
        } finally { $in.Dispose() }
    }
} finally {
    $zip.Dispose()
}

Remove-Item -LiteralPath $stage -Recurse -Force

$size = (Get-Item -LiteralPath $OutZip).Length
$sha = (Get-FileHash -LiteralPath $OutZip -Algorithm SHA256).Hash
"已打包源码条目: $count"
"输出: $OutZip"
"大小: $size B"
"SHA-256: $sha"