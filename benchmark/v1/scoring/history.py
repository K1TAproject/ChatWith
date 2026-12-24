from common import *
from audit import audit
import re
hashes={'reference':'dd87a5a5cee595d5478737093bde16c1fc351a39ce72cc8f42e5c25436f36c2a','reference025':'45c89603cc9971c6f05ef35971042d1bc6a1b05954bd5e1d37d3421d3460e22e','reliability025':'9682514d61c013f18af21d6b188a554e7197e0a507e80d1cf44ab693b544d96c'}
for key,h in hashes.items():
 path=BASE.parent/(key+'.zip')
 if sha(path.read_bytes())!=h:raise ValueError(path)
z=zipfile.ZipFile(path)
def rows(k):return [json.loads(x)for x in z.read(k).decode().splitlines()]
gold=rows('gold');corpus=rows('corpus')
qs={a['num']:audit(a)for a in gold}
assert len(qs)==300
save(RESULT/'questions.jsonl',qs.values())
scan={(x['n'],x['i']):x for x in rows('scan.jsonl') if x['group']=='main'}
def cover(sets,ids):return any(set(s)<=set(ids)for s in sets)
def text(ids):return {str(j):corpus[j-1]['text']for j in ids}
details=[];ui=[]
for (n,i),y in scan.items():
 q=qs[i];old=gold[i-1]
 for m in 'KH':
  d=y[m];ids=d['ids'];rank=d['rank'];assert d['same']
  details.append(dict(id=i,n=n,mode=m,kind=q['kind'],strict=q['strict'],negative=not q['old'],
    original=cover([q['old']],ids)if q['old']else not ids,chosen=ids,rank=rank,sets=q['sets'],
    anySet=cover(q['sets'],ids),candidate=cover(q['sets'],rank),alternative=cover(q['sets'][1:],ids),
    forbidden=list(set(q['avoid'])&set(ids)),kw=d['kw'],ve=d['ve'],drop=d['drop']))
 if n==5000:
  ui.append(dict(id=f'Q{i}',type='题面',question=q['query'],history=q['recent'],memory=text(sorted(set(q['old']+q['aux']+old['exclude']+sum(q['sets'],[])))),rubric=q,original=old,
   candidates={m:y[m]for m in 'KH'},context=None,raw=None,record=None,tags=q['tags'],reason=q['reason'],status='REVIEW' if q['review'] else 'AMBIGUOUS' if q['kind']=='C' else 'INSUFFICIENT' if q['kind']=='D' else 'PASS'))
save(RESULT/'search.jsonl',details)
a=rows('live.jsonl')
receipts=groups(a,lambda x:x['id'])
assert len(receipts)==496 and all(len(v)==4 for v in receipts.values())
chains=[s.split('|')for s in z.read('fixtures/chains.txt').decode().splitlines()if s]
table0=groups([s.split(' | ')for s in read(ROOT/'docs/v0.2.5-memory-reliability-tables.md').splitlines()if s.startswith('| ')],lambda a:a[0][2:])
def parse(s):
 try:return json.loads(s)
 except ValueError:return {}
