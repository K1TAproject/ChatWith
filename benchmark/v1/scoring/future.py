"""Offline unless both the explicit paid flag and explicit price confirmation are supplied."""
from baseline import *
import argparse
def plan():
 check()
 bank={x['id']:x for x in pool()if x['split']=='development'}
 samples=raw('v025')
 seed=next(x['requested']for x in samples if x['mode']=='OFF'and len(x['requested'])==2)
 prior=lines(WORK/'history.jsonl')
 def request(k,msgs,rubric,memory=None):
  return dict(id='live-'+k,rubric=rubric,memory=memory,context=dict(messages=msgs,model='deepseek-flash',max_tokens=2048,response_format={'type':'json_object'}))
 for x in samples:
  if x['id'].startswith('pot-'):
   yield request(x['id']+'-'+x['mode'],x['requested'],dict(variant=ctl['pot']['variants'][int(x['id'][4:])],allow=ctl['pot']['allow'],forbid=ctl['pot']['forbid']),ctl['pot']['facts'])
 for domain in ['direct','indirect','joint','context','time','link','lack']:
  for q in [v for v in bank.values()if v['domain']==domain][:4]:
   x=next(t for t in samples if t['id']==q['id']and t['mode']=='H')
   yield request(q['id'],x['requested'],q,q['database'])
 for domain in ['risk','retain','view']:
  for q in [v for v in bank.values()if v['domain']==domain][:10]:
   msgs=[seed[0]]
   for t in q['history'][:-1]:
    msgs.extend([dict(role='user',content=t),dict(role='assistant',content=dump({'messages':['嗯'],'memories':[]}))])
   msgs.append(dict(role='user',content=seed[-1]['content'].split('【用户消息】')[0]+'【用户消息】\n'+q['new']))
   yield request(q['id'],msgs,q)
 for name in ['P2-ask','P16-ask']:
  x=next(v for v in prior if v['id']==name)
  yield request(name,x['context']['messages'],x['rubric'],x['memory'])
def validate(t):
 assert len(t)==len({x['id'] for x in t})==120
 for x in t:
  assert x['context']['messages'][0]['role']=='system'
  assert x['context']['messages'][-1]['role']=='user'
  assert not re.search('(?i)authorization|bearer |sk-[a-z0-9_-]{12,}',dump(x))
def execute(t,paid,prices):
 if not paid or not prices:raise SystemExit('Future paid mode requires explicit opt-in and price verification')
 import http.client,ssl,os,time
 key=os.environ.get('CW_BENCHMARK_KEY','').strip()
 if not re.fullmatch('sk-[A-Za-z0-9_-]{16,100}',key):raise SystemExit('Missing temporary environment credential')
 cost=0;fails=0;log=WORK/'future.jsonl'
 with log.open('x',encoding='utf8') as f:
  def record(obj):
   s=dump(obj)
   if key in s or re.search('(?i)authorization|bearer |sk-[a-z0-9_-]{12,}',s):raise SystemExit('unsafe output')
   f.write(s+'\n');f.flush();os.fsync(f.fileno())
  for i,item in enumerate(t,1):
   body=item['context'];data=dump(body).encode()
   reserve=(2*(len(data)+1024+16*len(body['messages']))+8*2048)/1e6
   if cost+reserve>2 or i>120 or fails>=4:break
   cost+=reserve
   record(dict(id=item['id'],reserved=reserve,ceiling=cost,request=sha(data)))
   client=http.client.HTTPSConnection('api.deepseek.com',timeout=70,context=ssl.create_default_context())
   start=time.monotonic();charge=reserve;raw=None;usage=None
   try:
    client.request('POST','/chat/completions',body=data,headers={'Content-Type':'application/json','Authorization':'Bearer '+key})
    resp=client.getresponse()
    if resp.status==200:
     result=json.loads(resp.read(512000))
     raw=result['choices'][0]['message']['content']
     u=result['usage']
     hit,miss,out,total=[u[k]for k in ('prompt_cache_hit_tokens','prompt_cache_miss_tokens','completion_tokens','prompt_tokens')]
     if all(type(n)is int and n>=0 for n in (hit,miss,out,total))and hit+miss==total:
      usage=u;charge=(.04*hit+2*miss+8*out)/1e6
   except Exception:pass
   finally:client.close()
   if not usage or not raw:fails+=1
   cost+=charge-reserve
   record(dict(id=item['id'],usage=usage,charge=charge,total=cost,raw=raw,ms=int(1000*(time.monotonic()-start))))
   if charge>reserve:break
def review(t):
 obs=lines(WORK/'future.jsonl');outputs={x['id']:x for x in obs if 'raw'in x}
 attempted={x['id']:x for x in obs if 'reserved'in x}
 data=[]
 for x in t:
  k=x['id'];m=x['context']['messages']
  if k not in attempted:continue
  assert attempted[k]['request']==sha(dump(x['context']).encode())
  body=outputs.get(k,{}).get('raw')
  data.append(dict(**x,history=m[1:-1],type='新只读回执',question=m[-1]['content'].split('【用户消息】\n')[-1],
       raw=body,status='REVIEW'if body else 'INSUFFICIENT',record=None,original=None,candidates=None,tags=['T11'],reason='按请求独立盲评。没有执行写回。'))
 save(WORK/'future.review.jsonl',data)
if __name__=='__main__':
 p=argparse.ArgumentParser()
 p.add_argument('--allow-paid',action='store_true')
 p.add_argument('--verified-price-ceiling',action='store_true')
 p.add_argument('--review',action='store_true')
 args=p.parse_args()
 t=list(plan());validate(t)
 if args.review:review(t)
 elif args.allow_paid:execute(t,args.allow_paid,args.verified_price_ceiling)
 else:print('Offline plan only:',len(t),sha(dump(t).encode()))

