"""Build test-only copies of the historical fixtures. Never modify the v1 runner or archives."""
import sys, shutil
sys.path.insert(0,'benchmark/v1/scoring')
from baseline import *
import future

out=Path('.local/v026')
src=out/'src'
src.mkdir(parents=True,exist_ok=True)
write(src/'Tools.kt',read(WORK/'src/Tools.kt').replace('.local/benchmark-v1','.local/v026').replace('Bench::','Trial::'))
transport=read('benchmark/Paid.kt').split('private val facts=listOf(')[0]
write(src/'Transport.kt',transport.replace('private class Meter','internal class Meter').replace('private class Scenario','internal class Scenario'))
write(src/'Ops.kt',read('benchmark/r2/Ops.kt'))
write(src/'Blind.kt',read('benchmark/r2/Blind.kt').split('suspend fun blind(')[0])
with zipfile.ZipFile('benchmark/reliability025.zip') as z:
 for name in ('cases','corpus','gold','version'):
  (out/name).write_bytes(z.read(name))
cache=Path('.local/r2/vectors')
if cache.exists() and cache.stat().st_size==20480000 and all((cache.parent/n).read_bytes()==(out/n).read_bytes() for n in ('corpus','version')):
 shutil.copyfile(cache,out/'vectors')
if len(sys.argv)>1:
 assert not (out/'live.jsonl').exists()
 future.raw=lambda _:raw(sys.argv[1])
 items=list(future.plan())
 future.validate(items)
 save(out/'plan.jsonl',items)
