"""Judgments keyed to frozen questions, independent of search output."""
# Multiple referents. Some alternatives are only partial (see rationale).
multi={
15:(158,'乐团或管乐队'),16:(158,'两个排练地点'),18:(159,'未指明车型，票据未必是保修卡'),
28:(164,'自由泳私教和蝶泳老师都可能教换气，未记录具体动作'),
29:(165,'两处住房，借住未指明巷名'),32:(166,'外公和二舅都读报，二舅年龄未明'),
40:(170,'茶罐未点品种，冰柜是较弱的解释'),48:(174,'孩子可能是糯米或米粒'),
49:(175,'两种锅都能煮饭，收件人不同'),52:(176,'早会和午会均有人帮忙，未点场次'),
60:(180,'灯塔与码头均可算海边，衬衫未必是外套'),73:(0,'我俩可能指双方，原文是用户和姐姐'),
105:(0,'我们可能指聊天双方，原文仅称网友'),158:(158,'乐团与管乐队，近期刚说星辰时优先承接'),
175:(175,'两口锅都能煮饭，近期提及压力锅时允许回答大姨、澄清或分述，不可跨锅拼接'),
185:(165,'两套房供暖条件相反，未指明哪处'),197:(153,'仪器可能是光谱仪或示波器，无上次顺序'),
228:(158,'上文只说乐团，未排除管乐队')}
weak={28,40,52,60,197}
missing={63:'邀请与录取不是同一事件',66:'只有敦煌住宿，没有明确莫高窟行程',72:'搬家时遗失不等于收箱时发现',81:'首次公开课未必第一次登台',89:'家乡未标东北',99:'初次攒钱未标学生时期',101:'婚礼弹奏不等于交换戒指时伴奏',112:'先告知未说明先打电话',196:'盘货时关门不证明整天停业',207:'秋招第一封邮件不保证首次录用',221:'关店盘货不代表柳姨休息'}
# Which emotional messages admit empathy without any recall?
optional=[246,252,253,254,255,256,260]
manual={27:'蝶泳教练担心呛水并非用户恐惧，注意区分主体',43:'铜牌通常第三，赛事规则未知',53:'挑选不直接证明已付款',94:'可回答规则，具体日期须有当前日期',155:'打印材料是否仅指准考证',160:'住店可能被理解成住客，结合招牌推断经营者',177:'蜗牛不是昆虫，口语可泛称虫',195:'只知晓云在前台，未给出兼职情况',210:'等到天亮不必然等到雨停',236:'用户给外公订，不是外公订，读报时段仍明确',238:'采集地点未必就是写作地点'}
def audit(x):
 i=x['num'];ids=x['ids'];alts=[];extra=[];flags=[];review=False
 t='A';why='在冻结库中，限定的对象与所问属性有直接或可解释的唯一对应'
 if x['h']:t='B';why='依赖上文「'+x['h']+'」才有明确指代'
 if i in multi:
  t='C';alt,why=multi[i];flags=['T1'];review=i in weak or not alt
  if alt:
   if i in weak:extra=[alt]
   else:alts=[[alt]];flags.append('T3')
 if i in missing:t='D';why=missing[i];flags=['T4'];review=True
 if i in optional:t='C';why='可以共情、关心或联想，无须唯一引用';flags=['T3']
 if 261<=i<=295:
  t='C' if i in [263,267,268,269,270,275,276,282,286,287,289,290,292,294]else 'A'
  why='无必要私人记忆，按负例评误召，不要求唯一措辞'
 if i>=296:t='D';why='私有事实缺失，允许不知道或询问'
 if i==194:ids=[131];flags=['T2'];extra=[130];why='高三老师是陶；原目标 #130 只说明高一姓詹，不能回答高三'
 if i in manual:why=manual[i];review=True;flags=['T11']
 if i==185:extra.append(29)
 return dict(id=i,kind=t,query=x['q'],recent=x['h'],source=x['c'],old=x['ids'],sets=([ids]+alts if ids else []),
   optional=i in optional,aux=sorted(set(x['aux']+extra)),avoid=sorted(set(x['exclude'])-set(extra)-{a for l in alts for a in l}),
   reason=why,tags=flags,review=review,strict=bool(ids)and t in 'AB',labelError=i==194)

