from pathlib import Path
import json,zipfile,collections,hashlib
p=Path('.local/r2')
p.mkdir(parents=True,exist_ok=True)
modes=['WORDS','HYBRID']
def old(path):
    z=zipfile.ZipFile('benchmark/'+path+'.zip')
    get=lambda f:z.read(f).decode().splitlines()
    q=get('queries')
    r={}
    for line in get('windows.tsv'):
        n,m,t,*a=line.split('\t')
        if m not in modes or a[0]=='-1':continue
        i=int(a[0]);g=int(q[i].split('\t')[0].split('/')[0])
        ids=[int(k) for k in a[1].split(',') if k]
        r[int(n),m,i]=[ids,g in ids,ids[:1]==[g]] if g else [ids,not ids,not ids]
    assert len(r)==1000
    return q,r
q,a=old('reference')
q2,b=old('reference025')
assert q==q2
cats=sum(([s]*n for s,n in zip('直词 改写 间接 相似 否定 人时地 无关'.split(),[15,20,15,15,10,10,15])),[])
with (p/'history.tsv').open('w',encoding='utf8')as out:
 print('N 模式 题号 类型 目标 问题 024 025 首位变化 覆盖变化'.replace(' ','\t'),file=out)
 for k in a:
    n,m,i=k
    print(n,m,i+1,cats[i],q[i],a[k][0],b[k][0],int(b[k][2])-a[k][2],int(b[k][1])-a[k][1],sep='\t',file=out)
for i in (1,2):
 for sign in (1,-1):print(i,sign,[k[2]+1 for k in a if k[:2]==(5000,'HYBRID') and b[k][i]-a[k][i]==sign])
for path in ['reference','reference025']:
 print(path,hashlib.sha256(Path('benchmark/'+path+'.zip').read_bytes()).hexdigest())
