"""Package only explicitly named synthetic runs. Never include settings or test logs."""
from pathlib import Path
import zipfile, json, re, hashlib

base=Path('benchmark/v027')
lab=Path('.local/v027')
bench=Path('.local/benchmark-v1')
target=base/'v027.zip'
files={}
for name in ('usage.json','metrics.md','track','cases','corpus','gold','version'):
    files[name]=lab/name
for name in ('chains.jsonl','selection.jsonl','extra.jsonl','freeze.json','review.md','Checks.kt'):
    files[name]=base/name
for stem in ('checks','checks1','checks2','early-checks','early-negative','early-oplog',
             'cw27d.interrupted','selection-live','live','local','plan','negative','oplog','extra'):
    files[stem+'.jsonl']=lab/(stem+'.jsonl')
for run in ('cw027','cw27a','cw27c','cw27e','cw27f'):
    for name in ('protocol.json','raw.jsonl','scores.jsonl'):
        files[run+'/'+name]=bench/(run+'.'+name)
for r in range(20):
    for kind in ('life','decisions'):
        name=f'{kind}{r}.jsonl'
        for folder in ('snap','early-snap'):
            files[folder+'/'+name]=lab/folder/name
    for t in (50,100,200,500,1000):
        name=f'snap/role{r}-{t}.db'
        files[name]=lab/name
manifest={}
for path,p in files.items():
    data=p.read_bytes()
    if re.search(rb'(?i)authorization:|bearer |sk-[a-z0-9_-]{15,}',data):
        raise ValueError(path)
    manifest[path]=hashlib.sha256(data).hexdigest()
with zipfile.ZipFile(target,'x',compression=zipfile.ZIP_DEFLATED) as z:
    for path,p in files.items():z.write(p,path)
    z.writestr('manifest.json',json.dumps(manifest,indent=2))
print(len(files),hashlib.sha256(target.read_bytes()).hexdigest())
