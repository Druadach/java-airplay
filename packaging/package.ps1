[CmdletBinding()]
param(
    [string]$JreDir = '',
    [string]$GstreamerDir = '',
    [switch]$SkipInstaller,
    [switch]$SkipPortable
)

$ErrorActionPreference = 'Stop'

$packagingRoot = $PSScriptRoot
$root = Split-Path -Parent $packagingRoot
$version = (Get-Content -LiteralPath (Join-Path $root 'VERSION') -Raw).Trim()
$stageRoot = Join-Path $packagingRoot 'stage'
$stage = Join-Path $stageRoot 'AirPlay接收器'
$dist = Join-Path $packagingRoot 'dist'
$jre = if ($JreDir) { $JreDir } else { Join-Path $root 'jre' }
$gstreamer = if ($GstreamerDir) { $GstreamerDir } else { Join-Path $root 'gstreamer' }
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'

$javaHome = if (Test-Path -LiteralPath (Join-Path $jre 'bin\jar.exe')) { $jre } elseif ($env:JAVA_HOME) { $env:JAVA_HOME } else { $jre }
$jarTool = Join-Path $javaHome 'bin\jar.exe'

foreach ($requiredPath in @($jre, $gstreamer, $csc, $jarTool,
        (Join-Path $root 'java-airplay-gstreamer.jar'),
        (Join-Path $root 'java-airplay-ffmpeg.jar'),
        (Join-Path $root 'java-airplay-launcher.jar'),
        (Join-Path $root 'application.properties'),
        (Join-Path $root 'run_airplay_gui.bat'),
        (Join-Path $root 'run_airplay_server.bat'))) {
    if (-not (Test-Path -LiteralPath $requiredPath)) {
        throw "Required path does not exist: $requiredPath (run build_patch.ps1 first)"
    }
}

if (Test-Path -LiteralPath $stage) {
    Remove-Item -LiteralPath $stage -Recurse -Force
}
[void][IO.Directory]::CreateDirectory($stage)
[void][IO.Directory]::CreateDirectory($dist)

Write-Output 'Staging runtime, jars and launcher...'
Copy-Item -LiteralPath $jre -Destination (Join-Path $stage 'jre') -Recurse
Copy-Item -LiteralPath $gstreamer -Destination (Join-Path $stage 'gstreamer') -Recurse
foreach ($file in @('java-airplay-gstreamer.jar', 'java-airplay-ffmpeg.jar', 'java-airplay-launcher.jar',
        'application.properties', 'run_airplay_gui.bat', 'run_airplay_server.bat',
        'README.md', 'README.zh-CN.md', 'LICENSE')) {
    $source = Join-Path $root $file
    if (Test-Path -LiteralPath $source) {
        Copy-Item -LiteralPath $source -Destination (Join-Path $stage $file) -Force
    }
}

$manifest = Get-Content -LiteralPath (Join-Path $root 'build\windows-jars.json') -Raw | ConvertFrom-Json
if ($manifest.version -cne $version) { throw 'Rebuild jars for the current VERSION' }
foreach ($backend in @('gstreamer', 'ffmpeg', 'launcher')) {
    $name = "java-airplay-$backend.jar"
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $stage $name)).Hash -ne $manifest.jars.$name) {
        throw "Rebuild required: $name does not match the tested build"
    }
}

& $csc -nologo -codepage:65001 -utf8output -target:winexe -optimize+ `
        "-out:$(Join-Path $stage 'AirPlayReceiver.exe')" `
        "-win32icon:$(Join-Path $packagingRoot 'airplay.ico')" `
        (Join-Path $packagingRoot 'AirPlayReceiver.cs')
if ($LASTEXITCODE -ne 0) {
    throw "Native launcher compilation failed with exit code $LASTEXITCODE"
}

$stageJava = Join-Path $stage 'jre\bin\java.exe'
$launcher = Join-Path $stage 'java-airplay-launcher.jar'
$javacTool = Join-Path $javaHome 'bin\javac.exe'
if (-not (Test-Path -LiteralPath $javacTool) -and $env:JAVA_HOME) {
    $javacTool = Join-Path $env:JAVA_HOME 'bin\javac.exe'
}
if (-not (Test-Path -LiteralPath $javacTool)) {
    throw 'A JDK (javac.exe) is required to compile NativeMenuFontTest.'
}
& $stageJava '-Djava.awt.headless=true' -jar $launcher --validate --stage "--base-dir=$stage" "--expected-version=$version"
if ($LASTEXITCODE -ne 0) { throw 'Staged application validation failed' }

$fontTest = Join-Path $root 'launcher\test\com\github\serezhka\airplay\launcher\NativeMenuFontTest.java'
$fontClasses = Join-Path $root 'build\font-test'
[void][IO.Directory]::CreateDirectory($fontClasses)
& $javacTool --release 17 -encoding UTF-8 -cp $launcher -d $fontClasses $fontTest
if ($LASTEXITCODE -ne 0) { throw 'Font test compilation failed' }
& $stageJava '--add-opens=java.desktop/sun.awt.windows=ALL-UNNAMED' '--add-opens=java.desktop/sun.awt=ALL-UNNAMED' `
        -cp "$fontClasses;$launcher" com.github.serezhka.airplay.launcher.NativeMenuFontTest
if ($LASTEXITCODE -ne 0) { throw 'Staged runtime font test failed' }

if (-not $SkipInstaller) {
    $iscc = Join-Path $env:LOCALAPPDATA 'Programs\Inno Setup 6\ISCC.exe'
    if (-not (Test-Path -LiteralPath $iscc)) {
        $iscc = Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6\ISCC.exe'
    }
    if (-not (Test-Path -LiteralPath $iscc)) {
        throw 'Inno Setup 6 (ISCC.exe) was not found.'
    }
    Push-Location $packagingRoot
    try {
        & $iscc /Qp (Join-Path $packagingRoot 'installer.iss')
        if ($LASTEXITCODE -ne 0) {
            throw "Inno Setup compilation failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }
}

if (-not $SkipPortable) {
    $sevenZip = Join-Path $env:ProgramFiles '7-Zip\7z.exe'
    if (-not (Test-Path -LiteralPath $sevenZip)) {
        $sevenZip = (Get-Command 7z -ErrorAction SilentlyContinue).Source
    }
    if (-not $sevenZip) {
        throw '7-Zip (7z.exe) was not found.'
    }
    $portableZip = Join-Path $dist "AirPlayReceiver_Portable_$version.zip"
    if (Test-Path -LiteralPath $portableZip) {
        Remove-Item -LiteralPath $portableZip -Force
    }
    Push-Location $stageRoot
    try {
        # -mcu=on: UTF-8 entry names with the 0x800 flag; java.util.zip (JDK 18+) rejects
        # non-UTF-8 CEN headers, which broke the in-app auto update before.
        & $sevenZip a -tzip -mx=7 -mcu=on $portableZip 'AirPlay接收器'
        if ($LASTEXITCODE -ne 0) {
            throw "7-Zip failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }
    & $jarTool tf $portableZip > $null
    if ($LASTEXITCODE -ne 0) {
        throw 'Portable zip is not readable by java.util.zip; rebuild with -mcu=on'
    }
    & $stageJava '-Djava.awt.headless=true' -jar $launcher --validate "--base-dir=$stage" "--archive=$portableZip"
    if ($LASTEXITCODE -ne 0) { throw 'Portable update extraction failed' }
    Write-Output "Created $portableZip"
}
