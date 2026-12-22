"""One-based target IDs; slash separates acceptable supporting IDs. Never train on results."""
import random, itertools, pathlib
p=pathlib.Path(__file__).resolve().parent
def dataset(out):
    out.mkdir(parents=True,exist_ok=True)
    base,*groups=(p/'cases.txt').read_text(encoding='utf8').strip().split('\n\n')
    assert list(map(lambda x:len(x.splitlines()),groups))==[15,20,15,15,10,10,15]
    rows=base.splitlines()
    assert len(rows)==40
    rng=random.Random(24021)
    # Compose distinct episodes from compatible motives, actions, places and outcomes.
    pool=[]
    for line in """花市 菜场 便利店 早市 超市 小卖部|买了一束百合 买错了盐 扫码付了两回 找不到零钱 挑了半天西瓜 退了一箱酸奶 忘了拿收据|店主追出来提醒 才发现手机快关机了 回去又绕了一大圈 碰到了邻居 赶上了打折
图书馆 自习室 会客厅 候车室 咖啡馆 新办公室|丢了门卡 改简历 看了半本传记 给平板充电 写明信片 弄坏了拉链 趴着睡着了|醒来才发现天黑了 窗外一直在施工 旁边有人打电话 临走发现少了把钥匙 坐久了腰疼
江边 公园 山顶 老街 广场 小区门口 灯塔旁|拍了一卷黑白照 试新镜头 录日落 等烟花 找流浪猫 试飞无人机|风太大只好提前回去 忘带三脚架 看见有人求婚 存储卡满了 电池一直发烫 淋了一身雨
地铁站 火车站 机场 客运站 码头 隧道口|碰到迷路的游客 拿错行李 走错出口 找洗手间 手机没信号 背包被刮破了|耽误了半小时 错过了末班车 最后打车回家 只好找工作人员求助 幸好同伴还在等
公司食堂 巷口面馆 楼下餐厅 夜市 小吃街 火锅店|尝了酸梅汤 点了一大份饺子 吃了两碗米饭 喝了冰饮 多要了辣椒 点错了菜|辣得直冒汗 觉得偏咸 没想到老板免单了 还打包了一份带走 结账时发现涨价了
体育馆 海边 学校操场 健身房 训练场|扭了脚 拉伸 热身 跟教练聊天 帮人计时 试穿新鞋|换了双袜子 运动手表突然坏了 接到快递电话 晚上肌肉酸痛 认识了新搭档
工作室 老宅 宿舍 地下室 客厅|翻出旧唱片 修电扇 收拾纸箱 安装书架 清理花盆 整理旅行照片|把工具箱忘在门口了 手上沾满了灰 意外找到毕业纪念册 发现灯泡坏了 赶在午饭前收工
美术馆 音乐厅 博物馆 影展 剧院|排队买票 找座位 看节目单 领纪念品 逛周边店|刚好赶上最后一场 不小心踩到别人的鞋 发觉走错了楼层 约好下个月再来 买了套明信片""".splitlines():
        places,acts,results=[s.split() for s in line.split('|')]
        for loc,act,res in itertools.product(places,acts,results):
            if res.startswith('醒来') and '睡' not in act:continue
            pool.append((loc,act,res))
    rng.shuffle(pool)
    people='我 叔叔 阿岚 邻居 老师 室友 组长 爷爷 表妹 同桌 同事小钟 我爸 学姐 大姨 好友夏夏 朋友小白 阿宁'.split()
    when='午休时 假期里 过年前 清晨 上个月 出差期间 毕业那年 上周末 去年秋天 昨天傍晚 暑假里 入冬前'.split()
    forms=['{t}{x}在{l}{a}，{r}','{x}{t}去{l}{a}，后来{r}','{l}那次还记得，{x}{a}的时候{r}','{x}说{t}在{l}{a}，{r}','{t}在{l}，{x}{a}之后{r}','上回{x}在{l}{a}。{r}，这事印象很深']
    while len(rows)<5000:
        l,a,r=pool[(len(rows)-40)%len(pool)]
        z=rng.choice(forms).format(t=rng.choice(when),x=rng.choice(people),l=l,a=a,r=r)
        if z not in rows: rows.append(z)
    (out/'notes').write_text('\n'.join(rows),encoding='utf8')
    (out/'queries').write_text('\n'.join(x.replace(' ', '\t',1) for g in groups for x in g.splitlines()),encoding='utf8')
if __name__=='__main__':dataset(p.parent/'.local/bench025')
