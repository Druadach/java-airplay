[CmdletBinding()]
param(
    [switch]$SkipGradleTests
)

$ErrorActionPreference = 'Stop'

$root = $PSScriptRoot
$versionFile = Join-Path $root 'VERSION'
$launcherSourceRoot = Join-Path $root 'launcher\src'
$launcherTestRoot = Join-Path $root 'launcher\test'
$launcherResourceRoot = Join-Path $root 'launcher\resources'
$packagingRoot = Join-Path $root 'packaging'
$trayIconSource = Join-Path $packagingRoot 'tray_icon.png'
$updaterSource = Join-Path $packagingRoot 'AirPlayUpdater.cs'
$updaterProtocol = Join-Path $launcherResourceRoot 'airplay-update-protocol.txt'

function Resolve-JavaHome {
    $bundled = Join-Path $root 'jre'
    if (Test-Path -LiteralPath (Join-Path $bundled 'bin\javac.exe')) {
        return $bundled
    }
    if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
        return $env:JAVA_HOME
    }
    throw 'No JDK found: expected .\jre\bin\javac.exe or JAVA_HOME with JDK 21.'
}

$javaHome = Resolve-JavaHome
# Native AWT menu fonts: the bundled JRE ships a fontconfig.properties with a
# Chinese-capable fallback chain; apply the same file when building against an
# external JDK (CI) so the native menu font test checks the shipped config.
$fontConfigSource = Join-Path $root 'packaging\jre-fontconfig.properties'
$fontConfigDir = Join-Path $javaHome 'conf\fonts'
if ((Test-Path -LiteralPath $fontConfigSource) -and (Test-Path -LiteralPath $fontConfigDir)) {
    Copy-Item -LiteralPath $fontConfigSource -Destination (Join-Path $fontConfigDir 'fontconfig.properties') -Force
}
$javaBin = Join-Path $javaHome 'bin'
$java = Join-Path $javaBin 'java.exe'
$javac = Join-Path $javaBin 'javac.exe'
$jarTool = Join-Path $javaBin 'jar.exe'
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'

foreach ($requiredPath in @($java, $javac, $jarTool, $csc, $versionFile, $launcherSourceRoot,
        $launcherTestRoot, $launcherResourceRoot, $trayIconSource, $updaterSource, $updaterProtocol)) {
    if (-not (Test-Path -LiteralPath $requiredPath)) {
        throw "Required path does not exist: $requiredPath"
    }
}

# 1. Upstream server jars (Gradle).
if (-not $env:AIRPLAY_SKIP_GRADLE) {
    Write-Output 'Building upstream server jars with Gradle...'
    & (Join-Path $root 'gradlew.bat') :app:gstreamer:bootJar :app:ffmpeg:bootJar --console=plain
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle bootJar failed with exit code $LASTEXITCODE"
    }
    if (-not $SkipGradleTests) {
        Write-Output 'Running upstream unit tests...'
        & (Join-Path $root 'gradlew.bat') test --console=plain
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle test failed with exit code $LASTEXITCODE"
        }
    }
}

