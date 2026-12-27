param(
    [string]$Jdk = "",
    [string]$Sdk = "",
    [string]$Keystore = "",
    [string]$PasswordFile = "",
    [string]$KeyAlias = "quizcrate-release",
    [switch]$Online,
    [switch]$RerunTasks
)

$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
if (-not $Jdk) { $Jdk = Join-Path $projectRoot 'work/jdk-21.0.13+9' }
if (-not $Sdk) { $Sdk = Join-Path $projectRoot 'work/android-sdk' }
if (-not $Keystore) { $Keystore = Join-Path $projectRoot 'local-inputs/signing/quizcrate-release.p12' }
if (-not $PasswordFile) { $PasswordFile = Join-Path $projectRoot 'local-inputs/signing/keystore-password.txt' }
foreach ($requiredPath in @($Jdk, $Sdk, $Keystore, $PasswordFile)) {
    if (-not (Test-Path -LiteralPath $requiredPath)) { throw "Required local path missing: $requiredPath" }
}
$env:JAVA_HOME = (Resolve-Path -LiteralPath $Jdk).Path
$env:ANDROID_HOME = (Resolve-Path -LiteralPath $Sdk).Path
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = Join-Path $projectRoot 'work/gradle-user-home'
$env:ANDROID_USER_HOME = Join-Path $projectRoot 'work/android-user-home'
$buildTools = Join-Path $env:ANDROID_HOME 'build-tools/36.0.0'
$gradle = Join-Path $projectRoot 'android/gradlew.bat'
$buildFile = Get-Content -LiteralPath (Join-Path $projectRoot 'android/app/build.gradle.kts') -Raw
$versionMatch = [regex]::Match($buildFile, 'versionName\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+)"')
if (-not $versionMatch.Success) { throw 'Expected a numeric major.minor.patch versionName.' }
$version = $versionMatch.Groups[1].Value
$codeMatch = [regex]::Match($buildFile, '(?m)^\s*versionCode\s*=\s*(\d+)\s*$')
if (-not $codeMatch.Success) { throw 'Expected a numeric versionCode.' }
$versionCode = $codeMatch.Groups[1].Value
$releaseDir = Join-Path $projectRoot "outputs/releases/$version"
$runDir = Join-Path $projectRoot ('work/release-build-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
$apkDir = Join-Path $projectRoot 'android/app/build/outputs/apk/release'
$variants = @(
    @{ Name = 'arm64-v8a'; Abis = @('arm64-v8a') }
    @{ Name = 'universal'; Abis = @('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64') }
)
foreach ($variant in $variants) {
    $variant.FileName = "Quizcrate-$version-$($variant.Name).apk"
    $variant.Unsigned = Join-Path $apkDir "app-$($variant.Name)-release-unsigned.apk"
    $variant.Signed = Join-Path $runDir $variant.FileName
    $variant.Target = Join-Path $releaseDir $variant.FileName
    foreach ($path in @($variant.Target, ($variant.Target + '.sha256'))) {
        if (Test-Path -LiteralPath $path) { throw "Refusing to overwrite existing release: $path" }
    }
}
New-Item -ItemType Directory -Path $runDir | Out-Null
New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null

function Invoke-LoggedNative {
    param([string]$Command, [string[]]$Arguments, [string]$LogPath)
    $savedPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $Command @Arguments *> $LogPath
        $nativeExit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $savedPreference
    }
    if ($nativeExit -ne 0) { throw "Native command failed ($nativeExit). See $LogPath" }
}

$gradleArgs = @('--project-dir', (Join-Path $projectRoot 'android'), '--no-daemon',
    '-Pkotlin.incremental=false', '-Pksp.incremental=false',
    ':app:testReleaseUnitTest', ':app:assembleRelease', ':app:lintRelease')
if (-not $Online) { $gradleArgs += '--offline' }
if ($RerunTasks) { $gradleArgs += '--rerun-tasks' }
Write-Output "Building and checking release $version..."
Invoke-LoggedNative -Command $gradle -Arguments $gradleArgs -LogPath (Join-Path $runDir 'build.log')

# Archive the exact R8 mapping privately for later stack-trace retracing.
$mapping = Join-Path $projectRoot 'android/app/build/outputs/mapping/release/mapping.txt'
Copy-Item -LiteralPath $mapping -Destination (Join-Path $runDir 'mapping.txt')
$metadata = Get-Content -LiteralPath (Join-Path $apkDir 'output-metadata.json') -Raw | ConvertFrom-Json
$expectedOutputs = $variants | ForEach-Object { Split-Path -Leaf $_.Unsigned }
if ((($metadata.elements.outputFile | Sort-Object) -join ',') -cne (($expectedOutputs | Sort-Object) -join ',')) {
    throw 'Expected exactly the ARM64 and universal APKs from the current build.'
}
foreach ($variant in $variants) {
    if (-not (Test-Path -LiteralPath $variant.Unsigned -PathType Leaf)) {
        throw "Unsigned release APK was not produced: $($variant.Unsigned)"
    }
}

