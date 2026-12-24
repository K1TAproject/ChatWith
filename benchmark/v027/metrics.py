"""Run from repo root after v1 offline + supplemental replay. No network."""
import sys, statistics
sys.path.insert(0,'benchmark/v1/scoring')
from baseline import *
dest=Path('.local/v027')
check()
name=sys.argv[1] if len(sys.argv)>1 else 'cw027'
oldfile=zipfile.ZipFile('benchmark/v026/v026.zip')
def old(key):return list(map(json.loads,oldfile.read(key).decode().splitlines()))
a=old('cw026release/scores.jsonl')
b=evaluate(name)
assert len(a)==len(b)==1811
def subset(data,mode='H',parts=('development','validation','holdout')):
 return [x for x in data if x['split'] in parts and x['mode']==mode]
def ab(data):
 return [x for x in data if x['kind'] in 'AB']
def score(x):return int(x['status']=='PASS')
def diff(x,y):
 old={i['id']:score(i) for i in x}
 delta=[(score(i)-old[i['id']],1) for i in y]
 return [pct(x,score),pct(y,score,True),delta.count((1,1)),delta.count((-1,1)),boot(delta)]
rows=[]
for domain in ('direct','indirect','context','joint','time','risk','retain','view'):
 def select(data):
  return [x for x in ab(subset(data))+subset(data,'OPS') if x['domain']==domain]
 rows.append([domain]+diff(select(a),select(b)))
for split in ('development','validation','holdout','all'):
 def select(data):
  return ab(subset(data)) if split=='all' else ab(subset(data,parts=[split]))
 rows.append([split]+diff(select(a),select(b)))
s=table('通过项 旧 新与Wilson95% 新增 退化 配对差pp95%',rows)
s+='\n'+table('版本 通道 题数 词 向量 并集 排1 排3 排5 注1 注3 注5 排MRR 注MRR 精度 必要项 F1 联合齐全 筛损 上下文齐全',[[ver,m]+metrics(subset(data,m)) for ver,data in [('026',a),('027',b)] for m in ['K','H']])
rows=[]
for data in [a,b]:
 h=subset(data)
 op=subset(data,'OPS')
 def dom(k):return [x for x in h+op if x['domain']==k]
 rt=dom('retain')
 rows.append([round(statistics.mean(x['tokens'] for x in h),2),*[pct(dom(k),lambda x:x['sent']) for k in ['link','lack']],pct(ab(dom('context')),lambda x:x['conflict']),pct(dom('risk'),lambda x:x['saved']),sum(x['confirmedAtoms'] for x in rt),sum(x['kept'] for x in rt),sum(x['atoms'] for x in rt),sum(x['repeated'] or 0 for x in rt),sum(x['sourceCount']for x in rt)])
s+='\n'+table('均Token 联想注入 缺信息注入 指代含禁混 风险留存 确认原子 保留原子 总原子 多余条 来源',rows)
z=zipfile.ZipFile('benchmark/reliability025.zip')
def load(k):return list(map(json.loads,z.read(k).decode().splitlines()))
cases=load('cases')
def ops(data):
 assert len(data)==len(cases)==580
 for c,x in zip(cases,data):
  assert x['i']==c['num']
  r=[n for n in x['rows'] if n['active']]
  if c['tag']=='ops':
   complete=all(any(t in n['text']or t=='@'+n['date'] for t in alts for n in r) for alts in c['goal'])
  elif c['tag']=='correct':
   complete=not r if c['goal']=='无' else any(c['goal'] in n['text'] for n in r)
  else:complete=None
  yield dict(id=x['i'],kind=c['kind'],n=len(r),all=complete,confirmed=any(n.get('proof',{}).get('confirmed') for n in r),sources=len(set(i for n in r for i in n['sources'])))
r0,r1=[list(ops(data)) for data in (old('tests/oplog.jsonl'),lines(dest/'oplog.jsonl'))]
save(dest/'extra.jsonl',r1)
s+='\n'+table('历史补测 样本 旧完整 新完整 旧有确认 新有确认 旧条 新条 旧来源 新来源',[[k,len(t),*[sum(x[field] for x in r if x['kind']==k) if t[0][field]!=None else '—' for field in ('all','confirmed','n','sources')for r in (r0,r1)]] for k,t in groups(r1,lambda x:x['kind']).items()])
neg=lines(dest/'negative.jsonl')
ref={x['i']:x['items'] for x in old('tests/negative.jsonl')}
assert len(neg)==40
s+='\n5k 无关误召 '+pct(neg,lambda x:ref[x['i']])+' → '+pct(neg,lambda x:x['items'],True)+'\n'
for d in (a,b):
 h=ab(subset(d))
 s+='\n无多余 '+pct(h,lambda x:x['complete'] and x['relevant']==len(x['sent']),True)
 s+='，指代无禁混 '+pct([x for x in h if x['domain']=='context'],lambda x:x['complete'] and not x['conflict'],True)+'\n'
life=[x for i in range(20) for x in lines(dest/f'snap/life{i}.jsonl')]
assert len(life)==100
timeline=[]
for t,g in groups(life,lambda x:x['t']).items():
 q=[v for x in g for v in x['tests']]
 timeline.append([t]+[sum(x[k] for x in g)for k in 'active inactive revs dup pending missing indexed covered conflicts pendingEnd bytes vector'.split()]+
  [round(statistics.mean(x['tokens'] for x in g),2)]+[pct([x for x in q if k in x],lambda x:x[k]) for k in 'present correct conflict past hit'.split()])
s+='\n'+table('轮 有效 失效 修订 重复 待确认 无来源 有索引 覆盖 冲突任务 未完末点 库字节 向量字节 均Token 存在 当前 矛盾 历史 检索',timeline)
import sqlite3
audit=Counter()
hits=Counter()
counts=Counter()
for row in life:
 if row['t']!=1000: continue
 for test in row['tests']:
  group=test['key'].rstrip('0123456789')
  counts[group]+=1
  hits[group]+=int(test['hit'])
 db=sqlite3.connect((dest/f"snap/role{row['r']}-1000.db").resolve().as_uri()+'?mode=ro',uri=True)
 try:
  assert db.execute('pragma integrity_check').fetchone()[0]=='ok'
  ids={i for i, in db.execute('select id from messages where chat=1')}
  for text,size in db.execute('select data,length(vector) from memories where number>0 and chat=1'):
   n=json.loads(text)
   if not n['active']:continue
   audit['active']+=1
   audit['valid_sources']+=int(bool(n['sources']) and set(n['sources'])<=ids)
   audit['indexed_bytes']+=int(size==2048)
   if '如果' in n['text']:
    audit['hypothesis']+=1
    audit['upgraded']+=int(n['proof']['confirmed'])
 finally:db.close()
s+='\n'+dump(dict(audit))+'\n'+table('千轮类别 命中',[[g,rate(hits[g],counts[g])] for g in counts])
write(dest/'metrics.md',s)
print(s)
