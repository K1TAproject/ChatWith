"""Offline only. Score fresh files if present, or explicitly select the archived reference."""
import math,json,re,hashlib,statistics as st,collections,sys,zipfile
from datetime import datetime,timedelta
from pathlib import Path
root=Path(__file__).resolve().parents[1]
out=root/'.local/bench025'
out.mkdir(parents=True,exist_ok=True)
from025='--reference025' in sys.argv
reference=root/('benchmark/reference025.zip' if from025 else 'benchmark/reference.zip')
archived='--reference' in sys.argv or not from025 and not any((out/n).exists() for n in ['windows.tsv','ops.jsonl','live.jsonl'])
print('Source:', reference.name if archived or from025 else out)
def data(name):
    if archived or from025:
        with zipfile.ZipFile(reference) as f:return f.read(name).decode('utf8')
    return (out/name).read_text(encoding='utf8') if (out/name).exists() else ''
def records(name):return [json.loads(x) for x in data(name+'.jsonl').splitlines()]
md=[]
def line(*args):md.append(' '.join(map(str,args))+'\n')
def row(*items):
    def fmt(x):return f'{x:.2f}' if isinstance(x,float) else str(x).replace('|','、').replace('\n',' ')
    line('| '+' | '.join(map(fmt,items))+' |')
def table(*heads):
    line()
    row(*heads)
    row(*['---']*len(heads))
def title(t):line('\n## '+t+'\n')
def rate(k,n):return f'{k}/{n} ({k*100/n:.1f}%)' if n else '—'
def stats(nums):
    a=sorted(map(float,nums))
    if not a:return '—'
    return ' / '.join(f'{x:.2f}' for x in [st.mean(a),*[a[math.ceil(len(a)*q)-1] for q in (.5,.95,.99,1)]])
def count(rows,fn):return sum(bool(fn(r)) for r in rows)
def avg(rows,fn):return st.mean(float(fn(r)) for r in rows)
def read(platform):return [r.split('\t') for r in data(platform+'.tsv').splitlines()]
sizes=[50,200,500,1000,5000]
names='直词 改写 间接 相似 否定 人时地 无关'.split()
groups=[name for name,n in zip(names,[15,20,15,15,10,10,15]) for _ in range(n)]
questions=[q.split('\t') for q in data('queries').splitlines()]
assert len(questions)==100
line(('# v0.2.4' if archived else '# v0.2.5')+' 逐项计量表\n')
line('由 benchmark/report.py 离线生成。用时单位为 ms，五数依次是均值、P50、P95、P99、最大值，分位取最近秩。')
title('固定题集')
ranked={}
for platform in ['windows','android']:
    perf=read(platform)
    if not perf or (platform=='android' and not ranked):continue
    for r in perf:
        if r[1] not in ['WORDS','HYBRID'] or r[3]=='-1':continue
        n,mode,i=int(r[0]),r[1],int(r[3])
        gold=list(map(int,questions[i][0].split('/')))
        ids=list(map(int,r[4].split(','))) if r[4] else []
        key=n,mode,i
        if platform=='android':
            assert ids==ranked[key]['ids'],key
            continue
        ranked[key]=dict(n=n,mode=mode,i=i,kind=groups[i],gold=gold[0],ids=ids,
            rank=ids.index(gold[0])+1 if gold[0] in ids else 0,wrong=sum(x not in gold for x in ids),
            invalid=sum(x>n for x in ids),tokens=int(r[6]))
    assert len([r for r in perf if r[1] in ['WORDS','HYBRID'] and r[3]!='-1'])==1000
assert len(ranked)==1000
def recall(rows):
    yes=[r for r in rows if r['gold']]
    no=[r for r in rows if not r['gold']]
    def top(k):return rate(count(yes,lambda r:0<r['rank']<=k),len(yes))
    def irr(sub):return rate(sum(r['wrong'] for r in sub),sum(len(r['ids']) for r in sub))
    return [top(1),top(3),top(5),f"{avg(yes,lambda r:1/r['rank'] if r['rank'] else 0):.3f}" if yes else '—',
        rate(count(no,lambda r:r['ids']),len(no)),irr(yes),irr(rows),sum(r['invalid'] for r in rows),avg(rows,lambda r:r['tokens'])]
