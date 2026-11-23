param(
    [string]$SdkPath = "$PSScriptRoot\..\tmp\android-tools\sdk",
    [string]$GradlePath = "$PSScriptRoot\..\tmp\android-tools\gradle-8.11.1\bin\gradle.bat",
    [switch]$Install,
    [switch]$OptimizeForPoco
)
$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path -LiteralPath "$PSScriptRoot\..").Path
$sdk = (Resolve-Path -LiteralPath $SdkPath).Path
$gradle = (Resolve-Path -LiteralPath $GradlePath).Path
if (-not (Test-Path -LiteralPath "$projectRoot\android\app\src\main\assets\generated\manifest.json")) {
    throw 'First run: python scripts/prepare_android_assets.py'
}
& "$PSScriptRoot\build_android_qwen.ps1" -SdkPath $sdk -OptimizeForPoco:$OptimizeForPoco
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:GRADLE_USER_HOME = "$projectRoot\tmp\android-tools\gradle-cache"
$env:ANDROID_USER_HOME = "$projectRoot\tmp\android-tools\android-home"
if (-not $env:JAVA_HOME) {
    $env:JAVA_HOME = Split-Path -Parent (Split-Path -Parent (Get-Command java).Source)
}
$debugKey = "$projectRoot\tmp\android-tools\debug.keystore"
if (-not (Test-Path -LiteralPath $debugKey)) {
    & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore $debugKey -storepass android -keypass android `
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Android,C=US'
    if ($LASTEXITCODE -ne 0) { throw 'Could not create development signing key' }
}
Push-Location -LiteralPath "$projectRoot\android"
try {
    & $gradle --console=plain :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
    if ($LASTEXITCODE -ne 0) { throw 'Android build or lint failed' }
    $apk = "$projectRoot\android\app\build\outputs\apk\debug\app-debug.apk"
    Write-Output "APK: $apk"
    if ($Install) {
        $adb = "$projectRoot\tmp\android-tools\platform-tools\adb.exe"
        & $adb install -r $apk
        if ($LASTEXITCODE -ne 0) { throw 'adb install failed; check authorization on the phone' }
        & $adb shell am start -n ru.medprotocol.probe/.MainActivity
    }
} finally { Pop-Location }
