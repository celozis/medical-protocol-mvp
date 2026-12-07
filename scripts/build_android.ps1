param(
    [string]$SdkPath = "$PSScriptRoot\..\tmp\android-tools\sdk",
    [string]$GradlePath = "$PSScriptRoot\..\tmp\android-tools\gradle-8.11.1\bin\gradle.bat",
    [switch]$Install,
    [switch]$OptimizeForPoco,
    [switch]$Benchmark,
    [switch]$Lfm3,
    [switch]$ModelTrial
)
$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path -LiteralPath "$PSScriptRoot\..").Path
$sdk = (Resolve-Path -LiteralPath $SdkPath).Path
$gradle = (Resolve-Path -LiteralPath $GradlePath).Path
$asrManifest = "$projectRoot\android\app\src\main\assets\generated\manifest.json"
$prepare = 'python scripts/prepare_android_assets.py'
if ($Benchmark) { $prepare += ' --benchmark' }
if ($ModelTrial) { $prepare += ' --model-trial' }
if ($Benchmark -and $ModelTrial) { throw 'Use -Benchmark or -ModelTrial' }
if ($Lfm3 -and !$Benchmark -and !$ModelTrial) { throw '-Lfm3 requires -Benchmark or -ModelTrial' }
if (-not (Test-Path -LiteralPath $asrManifest)) { throw "First run: $prepare" }
$asr = Get-Content -Raw -LiteralPath $asrManifest | ConvertFrom-Json
$expectedAsr = if ($ModelTrial) { 'gigaam-e2e-ctc' } else {
    (Get-Content -Raw -LiteralPath "$projectRoot\configs\android-models.json" | ConvertFrom-Json).asr_default
}
$variants = @($asr.variants.PSObject.Properties.Name)
$expectedVariants = @($expectedAsr, 'gigaam-e2e-ctc')
if ($Benchmark) { $expectedVariants = @('gigaam-ctc', 'gigaam-e2e-ctc', 'gigaam-ctc-rupunct') }
if (!$asr.variants -or $asr.model_id -ne $expectedAsr -or
        (Compare-Object @($expectedVariants | Sort-Object -Unique) @($variants | Sort-Object -Unique))) {
    throw "ASR assets are for a different build. Run: $prepare"
}
& "$PSScriptRoot\build_android_qwen.ps1" -SdkPath $sdk -OptimizeForPoco:$OptimizeForPoco -Benchmark:$Benchmark -Lfm3:$Lfm3 -ModelTrial:$ModelTrial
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
    $tasks = @(':app:assembleDebug', ':app:testDebugUnitTest', ':app:lintDebug')
    if ($Benchmark -or $ModelTrial) { $tasks += ':app:assembleDebugAndroidTest' }
    $gradleFlags = @()
    if ($ModelTrial) { $gradleFlags += '-PmodelTrial' }
    & $gradle --console=plain @gradleFlags @tasks
    if ($LASTEXITCODE -ne 0) { throw 'Android build or lint failed' }
    $apkName = if ($ModelTrial) { 'app-model-trial-debug.apk' } else { 'app-debug.apk' }
    $apk = "$projectRoot\android\app\build\outputs\apk\debug\$apkName"
    Write-Output "APK: $apk"
    if ($Install) {
        $adb = "$projectRoot\tmp\android-tools\platform-tools\adb.exe"
        & $adb install -r $apk
        if ($LASTEXITCODE -ne 0) { throw 'adb install failed; check authorization on the phone' }
        $package = if ($ModelTrial) { 'ru.medprotocol.probe.modeltrial' } else { 'ru.medprotocol.probe' }
        & $adb shell am start -n "$package/ru.medprotocol.probe.MainActivity"
    }
} finally { Pop-Location }
