param([ValidateSet('check','offline','life','selection','paid')][string]$Mode='check',[switch]$AllowPaid,[switch]$PricesVerified,[string]$Run='cw027')
$ErrorActionPreference='Stop'
$b='benchmark/v027';$o='.local/v027'
$arg=$Mode
if($Mode -in 'selection','paid'){
    if (!$AllowPaid -or !$PricesVerified){throw 'Explicit paid selection and verified prices required'}
    $arg='--verified-'+$Mode
}
python -B "$b/prepare.py" $Mode $Run
if($LASTEXITCODE){throw 'fixtures'}
# Reuse the exact test-only compiler invocation after a v1 offline run.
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
$src=(Get-ChildItem "$b/*.kt","$o/src/*.kt").FullName
java -Xmx3g "-Dfile.encoding=UTF-8" -cp "$compiler;$reflect;$scriptlib;$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-stdlib -no-reflect -jvm-target 17 "-Xfriend-paths=$friend" -cp $cp -d "$o/lab" $src
if($LASTEXITCODE){throw 'compile'}
java -Xmx3g "-Dfile.encoding=UTF-8" -cp "$o/lab;$cp" com.k1taproject.chatwith.Trial $arg
if($LASTEXITCODE){throw 'trial failed'}
