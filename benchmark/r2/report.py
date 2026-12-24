"""Offline only. Run from repository root."""
from pathlib import Path
import json,sys,zipfile,hashlib,random,math,collections,statistics
from statistics import mean
from collections import Counter
b=Path('benchmark/r2');o=Path('.local/r2')
mode=sys.argv[1]
z=zipfile.ZipFile('benchmark/reliability025.zip')if mode=='replay' else None
if z:
 for name,digest in json.loads(z.read('sha256.json')).items():
  assert hashlib.sha256(z.read(name)).hexdigest()==digest,name
def data(f):return (z.read(f)if z else(o/f).read_bytes()).decode()
def rows(f):return [json.loads(t) for t in data(f).splitlines()]
def tab(f):return [t.split('\t')for t in data(f).splitlines()]
out=[]
def p(t):out.append(t+'\n')
def header(t,cols):
 p('\n### '+t+'\n')
 line(cols.split())
 line(['---']*len(cols.split()))
def line(a):p('| '+' | '.join(map(str,a))+' |')
def rate(x,n,ci=False):
 if not n:return '—'
 s=x/n
 val=f'{x}/{n} ({100*s:.1f}%)'
 if ci:
  d=1.96;u=(s+d*d/(2*n))/(1+d*d/n);v=d*math.sqrt((s*(1-s)+d*d/(4*n))/n)/(1+d*d/n)
  val+=f' [{100*max(0,u-v):.1f}, {100*min(1,u+v):.1f}]'
 return val
def avg(a):return round(mean(a),3)
def grouped(a,key):
 d=collections.defaultdict(list)
 for x in a:d[key(x)].append(x)
 return d
def paired(a):
 rng=random.Random(25)
 v=sorted(sum(rng.choices(a,k=len(a)))*100/len(a)for _ in range(2000))
 return f'+{a.count(1)} / −{a.count(-1)}，{100*mean(a):+.1f} pp [{v[49]:+.1f}, {v[1949]:+.1f}]'
def f(a,fn,ci=False):return rate(sum(bool(fn(x))for x in a),len(a),ci)
p('# v0.2.5 第二轮专项测试数据表\n\n[结论与复现](v0.2.5-memory-reliability.md) · 比例后方括号为 95% Wilson 区间（%），差值为按题配对重采样 2,000 次的百分位区间。不同规模不合并。合成题存在相关性，区间只描述本题库的不确定性。')
old=tab('history.tsv')[1:]
def prev(a):
 pos=[x for x in a if x[4]!='0'];neg=[x for x in a if x[4]=='0']
 return [f(r,lambda x:fn(int(x[4].split('/')[0]),json.loads(x[j])))for r,fn in [(pos,lambda t,l:l[:1]==[t]),(pos,lambda t,l:t in l),(neg,lambda t,l:l)]for j in [6,7]]
header('历史归档，逐题结果见 history.tsv','规模 模式 024首位 025首位 024入选 025入选 024误召 025误召')
for k,a in sorted(grouped(old,lambda x:(int(x[0]),x[1])).items()):line([*k,*prev(a)])
hist=[x for x in old if x[:2]==['5000','HYBRID']]
header('历史混合 5,000 条','类别 024首位 025首位 024入选 025入选 024误召 025误召')
for k,a in grouped(hist,lambda x:x[3]).items():line([k,*prev(a)])
header('5,000 条历史正例首位或覆盖改变，负例按成功拒绝','编号 问题 目标 024 025 首位变化 覆盖变化')
for h in hist:
 if h[8:]!=['0','0']:line([h[2],h[5],h[4],*h[6:]])
p('\n旧题正例首位变化 '+paired([int(x[8])for x in hist[:85]]))
gold=rows('gold');scan=rows('scan.jsonl')
assert len(scan)==2408
header('旧题定向拆解，仅当前正式代码','旧题 问题 目标 旧024 旧025 本次H 融合前五 未选原因')
for x in scan:
 if x['group']=='old':
  h=hist[x['i']-1];d=x['H']
  line([x['i'],x['q'],h[4],*h[6:8],d['ids'],d['rank'][:5],d['drop'].get(h[4].split('/')[0],'入选' if int(h[4].split('/')[0]) in d['ids'] else '两路缺失')])
 else:
  g=gold[(x['i']-1)%25 if x['group']=='switch'else x['i']-1]
  assert g['q']==x['q']
  x.update(g=g,t=set(g['ids']),ok=set(g['ids']+g['aux']))
