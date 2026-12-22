"""Offline model/score ablation on the original fixed corpus. Requires onnxruntime and numpy."""
from pathlib import Path
import numpy as np
import collections, re, zipfile
p=Path('.local/bench025')
q=[x.split('\t') for x in (p/'queries').read_text(encoding='utf8').splitlines()]
notes=(p/'notes').read_text(encoding='utf8').splitlines()
gold=[int(x[0].split('/')[0])-1 for x in q]
if not (p/'sim-bert.npy').exists():
    import onnxruntime as ort
    with zipfile.ZipFile(next(Path('shared/model').glob('*.zip'))) as z:
        vocab={w:i for i,w in enumerate(z.read('vocab.txt').decode().split(chr(10)))}
        opt=ort.SessionOptions()
        opt.intra_op_num_threads=2
        sess=ort.InferenceSession(z.read('model_int8.onnx'),opt,providers=['CPUExecutionProvider'])
    def vec(text):
        ids=np.array([[101]+[vocab.get(c,100) for c in text.lower() if not c.isspace()]+[102]])
        a=sess.run(None,dict(input_ids=ids,attention_mask=np.ones_like(ids),token_type_ids=ids*0))[0][0,0]
        return a/np.linalg.norm(a)
    np.save(p/'sim-bert.npy',np.array([vec(x[1]) for x in q])@np.array([vec(n) for n in notes]).T)
sim=np.load(p/'sim-bert.npy')
def terms(t):
    return set(re.findall('[一-龥]',t))|{t[i:i+2]for i in range(len(t)-1)}
def score(n):
    docs=notes[:n]
    s=sim[:,:n]
    bm=np.zeros_like(s)
    lens=np.array(list(map(len,docs)))
    for word in set.union(*(terms(x[1])for x in q)):
        if word in '我是的在了上有给跟和不这他她个过也啊吗嘛你呀还那哪么什到着谁去来吗' or word in '的是,有没有,什么,记得,怎么,之前,上次,以前,我的,哪里,那个,这次,我的,一下,是我,时候,了吗,是不是,怎么,喜欢,还是,东西,问题,觉得,能不,能不能'.split(','):continue
        tf=np.array([t.count(word) for t in docs])
        idf=np.log((n+1)/((tf>0).sum()+.5))
        val=idf*2.2*tf/(tf+1.2*(.4+.6*lens/lens.mean()))*(.45 if len(word)==1 else 1)
        bm[[i for i,x in enumerate(q) if word in x[1]]]+=val
    def rrf(x):
        rank=(-x).argsort().argsort()
        return np.where((rank<20)&(x>0),1/(8+rank),0)
    weighted=bm/np.log(n+1)+np.maximum(0,s-.38)*5
    for mode,val in [('BM25',bm),('weighted',weighted),('RRF',rrf(bm)+rrf(s))]:
        a=(-val).argsort()[:,:5]
        print(n,mode,[sum(g in ids[:k] for g,ids in zip(gold,a)) for k in [1,5]])
    if n==5000:
        for i,(_,text) in enumerate(q):
            inds=(-weighted[i]).argsort()[:3]
            print(i+1,text,gold[i]+1,','.join(f'{j+1}:{bm[i,j]/np.log(n+1):.2f}/{s[i,j]:.2f}'for j in inds))
for n in [50,200,500,1000,5000]: score(n)