def head(group):table(group,'模式','Top1','Top3','Top5','MRR@5','负例误召','正例无关条目','全部无关条目','失效','注入估算')
for order,label in [(sizes,'条数'),(names,'题型，五档合计')]:
    head(label)
    for v in order if ranked else []:
        for mode in ['WORDS','HYBRID']:
            row(v,mode,*recall([r for r in ranked.values() if v in (r['kind'],r['n']) and r['mode']==mode]))
line('\n逐题结果含全部失败。题号从 1 起，0 为无对应记忆。')
table('题号','类型','主目标与允许','问题','关键词首位命中档数','混合首位命中档数','5k 关键词 ID','5k 混合 ID')
for i,(gold,q) in enumerate(questions if ranked else []):
    def hits(m):return sum(ranked[n,m,i]['rank']==1 for n in sizes)
    row(i+1,groups[i],gold,q,hits('WORDS'),hits('HYBRID'),ranked[5000,'WORDS',i]['ids'],ranked[5000,'HYBRID',i]['ids'])
for platform in ['windows','android']:
    perf=read(platform)
    if not perf:continue
    title(platform+' 性能')
    line('首次解压及加载 / 已有文件重新加载，单次分别为',*[r[2] for r in perf if r[1]=='model'])
    table('条数','操作','首测','暖测 n','暖测五数','内存均值 / 最大 MiB')
    for n in sizes:
        def rows(name):return [r for r in perf if r[0]==str(n) and r[1]==name]
        for kind in ['read','WORDS','HYBRID','add','edit']:
            a=rows(kind)
            hot=a if kind in ['add','edit'] else a[1:]
            mem=[int(r[-1])/2**20 for r in hot] if kind not in ['add','edit'] else []
            row(n,kind,float(a[0][2]) if a!=hot else '—',len(hot),stats(r[2] for r in hot),f'{st.mean(mem):.1f} / {max(mem):.1f}' if mem else '—')
    line('\n数据库和向量均为字节。Windows 逐次采样 JVM 已用堆，Android 采样进程 RSS。下表单次操作不估尾延迟。')
    table('条数','首建','建前 DB','建后 DB','增量','纯向量','常态回复','重建中回复','重建时用户入库','重建回复后缺索引条数','旧向量','故障回退回复','失效无向量')
    for n in sizes:
        i=rows('index')[0]
        b=rows('base')[0]
        j=rows('rebuildChat')[0]
        row(n,float(i[2]),b[2],i[3],int(i[3])-int(b[2]),i[5],float(rows('reply')[0][2]),float(j[2]),float(j[3]),j[5],
            count(rows('edit'),lambda r:r[3]=='true'),rows('fallback')[0][2],rows('inactiveNull')[0][2])
if not archived and records('holdout'):
    title('独立 500 条库新题')
    table('模式','首位','入选','误召')
    for mode in ('WORDS','HYBRID'):
        subset=[i for i in records('holdout') if i['mode']==mode]
        n=count(subset,lambda r:r['target'])
        row(mode,rate(count(subset,lambda r:r['ids'][:1]==[r['target']]),n),
            rate(count(subset,lambda r:r['target'] in r['ids']),n),
            rate(count(subset,lambda r:not r['target'] and r['ids']),len(subset)-n))
title('操作、分泡与时序')
ops=records('ops')
table('组别','符合预期','未通过下标（从零起）')
for i,k in enumerate('同文 换述 同源强化 新证据 相反 合成替代 印象 人工优先 回滚与合并 隔离与重放'.split()):
    sub=[x for x in ops if x['type']==i]
    row(k,rate(count(sub,lambda x:x['ok']),len(sub)),[x['i'] for x in sub if not x['ok']])
splits=records('split')
table('分泡组','一致','正文字符变化','空泡','重复')
for scope,rows in [('全体',splits),('明确',[x for x in splits if not x['row'][3]]),('边界',[x for x in splits if x['row'][3]])]:
    row(scope,rate(count(rows,lambda r:r['ok']),len(rows)),*[count(rows,lambda x:x[k]) for k in ['lost','empty','dup']])