$gstreamerJar = Get-ChildItem -LiteralPath (Join-Path $root 'app\gstreamer\build\libs') -Filter 'java-airplay-gstreamer-*.jar' |
    Where-Object { $_.Name -notlike '*-plain.jar' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
$ffmpegJar = Get-ChildItem -LiteralPath (Join-Path $root 'app\ffmpeg\build\libs') -Filter 'java-airplay-ffmpeg-*.jar' |
    Where-Object { $_.Name -notlike '*-plain.jar' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $gstreamerJar -or -not $ffmpegJar) {
    throw 'Built server jars were not found under app\*\build\libs'
}
Copy-Item -LiteralPath $gstreamerJar.FullName -Destination (Join-Path $root 'java-airplay-gstreamer.jar') -Force
Copy-Item -LiteralPath $ffmpegJar.FullName -Destination (Join-Path $root 'java-airplay-ffmpeg.jar') -Force

# Windows-only distribution: drop the non-windows ffmpeg / javacpp / netty-quic natives (~150 MB).
$sevenZip = Join-Path $env:ProgramFiles '7-Zip\7z.exe'
if (Test-Path -LiteralPath $sevenZip) {
    & $sevenZip d -y (Join-Path $root 'java-airplay-ffmpeg.jar') `
            'BOOT-INF/lib/ffmpeg-*-linux-*.jar' `
            'BOOT-INF/lib/ffmpeg-*-android-*.jar' `
            'BOOT-INF/lib/ffmpeg-*-macosx-*.jar' `
            'BOOT-INF/lib/javacpp-*-linux-*.jar' `
            'BOOT-INF/lib/javacpp-*-android-*.jar' `
            'BOOT-INF/lib/javacpp-*-macosx-*.jar' `
            'BOOT-INF/lib/javacpp-*-ios-*.jar' `
            'BOOT-INF/lib/javacpp-*-windows-arm64.jar' `
            'BOOT-INF/lib/netty-codec-native-quic-*-linux-*.jar' `
            'BOOT-INF/lib/netty-codec-native-quic-*-aarch_64.jar' `
            'BOOT-INF/lib/netty-codec-native-quic-*-osx-*.jar' | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "7-Zip failed to trim the FFmpeg jar with exit code $LASTEXITCODE"
    }
    Write-Output 'Trimmed non-Windows FFmpeg natives from java-airplay-ffmpeg.jar'
} else {
    Write-Warning '7-Zip not found; java-airplay-ffmpeg.jar keeps all platform natives'
}

# 2. Launcher + updater + tests.
$patchTempRoot = Join-Path ([IO.Path]::GetTempPath()) ('airplay-build-' + [guid]::NewGuid().ToString('N'))
$launcherOutput = Join-Path $patchTempRoot 'classes-launcher'
$launcherTestOutput = Join-Path $patchTempRoot 'classes-launcher-test'
$updaterOutput = Join-Path $launcherOutput 'updater'
$nativeLauncherTestExe = Join-Path $patchTempRoot 'launcher-argument-test.exe'
$nativeUpdaterTestExe = Join-Path $patchTempRoot 'updater-transaction-test.exe'
$validationDir = Join-Path $patchTempRoot 'launcher-validation'
$validationJavaBin = Join-Path $validationDir 'jre\bin'
$candidateLauncherJar = Join-Path $patchTempRoot 'java-airplay-launcher.jar'

try {
    foreach ($directory in @($launcherOutput, $launcherTestOutput, $updaterOutput, $validationDir, $validationJavaBin)) {
        [void][IO.Directory]::CreateDirectory($directory)
    }

    & $csc -nologo -codepage:65001 -utf8output -target:winexe `
            -main:AirPlayLauncher.Update.UpdaterProgram '-r:System.Windows.Forms.dll' `
            "-out:$(Join-Path $updaterOutput 'AirPlayUpdater.exe')" $updaterSource
    if ($LASTEXITCODE -ne 0) {
        throw "Native updater compilation failed with exit code $LASTEXITCODE"
    }
    Copy-Item -LiteralPath $updaterProtocol -Destination (Join-Path $launcherOutput 'airplay-update-protocol.txt')
    Copy-Item -LiteralPath $versionFile -Destination (Join-Path $launcherOutput 'airplay-version.txt')
    $menuDir = Join-Path $launcherOutput 'menu'
    [void][IO.Directory]::CreateDirectory($menuDir)
    Copy-Item -LiteralPath $trayIconSource -Destination (Join-Path $menuDir 'tray_icon.png')

    $launcherSources = @(Get-ChildItem -LiteralPath $launcherSourceRoot -Recurse -Filter '*.java' | ForEach-Object FullName)
    & $javac --release 17 -encoding UTF-8 -d $launcherOutput $launcherSources
    if ($LASTEXITCODE -ne 0) {
        throw "Launcher compilation failed with exit code $LASTEXITCODE"
    }

    $launcherTests = @(Get-ChildItem -LiteralPath $launcherTestRoot -Recurse -Filter '*.java' | ForEach-Object FullName)
    & $javac --release 17 -encoding UTF-8 -cp $launcherOutput -d $launcherTestOutput $launcherTests
    if ($LASTEXITCODE -ne 0) {
        throw "Launcher test compilation failed with exit code $LASTEXITCODE"
    }

    & $java '-Djava.awt.headless=true' -cp "$launcherTestOutput;$launcherOutput" `
            com.github.serezhka.airplay.launcher.LauncherCoreTest
    if ($LASTEXITCODE -ne 0) {
        throw "Launcher tests failed with exit code $LASTEXITCODE"
    }

    & $java '--add-opens=java.desktop/sun.awt.windows=ALL-UNNAMED' `
            '--add-opens=java.desktop/sun.awt=ALL-UNNAMED' `
            -cp "$launcherTestOutput;$launcherOutput" `
            com.github.serezhka.airplay.launcher.NativeMenuFontTest
    if ($LASTEXITCODE -ne 0) {
        throw "Native menu font configuration tests failed with exit code $LASTEXITCODE"
    }

    & $csc -nologo -target:exe -main:AirPlayLauncher.LauncherArgumentTest `
            '-r:System.Windows.Forms.dll' "-out:$nativeLauncherTestExe" `
            (Join-Path $packagingRoot 'AirPlayReceiver.cs') `
            (Join-Path $packagingRoot 'LauncherArgumentTest.cs')
    if ($LASTEXITCODE -ne 0) {
        throw "Native launcher argument test compilation failed with exit code $LASTEXITCODE"
    }
    & $nativeLauncherTestExe
    if ($LASTEXITCODE -ne 0) {
        throw "Native launcher argument tests failed with exit code $LASTEXITCODE"
    }

    & $csc -nologo -codepage:65001 -utf8output -target:exe `
            -main:AirPlayLauncher.Update.UpdaterTransactionTest '-r:System.Windows.Forms.dll' `
            "-out:$nativeUpdaterTestExe" $updaterSource (Join-Path $packagingRoot 'UpdaterTransactionTest.cs')
    if ($LASTEXITCODE -ne 0) {
        throw "Native updater transaction test compilation failed with exit code $LASTEXITCODE"
    }
    & $nativeUpdaterTestExe
    if ($LASTEXITCODE -ne 0) {
        throw "Native updater transaction tests failed with exit code $LASTEXITCODE"
    }

    & $jarTool --create --file $candidateLauncherJar `
            --main-class com.github.serezhka.airplay.launcher.AirPlayLauncher `
            -C $launcherOutput .
    if ($LASTEXITCODE -ne 0) {
        throw "Launcher JAR packaging failed with exit code $LASTEXITCODE"
    }
    & $jarTool --list --file $candidateLauncherJar | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Launcher JAR validation failed with exit code $LASTEXITCODE"
    }

    & $java '-Djava.awt.headless=true' -cp "$launcherTestOutput;$candidateLauncherJar" `
            com.github.serezhka.airplay.launcher.LauncherCoreTest
    if ($LASTEXITCODE -ne 0) {
        throw "Packaged launcher tests failed with exit code $LASTEXITCODE"
    }

    Copy-Item -LiteralPath (Join-Path $root 'java-airplay-gstreamer.jar') `
            -Destination (Join-Path $validationDir 'java-airplay-gstreamer.jar')
    Copy-Item -LiteralPath (Join-Path $root 'java-airplay-ffmpeg.jar') `
            -Destination (Join-Path $validationDir 'java-airplay-ffmpeg.jar')
    Copy-Item -LiteralPath (Join-Path $javaBin 'javaw.exe') `
            -Destination (Join-Path $validationJavaBin 'javaw.exe')
    & $java '-Djava.awt.headless=true' -jar $candidateLauncherJar --validate `
            "--base-dir=$validationDir"
    if ($LASTEXITCODE -ne 0) {
        throw "Launcher installation validation failed with exit code $LASTEXITCODE"
    }

    Copy-Item -LiteralPath $candidateLauncherJar -Destination (Join-Path $root 'java-airplay-launcher.jar') -Force
    Write-Output "Created $(Join-Path $root 'java-airplay-gstreamer.jar')"
    Write-Output "Created $(Join-Path $root 'java-airplay-ffmpeg.jar')"
    Write-Output "Created $(Join-Path $root 'java-airplay-launcher.jar')"
} finally {
    if (Test-Path -LiteralPath $patchTempRoot) {
        $resolvedTemp = [IO.Path]::GetFullPath($patchTempRoot)
        $systemTemp = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
        if ($resolvedTemp.StartsWith($systemTemp, [StringComparison]::OrdinalIgnoreCase) -and
                [IO.Path]::GetFileName($resolvedTemp).StartsWith('airplay-build-')) {
            Remove-Item -LiteralPath $resolvedTemp -Recurse -Force
        }
    }
}
