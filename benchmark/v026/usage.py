"""Offline audit. Only for the archived December 23 off-peak tariff."""
import json,datetime,collections
from pathlib import Path
out=Path('.local/v026')
def rows(k):return list(map(json.loads,(out/(k+'.jsonl')).read_text(encoding='utf8').splitlines()))
plan={x['id']:x for x in rows('plan')}
logs=rows('live')+rows('transition-live')
starts={x['id']:x for x in logs if x['type']=='start'}
usages={x['id']:x for x in logs if x['type']=='usage'}
assert len(starts)==185 and starts.keys()==usages.keys()
assert all(starts[k]['body']==x['context'] for k,x in plan.items())
audit=[]
for k,x in usages.items():
 time=datetime.datetime.fromisoformat(x['at'].replace('Z','+00:00')).astimezone(datetime.timezone(datetime.timedelta(hours=8)))
 assert str(time.date())=='2026-12-23' and time.hour>=18 and x['http']==200
 u=x['usage']
 assert u['prompt_cache_hit_tokens']+u['prompt_cache_miss_tokens']==u['prompt_tokens']
 peak=(.04*u['prompt_cache_hit_tokens']+2*u['prompt_cache_miss_tokens']+8*u['completion_tokens'])/1e6
 assert abs(peak-x['charge'])<1e-9 and peak<=starts[k]['reserve']
 try:
  obj=json.loads(x['content'])
  valid=isinstance(obj.get('memories'),list) and (k.endswith('-stage') or bool(obj.get('messages')))
 except (ValueError,TypeError,AttributeError):valid=False
 audit.append(dict(id=k,valid=valid,peak=peak,cost=peak/2,input=u['prompt_tokens'],hit=u['prompt_cache_hit_tokens'],output=u['completion_tokens'],finish=x['finish']))
for label,a in [('plan',[x for x in audit if x['id'] in plan]),('chains',[x for x in audit if x['id'] not in plan]),('total',audit)]:
 print(label,len(a),{key:round(sum(x[key] for x in a),8)for key in ['input','hit','output','cost','peak','valid']})
print('invalid',[(x['id'],x['finish'])for x in audit if not x['valid']])
print('stages',collections.Counter(x['state'][:4] for x in logs if x['type']=='stage'))
(out/'usage.jsonl').write_bytes(''.join(json.dumps(x)+'\n'for x in audit).encode())
