# Run in PowerShell 7 on Windows x64. Use a complete Windows JDK 24 with jpackage and NSIS 3.
param([string]$Jdk = $env:JAVA_HOME, [string]$Makensis = 'makensis.exe', [string[]]$GradleArgs = @())
$ErrorActionPreference = 'Stop'
$version = '0.2.5'
$root = Split-Path $PSScriptRoot
$dest = "$PSScriptRoot\build\distributions"
$base = "$dest\ChatWith-$version-windows-x64"
$stage = "$PSScriptRoot\build\image-$([guid]::NewGuid())"
$image = "$stage\ChatWith"
Push-Location $root
try {
    & .\gradlew.bat @GradleArgs :desktop:installDist
    if ($LASTEXITCODE) { throw 'Gradle failed' }
    & "$Jdk\bin\jpackage.exe" --type app-image --dest $stage --name ChatWith --app-version $version `
        --vendor K1TAproject --icon "$PSScriptRoot\packaging\ChatWith.ico" `
        --input "$PSScriptRoot\build\install\desktop\lib" --main-jar "desktop-$version.jar" `
        --main-class com.k1taproject.chatwith.MainKt --java-options '-Dfile.encoding=UTF-8' `
        --java-options '--enable-native-access=ALL-UNNAMED' `
        --add-modules java.desktop,java.sql,java.management,java.naming,java.net.http,jdk.crypto.ec,jdk.unsupported,jdk.charsets,jdk.accessibility,jdk.localedata `
        --jlink-options '--strip-debug --no-header-files --no-man-pages --include-locales=en,zh'
    if ($LASTEXITCODE) { throw 'jpackage failed' }
    # The Java runtime artifact includes native binaries for every OS and debug symbols.
    # Trim only the staged copy. Both distributions use this same Windows x64 image.
    $ort = Get-ChildItem -Path "$image\app\onnxruntime-*.jar" -File
    $zip = [System.IO.Compression.ZipFile]::Open($ort.FullName, 'Update')
    try {
        foreach ($entry in @($zip.Entries)) {
            if ($entry.FullName -like 'ai/onnxruntime/native/*' -and
                $entry.FullName -notlike 'ai/onnxruntime/native/win-x64/*.dll') {
                $entry.Delete()
            }
        }
        if (!$zip.GetEntry('ai/onnxruntime/native/win-x64/onnxruntime.dll')) { throw 'Missing x64 ORT' }
    } finally { $zip.Dispose() }
    New-Item -ItemType Directory -Force $dest | Out-Null
    $list = "$stage\uninstall.nsh"
    $files = Get-ChildItem -LiteralPath $image -Recurse -Force | Sort-Object FullName -Descending
    $remove = foreach ($file in $files) {
        $op = if ($file.PSIsContainer) { 'RMDir' } else { 'Delete' }
        $op + ' "$INSTDIR' + $file.FullName.Substring($image.Length) + '"'
    }
    $remove | Set-Content -Encoding utf8BOM $list
    & $Makensis /V2 "/DVERSION=$version" "/DOUTPUT=$base.exe" "/DIMAGE=$image" "/DREMOVE_LIST=$list" "$PSScriptRoot\packaging\installer.nsi"
    if ($LASTEXITCODE) { throw 'NSIS failed' }
    Compress-Archive -Path $image -DestinationPath "$base.zip" -Force
    Get-FileHash "$base.exe","$base.zip"
} finally {
    Pop-Location
}
