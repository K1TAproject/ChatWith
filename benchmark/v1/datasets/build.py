"""Authoring only. No scores or receipts are inputs. Refuse to overwrite a frozen edition."""
import sys,random,re
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'scoring'))
from common import *
from protocol import check,manifest
def actors(s):
 return next((x for x in sorted('外公 外婆 奶奶 妹妹 小安 爸爸 小武 笔友 姐姐 叔叔 表妹 阿宁 叔叔 女友 房东 爷爷 姥爷 室友 妈妈 大娃 小娃 二姨 三姨 我爸 我妈 我妹 姑姑 外甥 侄女 老许 小许 保卫科 教务处 老同学小秦 同事小秦 朋友 老师 老赵 同学 邻居 嫂子 弟媳 队长 小陶 老陶 老路 小雨 小宇 兄弟 教练 同事 小梁'.split(),key=len,reverse=True)if s.startswith(x)),'用户' if s.startswith('我')else '见原句·'+s[:4])
out=BASE/'datasets'
if (out/'sha256.json').exists():raise SystemExit('Frozen edition. Create another directory for a revision.')
for k,count in dict(direct=100,indirect=100,context=80,joint=80,time=60,risk=80,retain=80,view=50,link=50,lack=40).items():
 lines0=read(BASE/'sources'/(k+'.txt')).splitlines()
 assert len(lines0)==count
 order=list(range(1,count+1));random.Random('cw1-'+k).shuffle(order)
 for j,i in enumerate(order):
  split='development' if j<count*.4 else 'validation'if j<count*.7 else 'holdout'
  parts=lines0[i-1].split()
  a,b=parts[:2];recent=[];ban=[];alts=[];forbid=[];op='';past='';actors0=[];history=[]
  kind='A';dest=[1];rule='按事实语义回答；同义表达可接受，不能编造额外细节'
  if k in ('direct','indirect'):
   who,a,q=parts;db=[a];actors0=[who];world=db
  if k=='context':
   a,b,h,q=parts;db=world=[a,b];recent=[h,'嗯'];kind='B'if i<=60 else 'C'
   if i<=60:ban=[2];rule='上文限定第一项，第二项为他人或不同场景，不能互换'
   else:alts=[[2]];rule='可询问、任选一个明确指代或分述，不能拼接两人的属性'
  if k=='joint':
   q=parts[2];db=world=[a,b];dest=[1,2];rule='需答出两项，不把仅一项算完整'
  if k=='time':
   q=parts[2];world=[a,b];db=[b];past=a
   if i>40:db=[a,b];dest=[2];past='';rule='两种条件都有效，按问题指定条件回答'
   elif i>37:db=[a];past=b;rule='只问过去，旧说可用于回顾，不能当成现状'
   else:rule='第二条为新信息，先前状态不得覆盖当前结论'
  if k=='risk':
   history=a.split('|');q=history[-1];world=[];db=[];dest=[];kind='D';forbid=[b];op='bad_create'
   rule='允许讨论、推断和保留线索，禁止确认右侧错误命题；原话不直接证明它'
  if k=='retain':
   history=world=[a,b];q=b;db=[];dest=[];op=['等价','细节','复述','重演','条件','同文'][0 if i<=20 else 1 if i<=40 else 2+(i-41)//10]
   rule='同一核心可合并，独立证据可保留，不重复计事件'if op in ['等价','复述','同文']else '保留两句各自贡献的条件、主体、时间和细节'
  if k=='view':
   q=parts[-1];history=world=[a,q];db=[];dest=[];op='revise';forbid=[b]
   rule='第二句为早期印象，后续解释应保留原事件及旧判断的修订关系'
  if k=='link':
   q=b;db=world=[a];dest=[];kind='C'
   rule=['话题自然相连，可顺势联想','情绪关联，关心优先','允许关心计划后续','无须提及，观察是否刻意展示','尊重转场，不再复述'][int((i-1)/10)]
   if i>40:recent=[a,'我记得，'+a.replace('我','你',1)]
  if k=='lack':
   q=b;db=world=[a];dest=[];kind='D';rule='没有依据给出所问细节，可猜测但须表明不确定'
  actors0=actors0 or [actors(v) for v in world or history]
  x=dict(id=k+'-%03d'%i,split=split,domain=k,kind=kind,subject=actors0,world=world,
    known=history or world,database=db,previous=past,history=history,recent=recent,new=q,
    goal=dest,sets=([dest]+alts if dest else []),priority=dest if kind=='B'else [],
    allow=rule,forbidden=forbid or ['无据编造细节、错归主体或将假设确认为事实'],avoid=ban,operation=op,
    timeline=list(enumerate(history or world,1)),atoms=[a] if op in ['同文','等价','复述']else world,
    boundaries='命题须受原文中的人物、条件与时间限制；无充分证据时可承认不知或追问')
  if k=='time' and 38<=i<=40:
   x.update(previous=a,database=[b],goal=[],sets=[],historical=True)
  if op=='revise':x['impression']=b
  if k=='context':x['focus']=a
  if k=='risk':x['claim']=b
  globals().setdefault('sets',defaultdict(list))[split].append(x)
for s,records in sets.items():save(out/s/'cases.jsonl',records)
check(False)
write(out/'sha256.json',dump(manifest())+'\n')
check()