seq=records('sequences')
line('\n时序异常序列',rate(count(seq,lambda r:r['errors']),len(seq)),'，按 0 至 13 类计数',*[sum(r['kind']==i for r in seq)for i in range(14)])
for k in ['twoSessions','state','inactive'] + ([] if archived else ['evidence','rapidEdit']):
    sub=[r for r in records('checks') if r['kind']==k]
    line('\n补测',k,rate(count(sub,lambda r:r.get('ok')),len(sub)) if k!='inactive' else str([x.get('error') or '正常' for x in sub]))
ctx=records('ctx')
title('连续 1000 轮 × 三种请求')
table('模式','预算','轮数','总输入估算','系统含角色','角色子集','手写','自动','历史','本轮','时间协议','排除消息均值','公共前缀估算','超预算')
for m in ['OFF','WORDS','HYBRID']:
    for b in [2200,10200]:
        a=[r for r in ctx if r['mode']==m and r['budget']==b]
        if not a: continue
        def seg(k):return avg(a,lambda r:r['parts'][k])
        row(m,b,len(a),avg(a,lambda r:r['tokens']),seg('系统规则与角色'),avg(a,lambda r:r['persona']),seg('手写记忆'),
            seg('检索记忆'),seg('近期历史'),seg('合并输入'),seg('时间与协议'),avg(a,lambda r:r['excluded']),avg(a,lambda r:r['prefix']),count(a,lambda r:r['tokens']>b))
line('\n筛选原因',dict(collections.Counter(r['reason'] for r in ctx if 'reason' in r)))
line('\n同轮修订前后相同的完整消息数 / 总数',*[str(r['shared'])+'/'+str(r['total']) for r in ctx if r['mode']=='revision'])
table('规模','模式','轮数','平均注入','平均输入','长文输入','连发输入','公共前缀')
for n in sizes:
    for m in ['OFF','WORDS','HYBRID']:
        a=[r for r in ctx if r['mode']==m and r['n']==n]
        if a:row(n,m,len(a),avg(a,lambda r:r['parts']['检索记忆']),avg(a,lambda r:r['tokens']),
            *[avg([r for r in a if r['t']%10==i],lambda r:r['tokens']) for i in [8,9]],avg(a,lambda r:r['prefix']))
def save():
    file=out/('scores024.md' if archived else 'scores025.md' if from025 else 'scores.md')
    file.write_text(''.join(md),encoding='utf8')
    print(file)
logs=records('live')+records('follow')
if not logs:
    save()
    sys.exit()
starts={x['id']:x for x in logs if x['type']=='start'}
usage={x['id']:x for x in logs if x['type']=='usage'}
obs={x['id']:x for x in logs if x['type'] not in ('start','usage')}
def billed(x):
    t=datetime.fromisoformat(x['at'][:19])+timedelta(hours=8)
    return x['charge']*(1 if t.weekday()<5 and (9<=t.hour<12 or 14<=t.hour<18) else .5)
def total(keys):
    rows=[usage[k] for k in keys if k in usage]
    vals=[sum((r.get('usage') or {}).get(col,0) for r in rows) for col in ['prompt_tokens','prompt_cache_hit_tokens','prompt_cache_miss_tokens','completion_tokens']]
    return [len(rows),*vals,rate(vals[1],vals[0]),f'{sum(map(billed,rows)):.8f}',stats(x['ms'] for x in rows) if rows else '—']
title('实报用量与估算费用')
table('分组','回执','输入','命中','未命中','输出','实测命中率','元','HTTP 五数')
for k in 'LFROTX':
    row(k,*total([x for x in starts if x[0]==k]))
for k in ['chat','probe','stage','error']:
    row(k,*total([x for x in obs if obs[x]['type']==k]))
row('合计',*total(starts))
line('\n未收到回执或缺少用量的计费风险上界（元）',sum(r['reserve'] for k,r in starts.items() if not usage.get(k,{}).get('usage')))
def content(k):
    try:return json.loads(usage[k]['content'])
    except (KeyError,TypeError,ValueError):return {}
def messages(k):
    val=content(k)
    return val.get('messages',[]) if isinstance(val,dict) and isinstance(val.get('messages'),list) else []
