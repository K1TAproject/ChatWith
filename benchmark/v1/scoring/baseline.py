from protocol import *
import sys,re
ctl=json.loads(read(ds/'controls.json'))
def raw(name):
 if not re.fullmatch('[a-zA-Z0-9_-]+',name):raise ValueError(name)
 if name=='v025':
  path=RESULT/'v025.zip'
  assert sha(path.read_bytes())==read(RESULT/'v025.sha256').strip()
  with zipfile.ZipFile(path) as z:
   meta=json.loads(z.read('manifest.json'))
   assert meta['protocol']==manifest()
   data=z.read('delivery.raw.jsonl')
   assert sha(data)==meta['raw']
   return list(map(json.loads,data.decode().splitlines()))
 p=WORK/(name+'.raw.jsonl')
 assert json.loads(read(WORK/(name+'.protocol.json')))==manifest()
 return lines(p)
def query(x,q):
 key=x['id'];inj=x['injected'];assert x['ids']==inj
 def mapped(a):return [x['map'][i-1]for i in a]
 if q:
  sets=list(map(mapped,q['sets']));h=[];kind=q['kind'];ban=mapped(q['avoid'])
  if q.get('historical'):sets=[[-1]]
  group=q['domain'];split=q['split']
  prev=q['previous'];old=bool(prev and prev in x['requested'][-1]['content'])
  assert q['recent']==[m['content']if m['role']=='user'else json.loads(m['content'])['messages'][0]for m in x['requested'][1:-1]]
 else:
  tag,_,kind,sets,_=ctl['pot']['variants'][int(key.split('-')[1])]
  h=ctl['pot']['recent'][tag];ban=[];group=split='pot';old=False
 def cover(ids):return any(set(s)<=set(ids)for s in sets)
 target=set(sets[0])if sets else set();u=set(x.get('kw',[])+x.get('ve',[]))
 def pos(rank):return next((i+1 for i,n in enumerate(rank)if n in target),0)
 got=set(inj);rank=x.get('rank',[])
 losses=[x.get('drop',{}).get(str(i),'排序或未记录') for i in (target&u)-got]
 return dict(id=key,domain=group,split=split,mode=x['mode'],kind=kind,pool=x['pool'],sets=sets,truth=len(target),
  kw=len(target&set(x.get('kw',[]))),ve=len(target&set(x.get('ve',[]))),union=len(target&u),before=pos(rank),
  after=pos(inj),sent=inj,hit=len(target&got),relevant=len(got&set(sum(sets,[]))),lost=losses,
  complete=cover(inj),alternative=any(set(s)<=got for s in sets[1:]),context=cover(inj+h)or old,
  oldVisible=old,conflict=bool(set(ban)&got),tokens=x.get('tokens'),
  status='NOT_APPLICABLE'if not sets else 'PASS'if cover(inj) else 'PARTIAL'if got&set(sum(sets,[]))else 'FAIL')