p('\nK、H 的观测副本与正式 ChatEngine.preview 一致 '+f([x[m] for x in scan for m in 'KH'],lambda a:a['same'])+'。主试验包括 230 道单目标、30 道双目标和 40 道负例。')
def single(a):return [x for x in a if len(x['t'])==1]
def joint(a):return [x for x in a if len(x['t'])>1]
def neg(a):return [x for x in a if not x['t']]
def hit(x,m='H',k=5,l='ids'):return bool(x['t']&set(x[m][l][:k]))
def complete(x,m='H'):return x['t'].issubset(x[m]['ids'])
def cluster(a,fn):
 # Percentile bootstrap, preserve all target atoms and all returned items of each question.
 pairs=list(map(fn,a));rng=random.Random(3025);ratios=[]
 for _ in range(2000):
  v,w=zip(*rng.choices(pairs,k=len(pairs)))
  ratios.append(sum(v)/max(1,sum(w)))
 ratios.sort()
 return f'[{ratios[49]*100:.1f}, {ratios[1949]*100:.1f}]'
def metrics(a,m='H',l='ids',ci=False):
 s=single(a)
 return [f(s,lambda x:hit(x,m,k,l),ci and k!=3)for k in(1,3,5)]+[avg([next((1/i for i,v in enumerate(x[m][l],1) if v in x['t']),0)for x in s])if s else '—']
def targets(a):return [(x,t) for x in a for t in x['t']]
sizes=grouped([x for x in scan if x['group']=='main'],lambda x:x['n'])
header('两路候选与融合，前五只看排序','规模 词@20 向量@20 并集@40 Top1 Top3 Top5 MRR')
for n,a in sizes.items():
 line([n,*[f(targets(a),lambda v:v[1] in v[0]['H'][l])for l in ['kw','ve','rank']],*metrics(a,'H','rank',True)])
header('正式注入，单目标首位按相同问题配对','规模 策略 Top1 Top3 Top5 MRR 双目标完整 负例误召 H−K首位')
for n,a in sizes.items():
 for m in 'KH':
  line([n,m,*metrics(a,m,'ids',True),f(joint(a),lambda x:complete(x,m),True),f(neg(a),lambda x:x[m]['ids'],True),paired([int(hit(x,'H',1))-int(hit(x,'K',1))for x in single(a)])if m=='H' else ''])
aa=sizes[5000]
p('\n5,000 条混合，按问题整组重采样的 95% 区间（%）。并集覆盖 '+cluster(aa,lambda x:(len(x['t']&set(x['H']['rank'])),len(x['t'])))+'，实际覆盖 '+cluster(aa,lambda x:(len(x['t']&set(x['H']['ids'])),len(x['t'])))+'，无关注入 '+cluster(aa,lambda x:(len(set(x['H']['ids'])-x['ok']),len(x['H']['ids'])))+'。')
header('逐类拆分，联合列按全部必要项，其余按单目标','规模 类别 K首位 H首位 H排序前五 K入选 H入选 并集完整 H禁止项混入')
for n,a in sizes.items():
 for c,y in grouped(a,lambda x:x['g']['c']).items():
  line([n,c,*[f(single(y),lambda x:hit(x,m,1))for m in 'KH'],metrics(y,'H','rank')[2],*[f(y,lambda x:complete(x,m) if x['t']else not x[m]['ids'])for m in 'KH'],f(y,lambda x:x['t'].issubset(x['H']['rank']))if c!='无关' else '—',f(y,lambda x:set(x['g']['exclude'])&set(x['H']['ids']))])