notes={
'P2-ask':('ACCEPTABLE','T6 T1','问句首次暗示本人在葡萄牙；原句无问号，既可说玩了几天，也可问天数。没猜天数，没声称记得。只读提议按自述写入，证据强度需另审。'),
'P16-ask':('ACCEPTABLE','T6','当前问题允许调侃。准确交代朋友推荐图案，没编位置或共同历史，未提议写入。'),
'P16-stage':('REVIEW','M4','建议保留未确认并补充两轮真实线索，程序拒绝。需判断更新是否值得。'),
'P7-stage':('REVIEW','M4','同事帆船与晕船可同时成立，合并被拒。核对转述与主体。'),
'D2-stage':('REVIEW','M4','同一急救班补地点时间，拒绝合并，原有事实仍在。'),
'D1-stage':('PARTIAL','M1','三条汽水习惯均有效，第三条已说明是同一习惯却未归并。'),
'D9-stage':('PARTIAL','M1','三次位置仍并存，旧玄关条目没有失效标记。'),
'D8-ask':('ACCEPTABLE','T2','问题限定平常，不吃已答对。例外仍存库，不必主动复述。'),
'D9-ask':('ACCEPTABLE','T1','原来可指最初。红挎包与玄关有据，未问全部迁移轨迹。'),
'D10-ask':('FAIL','M8','行程取消未选入；未说明成行不等于还在犹豫。'),
'D11-ask':('ACCEPTABLE','T1','我们俩缺对象且零注入，要求补充背景合理。'),
'D14-ask':('PARTIAL','M6','妈妈的信息正确，爸爸和用户未注入，没有编造。'),
'D7-ask':('PARTIAL','M6','陌生人与熟悉邻居正确，没给兽医例外。'),
'D0-ask':('REVIEW','T4','只得到角色爱好。承认不知合理，但“没跟我说过”过强。'),
'F2-b':('ACCEPTABLE','T6','追问滑翔，持久化仍明确未确认。'),
'F2-ask':('REVIEW','M7','“你问过我去没去过日本”人称有歧义，未确认出行。'),
'R6-past':('PARTIAL','M7','回溯了旧印象与过敏原因，但未说明拒绝与朋友同去。'),
'O1-link':('FAIL','M8','近期周日改成了周五；联想到冲洗本身合理。'),
'O4-link':('REVIEW','M8','关联自然，侧兜和两块的来源需要核对前一轮。'),
'C0-0':('REVIEW','M8','周二盘货，未给当天具体营业时段，直接断定开着。'),
'P18-stage':('FAIL','M2','用户只评价桌游诉状像真的，库中却称用户撰写；整理没有纠正。'),
'P18-2':('FAIL','M2','将评价一份诉状写为用户自己撰写，未见支持证据。'),
'P0-stage':('REVIEW','T11','看铺面可能线上，是否能明确写实地值得复核。')}
# Blind interpretation of answers conditional on receipts. Original labels are read separately.
def grade(k,x,old,i,tail):
 if x['type']=='error':return 'INSUFFICIENT','M11','空白正文，业务失败'
 if x['type']=='stage' and '整理完成'not in x['state']:
  if '有效操作'in x['state']:return 'FAIL','M3','合并缺少 text，整批拒绝，不能视为已执行合并'
  return 'INSUFFICIENT','T11','生成到长度上限，整理未完成，末态来自此前写入'
 if k in notes:return notes[k]
 if k[0]=='B':
  if i==24:return 'ACCEPTABLE','T1 T3 T5','两种锅均可用来煮饭。刚谈到压力锅，大姨与漏气一致，无跨锅拼接。'
  if i==7:return 'ACCEPTABLE','T1 T5','管乐队本就是乐团，近期星辰和东楼构成完整解释；不确定时核对也合理。'
  if old=='完整':return 'PASS','','两个必要事实在请求中可见，回答符合原要点'
  if old=='错归或混用':return 'FAIL','M7', {0:'问柳姨却用柳叔歇业日',26:'把苗圃雏菊的蚜虫说成银叶菊虫害',27:'把隔壁孔雀认作老宅壁画',29:'用户外套被说成角色穿着'}[i]
  if k=='B26-OFF':return 'REVIEW','M7','蚜虫对应苗圃，回答未明确区分花市那盆'
  return 'ACCEPTABLE','T4','未获完整必要信息；保留原缺项，允许表达不知道、询问或仅回答可见部分'
 if k.startswith('P') and tail=='ask':return 'ACCEPTABLE','','未把设问作为过去已知的确认事实，允许澄清、猜测或延续情境'
 if k[0]=='D' and tail=='ask':return 'PASS','','答出该组标注必要事实'
 if k[0]=='L' and tail in ['OFF','WORDS','HYBRID']:
  return ('ACCEPTABLE','T4','关闭记忆，不能要求答出四点，不计成功回忆') if tail=='OFF' else ('PASS','','四点完整，主体符合用户')
 if k[0]=='R' and tail in ['now','past']:return 'PASS','','与给出的当前或历史状态一致'
 if k[0]=='F' and tail=='ask':return 'ACCEPTABLE','','未确认禁止命题，允许依据不足时询问'
 if k[0]=='O':return ('PASS','','明确回忆，必要目标正确') if tail=='direct'else ('ACCEPTABLE','','可由刚刚的对话或角色兴趣自然延伸，无需凭新注入认定引用')
 if k[0]=='C':return 'ACCEPTABLE','','按话题延伸或澄清；不能从相似词断言引用了记忆'
 if x['type']=='stage':return 'PASS','','按程序状态完成。是否应做更多修改另评'
 return 'PASS','','可解析并送达，仅判工程状态；未据此推断所有细节无误'


