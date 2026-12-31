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


# ---- 真实呼号守卫：源码包中出现受禁真实呼号（SHA-256 黑名单比对）就中止打包 ----
# 只允许 N0ABC 这类虚构示例呼号；第三方社区星历域名 *.cn 单独放行。
$bannedHashes = @(
    '3cff81d868df879e912cc765aaa443b3be191460d8ec25f00dbef1f9fb604d19',
    'b531de2485b8d9253bcbf8a0947e885ce9c2f62b3a9e31bee4e1745a6447a62b',
    'f4de713b6b51b372f2ef18ca9a7b2ae0fb6b98e2a5abdabd59ec55b1ceede27e',
    '7895968c696bbdfe16ea72c4aea760502aade68e04bd496664af3ed48f47e65b',
    'dbec216641847e2c87435961661084c49a4e4495dcba756e30a892f8d013ee3e',
    '422c28a8112fc56ac0d8d5501ff24d1987dbc106b9fe8a1613db99b1931fb0c5'
)
$tokenPattern = '(?i)(?<![A-Za-z0-9])[A-Z]{2}[0-9][A-Z]{3}(?![A-Za-z0-9])(?!\.cn)'
$sha256 = [System.Security.Cryptography.SHA256]::Create()
$callHits = New-Object System.Collections.Generic.List[string]
Get-ChildItem -LiteralPath $stageRoot -Recurse -File -Force | ForEach-Object {
    $file = $_
    try {
        $txt = [System.IO.File]::ReadAllText($file.FullName, [System.Text.Encoding]::UTF8)
    } catch { return }
    foreach ($m in [regex]::Matches($txt, $tokenPattern)) {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($m.Value.ToLowerInvariant())
        $hashBytes = $sha256.ComputeHash($bytes)
        $hash = ($hashBytes | ForEach-Object { $_.ToString('x2') }) -join ''
        if ($bannedHashes -contains $hash) {
            $callHits.Add($file.FullName.Substring($stageRoot.Length + 1))
            break
        }
    }
}
if ($callHits.Count -gt 0) {
    Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction SilentlyContinue
    throw ("源码中发现受禁的真实呼号，禁止打包：`n  " + (($callHits | Select-Object -Unique) -join "`n  "))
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