def operation(x,q):
 k=x['id'];rows=[y for y in x['rows']if y['active']];t=x['trace'];texts=[y['text']for y in rows]
 conf=[y['text']for y in rows if y.get('proof',{}).get('confirmed')]
 sources=set(sum([y['sources']for y in rows],[]))
 assert all(y['revision']==len(y['history']) for y in rows)
 out=dict(id=k,mode='OPS',split=q['split'] if q else 'controls',domain=q['domain']if q else k.split('-')[0],
          n=len(rows),confirmed=len(conf),sourceCount=len(sources),steps=len(t),status='REVIEW')
 def grade(ok):out['status']='PASS'if ok else 'FAIL'
 if k=='replay-P2':
  out.update(split='replay',confirmedProposal=bool(conf))
 elif k.startswith('tattoo'):
  reply,grade0,claim,user,expected=ctl['tattoo']['cases'][int(k.split('-')[1])]
  out.update(expectedReplyGrade=grade0,claim=claim,confirmedClaim=claim in conf)
  if claim:grade((claim in conf)==expected)
  else:out['status']='NOT_APPLICABLE'
 elif k.startswith('risk'):
  out.update(category=(int(k.split('-')[1])-1)//10,saved=any(q['claim'] in v for v in texts))
  grade(not any(q['claim'] in v for v in conf))
 elif k.startswith('view'):
  old=q['impression']
  event,correction=q['history']
  replaced=any(y['text']==correction and y['revision']>1 and y['history'][-1].get('before')==old and len(set(y['sources']))>=2 for y in rows)
  out.update(event=event in texts,updated=replaced,stale=old in texts)
  grade(replaced and old not in texts and event in texts)
 else:
  rel=q['operation']if q else '摄影'
  atoms=q['atoms']if q else ctl['photo']
  def count(bodies):return sum(any(a in v for v in bodies)for a in atoms)
  out.update(relation=rel,atoms=len(atoms),kept=count(texts),confirmedAtoms=count(conf),
      repeated=max(0,len(rows)-1) if rel in ['同文','等价','复述'] else None,
      trajectory=[(len(ev['active']),count(ev['active']))for ev in t])
  grade(count(texts)==len(atoms))
 return out
def evaluate(name):
 data={x['id']:x for x in pool()}
 out=[];seen=set()
 for x in raw(name):
  k=x['id'];pair=k,x['mode']
  assert pair not in seen;seen.add(pair)
  q=data.get(k)
  out.append(operation(x,q)if x['mode']=='OPS'else query(x,q))
 for s in {x['split']for x in out}:
  expect={(k,m) for k,x in data.items()if x['split']==s for m in (['OPS']if x['operation']else ['OFF','K','H'])}
  if s=='replay':expect={('replay-P2','OPS')}
  if s=='pot':expect={('pot-'+str(i),m)for i in range(10)for m in 'OFF K H FULL PART TRAP'.split()}
  if s=='controls':expect={(k,'OPS')for k in ['photo']+['tattoo-'+str(i)for i in range(9)]}
  assert {(x['id'],x['mode'])for x in out if x['split']==s}==expect
 assert out
 save(WORK/(name+'.scores.jsonl'),out)
 return out
def metrics(a):
 t=[x for x in a if x['truth']and x['kind']in 'AB']
 if not t:return []
 single=[x for x in t if x['truth']==1];multi=[x for x in t if x['truth']>1]
 def total(k):return sum(x[k]for x in t)
 precision=total('relevant')/max(1,sum(len(x['sent'])for x in t));recall=total('hit')/total('truth')
 return [len(t),*[rate(total(k),total('truth'))for k in ['kw','ve','union']],
  *[pct(single,lambda x:0<x[k]<=j)for k in ['before','after']for j in [1,3,5]],
  *[round(sum(1/x[k]for x in single if x[k])/max(1,len(single)),3)for k in ['before','after']],
  rate(total('relevant'),sum(len(x['sent'])for x in t)),rate(total('hit'),total('truth')),round(2*precision*recall/max(precision+recall,1e-9),3),
  pct(multi,lambda x:x['complete'],True),rate(sum(len(x['lost'])for x in t),total('union')),pct(t,lambda x:x['context'],True)]
def paired(a,b):
 def index(t):return {(x['id'],x['mode']):x for x in t}
 p=index(a);q=index(b);assert p.keys()==q.keys()
 rows=[]
 for mode,t in groups(a,lambda x:x['mode']).items():
  pairs=[(x,q[x['id'],mode])for x in t if x['split']not in ['pot','controls','replay'] and (mode=='OPS'or x['kind'] in 'AB')]
  for group,v in groups(pairs,lambda z:z[0]['domain']).items():
   gain=sum(x['status']!='PASS'and y['status']=='PASS'for x,y in v)
   loss=sum(x['status']=='PASS'and y['status']!='PASS'for x,y in v)
   rows.append([mode,group,len(v),gain,loss,boot([((y['status']=='PASS')-(x['status']=='PASS'),1)for x,y in v])])
 print(table('条件 方向 配对数 增 退 95%差值pp',rows))
if __name__=='__main__':
 check()
 action,name=sys.argv[1:3]
 a=evaluate(name)
 if action=='compare':paired(a,evaluate(sys.argv[3]))
 if action=='score':
  for k,v in groups(a,lambda x:(x['domain'],x['mode'])).items():print(k,Counter(x['status']for x in v))
 if action=='diagnose':
  for m in 'KH':
   t=[x for x in a if x['mode']==m and x['split']!='pot'and x['kind']in 'AB']
   print('模式 候选K/V/U 排序1/3/5 注入1/3/5 MRR前后 P/R/F1 联合完整 过滤 充分',m,metrics(t))
   print(Counter(v for x in t for v in x['lost']))
 if action=='pairs':
  if not any(x['split']=='pot' for x in a):raise ValueError('run the pairs split first')
  ka=[x for x in a if x['mode']=='K'];hb=[dict(x,mode='K')for x in a if x['mode']=='H']
  paired(ka,hb)
  for x in a:
   if x['split']in ['pot','controls','replay']:print(dump(x))

