# Azu 相簿 一鍵編譯（Windows PowerShell）
# 用法：在 D:\相簿App 執行  .\azu-build.ps1          → 編 release（正式版，用 keystore.properties 簽章）
#                           .\azu-build.ps1 -Debug   → 編 debug（測試版）
#                           .\azu-build.ps1 -NoAi    → 不帶「AI 看圖搜尋」（安裝檔小約 12 MB，檔名會加上 -noai）
#                           .\azu-build.ps1 -Emulator → 多放 x86_64 的程式庫，給舊版 Android 的電腦模擬器測試用
#                             （檔名會加上 -emulator；這種檔案比較大，不要拿去發佈）
# 為什麼要這樣繞：
#   1. 安卓編譯工具不接受中文路徑 → 用 subst 把 D:\相簿App 掛成 G:\ 再編
#   2. Gallery 依賴 commons\ 裡修改過的 Fossify Commons → 先編好放到本機程式庫（mavenLocal），版本 7.1.3-azu1
param([switch]$Debug, [switch]$Emulator, [switch]$NoAi)
$ErrorActionPreference = 'Stop'

$jdk = Get-ChildItem 'C:\Program Files\Eclipse Adoptium' -Directory -Filter 'jdk-21*' | Select-Object -First 1
if (-not $jdk) { throw '找不到 Temurin JDK 21，請先安裝：winget install EclipseAdoptium.Temurin.21.JDK' }
$env:JAVA_HOME = $jdk.FullName
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'

$root = $PSScriptRoot
if (-not (Test-Path 'G:\gradlew.bat')) { subst G: $root }
if (-not (Test-Path 'G:\azu-build.ps1')) { throw 'G: 已經被別的東西佔用，請改用其他磁碟代號' }

# Gradle 會把警告寫到 stderr，PowerShell 5.1 會誤當成錯誤，所以下面只看結束代碼
$ErrorActionPreference = 'Continue'
Push-Location 'G:\commons'
try {
    & .\gradlew.bat :commons:publishToMavenLocal '-PVERSION=7.1.3-azu1' '-Pksp.incremental=false' --no-daemon
    if ($LASTEXITCODE -ne 0) { throw 'Commons 編譯失敗' }
    Set-Location 'G:\'
    $task = if ($Debug) { 'assembleFossDebug' } else { 'assembleFossRelease' }
    $kind = if ($Debug) { 'debug' } else { 'release' }
    $outDir = "G:\app\build\outputs\apk\foss\$kind"
    # 上次留下來的模擬器專用檔先刪掉，免得跟正式的搞混
    if (Test-Path $outDir) { Get-ChildItem "$outDir\*.apk" -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '-(emulator|noai)' } | Remove-Item -Force }
    $extra = @()
    $suffix = ''
    if ($NoAi) { $extra += '-PAZU_AI=false'; $suffix += '-noai' }
    if ($Emulator) { $extra += '-PAZU_ABIS=arm64-v8a,armeabi-v7a,x86_64'; $suffix += '-emulator' }
    & .\gradlew.bat $task @extra --no-daemon
    if ($LASTEXITCODE -ne 0) { throw 'Azu 相簿編譯失敗' }
    if ($suffix) {
        Get-ChildItem "$outDir\*.apk" | ForEach-Object { Rename-Item $_.FullName ($_.BaseName + $suffix + '.apk') -Force }
    }
    Get-ChildItem "$outDir\*.apk" | Select-Object Name, Length, LastWriteTime
} finally {
    Pop-Location
}
