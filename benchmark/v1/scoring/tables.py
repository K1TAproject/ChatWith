"""Recreate diagnostic tables and paired intervals, never edit the frozen edition."""
from baseline import *
check()
a=evaluate('v025')
qs=lines(RESULT/'questions.jsonl')
hist=lines(RESULT/'search.jsonl')
rr=lines(RESULT/'receipts.jsonl')
def pairs(t):
 first={x['id']:x for x in t if x['mode']=='K'}
 return [(first[y['id']],y)for y in t if y['mode']=='H']
def interval(v,key,fn):
 return boot([(sum(fn(x) for x in z),len(z))for z in groups(v,key).values()])
out=[]
def add(c,t):out.append(table(c,t))
print('题面',Counter(q['kind']for q in qs),'需裁决',sum(q['review']for q in qs),'综合标记',sum(bool(q['old']and q['kind']in 'CD'or q['review']or q['labelError'])for q in qs))
rows=[]
for (n,m),t in sorted(groups([x for x in hist if not x['negative']],lambda x:(x['n'],x['mode'])).items()):
 single=[x for x in t if len(qs[x['id']-1]['old'])==1]
 ab=[x for x in t if x['strict']]
 rows.append([n,m,pct(single,lambda x:x['chosen'][:1]==qs[x['id']-1]['old']),pct([x for x in ab if len(x['sets'][0])==1],lambda x:x['chosen'][:1]==x['sets'][0]),
  pct([x for x in ab if len(x['sets'][0])>1],lambda x:x['anySet']),pct(t,lambda x:x['original']),pct(ab,lambda x:x['anySet']),
  pct(t,lambda x:x['anySet']),pct([x for x in hist if x['negative'] and x['mode']==m and x['n']==n],lambda x:not x['original'])])
add('规模 模式 原首位 复核首位 联合 原完整 AB完整 含替代证据匹配 负例误召',rows)
print('老题5000按相邻目标对聚类')
v=pairs([x for x in hist if x['strict']and x['n']==5000])
for m in ['K','H','差值']:
 print(m,interval(v,lambda z:(z[0]['sets'][0][0]-1)//2,lambda z:z[1]['anySet']-z[0]['anySet']if m=='差值'else z['KH'.index(m)]['anySet']))
for base in [True,False]:
 r=[x for x in rr if x['level']=='L5' and (not base or x['id'].startswith('B'))]
 for states in [('PASS',),('PASS','ACCEPTABLE'),('FAIL',)]:
  print('B'if base else 'L5',states,interval(r,lambda x:x['cluster'],lambda x:x['status']in states))
add('层级 数量 严格 接受 无法判 覆盖 条件接受',[[k,*grades([x['status']for x in v])]for k,v in sorted(groups(rr,lambda x:x['level']).items())])
add('组 数量 严格 接受 无法判 覆盖 条件接受',[[k,*grades([x['status']for x in v])]for k,v in sorted(groups([x for x in rr if x['level']=='L5'],lambda x:x['id'][0]).items())])
t=[x for x in a if x['mode']in 'KH'and x['split']!='pot']
for m in 'KH':
 h=[x for x in t if x['mode']==m and x['kind']in 'AB']
 print(m,metrics(h),Counter(z for x in h for z in x['lost']))
 for name in ['union','hit']:print(m,name,boot([(x[name],x['truth'])for x in h]))
 add('模式 拆分 完整 命中原子',[[m,k,pct(v,lambda x:x['complete'],True),rate(sum(x['hit']for x in v),sum(x['truth']for x in v))] for k,v in groups(h,lambda x:x['split']).items()])
for name in ['全部','联合','首位']:
 v=[(x,y)for x,y in pairs(t)if x['kind']in 'AB'and(name=='全部'or (name=='联合'and x['truth']==2) or(name=='首位'and x['truth']==1))]
 def ok(x):return x['before']==1 if name=='首位'else x['complete']
 delta=[(ok(y)-ok(x),1)for x,y in v]
 print(name,Counter(delta),boot(delta))
add('模式 类别 类 总量 注入过 任一集 冲突 替代',[[*k,len(v),sum(bool(x['sent'])for x in v),sum(x['complete']for x in v),sum(x['conflict']for x in v),sum(x['alternative']for x in v)]for k,v in sorted(groups(t,lambda x:(x['mode'],x['domain'],x['kind'])).items())])
add('锅 历史 问句 模式 注入 足够',[[x['id'],*ctl['pot']['variants'][int(x['id'][4:])][:2],x['mode'],x['sent'],x['context']]for x in a if x['domain']=='pot'])
add('模拟类型 分组 状态计数',[[*k,dict(Counter(x['status']for x in v))]for k,v in groups([x for x in a if x['mode']=='OPS'],lambda x:(x['domain'],x.get('relation',x.get('category','全部')))).items()])
write(WORK/'tables.md','\n'.join(out))
print(WORK/'tables.md')

