param(
 [ValidateSet('check','history','offline','score','diagnose','pairs','review','summary','compare','plan','tables')][string]$Mode='check',
 [string]$Run='v025',[string]$Other='', [string[]]$Files=@(),
 [ValidateSet('development','validation','holdout','pairs','replay')][string[]]$Splits=@('development','validation','holdout','pairs','replay')
)
$ErrorActionPreference='Stop'
$env:PYTHONUTF8='1'
Push-Location (Join-Path $PSScriptRoot '../..')
try {
 $b='benchmark/v1'
 function Invoke-BenchmarkPython([string]$file,[string[]]$params=@()) {
  python -B "$b/scoring/$file.py" @params
  if($LASTEXITCODE){throw "$file failed"}
 }
 if($Mode -in 'history','review','summary','tables'){
  Invoke-BenchmarkPython protocol
  Invoke-BenchmarkPython history
  if($Mode -eq 'tables'){Invoke-BenchmarkPython tables}
  if($Mode -eq 'review'){
   Invoke-BenchmarkPython review @('build')
   Invoke-Item -LiteralPath "$b/review/index.html"
  }
  if($Mode -eq 'summary'){Invoke-BenchmarkPython review (@('summary')+$Files)}
 }elseif($Mode -eq 'check'){Invoke-BenchmarkPython protocol}
 elseif($Mode -eq 'offline'){
  if($Run -eq 'v025'){$Run='trial-'+(Get-Date -Format yyyyMMdd-HHmmss)}
  & "$b/runners/offline.ps1" -Run $Run -Splits $Splits
  Invoke-BenchmarkPython baseline @('score',$Run)
  Write-Output "Run = $Run"
 }elseif($Mode -eq 'plan'){Invoke-BenchmarkPython history;Invoke-BenchmarkPython future}
 else{
  if($Mode -eq 'compare' -and !$Other){throw 'provide -Other run id'}
  Invoke-BenchmarkPython baseline @($Mode,$Run,$Other)
 }
} finally {Pop-Location}