$signerDigest = $null
foreach ($variant in $variants) {
    $name = $variant.Name
    $signed = $variant.Signed
    $aligned = Join-Path $runDir "$name-aligned-unsigned.apk"
    $signatureLog = Join-Path $runDir "$name-signature.log"
    $badgingLog = Join-Path $runDir "$name-badging.log"
    Invoke-LoggedNative -Command (Join-Path $buildTools 'zipalign.exe') -Arguments @('-P', '16', '4', $variant.Unsigned, $aligned) -LogPath (Join-Path $runDir "$name-align.log")
    Invoke-LoggedNative -Command (Join-Path $buildTools 'apksigner.bat') -Arguments @('sign', '--ks', (Resolve-Path -LiteralPath $Keystore).Path,
        '--ks-type', 'PKCS12', '--ks-key-alias', $KeyAlias,
        '--ks-pass', ('file:' + (Resolve-Path -LiteralPath $PasswordFile).Path),
        '--v4-signing-enabled', 'false', '--out', $signed, $aligned) -LogPath (Join-Path $runDir "$name-sign.log")
    Invoke-LoggedNative -Command (Join-Path $buildTools 'apksigner.bat') -Arguments @('verify', '--verbose', '--print-certs', $signed) -LogPath $signatureLog
    Invoke-LoggedNative -Command (Join-Path $buildTools 'zipalign.exe') -Arguments @('-c', '-P', '16', '4', $signed) -LogPath (Join-Path $runDir "$name-alignment-check.log")
    Invoke-LoggedNative -Command (Join-Path $buildTools 'aapt.exe') -Arguments @('dump', 'badging', $signed) -LogPath $badgingLog

    $signature = Get-Content -LiteralPath $signatureLog -Raw
    $signers = [regex]::Matches($signature, '(?im)^Signer #\d+ certificate SHA-256 digest:\s*([a-f0-9]{64})\s*$')
    if ($signers.Count -ne 1) { throw "Expected a single signing certificate for $name. See $signatureLog" }
    $digest = $signers[0].Groups[1].Value
    if ($signerDigest -and $signerDigest -ne $digest) { throw 'Release APK signing certificates differ.' }
    $signerDigest = $digest

    $badging = Get-Content -LiteralPath $badgingLog -Raw
    if ($badging -match '(?m)^application-debuggable') { throw "Release APK is unexpectedly debuggable: $name" }
    $package = [regex]::Match($badging, "(?m)^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'")
    if (-not $package.Success -or $package.Groups[1].Value -cne 'com.offlinequiz.app' -or
        $package.Groups[2].Value -ne $versionCode -or $package.Groups[3].Value -ne $version) {
        throw "Unexpected package or version for $name. See $badgingLog"
    }
    $nativeCode = [regex]::Match($badging, '(?m)^native-code: (.*)$').Groups[1].Value
    $abis = [regex]::Matches($nativeCode, "'([^']+)'") | ForEach-Object { $_.Groups[1].Value }
    if ((($abis | Sort-Object) -join ',') -cne (($variant.Abis | Sort-Object) -join ',')) {
        throw "Unexpected native ABIs for $name. See $badgingLog"
    }
    $variant.Sha256 = (Get-FileHash -LiteralPath $signed -Algorithm SHA256).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText(($signed + '.sha256'), ($variant.Sha256 + '  ' + $variant.FileName + [char]10), [Text.Encoding]::ASCII)
}

# Only copy verified pairs. Refuse overwrites even if a file appeared during the build.
$artifacts = foreach ($variant in $variants) {
    [IO.File]::Copy($variant.Signed, $variant.Target, $false)
    [IO.File]::Copy(($variant.Signed + '.sha256'), ($variant.Target + '.sha256'), $false)
    [ordered]@{ variant = $variant.Name; apk = $variant.Target; bytes = (Get-Item -LiteralPath $variant.Target).Length; sha256 = $variant.Sha256 }
}
$result = [ordered]@{ version = $version; versionCode = [int]$versionCode; artifacts = $artifacts; logs = $runDir }
$json = $result | ConvertTo-Json -Depth 4
$json | Set-Content -LiteralPath (Join-Path $runDir 'result.json') -Encoding UTF8
$json
