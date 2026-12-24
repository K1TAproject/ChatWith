"""Import the exact r2 Ranking/Recall observer generator, not the network harness."""
from pathlib import Path
import sys,json
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'scoring'))
from protocol import *
check()
with zipfile.ZipFile(BASE.parent/'reliability025.zip') as z:
 rows=[json.loads(t) for t in z.read('live.jsonl').decode().splitlines()]
 p={x['type']:x for x in rows if x['id']=='P2-ask'}
 query=p['start']['body']['messages'][-1]['content'].split('【用户消息】\n')[-1]
 proposal=json.loads(p['usage']['content'])['memories'][0]
 write(WORK/'replay.json',dump(dict(id='replay-P2',operation='replay',history=[query],proposal=proposal)))
src=WORK/'src';src.mkdir(exist_ok=True)
base=ROOT/'shared/src/jvmAndroidMain/kotlin/com/k1taproject/chatwith'
load=read
gen=read(BASE.parent/'r2/prepare.py')
section=gen[gen.index("a=load(base/"):gen.index("if Path('benchmark/r2/Live.kt')")]
exec(section,dict(load=read,base=base,write=lambda n,v:write(src/n,v)))
a=read(BASE.parent/'Baseline.kt').split('object Baseline {')[0]
a=a[:a.index('val notes=')]+a[a.index('internal suspend fun withDb'):]
a=a.replace('bench025','benchmark-v1').replace('Baseline::','Bench::')
write(src/'Tools.kt',a)

