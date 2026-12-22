param([ValidateSet('offline','checks','perf','paid','follow-paid','score','reference','reference025','build')][string]$Mode='offline')
$ErrorActionPreference='Stop'
$o='.local/bench025'
if($Mode -eq 'reference'){ python benchmark/report.py --reference;exit $LASTEXITCODE }
if($Mode -eq 'reference025'){ python benchmark/report.py --reference025;exit $LASTEXITCODE }
if($Mode -eq 'score'){ python benchmark/report.py;exit $LASTEXITCODE }
python benchmark/data.py
if($LASTEXITCODE){throw 'fixtures'}
if($Mode -eq 'build' -or !(Test-Path "$o/cp")){
    & .\gradlew.bat -I benchmark/bench.gradle :desktop:benchCp
    if($LASTEXITCODE){throw 'classpath'}
    if($Mode -eq 'build'){exit 0}
}
$cp=Get-Content "$o/cp" -Raw
if($Mode -eq 'perf'){
    java -Xmx2g "-Dfile.encoding=UTF-8" -cp $cp com.k1taproject.chatwith.ScaleWindows
    exit $LASTEXITCODE
}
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
python benchmark/bubbles.py
python benchmark/virtual.py
if($LASTEXITCODE){throw 'virtual fixture'}
$src=(Get-ChildItem benchmark/*.kt,"$o/virtual/*.kt").FullName
java -Xmx2g "-Dfile.encoding=UTF-8" -cp "$compiler;$reflect;$scriptlib;$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-stdlib -no-reflect -jvm-target 17 "-Xfriend-paths=$friend" -cp $cp -d "$o/tests" $src
if($LASTEXITCODE){throw 'compile'}
java -Xmx2g "-Dfile.encoding=UTF-8" -cp "$o/tests;$cp" com.k1taproject.chatwith.Baseline $Mode
exit $LASTEXITCODE
