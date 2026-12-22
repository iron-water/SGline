$ErrorActionPreference = 'Stop'
if ($IsWindows) {
    $jbr = Join-Path $env:ProgramFiles 'Android/Android Studio/jbr'
    $sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk'
    if (Test-Path "$jbr/bin/java.exe") { $env:JAVA_HOME = $jbr }
    if (Test-Path "$sdk/platforms/android-36") { $env:ANDROID_HOME = $sdk }
}
if (!$env:ANDROID_HOME -or !$env:JAVA_HOME) { throw 'Set ANDROID_HOME and JAVA_HOME first.' }
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:PATH = @("$env:JAVA_HOME/bin", "$HOME/.cargo/bin", "$env:ANDROID_HOME/platform-tools", "$env:ANDROID_HOME/emulator", $env:PATH) -join [IO.Path]::PathSeparator
if (!$env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME = Join-Path $HOME '.gradle' }
if (!$env:CARGO_TARGET_DIR) { $env:CARGO_TARGET_DIR = Join-Path (Split-Path -Parent $PSScriptRoot) 'build/cargo' }