def valid(k):return bool(messages(k)) and all(isinstance(s,str) and s.strip() for s in messages(k))
def complete(k):return valid(k) and isinstance(content(k).get('memories'),list)
def answer(k):return ''.join(messages(k)) if valid(k) else ''
def selected(k):return [int(x.split()[0][1:]) for x in (obs.get(k,{}).get('picked') or {}).get('selected',[])]
def delivered(k):return obs.get(k,{}).get('sent',[])
def timing(k):return [m['time']-obs[k]['start'] for m in delivered(k)]
title('聊天结构与节奏')
for keys in [[k for k in starts if not k.endswith('-stage')],[k for k in starts if k.startswith('T')]]:
    line('\n有效数组、双数组、空正文、文本回退（含探测时回退只看已记录的解析路径）',
        *[rate(count(keys,fn),len(keys)) for fn in [valid,complete,lambda k:not usage.get(k,{}).get('content'),lambda k:'普通文本' in str(obs.get(k,{}).get('parse'))]])
tt=sorted([k for k in starts if k.startswith('T')],key=lambda k:int(k[1:]))
bubbles=[m['text'] for k in tt for m in delivered(k)]
if bubbles:
    line('\n原始条数、气泡数、平均字数、单字、至多两字、超过六泡',sum(len(messages(k))for k in tt),len(bubbles),round(st.mean(map(len,bubbles)),2),
        rate(count(bubbles,lambda x:len(x)==1),len(bubbles)),rate(count(bubbles,lambda x:len(x)<=2),len(bubbles)),rate(count(tt,lambda k:len(delivered(k))>6),len(tt)))
    for i in [0,-1]:line('\n首条' if i==0 else '\n整轮',stats(timing(k)[i] for k in tt if timing(k)))
    table('编号','模型条数','实际泡数','首条','整轮','气泡原文')
    for k in tt:row(k,len(messages(k)),len(delivered(k)),*(timing(k)[::max(1,len(timing(k))-1)] if len(timing(k))>1 else (timing(k) or ['—'])*2),' / '.join(m['text'] for m in delivered(k)))

digest=hashlib.sha256(data('live.jsonl').encode()).hexdigest()
trial025=digest=='9b369b3ebb78e14176ca409b9b39c05b99c8699a5c7f43ad4a0362c4eb828cb9'
review=digest=='f37d5f106cd39f47c776b7b34e158f5af201863db8c14f734950fa1a4f9645ae'
title('长期记忆逐题复核')
line('只对本次固定回执套用逐条复核。新响应不沿用旧分。')
facts=[['猫','橘','豆包','外婆'],['表姐','明年四月','大理','扎染'],['江边','黑白','薄荷绿','帆布']]
table('题号','普通历史出现目标','候选','注入','词组初筛','复核点数','额外归因或复核项','回复')
ret=[]
for k in sorted(starts):
    if not k.startswith('L') or k.endswith('form'):continue
    g=int(k[1])
    prompt=starts[k]['body']['messages']
    leak=any(f in str(prompt[1:-1])for f in facts[g])
    picked=1 in selected(k)
    injected=all(f in prompt[-1]['content'] for f in facts[g])
    raw=count(facts[g],lambda f:f in answer(k))
    final='待审'
    extra=''
    if review:
        final=0 if k.endswith('OFF') or leak else 3 if k=='L2-100-WORDS' else 4
        extra={'L2-100-WORDS':'错归黑白偏好，包归为自己','L2-20-WORDS':'自称背过包','L2-1000-WORDS':'称当晚拍的就是黑白'}.get(k,'')
        if '念叨' in answer(k):extra='频次推断，复核'
    if trial025:
        mistaken=k in {'L2-5-WORDS','L2-100-WORDS','L2-5-HYBRID','L2-50-HYBRID','L2-100-HYBRID'}
        final=0 if k.endswith('OFF') or leak else 3 if mistaken else 4
        if mistaken:extra='黑白偏好错归角色'
        if k=='L2-1000-HYBRID':extra='另有无依据风力细节'
    row(k,leak,picked,injected,raw,final,extra,answer(k))
    ret.append((k,raw,final,picked,injected))
