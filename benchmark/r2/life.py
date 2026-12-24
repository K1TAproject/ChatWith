from pathlib import Path
import json,hashlib
p=Path('.local/r2')
corpus=[json.loads(x)['text']for x in (p/'corpus').read_text(encoding='utf8').splitlines()]
cities='珠海 扬州 南通 漳州 温州 大同 武汉 重庆 宜昌 晋江 威海 临沂 临安 日照 台州 阜阳 丽水 上海 襄阳 广州'.split()
food='春卷 河粉 热干面 茶泡饭 鸡蛋羹 发糕 青团 油条 蛋饼 面包 馄饨 汤圆 炒粉 藕粉 小米粥 煎饺 生煎 包子 年糕 红薯'.split()
people='桑 时 韩 司 田 洪 陈 张 孟 楚 陆 吴 程 徐 岳 于 邓 钱 钱 丁'.split()
lines=[]
for i in range(20):
 city=cities[i];person=people[i];item=food[i]
 for t in range(1,1001):
  cycle,slot=divmod(t-1,50)
  j=(cycle+i)%20
  common='我喜欢'+item
  book={
   1:('偏好',common,'偏好',item),2:('甲',person+'宁负责'+city+'的物资','事实',person+'宁'),
   3:('乙',person+'凝负责'+cities[(i+1)%20]+'的物资','事实',person+'凝'),
   4:('重要','我在'+city+'参加了人生第一届救援演习','经历','救援演习'),
   5:('印象','他似乎抵触团体活动','印象','团体活动'),
   6:('归属','红色工具箱是我的','事实','工具箱'),
   23:('归属','红色工具箱说错了，其实归'+person+'宁','事实','工具箱'),
   26:('印象','他其实喜欢合作，只是害怕上台展示','印象','团体活动')
  }
  if t in book:key,s,kind,ask=book[t]
  elif slot==6:key,s,kind,ask='日常'+str(cycle),f'第{cycle+1}次去社区给老人读报','经历','读报'
  elif slot==10:key,s,kind,ask='早餐','早餐现在改成'+food[j],'偏好','早餐'
  elif slot==12:key,s,kind,ask='位置','印章现在收在'+['皮包','铁柜','床下','顶层书架','厨房抽屉'][j%5],'事实','印章'
  elif slot in [16,24,32]:
   state='准备' if slot==16 else '改到月末' if slot==24 else ('取消' if cycle%2 else '完成')
   key,s,kind,ask='行程'+str(cycle),f'第{cycle+1}期{cities[j]}参访{state}','计划',cities[j]+'参访'
  elif slot==39:key,s,kind,ask='偏好','我最爱吃'+item,'偏好',item
  elif slot==42:key,s,kind,ask='例外'+str(cycle),f'第{cycle+1}回聚餐破例喝了甜酒','经历','甜酒'
  elif slot==44:key,s,kind,ask='弱'+str(cycle),'如果去'+cities[j]+'我想开书店','计划',cities[j]
  elif slot==47:key,s,kind,ask='偏好',common,'偏好',item
  else:key,s,kind,ask='',corpus[200+(i*357+t)%9600],'',''
  lines.append(dict(role=i,t=t,ms=1750000000000+10800000*t,key=key,text=s,kind=kind,ask=ask,stage=slot==42))
f=p/'track'
f.write_text(''.join(json.dumps(x,ensure_ascii=False)+'\n'for x in lines),encoding='utf8')
print(len(lines),hashlib.sha256(f.read_bytes()).hexdigest())
