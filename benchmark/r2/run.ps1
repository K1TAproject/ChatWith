param([ValidateSet("blind","ops","life","perf","paid","history","score","replay","compile","diagnose","android","control","burst","burstAndroid","follow")][string]$Mode="history",[switch]$AllowPaid,[string]$Serial="emulator-5582")
$ErrorActionPreference="Stop"
if($Mode -eq 'paid' -and !$AllowPaid){throw 'Requires -AllowPaid'}
$env:PYTHONUTF8='1'
$o='.local/r2'
$b='benchmark/r2'
New-Item -ItemType Directory -Force $o | Out-Null
if($Mode -eq "history"){python "$b/history.py";exit $LASTEXITCODE}
if($Mode -in 'score','replay','diagnose'){python "$b/report.py" $Mode;exit $LASTEXITCODE}
if($Mode -in "paid","control"){
    if(!(Test-Path "$o/version") -or !(Test-Path "$o/vectors") -or (Get-Item "$o/vectors").Length -ne 20480000){throw 'Run blind first'}
}
if($Mode -eq 'paid' -and (Test-Path "$o/live.jsonl")){throw 'Existing live receipts are protected'}
python "$b/fixture.py"
if($LASTEXITCODE){throw 'fixture'}
if($Mode -in "android","burstAndroid"){& "$b/android.ps1" -Burst:($Mode -eq "burstAndroid") -Serial $Serial -Apk .local/v025/ChatWith-0.2.5.apk;exit $LASTEXITCODE}
if(!(Test-Path ".local/bench025/cp")){
    & .\gradlew.bat -I benchmark/bench.gradle :desktop:benchCp
    if($LASTEXITCODE){throw 'classpath'}
}
$cp=Get-Content ".local/bench025/cp" -Raw
# Test-only Kotlin compiler and friend paths. No changes to production source sets.
$cache=if($env:GRADLE_USER_HOME){$env:GRADLE_USER_HOME}else{"$HOME/.gradle"}
$libs="$cache/caches/modules-2/files-2.1"
function Find-Jar($module,$name,$v) {
    (Get-ChildItem "$libs/$module/$name/$v" -Recurse -Filter "$name-$v.jar" -ErrorAction SilentlyContinue|Select-Object -First 1).FullName
}
$compiler=Find-Jar org.jetbrains.kotlin kotlin-compiler-embeddable 2.2.21
if(!$compiler){$compiler=(Get-ChildItem .local/v013/maven -Recurse -Filter 'kotlin-compiler-embeddable-2.2.21.jar'|Select-Object -First 1).FullName}
$reflect=Find-Jar org.jetbrains.kotlin kotlin-reflect 1.6.10
$scriptlib=Find-Jar org.jetbrains.kotlin kotlin-script-runtime 2.2.21
$test=Find-Jar org.jetbrains.kotlinx kotlinx-coroutines-test-jvm 1.10.2
$cp="$cp;$test"
$friend=(Resolve-Path shared/build/libs/shared-jvm.jar).Path+','+(Resolve-Path desktop/build/classes/kotlin/main).Path
$env:PYTHONDONTWRITEBYTECODE='1'
python "$b/cases.py"
if((Get-FileHash "$o/cases").Hash -ne "519caab3790222f162c01b0964a73d7ae44f26b5c465974c8a4610a0251506aa"){throw 'unexpected cases'}
if($Mode -in "life","compile"){
python "$b/life.py"
if((Get-FileHash "$o/track").Hash -ne "0bca8be50ca481982319c7058879545fac43154453bc557ebcbd65fd8ec827cf"){throw 'unexpected timeline'}
}
if($Mode -eq "compile"){
python "$b/prepare.py"
if($LASTEXITCODE){throw 'prepare'}
$src=(Get-ChildItem "$b/*.kt","$o/src/*.kt").FullName
java -Xmx3g "-Dfile.encoding=UTF-8" -cp "$compiler;$reflect;$scriptlib;$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-stdlib -no-reflect -jvm-target 17 "-Xfriend-paths=$friend" -cp $cp -d "$o/lab" $src
if($LASTEXITCODE){throw 'compile'}
exit 0
}
$env:CW_R2_PAID=if($Mode -eq 'paid' -and $AllowPaid){'YES'}else{'NO'}
java -Xmx3g "-Dfile.encoding=UTF-8" -cp "$o/lab;$cp" com.k1taproject.chatwith.Baseline $Mode
exit $LASTEXITCODE