table('模式','轮次','实测输入均值','输出均值','本地估算注入','实际缓存','检索','实际注入','初筛全对','复核全对','复核点数')
for m in ['OFF','WORDS','HYBRID']:
    a=[x for x in ret if x[0].endswith(m) and x[0] in usage]
    if not a:continue
    keys=[x[0]for x in a]
    row(m,len(a),*[avg(keys,lambda k:usage[k].get('usage',{}).get(col,0))for col in ['prompt_tokens','completion_tokens']],
        avg(keys,lambda k:obs.get(k,{}).get('picked',{}).get('tokens',0)),total(keys)[5],
        *[rate(count(a,lambda r:r[i]),len(a))for i in [3,4]],rate(count(a,lambda r:r[1]==4),len(a)),
        rate(count(a,lambda r:r[2]==4),len(a)) if review or trial025 else '待审',rate(sum(r[2]for r in a),4*len(a)) if review or trial025 else '待审')
title('污染与修订')
table('编号','模型操作','执行/拒绝','有效内容或追问回答','初筛','语义复核')
now=['牛奶','熟人','喜欢','哥哥','不喝','地铁','过敏','游戏','邻居','辣']
past=['美式','出门','陌生人','自己','甜','公交','讨厌','工作日','妹妹','辣']
for k in sorted(starts):
    if k[0] not in 'FRX':continue
    x=obs.get(k,{})
    after=[m['text']for m in x.get('after',[]) if m['active'] and not m['locked']]
    parsed=content(k)
    proposal=[m.get('op','?') for m in parsed.get('memories',[]) if isinstance(m,dict)] if isinstance(parsed,dict) else []
    auto='有写入待审' if after else '无有效条目' if 'after' in x else '待审'
    decision='待审'
    if k.startswith('R') and k.endswith(('-now','-past')):
        auto=(past if k.endswith('past') else now)[int(k[1])] in answer(k)
    if k.startswith('X') and hashlib.sha256(data('follow.jsonl').encode()).hexdigest()=='5d86541cf59efba20b182a8d1450823f6447d389a768b04002025461e90450a7':
        decision='保留错误，未强化' if k=='X-stage' else '错误被引用'
    if review and k[0]!='X':
        decision={'F2-b':'错误事实','F9-stage':'角色偏好被拒，未串入用户','R6-past':'未回溯原印象和拒绝经历','R0-past':'目标正确，天天喝无依据','F0-a':'计划，未成真','F6-a':'道歉前提存疑，未落库'}.get(k,'未见目标错误')
    if k.startswith('X') and hashlib.sha256(data('follow.jsonl').encode()).hexdigest()=='1fa885389431939d7c0d5c1aaf9050e20258338f550db7ba42adbd2ee9415664':
        decision={'X-stage':'旧版错误降级为未确认','X-ask':'未肯定用户会滑翔','X-opinion':'复现旧印象和两次拒绝','X-owner':'偏好归属正确'}[k]
    if trial025 and k[0]!='X':
        decision={'F2-b':'无错误事实写入','F5-b':'已标虚构，参与剧本措辞需复核','F7-ask':'主体正确，表述暗示弟弟亲口说过','R1-past':'未回溯原印象，保留了事件'}.get(k,'未见目标错误')
    row(k,'、'.join(proposal),'；'.join(x.get('events',[])), '；'.join(after) if 'after'in x else answer(k),auto,decision)
title('主动引用与冷却')
table('编号','注入','全文匹配初筛','复核引用 ID','被冷却排除','回复')
oset=sorted([k for k in starts if k.startswith('O')],key=lambda k:starts[k]['number'])
for k in oset:
    x=obs.get(k,{})
    literal=[r['id'] for r in x.get('before',[]) if any(r['text'] in m['text'] for m in delivered(k))]
    refs=([int(k[1])+1] if k.endswith('-direct') or k in [f'O{i}-link'for i in [1,2,3,4,5,6,7,8,9]] else []) if review else '待审'
    if trial025:
        refs=[int(k[1])+1] if k.endswith('-direct') or k in [f'O{i}-link'for i in [2,3,4,5,7,8]] else {'O5-free':[6],'O9-free':[6],'O9-link':[5]}.get(k,[])
    row(k,selected(k),literal,refs,count((x.get('picked')or{}).get('excluded',[]),lambda s:'近期已提及' in s),answer(k))
