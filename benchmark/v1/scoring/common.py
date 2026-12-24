from pathlib import Path
from collections import Counter,defaultdict
import hashlib,json,random,math,zipfile
BASE=Path(__file__).resolve().parents[1]
ROOT=BASE.parents[1]
WORK=ROOT/'.local/benchmark-v1'
WORK.mkdir(exist_ok=True,parents=True)
RESULT=BASE/'results'
RESULT.mkdir(exist_ok=True)
def read(p):return Path(p).read_text(encoding='utf8')
def dump(x):return json.dumps(x,ensure_ascii=False,separators=(',',':'),sort_keys=True)
def lines(p):return [json.loads(t)for t in read(p).splitlines()if t]
def write(p,x):
 p=Path(p);p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(x.encode())
def save(p,a):write(p,''.join(dump(x)+'\n'for x in a))
def sha(data):return hashlib.sha256(data).hexdigest()
def groups(a,key):
 d=defaultdict(list)
 for x in a:d[key(x)].append(x)
 return d
def rate(a,n,ci=False):
 if not n:return '—'
 p=a/n;r=f'{a}/{n} ({100*p:.1f}%)'
 if ci:
  t=1.96;d=1+t*t/n;c=(p+t*t/2/n)/d;h=t*math.sqrt(p*(1-p)/n+t*t/(4*n*n))/d
  r+=f' [{100*max(0,c-h):.1f}, {100*min(1,c+h):.1f}]'
 return r
def boot(pairs):
 rng=random.Random(1001)
 values=sorted(sum(s[0]for s in batch)/sum(s[1]for s in batch)for batch in (rng.choices(pairs,k=len(pairs))for _ in range(2000)))
 return f'[{100*values[49]:.1f}, {100*values[1949]:.1f}]'
def pct(a,fn,ci=False):return rate(sum(bool(fn(x))for x in a),len(a),ci)
def table(cols,a):
 def row(items):return '| '+' | '.join(str(x).replace('|','/').replace('\n',' ')for x in items)+' |'
 return '\n'.join([row(cols.split()),row(['---']*len(cols.split())),*map(row,a)])+'\n'
STATES='PASS PARTIAL FAIL ACCEPTABLE AMBIGUOUS INSUFFICIENT INVALID REVIEW NOT_APPLICABLE'.split()
def grades(a):
 d=Counter(a);n=len(a)-d['NOT_APPLICABLE'];known=sum(d[k]for k in ['PASS','ACCEPTABLE','PARTIAL','FAIL'])
 return [len(a),rate(d['PASS'],n),rate(d['PASS']+d['ACCEPTABLE'],n),rate(n-known,n),rate(known,n),rate(d['PASS']+d['ACCEPTABLE'],known)]

