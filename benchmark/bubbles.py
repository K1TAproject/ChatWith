import json
from data import p
out=p.parent/'.local/bench025'
records=[]
# Human specified segments. Expected bubbles are independent of the product tokenizer.
for i,word in enumerate('等我一下 我刚下班 快看窗外 找到钥匙了 路上堵车 我到家了 别着急 我先洗澡 下次见 太好了'.split()):
    for j,(raw,gold) in enumerate([
        ('呀，@。','呀|@'),('@，好；嗯：行。','@|好|嗯|行'),('“@，别走！好吗？”然后呢？','“@，别走！好吗？”然后呢？'),
        ('"@, OK? Yes!"，好。','"@, OK? Yes!"|好'),('要带伞、帽子、水，@','要带伞、帽子、水|@'),
        ('啊？？！@！！','啊？？！|@！！'),('@……真的...好吧','@……|真的...|好吧'),
        ('@，温度是-2.5度。','@|温度是-2.5度'),('OK. @, see you!','OK|@|see you!'),
        ('@，打开 https://example.com/a.b 看看。','@|打开 https://example.com/a.b 看看'),
        ('在 note.txt 里，@','在 note.txt 里|@'),('🥺，@！👍🏽','🥺|@！|👍🏽'),
        ('@\n等下\r\n好','@|等下|好'),('“@，\n别急。”','“@，\n别急”'),
        ('@，我去。','@|我去'),('先说“@！”，再说"OK?"。','先说“@！”|再说"OK?"'),
        ('@，12:30碰头','@|12:30碰头'),('“@，嗯，行','“@|嗯|行'),
        ('@，价格1,200元。','@|价格1,200元'),('等下……@？','等下……|@？')]):
        raw=raw.replace('@',word)
        if j==19:raw='{"messages":['+json.dumps(raw,ensure_ascii=False)+','
        records.append([str(j),raw,gold.replace('@',word).split('|'),j in (9,16,17,18),j in (14,19)])
for raw,gold in [('。',[]),('，；。',[]),('  ',[]),('？？',['？？']),('……',['……']),('...',['...']),('!!!',['!!!']),('？！？',['？！？']),('；',[]),('、、、',['、、、'])]:
    records.append(['20',raw,gold,True,False])
(out/'bubbles').write_text('\n'.join(json.dumps(x,ensure_ascii=False) for x in records),encoding='utf8')