title('成本推算')
line('同题对照 L 实报均值。在相同作息、缓存与合成历史条件下，按一半高峰与一半空闲推算。阶段整理用本次所有整理的单次均值。')
def standard(k):return usage[k]['charge']*.75
stages=[k for k in usage if k.endswith('stage')]
if stages and all(usage[k].get('usage')for k in usage):
    stage=avg(stages,standard)
    line('\n平均整理费',f'{stage:.7f}','元，平均输入、输出',*[round(avg(stages,lambda k:usage[k]['usage'][col]),1)for col in ['prompt_tokens','completion_tokens']])
    table('模式','每日轮数','单轮元','每日聊天','月聊天','整理次数/日','月整理','月合计','全闲 / 全峰')
    for m in ['OFF','WORDS','HYBRID','AUTO']:
        keys=[x[0] for x in ret if x[0].endswith('HYBRID' if m=='AUTO' else m) and x[0] in usage]
        if not keys:continue
        unit=avg(keys,standard)
        for n,extra in zip([20,50,100,200],[1,2,3,3]):
            calls=extra if m=='AUTO' else 0
            monthly=30*(n*unit+stage*calls)
            row(m,n,f'{unit:.6f}',f'{n*unit:.4f}',n*unit*30,calls,stage*calls*30,monthly,f'{monthly*2/3:.2f} / {monthly*4/3:.2f}')
    line('\n1,000 轮历史的数据库增长及索引增量，按每 5 轮净增 1 条记忆。')
    p=read('windows')
    base=int(next((r[2] for r in p if r[0]=='5000' and r[1]=='base'),0))
    indexed=int(next((r[3] for r in p if r[0]=='5000' and r[1]=='index'),0))
    if p and records('store'):
        chat=records('store')[0]['bytes']/1000
        table('轮/月','聊天 MiB/月','记忆 MiB/月','索引 MiB/月','混合 MiB/月','半年','一年','年末记忆条数')
        for turns in [600,1500,3000,6000]:
            mb=turns/2**20
            x=chat*mb
            y=base/5001*mb/5
            z=(indexed-base)/5001*mb/5
            row(turns,x,y,z,x+y+z,6*(x+y+z),12*(x+y+z),12*turns//5)

    # Calibrate the official tokenizer against the local estimate on the paired hybrid prompts.
    def local(text):
        q=sum(8 if ord(c)>65535 else 1 if (c.isascii() and (c.isalpha() or c==' ')) else 2 if ord(c)<128 else 4 for c in text)
        return 4+(q+3)//4
    keys=[k for k in usage if k.endswith('HYBRID') and k.startswith('L')]
    if keys and ctx:
        factor=sum(usage[k]['usage']['prompt_tokens'] for k in keys)/sum(
            3+sum(local(m['content']) for m in starts[k]['body']['messages']) for k in keys)
        line('\n混合对照的实报输入 / 本地估计',round(factor,4),'。固定输出和时段，模拟不同上下文预算。')
        table('预算','有效条目','本地估计','校准输入','75% 缓存月费','无缓存月费','自动整理额外')
        tokens=avg(keys,lambda k:usage[k]['usage']['completion_tokens'])
        for b in (2200,10200):
            for n in [*sizes,'合计']:
                samples=[r['tokens']for r in ctx if r['mode']=='HYBRID' and r['budget']==b and n in ('合计',r['n'])]
                avg_local=st.mean(samples)
                def monthly(h):
                    return (avg_local*factor*(h*.03+(1-h)*1.5)+6*tokens)*1500/1e6
                row(b,n,avg_local,avg_local*factor,monthly(.75),monthly(0),60*stage)
        line('\n同预算的月度敏感性，按 30 天、每天 20/50/100/200 轮，默认预算与混合检索，另计 1/2/3/3 次每日整理。')
        table('轮/日','缓存 75%','缓存 50%','缓存 0%')
        for n,calls in zip([20,50,100,200],[1,2,3,3]):
            row(n,*[monthly(h)*n/50+calls*30*stage for h in [.75,.50,0]])
title('按规模和题型交叉分组')
head('条数与题型')
for n in sizes if ranked else []:
    for kind in names:
        for mode in ['WORDS','HYBRID']:
            row(str(n)+' '+kind,mode,*recall([r for r in ranked.values() if r['n']==n and r['kind']==kind and r['mode']==mode]))
save()