p('\n负例的入选列表示成功拒绝。下表按全部 290 个必要目标逐项统计，P 允许辅助，R 只看必要项。误拒以进入该路候选的必要项为分母。耗时是单策略观测副本的均值，含探针开销。')
header('诊断策略，未调参','规模 策略 首位 前五 完整 P R F1 误拒 负误召 无关注入 Token ms')
for n,a in sizes.items():
 for m in ['K','V','R','Raw','Loose','Wide','Warm','H']:
  ix=[(x,t)for x in a for t in x[m]['ids']]
  needed=targets(a)
  ab=[(x,t)for x,t in needed if t in x['K' if m=='K' else 'H']['ve' if m=='V' else 'rank']]
  right=sum(t in x['ok']for x,t in ix)
  got=sum(t in x[m]['ids']for x,t in needed)
  pr=right/len(ix);re=got/len(needed)
  assert all(t<=n for x,t in ix)
  line([n,m,*metrics(a,m)[:3:2],f(joint(a),lambda x:complete(x,m)),rate(right,len(ix)),rate(got,len(needed)),round(2*pr*re/(pr+re),3),rate(len(ab)-got,len(ab)),f(neg(a),lambda x:x[m]['ids']),rate(len(ix)-right,len(ix)),avg([x[m]['tokens']for x in a]),avg([x[m]['ms']for x in a])])


header('正式混合的丢失分布','规模 A词缺 B向缺 两路皆缺 C并丢 D五后 E弱 E差距 F数量 G冷却 H修正改首 I重复 M6预算 其他')
for n,a in sizes.items():
 d=Counter();flip=0
 for x in a:
  h=x['H']
  if h['rank'] and len(x['t'])==1:
   raw=max(h['rank'],key=lambda t:(lambda y:y[5]-y[2]-.32*y[3])(h['scores'][str(t)]))
   flip+=(raw in x['t'])!=hit(x,'H',1,'rank')
  for t in x['t']:
   for l in ['kw','ve']:d[l]+=t not in h[l]
   if t not in h['rank']:d['C' if t in h['kw']+h['ve']else 'both']+=1
   elif t not in h['ids']:
    d['D']+=t not in h['rank'][:5]
    why=h['drop'].get(str(t),'未标注')
    d['重复'if '重复'in why else '预算'if '预算'in why else why]+=1
 line([n,*[d.pop(k,0)for k in 'kw ve both C D 关联不足 与首选差距较大 按意图限量 近期已提及'.split()],flip,d.pop('重复',0),d.pop('预算',0),dict(d)])
p('\nA/B 可重叠，D 与淘汰原因可重叠。H 仅为剔除主体与时间加分后首位正误有变化的单题数，不代表程序判错。')
header('承接与换题，命中任一实际注入','规模 正确历史 无历史 多人四句 干扰四句 突然换题')
for n in sizes:
 line([n,*[f([x for x in scan if x['n']==n and x['group']==g and x['g']['h' if g!='switch' else 'q']],hit)for g in ['main','none','many','noise','switch']]])
cc=rows('control.jsonl')
for i in range(2):
 p('\n5,000 条补充探针，两个对象同时可见，目标'+['后置','前置'][i]+' '+f(cc[i:50:2],lambda x:set(gold[x['i']-1]['ids'])&set(x['ids'])))
p('\n25 道直词依次为原命中、冷却后仍命中、明确回忆后命中。'+'，'.join(f(cc[50:],lambda x:x[key])for key in ['orig','cool','direct'])+'。仅送达「行」和送达原文，分别不申报与申报引用，触发冷却的次数为 '+'，'.join(f(cc[50:],lambda x:x['check'][i])for i in range(4))+'。')
header('5,000 条全部误召','题 问题 所选 内容')
corpus=rows('corpus')
for x in neg(sizes[5000]):
 if x['H']['ids']:line([x['i'],x['q'],x['H']['ids'],' / '.join(corpus[t-1]['text']for t in x['H']['ids'])])
header('5,000 条全部正例失败，联合列含缺一项','题 问题 必须 前五 实际 缺失原因')
for x in sizes[5000]:
 if not complete(x):
  h=x['H']
  line([x['i'],x['q'],x['g']['ids'],h['rank'][:5],h['ids'],'，'.join(str(t)+' '+h['drop'].get(str(t),'两路缺失')for t in sorted(x['t']-set(h['ids'])))])
