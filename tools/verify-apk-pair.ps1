# Compare signed or unsigned APK payloads without unpacking, signing or installing.
# Baseline must be a trusted universal APK with the same OCR/PDF dependencies.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Arm64,
    [Parameter(Mandatory = $true)][string]$Universal,
    [Parameter(Mandatory = $true)][string]$Baseline
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Get-QuizApkContents {
    param([string]$Path, [string]$Label, [string[]]$Abis)
    $file = Get-Item -LiteralPath $Path
    $zip = [IO.Compression.ZipFile]::OpenRead($file.FullName)
    $sha = [Security.Cryptography.SHA256]::Create()
    # ZIP paths are case-sensitive, unlike PowerShell's default hashtables.
    $hashes = [Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal)
    try {
        foreach ($entry in $zip.Entries) {
            $name = $entry.FullName
            if (-not $entry.Name -or $name -cmatch '^META-INF/[^/]+\.(SF|RSA|DSA|EC|MF)$') { continue }
            if ($hashes.ContainsKey($name)) { throw "$Label duplicate ZIP entry: $name" }
            if ($name -cmatch '^lib/' -and $name -cnotmatch '^lib/[^/]+/[^/]+\.so$') {
                throw "$Label unexpected native library path: $name"
            }
            if ($name -cmatch '^assets/ocr/.*\.onnx$') {
                # Equal lengths alone do not prove ZIP_STORED. Both .NET Framework
                # and .NET expose the actual ZIP method on ZipArchiveEntry internally.
                $method = $entry.GetType().GetProperty('CompressionMethod', [Reflection.BindingFlags]'Instance,NonPublic,Public')
                if ($null -eq $method) { throw 'Cannot check ZIP storage method on this .NET runtime.' }
                if ([int]$method.GetValue($entry, $null) -ne 0 -or $entry.Length -ne $entry.CompressedLength) {
                    throw "$Label must store $name uncompressed for AssetManager.openFd."
                }
            }
            $stream = $entry.Open()
            try { $hashes.Add($name, [BitConverter]::ToString($sha.ComputeHash($stream))) }
            finally { $stream.Dispose() }
        }
        foreach ($name in @('AndroidManifest.xml', 'resources.arsc', 'classes.dex',
                            'assets/ocr/det.onnx', 'assets/ocr/rec.onnx', 'assets/ocr/labels.txt')) {
            if (-not $hashes.ContainsKey($name) -or $zip.GetEntry($name).Length -eq 0) {
                throw "$Label missing or empty: $name"
            }
        }
        foreach ($abi in $Abis) {
            foreach ($lib in @('libonnxruntime.so', 'libonnxruntime4j_jni.so', 'libandroidx.graphics.path.so')) {
                $name = "lib/$abi/$lib"
                if (-not $hashes.ContainsKey($name) -or $zip.GetEntry($name).Length -eq 0) {
                    throw "$Label missing or empty: $name"
                }
            }
        }
        foreach ($name in $hashes.Keys -cmatch '^lib/') {
            if ($name.Split('/')[1] -cnotin $Abis) { throw "$Label unexpected ABI: $name" }
        }
    } finally {
        $sha.Dispose()
        $zip.Dispose()
    }
    [pscustomobject]@{ Label = $Label; Bytes = $file.Length; Hashes = $hashes; Abis = $Abis }
}

function Assert-QuizApkContents {
    param($Reference, $Candidate, [string]$Pattern)
    $expected = $Reference.Hashes.Keys -cmatch $Pattern
    $actual = $Candidate.Hashes.Keys -cmatch $Pattern
    foreach ($name in $expected) {
        if (-not $Candidate.Hashes.ContainsKey($name)) { throw "$($Candidate.Label) missing: $name" }
        if ($Reference.Hashes[$name] -cne $Candidate.Hashes[$name]) {
            throw "$($Candidate.Label) differs from $($Reference.Label): $name"
        }
    }
    foreach ($name in $actual) {
        if (-not $Reference.Hashes.ContainsKey($name)) { throw "$($Candidate.Label) extra entry: $name" }
    }
}

$allAbis = @('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64')
$base = Get-QuizApkContents $Baseline 'Baseline' $allAbis
$arm = Get-QuizApkContents $Arm64 'ARM64' @('arm64-v8a')
$full = Get-QuizApkContents $Universal 'Universal' $allAbis
$pdfCount = @($base.Hashes.Keys -cmatch '^assets/com/tom_roush/').Count
if ($pdfCount -eq 0) { throw 'Baseline has no PDFBox assets.' }

# Compare every common payload, including DEX, resources, manifest and assets.
Assert-QuizApkContents $full $arm '^(?!lib/)'
Assert-QuizApkContents $base $full '^(lib/|assets/(ocr|com/tom_roush)/)'
Assert-QuizApkContents $base $arm '^(lib/arm64-v8a/|assets/(ocr|com/tom_roush)/)'

# Resource shrinking can rename ZIP entries. Match the baseline artwork by bytes.
foreach ($ext in @('webp', 'gif')) {
    $pattern = "^res/.+\.$ext$"
    $originals = @($base.Hashes.Keys -cmatch $pattern)
    $minimum = if ($ext -eq 'webp') { 4 } else { 1 }
    if ($originals.Count -lt $minimum) { throw "Baseline missing expected mascot artwork (*.$ext)." }
    $images = @($full.Hashes.Keys -cmatch $pattern | ForEach-Object { $full.Hashes[$_] })
    foreach ($name in $originals) {
        if ($base.Hashes[$name] -cnotin $images) { throw "Missing or changed artwork: $name" }
    }
}

foreach ($apk in @($base, $arm, $full)) {
    '{0,-10} {1,7:N2} MiB  {2}' -f $apk.Label, ($apk.Bytes / 1MB), ($apk.Abis -join ', ')
}
$dexCount = @($full.Hashes.Keys -cmatch '^classes\d*\.dex$').Count
"PASS: $dexCount identical DEX file(s) and all other non-native payloads across variants."
"PASS: uncompressed OCR models, labels, $pdfCount PDFBox assets, native libraries and mascot artwork match baseline SHA-256."