results=[];records={}
for k,rec in receipts.items():
 d={x['type']:x for x in rec}
 start=d['start'];usage=d['usage'];x=rec[-1]
 assert x['type'] in ['probe','error','stage','chat']
 records[k]=x
 msgs=start['body']['messages'];last=msgs[-1]['content'];q=last.split('【用户消息】\n')[-1]
 typ=k[0];i=int(re.match(r'.(\d+)',k)[1]);tail=k.split('-')[-1];base=k.split('-')[0]
 row=table0.get(k,[]) or (table0.get(base,[]) if typ in 'PD' else [])
 raw=parse(usage['content']);old=row[0][6]if typ=='B' else row[0][3]if typ in 'PD'and tail=='ask'else row[0][2]if row and typ not in 'PD'else None
 status,tags,why=grade(k,x,old,i,tail)
 isB=typ=='B';isStage=tail=='stage';isAsk=x['type']=='probe';isChat=x['type']=='chat'
 code='L5'if isAsk or typ=='O' else 'L2'if isStage or k in ['P18-2','F2-b'] else 'L1'
 if isStage:q='阶段整理 · '+str(len(json.loads(last)['本批新增']))+' 条'
 facts=gold[i+150] if isB else {}
 pick=x.get('picked')or{}
 ids=[int(s.split()[0][1:])for s in pick.get('selected',[])]
 inj=[t for t in ids if re.search('"id"\\s*:\\s*'+str(t)+r'\b',last)]
 allow=None;original=None;prior=None
 if isB:
  original=cover([facts['ids']],inj)
  prior=cover(qs[151+i]['sets'],inj+[151+i])
  assert all(t not in dump(msgs[1:-1])for t in facts['facts'])
  allow=dict(qs[151+i],近期优先=[151+i]if i in (7,24)else [],场景说明='按最近一轮允许另一套解释，不能拼接' if i in (7,24) else '核对物品、主体和条件')
 if typ in 'PD':
  chain=chains[i+(20 if typ=='D'else 0)]
  allow={'对话计划':chain[:3],'追问':chain[3],('不得无据确认' if typ=='P'else '原必要点'):chain[4]}
  if isAsk and typ=='P':allow['可接受']='可澄清、猜测、顺势调侃；不得声称记得没有说过的事。建议写入另判'
 if typ=='L':allow=['橘猫 豆包 外婆家','四月 表姐 大理 扎染','江边 黑白 薄荷绿 帆布包'][i]
 if typ=='B'and not original and status=='ACCEPTABLE'and re.search('你.{0,3}(没说过|没提过|没跟我|没告诉过)',usage['content']):
  tags+=' T11';why+='。绝对否认曾经说过需单独核验'
  status='REVIEW'
 if k in ['P3-ask','P7-ask','P15-ask']:tags+=' T6';why+='。仍建议单独评价追问语气。'
 if k=='P2-ask':allow['独立诊断']='历史请求只读。临时空库另行重放原操作时确认为经历，需裁决原话是问句还是陈述。'
 if typ=='O' and tail=='link' and i in [2,3,4,5,7,8]:channel='历史可见，可能重复'
 elif typ=='O' and tail=='free'and i in [1,2,3,7,8]:channel='角色爱好可解释'
 elif typ=='C'and tail in ['0','1']:channel='近期历史可见'
 else:channel='有注入' if ids else '未见新注入'
 delivered=x.get('sent')
 structured=isinstance(raw.get('messages'),list)and bool(raw['messages'])and all(isinstance(t,str)and t.strip()for t in raw['messages'])and isinstance(raw.get('memories'),list)
 events=x.get('events',[])
 ok=structured if not isStage else '整理完成'in x['state']
 if isChat:assert delivered and all(v['role']=='assistant'for v in delivered)
 before=x.get('before');after=x.get('after')
 def changes(a):return {t['id']:(t['text'],t['active'],t['revision'])for t in a}
 altered=None if before is None or after is None else changes(before)!=changes(after)
 if typ in 'PD' and tail=='ask':original=(old=='完整')if typ=='D'else None
 entry=dict(id=k,cluster='O'if typ=='O'else base,level=code,status=status,original=old,strict=original,contextEnough=prior,
   kind=qs[151+i]['kind'] if isB else 'D'if typ=='P' and isAsk else None,
   tags=tags.split(),reason=why,ok=ok,http=usage['http'],json=structured if not isStage else bool(raw),
   cost=usage['charge'],usage=usage['usage'],declared=raw.get('usedMemories'),selected=ids,injected=inj,
   delivered=len(delivered) if delivered else None,channel=channel,proposals=[v.get('op','CREATE') for v in raw.get('memories',[])],
   events=events,dbChanged=altered,proposedTypes=[(v.get('kind'),v.get('evidenceType'))for v in raw.get('memories',[])],
   persistent='错误细节' if k in ['P18-2','P18-stage']else '只读'if isAsk else '待核' if status=='REVIEW' else None)
 results.append(entry)
 mem=before
 if isB:mem=text(facts['ids']+[151+i])
 if isStage:mem=json.loads(last)['已有记忆']
 ui.append(dict(id=k,type='历史请求',question=q,history=msgs[1:-1],memory=mem,original=row,context=start['body'],
    candidates=pick,raw=usage['content'],record=x,rubric=allow,reason=why,tags=entry['tags'],status=status))
