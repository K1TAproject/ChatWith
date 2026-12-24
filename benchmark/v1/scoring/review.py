from common import *
import sys
def code(k):return sha(('cw1-judge/'+k).encode())[:12]
ui=lines(WORK/'history.jsonl')
if (WORK/'future.review.jsonl').exists() and '--future' in sys.argv:ui+=lines(WORK/'future.review.jsonl')
bycode={code(x['id']):x for x in ui}
assert len(bycode)==len(ui)
edition=sha(dump(sorted(bycode)).encode())
if len(sys.argv)<2 or sys.argv[1]=='build':
 data=[]
 for key,x in sorted(bycode.items()):
  rec=x.get('record')or{}
  item=dict(x,code=key)
  item['flag']=x['status'] in ['REVIEW','AMBIGUOUS','FAIL','PARTIAL','INSUFFICIENT']or bool(x['tags'])or x['id'] in ('D8-ask','D9-ask')
  item['sent']=rec.get('sent')
  item['events']=rec.get('events')
  # No other grades or strategy fields in the blind evidence.
  item['versions']={k:rec[k] for k in ('before','after','state') if k in rec}
  item.pop('record')
  data.append(item)
 write(BASE/'review/data.js','const bank='+dump(dict(edition=edition,cases=data))+';\n')
 print('generated',len(data),edition)
else:
 combined=defaultdict(list)
 if len({Path(f).resolve() for f in sys.argv[2:]})!=len(sys.argv[2:]):raise ValueError('duplicate review input')
 for file in (s for s in sys.argv[2:] if s!='--future'):
  blob=json.loads(read(file));assert blob['edition']==edition
  rows=blob['reviews'];assert isinstance(rows,dict)
  for k,r in rows.items():
   assert k in bycode and all(r[m] in ['']+STATES for m in ['memory','natural'])and isinstance(r['note'],str)
   combined[k].append(r)
  for m in ['memory','natural']:
   marked=[v[m]for v in rows.values()if v[m]]
   print(Path(file).name,m,Counter(marked),grades(marked))
 print('证据条目',len(ui),'有记录',len(combined),'未完成',sum(not any(r['memory']and r['natural']for r in combined.get(k,[]))for k in bycode))
 for m in ['memory','natural']:
  shared={k:set(r[m]for r in v if r[m])for k,v in combined.items()if sum(bool(r[m])for r in v)>1}
  print(m,'双评一致',rate(sum(len(s)==1 for s in shared.values()),len(shared)),'分歧',[bycode[k]['id']for k,s in shared.items()if len(s)>1])
 if combined:save(WORK/('manual-'+sha(dump(combined).encode())[:12]+'.jsonl'),[dict(id=bycode[k]['id'],initial=bycode[k]['status'],reason=bycode[k]['reason'],judges=v)for k,v in combined.items()])

