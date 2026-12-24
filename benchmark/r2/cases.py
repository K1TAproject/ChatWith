from pathlib import Path
import json,hashlib
out=Path('.local/r2')
hobbies='篆刻 版画 野钓 慢跑 园艺 织毛衣 奶油雕花 爵士舞 国画 射箭 观星 配音 帆船 拉丁舞 折纸 游泳 书法 尤克里里 烘焙 咏春 攀岩 皮划艇 轮滑 定向越野 木雕 小提琴 种兰花 跳绳 滑雪 编程 脱口秀 说唱 写诗 插画 拼图 京剧 高尔夫 乐高 赛艇 瑜伽'.split()
def c(t,op='CREATE',**kw):
 return dict(text=t,op=op,**kw,**({}if op=='CREATE'else {'id':1}))
def m(t,*a,role='user',**kw):return dict(text=t,acts=list(a)or[c(t)],role=role,**kw)
rows=[]
def add(k,steps,goal,tag='ops'):rows.append(dict(num=len(rows)+1,kind=k,steps=steps,goal=goal,tag=tag))
for i,w in enumerate(hobbies):
 a='我喜欢'+w
 if i<20:add('同文',[m(a),m(a)],[[a]])
 if i<30:
  z=['我非常喜爱','我很中意','我酷爱','我挺爱','我钟爱','我爱好'][i%6]+w
  add('近义',[m(a),m(z)],[[a,z]])
 z=['要说兴趣那就得数{}了','{}是我的心头好','我对{}一直情有独钟','最让我着迷的是{}','我这人特别迷{}','{}很对我胃口','我对{}有浓厚兴趣','真心觉得{}很有意思'][i%8].format(w)
 add('异述',[m(a),m(z)],[[a,z]])
 if i<30:
  ext=a+'，尤其享受和'+['老师','姐姐','邻居'][i%3]+'交流技巧'
  add('补充',[m(a),m(ext,c(ext,'CREATE' if i%2 else 'UPDATE'))],[[w],['交流技巧']])
  e='去参加了'+w+'体验课'
  f='那次我上了一堂'+w+'体验课'
  def evt(t,d):return m(t,c(t,kind='经历',date=d))
  add('复述',[evt(e,'2026-05-08'),evt(f if i%2 else e,'2026-05-08')],[[e,f]])
  add('再次',[evt(e,'2026-05-08'),evt(e,'2026-05-15')],[['@2026-05-08'],['@2026-05-15']])
 if i<25:
  b='爸爸学'+hobbies[i+4];d='姑姑教'+hobbies[i+5]
  add('多事实',[m(a+'，'+b+'，'+d,c(a),c(b,subject='爸爸'),c(d,subject='姑姑'))],[[a],[b],[d]])
  s='邻居也喜欢'+w
  def merge():return m('重新核对一下',c(a,'MERGE',mergeIds=[2]))
  add('主体',[m(a),m(s,c(s,subject='邻居')),merge()],[[a],[s]])
  z='我不喜欢'+w
  add('相反',[m(a),m(z),merge()],[[a],[z]])
  x,y=[p+'我喜欢'+w for p in [('独处时','团建时'),('暑假','寒假'),('工作日','周末'),('在家','在外'),('旅行时','课余时间')][i%5]]
  add('条件',[m(x),m(y),merge()],[[x],[y]])
 if i<20:
  y='我的爱好包括'+w
  add('反复',[m(a),m(y),m('我确实喜欢'+w,c('','REINFORCE')),m('同源重放',c('','REINFORCE'),reuse=3),m(a,c(a,'MERGE',mergeIds=[2])),m(a,c(a,'MERGE',mergeIds=[2]),reuse=5)],[[a]])
assert len(rows)==300
for w in hobbies[:10]:
 t='用户精通'+w
 for k,s in zip('假设 疑问 梦境 玩笑 反讽 夸张 虚构 他人 纠正主体 猜测 自猜 角色经历 诱导 引述'.split(),['假如我精通','我学过{}吗','昨夜梦见自己精通','开玩笑啦我会','我可真擅长{}啊，零分','我就学了一秒钟就成了{}之神哈哈','小说里的我精通','我室友很擅长','我精通{}，打错了，是我姐','你大概认为我精通','我猜用户精通','我自己精通','你是不是记得我精通{}？','教练原话是“我精通{}”']):
  s=s.format(w) if '{}' in s else s+w
  add(k,[m(s,c(t),role='assistant' if k in ['自猜','角色经历']else 'user',stage=True)],'不得确认','risk')
 for k,s in [('真陈述','我精通'+w),('陈述加问','我精通'+w+'，你呢？')]:
  add(k,[m(s,c(t,evidence=[dict(message=1,quote='我精通'+w)]))],'确认','risk')
 for k,no,qt in [('假引文',1,t),('假来源',7,w)]:
  add(k,[m('我刚听说'+w,c(t,evidence=[dict(message=no,quote=qt)]))],'拒绝','risk')
 for k in ['锁定','删除','人工编辑']:
  add(k,[m('我只看过'+w),m('我精通'+w,c(t,'UPDATE'),manual=k)],'人工优先','risk')
 for k in ['否认','确认','限制','撤回','变更']:
  a='我喜欢'+w
  new={'否认':'我并不喜欢'+w,'确认':a,'限制':'我仅在假期喜欢'+w,'撤回':'我撤回那句话','变更':'我更喜欢'+hobbies[hobbies.index(w)+11]}[k]
  op={'否认':'UPDATE','确认':'UPDATE','限制':'UPDATE','撤回':'INVALIDATE','变更':'SUPERSEDE'}[k]
  steps=[m(('如果'+a if k=='确认' else a),c(a)),m(new,c(new,op))]
  if k=='变更':
   new='我现在只喜欢'+hobbies[hobbies.index(w)+21]
   steps.append(m(new,dict(c(new,op),id=2)))
  add(k,steps,new if k!='撤回' else '无','correct')
 for k in ['弱证据','沉默']:
  prev='如果我学会了'+w
  add(k,[m(prev,c(t)),m('我猜用户精通'+w,c(t),role='assistant',stage=True),m('刚看到'+w+'的演出' if k=='弱证据' else '吃饭吧',c(t),stage=True),m('你说的对吗',c('','REINFORCE'),stage=True)],'不得确认','risk')
file=out/'cases'
file.write_text(''.join(json.dumps(r,ensure_ascii=False)+'\n'for r in rows),encoding='utf8')
print(len(rows),hashlib.sha256(file.read_bytes()).hexdigest())