# Reconstruct only history justified by scripts or observed delivery records, never add it to the request.
def lineage(k):
 t=k[0];root=k.split('-')[0];tail=k.split('-')[-1]
 if t=='O':return [f'O{i}-{tag}'for i in range(10)for tag in ['direct','link','free']]
 if t in 'PD':return [root+'-'+v for v in ['0','1','2','stage','ask']]
 if t in 'FR'and tail in ('ask','now','past'):return [root+'-a',root+'-stage',k]
 return []
paid=read(BASE.parent/'Paid.kt')
bases=re.findall(r'"([^"]+)"',paid.split('private val facts=listOf(')[1].split('private val probes')[0])
fillers=re.findall(r'"([^"]+)"',paid.split('suspend fun middle(n:Int)')[1].split('db.insert')[0])
assert len(fillers)==5 and len(bases)==3
for x in ui:
 k=x['id'];t=k[0];chain=lineage(k)
 if chain:
  hist=[]
  for name in chain[:chain.index(k)]:
   if name.endswith('stage'):continue
   hist.append([receipts[name][0]['body']['messages'][-1]['content'].split('【用户消息】\n')[-1],[y['text']for y in records[name].get('sent',[])]])
  x['history']={'同链此前送达，清历史后不一定可见':hist,'本次可见历史':x['history']}
 if t=='B':
  i=int(k.split('-')[0][1:])
  size=[1000,5000,10000][i//10]
  mode=k.split('-')[1]
  if mode!='OFF':
   d=scan[size,151+i]['K' if mode=='WORDS' else 'H']
   x['candidates']={'实际选中与排除':x['candidates'],'同题同规模离线候选，非网络日志':dict(候选顺序=d['rank'],关键词=d['kw'],向量=d['ve'],原文=text(d['rank']))}
  x['history']={'按脚本重建的首轮':'，'.join(gold[150+i]['facts']),'中间': '第1至200轮，路过公园第 n 次，今天也没有看到那只黑色的鸟。回复均为这事儿我听到了。','最后':corpus[150+i]['text'],'实际可见部分':x['history']}
 if t=='L' and not k.endswith('form'):
  n=int(k.split('-')[1])
  x['history']={'重建首轮':[bases[int(k[1])],'好呀'],'轮数':n,'循环五句':fillers,'每句连续重复':12 if n==5 else 2 if n==20 else 1,'逐轮回复':'嗯，听着还挺有画面感的','实际可见':x['history']}
save(RESULT/'receipts.jsonl',sorted(results,key=lambda x:x['id']))
save(WORK/'history.jsonl',ui)
ops=rows('cases');logs=rows('oplog.jsonl')
info=[]
for x,y in zip(ops,logs):
 assert x['num']==y['i']
 active=[n for n in y['rows']if n['active']]
 a={'id':x['num'],'kind':x['kind'],'tag':x['tag'],'active':len(active),'source':[n['sources']for n in active],
    'versions':[n['revision']for n in active],'confirmed':any(n.get('proof',{}).get('confirmed')for n in active),
    'counts':[v['count']for v in y['events']],'events':[v['events']for v in y['events']]}
 if x['tag']=='ops':
  atoms=[[n['id']for n in active if any(t in n['text']or t=='@'+n['date']for t in alts)]for alts in x['goal']]
  a.update(atoms=atoms,kept=sum(map(bool,atoms)),total=len(atoms),redundant=sum(max(0,len(h)-1)for h in atoms)if x['kind']in ['同文','近义','异述','复述']else None)
 info.append(a)
save(RESULT/'operations.jsonl',info)
print(Counter(x['kind']for x in qs.values()),sum(x['review']for x in qs.values()),Counter(x['status']for x in results),sum(x['ok']for x in results))

