from common import *
ds=BASE/'datasets'
schema=json.loads(read(BASE/'schemas/case.json'))
files=[ds/s/'cases.jsonl'for s in schema['splits']]
def manifest():
 paths=files+[ds/'controls.json',BASE/'schemas/case.json',ROOT/'docs/benchmark-scoring.md',BASE/'scoring/audit.py']
 return {str(p.relative_to(ROOT)).replace('\\','/'):sha(read(p).replace('\r\n','\n').encode())for p in paths}
def pool():return [x for p in files for x in lines(p)]
def check(frozen=True):
 if frozen and json.loads(read(ds/'sha256.json'))!=manifest():raise ValueError('edition or rubric changed')
 ids=set();events=set();sentences={};counts=Counter()
 for path in files:
  for x in lines(path):
   assert set(schema['required'])<=set(x) and x['kind'] in schema['kind']
   assert x['split']==path.parent.name and x['subject'] and x['new'].strip() and x['allow'] and x['forbidden']
   assert x['id']not in ids and tuple(x['known'])not in events,x['id']
   for t in x['known']+x['database']+[x['new']]:
    if t in sentences and len(t)>=6:assert sentences[t]==x['split'],(x['id'],t)
    sentences[t]=x['split']
   ids.add(x['id']);events.add(tuple(x['known']));counts[x['split']]+=1
   valid=set(range(1,len(x['database'])+1))
   for s in x['sets']:assert s and set(s)<=valid and not set(s)&set(x['avoid'])
   assert set(x['avoid']+x['priority'])<=valid
   if x['kind']=='B':assert x['recent']
   if x['domain']=='risk':assert x['claim'] not in x['known']
 assert counts=={'development':288,'validation':216,'holdout':216}
 print('Benchmark 1.0',dict(counts),sha(dump(manifest()).encode()))
if __name__=='__main__':check()

