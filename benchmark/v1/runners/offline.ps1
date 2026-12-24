param([string[]]$Splits=@('development','validation','holdout','pairs','replay'),[string]$Run='trial')
$ErrorActionPreference='Stop'
$b='benchmark/v1'; $o='.local/benchmark-v1'
if($Run -eq 'v025' -or $Run -notmatch '^[a-zA-Z0-9_-]+$'){throw 'run id'}
$dest="$o/$Run.raw.jsonl"
if((Test-Path $dest) -or (Test-Path "$o/trial.jsonl")){throw 'choose a new run id and preserve any interrupted trial.jsonl'}
python -B "$b/runners/prepare.py"
if($LASTEXITCODE){throw 'validation'}
$repo=@()
if(Test-Path '.local/v020/cache.gradle'){$repo=@('-I','.local/v020/cache.gradle')}
& .\gradlew.bat --offline @repo -I benchmark/bench.gradle :desktop:benchCp;if($LASTEXITCODE){throw 'classpath'}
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
$src=(Get-ChildItem "$b/runners/*.kt","$o/src/*.kt").FullName
java -Xmx3g "-Dfile.encoding=UTF-8" -cp "$compiler;$reflect;$scriptlib;$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-stdlib -no-reflect -jvm-target 17 "-Xfriend-paths=$friend" -cp $cp -d "$o/lab" $src
if($LASTEXITCODE){throw 'compile'}
java -Xmx3g "-Dfile.encoding=UTF-8" -cp "$o/lab;$cp" com.k1taproject.chatwith.Bench @Splits
if($LASTEXITCODE){throw 'offline trial failed'}
Copy-Item -LiteralPath "$b/datasets/sha256.json" -Destination "$o/$Run.protocol.json"
Move-Item -LiteralPath "$o/trial.jsonl" -Destination $dest