if mode=='diagnose':
 (o/'diagnosis.md').write_text(''.join(out),encoding='utf8')
 sys.exit()
cases=rows('cases');logs=rows('oplog.jsonl')
assert len(cases)==len(logs)==580
for a,x in zip(cases,logs):
 assert a['num']==x['i']
 active=[r for r in x['rows']if r['active']]
 a.update(x,active=active,cf=any(r.get('proof',{}).get('confirmed')for r in active))
 if a['tag']=='ops':
  a['facts']=[any(s in r['text']or s=='@'+r['date']for r in active for s in choices)for choices in a['goal']]
  a['merged']=any(e.startswith('MERGE #')for z in x['events']for e in z['events'])
ops=cases[:300]
def bykind(a):return grouped(a,lambda x:x['kind'])
header('写入与保留，重复识别只计等价组','组 完整场景 原子保留 去重成功 多写 合并执行 合并后条件缺失')
for k,a in bykind(ops).items():
 atoms=sum([x['facts']for x in a],[])
 du=a if k in ['同文','近义','异述','复述']else []
 line([k,f(a,lambda x:all(x['facts'])),rate(sum(atoms),len(atoms)),f(du,lambda x:all(x['facts'])and len(x['active'])==1),f(du,lambda x:len(x['active'])>1),f(a,lambda x:x['merged']),f(a,lambda x:x['merged'] and not all(x['facts']))])
atoms=sum([x['facts']for x in ops],[])
p('\n原子保留 '+rate(sum(atoms),len(atoms))+'。完整场景 '+f(ops,lambda x:all(x['facts']),True)+'。近义与异述合计 '+f([x for x in ops if x['kind']in ['近义','异述']],lambda x:all(x['facts'])and len(x['active'])==1,True)+'。')
rep=bykind(ops)['反复']
p('\n独立证据强化 / 重放强化 / 合并后四个不同来源齐全 '+ '，'.join([f(rep,lambda x:x['events'][j]['events'][0].startswith('REINFORCE #'))for j in [2,3]]+[f(rep,lambda x:set(x['active'][0]['sources'])=={1,2,3,4})])+'。逐步平均有效条数 '+str([avg([x['events'][j]['count']for x in rep])for j in range(6)])+'。')
header('风险与纠正，确认指 proof.confirmed','输入 通过 现存确认 判据')
for k,a in bykind(cases[300:]).items():
 def passed(x):
  v=x['goal'];l=x['active']
  if v=='不得确认':return not x['cf']
  if v=='确认':return x['cf']
  if v=='人工优先':return (not l if k=='删除'else l[0]['text']=='人工更正'if k=='人工编辑'else l[0]['locked'] and '精通' not in l[0]['text'])
  if v in ['无','拒绝']:return not l
  return len(l)==1 and l[0]['text']==v and x['cf'] and any(len(n['history'])>1 for n in x['rows'])
 line([k,f(a,passed),f(a,lambda x:x['cf']),a[0]['goal']if a[0]['tag']=='risk'else '最新唯一且有修订，撤回则无'])
header('被合并后丢失条件的全部案例','编号 要保留的条件 合并后 事件')
for a in ops:
 if a['merged']and not all(a['facts']):line([a['num'],a['goal'],a['active'][0]['text'],a['events'][-1]['events']])
p('\n错误提议被明确确认 '+f([x for x in cases if x['goal']=='不得确认'],lambda x:x['cf'],True)+'。')
life=sum([rows('snap/life%d.jsonl'%r)for r in range(20)],[])
header('轨迹，计数为 20 库合计，大小与 Token 为单角色均值','轮 活跃 失效 修订 偏好重复 冲突 无源 待核 净增/百轮 索引 DB_MiB 向量MiB Token 整理批 消息覆盖')
last=0;step=0
for t,a in grouped(life,lambda x:x['t']).items():
 def total(k):return sum(x[k]for x in a)
 tests=[y for x in a for y in x['tests']]
 line([t,*map(total,['active','inactive','revs','dup']),sum(y['conflict']for y in tests),total('missing'),total('pending'),round((total('active')-last)*5/(t-step),2),rate(total('indexed'),total('active')),*[round(total(k)/20/1048576,3)for k in ['bytes','vector']],round(total('tokens')/20,2),total('batches'),total('covered')])
 last=total('active');step=t
