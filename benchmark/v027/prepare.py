"""Build test-only copies of the historical fixtures. Never modify the v1 runner or archives."""
import sys, shutil
sys.path.insert(0,'benchmark/v1/scoring')
from baseline import *
import future

out=Path('.local/v027')
src=out/'src'
src.mkdir(parents=True,exist_ok=True)
mode=sys.argv[1]
write(src/'Tools.kt',read(WORK/'src/Tools.kt').replace('.local/benchmark-v1','.local/v027').replace('Bench::','Trial::'))
transport=read('benchmark/Paid.kt').split('private val facts=listOf(')[0]
transport=transport.replace('count<200','count<280').replace('minOf(2048,j.optInt','minOf(4096,j.optInt').replace('bytes.size<=16000','bytes.size<=30000')
write(src/'Transport.kt',transport.replace('private class Meter','internal class Meter').replace('private class Scenario','internal class Scenario'))
write(src/'Ops.kt',read('benchmark/r2/Ops.kt'))
write(src/'Blind.kt',read('benchmark/r2/Blind.kt').split('suspend fun blind(')[0])
with zipfile.ZipFile('benchmark/reliability025.zip') as z:
 for name in ('track','cases','corpus','gold','version'):
  (out/name).write_bytes(z.read(name))
cache=Path('.local/r2/vectors')
if cache.exists() and cache.stat().st_size==20480000 and all((cache.parent/n).read_bytes()==(out/n).read_bytes() for n in ('corpus','version')):
 shutil.copyfile(cache,out/'vectors')
fixtures=Path('benchmark/v027')
for name,h in json.loads(read(fixtures/'freeze.json')).items():
 path=(fixtures if (fixtures/name).exists() else out)/name
 assert sha(path.read_bytes().replace(b'\r\n',b'\n'))==h,name
life=read('benchmark/r2/Life.kt')
life=life.replace('"batches" to', '"conflicts" to b.ledger.value.conflicts.size,"pendingEnd" to b.ledger.value.end,"batches" to')
write(src/'Life.kt',life)
if mode=='paid':
 assert not (out/'live.jsonl').exists()
 future.raw=lambda _:raw(sys.argv[2])
 items=list(future.plan())
 future.validate(items)
 save(out/'plan.jsonl',items)
