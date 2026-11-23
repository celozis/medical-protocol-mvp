param([Parameter(Mandatory)][string]$SdkPath, [switch]$OptimizeForPoco)

$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path -LiteralPath "$PSScriptRoot\..").Path
$toolRoot = "$projectRoot\tmp\android-tools"
$llamaVersion = python -c "import sys; sys.path.insert(0, sys.argv[1]); from setup_models import LLAMA_VERSION; print(LLAMA_VERSION)" $PSScriptRoot
if ($LASTEXITCODE -ne 0 -or $llamaVersion -ne 'b11669') { throw 'Update the pinned Android llama.cpp archive when changing LLAMA_VERSION' }
$llamaSource = "$toolRoot\llama.cpp-$llamaVersion"
$archive = "$toolRoot\llama-$llamaVersion.tar.gz"
$archiveSha = 'e06ba4fa263e30fdb9f0e65f00a8965202ddaa0c51f548a67e1f9b2164d04efc'
$llamaCommit = '620d2225cc436ab0b001e3200e590e3b286ef9ab'
$cmake = "$SdkPath\cmake\3.22.1\bin\cmake.exe"
$ninja = "$SdkPath\cmake\3.22.1\bin\ninja.exe"
$toolchain = "$SdkPath\ndk\28.2.13676358\build\cmake\android.toolchain.cmake"
if (!(Test-Path -LiteralPath $toolchain) -or !(Test-Path -LiteralPath $cmake) -or !(Test-Path -LiteralPath $ninja)) {
    throw 'Install Android NDK 28.2.13676358 and CMake 3.22.1 in the Android SDK first.'
}
if (!(Test-Path -LiteralPath "$llamaSource\include\llama.h")) {
    New-Item -ItemType Directory -Force -Path $toolRoot | Out-Null
    if (!(Test-Path -LiteralPath $archive) -or (Get-FileHash -LiteralPath $archive).Hash -ne $archiveSha) {
        curl.exe --fail --location --retry 3 --silent --show-error --output "$archive.part" `
            "https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/$llamaVersion"
        if ($LASTEXITCODE -ne 0 -or (Get-FileHash -LiteralPath "$archive.part").Hash -ne $archiveSha) {
            throw 'Could not download or verify the pinned llama.cpp source archive'
        }
        Move-Item -LiteralPath "$archive.part" -Destination $archive -Force
    }
    tar.exe -xf $archive -C $toolRoot
    if ($LASTEXITCODE -ne 0) { throw 'Could not extract the pinned llama.cpp source archive' }
}

$cpuArch = if ($OptimizeForPoco) { 'armv8.2-a+dotprod+fp16' } else { 'portable-arm64' }
python "$PSScriptRoot\prepare_android_qwen.py" --llama-source $llamaSource --cpu-arch $cpuArch
if ($LASTEXITCODE -ne 0) { throw 'Could not prepare Android Qwen assets' }
$output = "$projectRoot\android\app\build\generated\qwen-jni\arm64-v8a"
$build = "$toolRoot\qwen-native"
$ggmlArch = ''
if ($OptimizeForPoco) {
    $build = "$toolRoot\qwen-native-poco"
    $ggmlArch = $cpuArch
}
& $cmake -S "$projectRoot\android\app\src\main\cpp" -B $build -G Ninja `
    "-DCMAKE_MAKE_PROGRAM=$ninja" "-DCMAKE_TOOLCHAIN_FILE=$toolchain" "-DLLAMA_SOURCE=$llamaSource" `
    "-DLLAMA_BUILD_COMMIT=$llamaCommit" "-DLLAMA_BUILD_NUMBER=$($llamaVersion.Substring(1))" '-DGIT_EXE=OFF' `
    "-DGGML_CPU_ARM_ARCH=$ggmlArch" `
    '-DCMAKE_BUILD_TYPE=Release' '-DANDROID_ABI=arm64-v8a' '-DANDROID_PLATFORM=android-26' '-DANDROID_STL=c++_static'
if ($LASTEXITCODE -ne 0) { throw 'Could not configure Android Qwen runtime' }
& $cmake --build $build --target medprotocol_qwen --parallel 6
if ($LASTEXITCODE -ne 0) { throw 'Could not build Android Qwen runtime' }
New-Item -ItemType Directory -Force -Path $output | Out-Null
Copy-Item -LiteralPath "$build\libmedprotocol_qwen.so" -Destination $output -Force