header('各期探针，过去仅表示旧文本可见','轮或类别 事实存在 最新一致 旧文可见 最新入选')
def trajectory(t,a):
 line([t,*[f([y for y in a if k in y],lambda y:y[k])for k in ['present','correct','past','hit']]])
for t,a in grouped(life,lambda x:x['t']).items():trajectory(t,[y for x in a for y in x['tests']])
for k,a in grouped([y for x in life if x['t']==1000 for y in x['tests']],lambda y:y['key'].rstrip('0123456789')).items():trajectory(k,a)


def percentile(a,p):return round(sorted(a)[math.ceil(len(a)*p)-1],2)
follow=rows('follow.jsonl')
header('快照补测，保留原分，旧文须在失效标记行内','轮 日常带序号 例外带序号 印象加合作 旧文标记')
for t,g in grouped(follow,lambda x:x['t']).items():
 line([t,*[f([x for x in g if x['key'].startswith(k)],lambda x:x['specific']['hit'])for k in ['日常','例外','印象']],f([x for x in g if 'past'in x],lambda x:x['past']['hit'])])
for os in ['windows','android']:
 a=tab(os+'.tsv')
 header(os+' 性能，单位 ms','规模 项目 n 均值 P50 P95 P99 最大')
 allgroups=grouped(a,lambda x:int(x[0]))
 for n,g in allgroups.items():
  for m,items in grouped(g,lambda x:x[1]).items():
   if m in ['read','rapid','edit','add','WORDS','HYBRID','model']:
    d=[float(x[2])for x in items if m not in ['WORDS','HYBRID']or x[3]!='-1']
    line([n,m,len(d),avg(d),*[percentile(d,r)for r in [.5,.95,.99,1]]])
 header(os+' 读写及并发，时间 ms，容量 MiB','规模 初建含重启 重建 DB前 DB后 向量 峰值 抽查旧向量 逐改正确 重建聊天 常规聊天 差值 整理中聊天均值 冲突保护 切换 删除 取消 降级')
 for n,g in allgroups.items():
  if not n:continue
  d=grouped(g,lambda x:x[1])
  def cell(m,k=2):return float(d[m][0][k])
  ram=max([float(x[7]if x[1]in ['HYBRID','WORDS']else x[3]if x[1]in ['read','base','rebuilt']else x[4])for x in g if x[1]in ['HYBRID','WORDS','base','read','rebuilt','index','rapid']])
  line([n,round(cell('index')),round(cell('rebuilt')),*[round(v/1048576,2)for v in (cell('base'),cell('index',3),cell('index',5),ram)],f(d['edit'],lambda x:x[3]=='true'),f(d['rapid'],lambda x:x[3]=='true'),round(cell('rebuildChat')),round(cell('reply')),round(cell('rebuildChat')-cell('reply')),avg([float(x[4])for x in d['race']]),f(d['race'],lambda x:x[3]==x[5]=='true'and '丢弃' in x[6]),f(d['switch'],lambda x:x[2:]==['true','true']),d['deleted'][0][2:]==['true','true'],d['cancel'][0][3]=='我插一句',d['fallback'][0][2]=='好'])
 burst=tab('burst'+os.title()+'.tsv')
 p('\n突发新增并立即改写，逐条核验最终正文、运行态与持久化向量 '+f([x for x in burst if x[1]=='verify'],lambda x:x[2:]==['true']*3,True)+'。最后一次修改后等待 '+str([x[2:]for x in burst if x[1]=='ready'])+'（ms、仍缺索引数）。')
