param(
    [string]$SdkRoot = $env:ANDROID_HOME,
    [string]$BuildToolsVersion = '35.0.0'
)

$ErrorActionPreference = 'Stop'

function Invoke-Tool {
    param([string]$Program, [string[]]$Arguments)
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Program exited with code $LASTEXITCODE"
    }
}

if (-not $SdkRoot) {
    $SdkRoot = $env:ANDROID_SDK_ROOT
}
if (-not $SdkRoot) {
    $SdkRoot = Join-Path $PSScriptRoot '.sdk'
}
$SdkRoot = (Resolve-Path -LiteralPath $SdkRoot).Path

$platform = Join-Path $SdkRoot 'platforms/android-35/android.jar'
if (-not (Test-Path -LiteralPath $platform)) {
    $platform = Join-Path $SdkRoot 'android-35/android.jar'
}
$tools = Join-Path $SdkRoot "build-tools/$BuildToolsVersion"
if ($BuildToolsVersion -eq '35.0.0' -and -not (Test-Path -LiteralPath $tools)) {
    $tools = Join-Path $SdkRoot 'android-15'
}
if (-not (Test-Path -LiteralPath $platform) -or -not (Test-Path -LiteralPath (Join-Path $tools 'aapt2.exe'))) {
    throw "Install Android SDK Platform 35 and Build-Tools $BuildToolsVersion, then pass -SdkRoot."
}

$aapt = Join-Path $tools 'aapt2.exe'
$zipalign = Join-Path $tools 'zipalign.exe'
$signer = Join-Path $tools 'lib/apksigner.jar'
$d8 = Join-Path $tools 'lib/d8.jar'
$lambdaStubs = Join-Path $tools 'core-lambda-stubs.jar'
$source = Join-Path $PSScriptRoot 'app/src/main'
$build = (New-Item -ItemType Directory -Force -Path (Join-Path $PSScriptRoot 'build')).FullName
$work = (New-Item -ItemType Directory -Path (Join-Path $build ([guid]::NewGuid().ToString('N')))).FullName
$classes = (New-Item -ItemType Directory -Path (Join-Path $work 'classes')).FullName
$dex = (New-Item -ItemType Directory -Path (Join-Path $work 'dex')).FullName
$generated = (New-Item -ItemType Directory -Path (Join-Path $work 'generated')).FullName
$keys = (New-Item -ItemType Directory -Force -Path (Join-Path $PSScriptRoot '.signing')).FullName
$keystore = Join-Path $keys 'counter.p12'
$password = Join-Path $keys 'keystore.password'

try {
    $compiled = Join-Path $work 'compiled-resources.zip'
    $unsigned = Join-Path $work 'unsigned.apk'
    $aligned = Join-Path $work 'aligned.apk'
    $signed = Join-Path $work 'signed.apk'
    $classJar = Join-Path $work 'classes.jar'
    $javaSources = @(Get-ChildItem -LiteralPath (Join-Path $source 'java') -Recurse -Filter '*.java' |
        ForEach-Object FullName)

    Invoke-Tool $aapt @('compile', '--dir', (Join-Path $source 'res'), '-o', $compiled)
    Invoke-Tool $aapt @('link', '-I', $platform, '--manifest', (Join-Path $source 'AndroidManifest.xml'),
        '--java', $generated, '-o', $unsigned, $compiled)
    $javaSources += @(Get-ChildItem -LiteralPath $generated -Recurse -Filter '*.java' | ForEach-Object FullName)
    Invoke-Tool 'javac' (@('-source', '8', '-target', '8', '-Xlint:-options', '-encoding', 'UTF-8',
        '-bootclasspath', "$lambdaStubs;$platform", '-d', $classes) + $javaSources)
    Invoke-Tool 'jar' @('cf', $classJar, '-C', $classes, '.')
    Invoke-Tool 'java' @('-cp', $d8, 'com.android.tools.r8.D8', '--release', '--min-api', '26',
        '--lib', $platform, '--output', $dex, $classJar)
    Invoke-Tool 'jar' @('uf', $unsigned, '-C', $dex, 'classes.dex')
    Invoke-Tool $zipalign @('-f', '-P', '16', '4', $unsigned, $aligned)

    if (-not (Test-Path -LiteralPath $keystore)) {
        if (-not (Test-Path -LiteralPath $password)) {
            $random = [byte[]]::new(32)
            $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
            try {
                $rng.GetBytes($random)
                [System.IO.File]::WriteAllText($password, [Convert]::ToBase64String($random))
            } finally {
                $rng.Dispose()
            }
        }
        Invoke-Tool 'keytool' @('-genkeypair', '-storetype', 'PKCS12', '-keystore', $keystore,
            '-storepass:file', $password, '-alias', 'simple-counter', '-keyalg', 'RSA', '-keysize', '3072',
            '-validity', '10000', '-dname', 'CN=Simple Counter', '-noprompt')
    }
    if (-not (Test-Path -LiteralPath $password)) {
        throw 'The existing signing key requires its original keystore.password file.'
    }

    Invoke-Tool 'java' @('-jar', $signer, 'sign', '--ks', $keystore, '--ks-key-alias', 'simple-counter',
        '--ks-pass', "file:$password", '--v4-signing-enabled', 'false', '--out', $signed, $aligned)
    Invoke-Tool 'java' @('-jar', $signer, 'verify', '--verbose', $signed)
    Invoke-Tool $zipalign @('-c', '-P', '16', '4', $signed)
    $output = Join-Path $PSScriptRoot 'SimpleCounter.apk'
    Copy-Item -LiteralPath $signed -Destination $output -Force
    Write-Output $output
} finally {
    $resolvedWork = (Resolve-Path -LiteralPath $work).Path
    if ((Split-Path -Parent $resolvedWork) -eq $build) {
        Remove-Item -LiteralPath $resolvedWork -Recurse -Force
    }
}
