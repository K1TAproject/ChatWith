"""Archive only standalone synthetic results. Never traverse application data."""
import hashlib,zipfile,sqlite3,re,json
from pathlib import Path
o=Path('.local/r2')
dest=Path('benchmark/reliability025.zip')
names="""gold corpus cases track history.tsv scan.jsonl control.jsonl follow.jsonl live.jsonl
version oplog.jsonl oplog-before-wait.jsonl ops.log ops2.log windows.tsv android.tsv
android-first.tsv burstWindows.tsv burstAndroid.tsv""".split()
files={n:o/n for n in names}
for i in range(20):
 for name in [f'life{i}.jsonl',f'decisions{i}.jsonl']+[f'role{i}-{t}.db'for t in (50,100,200,500,1000)]:
  files['snap/'+name]=o/'snap'/name
for f in ['chains.txt','base.txt','bank.txt','extra.txt','short.txt','burst.txt','extraStress.txt']:
 files['fixtures/'+f]=Path('benchmark/r2')/f
def verify(name,a):
 assert not re.search(rb'(?i)sk-[a-z0-9_-]{12,}|authorization:|bearer |[a-z]:[\\/]Users[\\/]',a),name
 return hashlib.sha256(a).hexdigest()
manifest={}
for name,f in files.items():
 if name.endswith('.db'):
  with sqlite3.connect(f.resolve().as_uri()+'?mode=ro',uri=True) as db:
   assert db.execute('pragma quick_check').fetchone()==('ok',)
   assert db.execute('select count(*) from messages').fetchone()[0]==2*int(f.stem.split('-')[-1])
 manifest[name]=verify(name,f.read_bytes())
a=(o/'android-first.log').read_bytes()
if b'\x00' in a:a=a.decode('utf-16').encode()
a=a[a.index(b'com.k1taproject.chatwith.ChatError'):]
manifest['android-first-error.log']=verify('first',a)
with zipfile.ZipFile(dest,'x',zipfile.ZIP_DEFLATED,compresslevel=6)as z:
 for name,f in files.items():z.write(f,name)
 z.writestr('android-first-error.log',a)
 z.writestr('sha256.json',json.dumps(manifest,indent=1))
with zipfile.ZipFile(dest)as z:
 assert all(verify(n,z.read(n))==digest for n,digest in manifest.items())
print(len(manifest),dest.stat().st_size,hashlib.sha256(dest.read_bytes()).hexdigest())