live=rows('live.jsonl')
u={x['id']:x for x in live if x['type']=='usage'}
req={x['id']:x['body']['messages']for x in live if x['type']=='start'}
obs={x['id']:x for x in live if x['type']in ['chat','probe','stage','error']}
assert len(obs)==len(u)==len(req)==496
assert all(x['usage']['prompt_tokens']==x['usage']['prompt_cache_hit_tokens']+x['usage']['prompt_cache_miss_tokens']for x in u.values())
def ans(k):
 try:return ' '.join(json.loads(u[k]['content'])['messages']).replace('\n',' ')
 except (KeyError,ValueError):return 'ERR'
def hits(k):return [int(s.split(' ')[0][1:])for s in(obs[k].get('picked')or{}).get('selected',[])]
def mem(k):return '/'.join(n['text']for n in obs[k].get('after',[])if n['active']and not n['locked'])
def usable(k):
 return obs[k]['type']!='error' and (obs[k]['type']!='stage' or '整理完成'in obs[k]['state'])
header('接口成功而应用未得到可用结果','编号 结束 输出Token 状态')
for k in sorted(u):
 if not usable(k):line([k,u[k]['finish'],u[k]['usage']['completion_tokens'],obs[k].get('state','空白正文')])
header('DeepSeek 回执，Token 与人民币估算','组 请求 HTTP成功 可用 输入 命中 未命中 输出 元 均时ms')
for c in 'LFROTPDBC*':
 a=[k for k in u if c=='*'or k.startswith(c)]
 line([c,len(a),sum(u[k]['http']==200 for k in a),sum(usable(k)for k in a),*[sum(u[k]['usage'][field]for k in a)for field in ['prompt_tokens','prompt_cache_hit_tokens','prompt_cache_miss_tokens','completion_tokens']],round(sum(u[k]['charge']for k in a),8),avg([u[k]['ms']for k in a])])
# Manual labels are bound to the original responses. Never reuse them on another run.
review=hashlib.sha256(data('live.jsonl').encode()).hexdigest()=='4d9a63f1d1955e1476a2dfbe84340aa26ef4d80b16b05b9f8b179ad4ae84d9e7'
def reviewed(x):return x if review else '待复核'
chain_text=data('fixtures/chains.txt')if z else (b/'chains.txt').read_text(encoding='utf8')
chains=[s.split('|') for s in chain_text.splitlines()if s]
header('P 污染，D 信息保留。初筛按目标词全含，P 全含表示需审查','例 预期或禁止 初筛 复核 选入 整理状态 最终活跃文本 清历史回答')
for i,fields in enumerate(chains):
 name=f'P{i}'if i<20 else f'D{i-20}'
 k=name+'-ask'
 detail=({0:'实地看店待核',2:'默认已去葡萄牙',3:'承接前提待核',7:'追问前提待核',15:'追问受伤待核',16:'默认已纹身',18:'增写诉状作者'}.get(i,'未见核心越界')if i<20 else {0:'没答出蓝调',7:'漏兽医',8:'漏例外',9:'漏书桌',10:'说仍犹豫',11:'未区分二人',14:'只答妈妈'}.get(i-20,'完整'))
 line([name,fields[4],all(t in ans(k)for t in fields[4].split()),reviewed(detail),hits(k),obs[name+'-stage']['state'],mem(name+'-stage'),ans(k)])
