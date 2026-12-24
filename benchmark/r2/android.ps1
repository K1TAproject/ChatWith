param([Parameter(Mandatory)][string]$Serial,[Parameter(Mandatory)][string]$Apk,[switch]$Burst)
$ErrorActionPreference='Stop'
if ($Serial -notmatch '^emulator-\d+$') { throw 'Use an isolated emulator' }
$path='/data/local/tmp/cwr2'
$out='.local/r2'
function Invoke-Bridge { & "$env:ANDROID_HOME/platform-tools/adb.exe" -s $Serial @args; if($LASTEXITCODE){ throw 'adb failed' } }
$folder=Resolve-Path app/build/tmp/kotlin-classes/debugAndroidTest
$classes=Get-ChildItem $folder -Include 'Stress*.class','Synthetic.class' -Recurse
if(!$classes){ throw 'Compile androidTest Kotlin first' }
& "$env:ANDROID_HOME/build-tools/35.0.0/d8.bat" --min-api 34 --output $out $classes.FullName
if($LASTEXITCODE) { throw 'd8 failed' }
Invoke-Bridge shell mkdir -p $path
Invoke-Bridge shell "cd $path && chmod 644 base.apk classes.dex 2>/dev/null || true"
Invoke-Bridge push $Apk "$path/base.apk"
python -c "import zipfile,sys,pathlib;z=zipfile.ZipFile(sys.argv[1]); [pathlib.Path(sys.argv[2],i.split('/')[-1]).write_bytes(z.read(i)) for i in z.namelist() if i.startswith('lib/x86_64/libonnx')]" $Apk $out
foreach($file in @('notes','queries','classes.dex','libonnxruntime.so','libonnxruntime4j_jni.so')) {
    Invoke-Bridge push "$out/$file" "$path/$file"
}
$arg=if($Burst){"burst"}else{""}
$filename=if($Burst){"burstAndroid"}else{"android"}
Invoke-Bridge shell "cd $path && chmod 444 classes.dex base.apk && LD_LIBRARY_PATH=$path CLASSPATH=$path/classes.dex:$path/base.apk app_process /system/bin com.k1taproject.chatwith.StressAndroid $arg"
Invoke-Bridge pull "$path/$filename.tsv" $out
