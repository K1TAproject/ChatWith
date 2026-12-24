"""Offline audit. Pass a results ZIP, or run against the local lab outputs."""
from pathlib import Path
from math import ceil
import collections, hashlib, json, sys, zipfile

root = Path('.local/v027')
archive = zipfile.ZipFile(sys.argv[1]) if len(sys.argv) > 1 else None
def get(name):
    if archive:
        return archive.read(name)
    return (Path('benchmark/v027') / name if name in ('selection.jsonl','chains.jsonl') else root / name).read_bytes()
def load(name):
    return list(map(json.loads, get(name+'.jsonl').decode().splitlines()))
if archive:
    for k,v in json.loads(get('manifest.json')).items():
        assert hashlib.sha256(get(k)).hexdigest()==v,k
logs=load('selection-live')+load('live')
def records(t):
    data=[x for x in logs if x['type']==t]
    assert len(data)==len({x['id'] for x in data})
    return {x['id']:x for x in data}
start,usage=records('start'),records('usage')
assert usage.keys()==start.keys()
for key,x in usage.items():
    u=x['usage']
    assert x['http']==200 and x['model']=='deepseek-flash'
    hit,miss,out=[u[t] for t in ('prompt_cache_hit_tokens','prompt_cache_miss_tokens','completion_tokens')]
    assert hit+miss==u['prompt_tokens']
    assert abs(x['charge']-(.04*hit+2*miss+8*out)/1e6)<1e-9 and x['charge']<=start[key]['reserve']
def structured(x):
    try:
        obj=json.loads(x['content'])
        return bool(obj.get('messages')) and isinstance(obj.get('memories'),list)
    except (ValueError, AttributeError):
        return False
def summary(keys):
    rows=[usage[i] for i in keys]
    ms=sorted(x['ms'] for x in rows)
    return dict(n=len(rows),input=sum(x['usage']['prompt_tokens'] for x in rows),
        cached=sum(x['usage']['prompt_cache_hit_tokens'] for x in rows),
        output=sum(x['usage']['completion_tokens'] for x in rows),
        rmb=round(sum(x['charge'] for x in rows),8),mean=round(sum(ms)/len(ms)),p50=round(ms[ceil(.5*len(ms))-1]),
        p95=round(ms[ceil(.95*len(ms))-1]),max=round(max(ms)),blank=sum(not x.get('content','').strip() for x in rows),
        messagesAndMemories=sum(structured(x) for x in rows))
groups={'plan':[x['id'] for x in load('plan')], 'selection':list(records('local').keys() & usage.keys())}
for tag in ('chat','stage','probe'):
    groups[tag]=list(records(tag))
assert collections.Counter(i for g in groups.values() for i in g)==collections.Counter(list(usage))
result={tag:summary(ids) for tag,ids in groups.items()}
result['total']=summary(usage)
result['archive']=dict(collections.Counter(x['state'].split(' ·')[0] for x in records('stage').values()))
print(json.dumps(result,ensure_ascii=False,indent=1))
trials=[]
for i,q in enumerate(load('selection')):
    label='S'+str(i)
    orig=records('local')[label]
    revised=load('local')[i]
    assert revised['id']==label
    picked=json.loads(usage[label]['content'])['ids'] if label in usage else orig['ids']
    assert set(picked)<=set(orig['candidates'])
    def check(ids):
        return set(q['need'])<=set(ids) and not set(q['ban']).intersection(ids)
    trials.append(dict(id=label,initial=check(orig['ids']),final=check(revised['ids']),selector=check(picked),
        ids=picked,samePool=set(orig['candidates'])==set(revised['candidates'])))
print({k:sum(x[k] for x in trials)for k in ('initial','final','selector','samePool')})
print('replay',[(x['id'],x['selector'])for x in trials if x['final']!=x['selector']])
if not archive:
    (root/'usage.json').write_text(json.dumps(dict(totals=result,selection=trials),ensure_ascii=False,indent=2),encoding='utf8')