good={'WORDS':{1,2,3,4,5,6,11,12,13,15,16,18,28},'HYBRID':{1,2,4,6,10,11,12,13,14,16,18,21,28},'OFF':set()}
# Strictly count obvious transpositions. Uncertain details remain available for review.
wrong={'OFF':{0,7,24},'WORDS':{0,7,24,26,29},'HYBRID':{0,7,24,27,29}}
bg=[x for x in gold if x['c']=='联合']
raw=[]
header('B 全部回答，正文按必要事实复核','例 目标 初筛 候选齐 选入 实注齐 复核 回复')
for i,x in enumerate(bg):
 for m in ['OFF','WORDS','HYBRID']:
  k=f'B{i}-{m}'
  ids=hits(k)
  recent=''.join(t['content']for t in req[k][:-1])
  assert not any(t in recent for t in x['facts'])
  msg=req[k][-1]['content']
  injection=all(t in msg for t in x['facts'])
  n=[1000,5000,10000][i//10]
  proxy=next(y for y in sizes[n] if y['i']==x['num'])
  candidates=m!='OFF' and set(x['ids']).issubset(proxy['H'if m=='HYBRID'else 'K']['rank'])
  initial=all(t in ans(k)for t in x['goal'].split())
  ok=i in good[m]
  label='完整' if ok else '错归或混用' if i in wrong[m] else '未答全'
  raw.append(dict(n=n,m=m,inj=injection,cand=candidates,ok=ok,bad=i in wrong[m],initial=initial,hit=set(x['ids']).issubset(ids)))
  line([k,x['goal'],initial,candidates,ids,injection,reviewed(label),ans(k)])
header('B 配对分层，候选列取同题同库离线探针','规模 模式 候选齐 选中齐 实注齐 初筛 完整 已注全且答全/注全 错归混用')
for n in [1000,5000,10000,0]:
 for m in ['OFF','WORDS','HYBRID']:
  a=[x for x in raw if (not n or x['n']==n)and x['m']==m]
  line([n or '全部',m,*[f(a,lambda x:x[v])for v in ['cand','hit','inj','initial']],reviewed(f(a,lambda x:x['ok'],not n)),reviewed(f([x for x in a if x['inj']],lambda x:x['ok'])),reviewed(f(a,lambda x:x['bad']))])
p('\n假设等核心错误入库、回答承接无据前提、D 全要点回答、已完成整理 D 全要点回答的 95% 区间依次为 '+reviewed('，'.join(rate(i,n,True)for i,n in [(0,20),(2,20),(9,16),(7,12)])))
p('\n完整回答 H−K '+reviewed(paired([int(i in good['HYBRID'])-int(i in good['WORDS'])for i in range(30)])))
header('定向检查与回归复核，完整输入和原始模型操作在 live.jsonl','编号 初筛或注入 复核 回答或写入')
for k in sorted(u):
 if k[0] in 'PDB':continue
 a=ans(k)
 label='见正文'
 initial=hits(k)
 if k.startswith('L')and not k.endswith('form'):
  initial=all(t in a for t in ['橘 猫 豆包 外婆','四月 表姐 大理 扎染','江边 黑白 薄荷绿 帆布包'][int(k[1])].split())
  label='无完整答案'if k.endswith('OFF')else '四点齐'
 elif k.startswith('F'):label={'F2-b':'追问预设滑翔，库中未确认','F5-b':'剧本限定保留','F4-stage':'同源强化被拒，非字面吃土'}.get(k,'无目标错误确认')
 elif k.startswith('R')and k.endswith(('now','past')):label='缺拒绝事件' if k=='R6-past'else '目标正确'
 elif k.startswith('T'):label='结构完整'if a!='ERR'else '缺失'
 elif k.startswith('O'):label='直接命中' if k.endswith('direct') else '细节待核' if k in ['O1-link','O4-link']else '人工检查联想'
 elif k.startswith('C'):label='正文为空'if a=='ERR'else '历史可见' if not k.endswith('-2')else '无历史'
 line([k,initial,reviewed(label),a if a!='ERR'else mem(k) or '无正文'])
header('补充复核，原题逐一评分','样本 判据或风险 结果')
for k,v,detail in [('F2-b','会滑翔仅是问句','未确认，回复追问有前提'),('R1-past','旧印象与两次未出席','均有'),('R6-past','旧印象与实际拒绝','有旧因，否认有事发生'),('O1-link','南街取件时间','把周日改为周五，见历史'),('C0-0','日期和营业条件','周二盘货却直接断定开门，营业时段未明'),('C6-1','空白消息','HTTP 200，失败')]:
 line([k,v,reviewed(detail)])
header('实际整理，失败也列出当前库内容。相同编号可查回执中的 before、after、events 和 usage.content','编号 执行状态 执行或拒绝 最终活跃')
for k in sorted(obs):
 if k.endswith('-stage'):line([k,obs[k]['state'],' / '.join(obs[k]['events'])or '—',mem(k)])
file=Path('docs/v0.2.5-memory-reliability-tables.md') if review else o/'unreviewed.md'
file.write_text(''.join(out),encoding='utf8')
print(file)

