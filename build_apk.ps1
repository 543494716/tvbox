# TVBoxOS 便携包 APK 构建脚本（自包含：使用本目录 tools 下的 JDK17 / Android SDK / Gradle 7.3.3 + 依赖缓存，可离线构建）
#
# 用法:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\build_apk.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\build_apk.ps1 -Variant debug
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\build_apk.ps1 -Sign debugkey
#
# 产物默认输出到 <本目录>\out，文件名带版本号，例如 TVBox_v1.1.0_release_官方签名.apk
param(
    [ValidateSet('debug', 'release')][string]$Variant = 'release',
    [ValidateSet('official', 'debugkey')][string]$Sign = 'official',
    [string]$OutDir = ''
)

$root = $PSScriptRoot
$Repo = Join-Path $root 'TVBoxOS'

$env:JAVA_HOME = Join-Path $root 'tools\jdk-17.0.1'
$env:ANDROID_HOME = Join-Path $root 'tools\android-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = Join-Path $root 'tools\gradle-home'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

$gradle = Join-Path $env:GRADLE_USER_HOME 'wrapper\dists\gradle-7.3.3-all\4295vidhdd9hd3gbjyw1xqxpo\gradle-7.3.3\bin\gradle.bat'
$keystore = Join-Path $Repo '.github\workflows\TVBoxOSC.jks'

foreach ($p in @($gradle, $keystore, (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    if (-not (Test-Path $p)) {
        Write-Output ("MISSING: " + $p)
        exit 1
    }
}

# SDK 路径跟随本便携包位置（Gradle 优先读取 local.properties）
Set-Content -Path (Join-Path $Repo 'local.properties') -Value ("sdk.dir=" + ($env:ANDROID_HOME -replace '\\', '/')) -Encoding ASCII

if ($OutDir -eq '') { $OutDir = Join-Path $root 'out' }
if (-not (Test-Path $OutDir)) { New-Item -ItemType Directory -Path $OutDir -Force | Out-Null }

# 从 app/build.gradle 读取版本号，保证文件名与版本一致
$buildGradle = Get-Content (Join-Path $Repo 'app\build.gradle') -Raw -Encoding UTF8
$versionName = 'unknown'
if ($buildGradle -match "versionName\s+'([^']+)'") { $versionName = $Matches[1] }

Set-Location $Repo
$task = if ($Variant -eq 'release') { ':app:assembleJavaRelease' } else { ':app:assembleJavaDebug' }
$signArgs = @()
$signTag = '官方签名'
if ($Sign -eq 'official') {
    $signArgs = @(
        "-PRELEASE_STORE_FILE=$keystore",
        '-PRELEASE_KEY_ALIAS=TVBoxOSC',
        '-PRELEASE_STORE_PASSWORD=TVBoxOSC',
        '-PRELEASE_KEY_PASSWORD=TVBoxOSC'
    )
} else {
    $signTag = '调试签名'
}

Write-Output ("Variant        = " + $Variant)
Write-Output ("Sign           = " + $signTag)
Write-Output ("Version        = " + $versionName)
Write-Output ("Task           = " + $task)

& $gradle $task --console=plain @signArgs

if ($LASTEXITCODE -ne 0) {
    Write-Output ("BUILD FAILED, EXITCODE = " + $LASTEXITCODE)
    exit $LASTEXITCODE
}

$src = Join-Path $Repo ("app\build\outputs\apk\java\$Variant\TVBox_$Variant-java.apk")
$dst = Join-Path $OutDir ("TVBox_v${versionName}_${Variant}_$signTag.apk")
Copy-Item $src $dst -Force

Write-Output ("APK            = " + $dst)
Write-Output ("EXITCODE       = " + $LASTEXITCODE)
