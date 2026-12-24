import random,hashlib,json,zipfile,itertools
from pathlib import Path
p=Path(__file__).resolve().parent
out=Path('.local/r2');out.mkdir(exist_ok=True,parents=True)
rng=random.Random(252022)
def parts(name):return [t.splitlines() for t in (p/(name+'.txt')).read_text(encoding='utf8').strip().split('\n\n')]
base,ind=parts('base')
people,neg=parts('bank')
pairs,no,time=parts('extra')
short,emotion,none=parts('short')
A=[];Q=[]
def q(c,i,t,h='',goal=''):
 ids=list(map(int,str(i).split())) if i else []
 aux=[(ids[0]-1)^1] if len(ids)==1 and ids[0]<=60 else []
 Q.append(dict(num=len(Q)+1,c=c,q=t,ids=ids,aux=[x+1 for x in aux],exclude=[151+(ids[0]-1)//2] if ids and ids[0]<=60 else [],h=h,goal=goal))
for c,group,n in zip('直词 改写 间接 人物 否定'.split(),[base[:25],base[25:],ind,people,neg],[25,45,45,25,10]):
 assert len(group)==n
 for line in group:
  t,ask=line.split('|')
  A.append(t);q(c,len(A),ask)
for c,group,n in zip('联合 否定 时态 承接 情绪'.split(),[pairs,no,time,short,emotion],[30,15,25,25,15]):
 assert len(group)==n
 for l in group:
  a,*r=l.split('|')
  if c=='联合':q(c,a,r[0],goal=r[1])
  else:q(c,a,r[-1],r[0] if len(r)>1 else '')
for t in none:q('无关',0,t)
assert len(Q)==len(set(x['q']for x in Q))==300
for fn in ['reference','reference025']:
 z=zipfile.ZipFile('benchmark/'+fn+'.zip')
 assert not set(x['q']for x in Q)&set(t.split('\t')[1]for t in z.read('queries').decode().splitlines())
A+='''柳叔的小卖部周六歇业，账本由阿卓管
室友的仓鼠叫松露，用玻璃杯喝水
光谱仪借用要孔工同意，周五还
阿越在福州看戏后坐白鹭号回家
弟弟十月考会计，材料在青竹目录
舅舅建的菜棚钥匙在水井边
外婆过年蒸玫瑰发糕
管乐队由星辰指挥，在东楼排练
爸爸的公路车是铝架，票据在高姐那儿
听风客栈允许金毛入住
许主任的眼科复查要带验光单
早班通勤大巴六点停北门
阿芒卖旧书给养老院募款
韩老师教蝶泳，担心呛水
梧桐巷公寓朝东不包暖气
二舅清早看体育日报
给美术老师送了帆布背包
表姐在牧场写实习日志
小彻把镜框丢在温州
舅舅爱喝白茶，放在冰柜
花坛的薄荷由王叔照料
夏令营射箭银牌放客厅
同学的背包在西宁坏了，花九元
小初的女儿米粒睡前听雨声
电压力锅借给大姨，锅盖漏气
午会是李主管代我宣读报告
苗圃的雏菊被蚜虫啃了
隔壁墙上的孔雀是瓦匠画的
旧书店的录音机等香港寄磁带
和小学同桌在码头碰头时穿蓝衬衫'''.splitlines()
assert len(A)==180
groups=['图文室 校刊社 文印店|装订讲义 复印错题 校对样张 找水印 换墨粉|纸边起皱 老板送了封套 发现页码颠倒 文件被退回','果蔬摊 早市 生鲜店|挑桃子 买藕 挑西瓜 拎橙子 称土豆|袋子漏了 老板抹零 找错零钱 送给了保洁','医院 药房 社区诊所|取药 排队 找收费处 遇到义工|被问路 忘带医保卡 帮老人读单据 去做了登记','综合馆 训练中心 体育公园|踢球 看排球赛 帮人压腿 练跳绳|外套沾灰 结识裁判 意外滑倒 发现鞋带断了','陶坊 手工室 展销中心|买泥料 选挂件 画图案 挑杯子|包装破了 喜欢上青色 排队太久 决定退货','客运大厅 渡口 轻轨站|买票 领行李 等同学 打听路线|临时封路 背包淋湿 遇到乐手 赶上加班车','服务台 公司大厅 办事处|咨询报销 换门卡 递材料 交申请|发现证件过期 漏写了日期 遇到旧邻居 得到了表扬','小吃店 面包房 肠粉铺|买宵夜 选套餐 付早餐钱 等打包|忘拿零钱 撞见熟客 店家送饮料 手机没电']
parts3=[x.split()for x in ['母亲 程叔 老吴 同桌 田老师 阿彦 蔡姐 瑜伽教练 小魏 梁叔 学弟 我','上个季度 清明前 入职当天 复工后 仲夏 立秋那周 年底 前年 台风过后 春游前','{t}{x}去{l}{a}，结果{r} {l}那回{x}{a}时{r}，是在{t} {x}{t}到{l}{a}后{r} {t}聊起{l}，{x}说{a}时{r} {x}在{l}{a}还记得吗，{t}那次{r}']]
seen=set(A)
while len(A)<10000:
 l,a,r=[rng.choice(z.split())for z in rng.choice(groups).split('|')]
 x,t,f=map(rng.choice,parts3)
 s=f.format(**locals())
 if s not in seen:seen.add(s);A.append(s)
old={1:'杂货铺原来周日停业',6:'最初要在周三早上归还示波器',9:'税务考试原定八月',16:'乐团原先在礼堂排练',24:'末班接驳曾是十点',30:'原租约暖气另收',65:'旧床垫是棕榈',82:'跑团搭子原本练长跑',122:'陈姐原来在南京',146:'去年办理了瑜伽馆年卡'}
for x in Q:x['facts']=[A[i-1]for i in x['ids']]
def dump(name,lines): (out/name).write_text(''.join(json.dumps(x,ensure_ascii=False)+'\n'for x in lines),encoding='utf8')
dump('gold',Q);dump('corpus',[dict(id=i,text=t,prev=old.get(i,''),who=('用户' if t.startswith('我')else t[:2] if t.startswith(('阿','柳','松果','小楚','奶奶','外公','糯米'))else ''))for i,t in enumerate(A,1)])
(out/'notes').write_text('\n'.join(A),encoding='utf8')
(out/'queries').write_text('\n'.join('0\t'+x['q']for x in Q),encoding='utf8')
for f in ['gold','corpus']:print(f,hashlib.sha256((out/f).read_bytes()).hexdigest())
