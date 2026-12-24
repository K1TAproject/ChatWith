"""Package only the synthetic v0.2.6 run. No credentials, user database, build tree or native logs."""
from pathlib import Path
import re,hashlib,zipfile,json
here=Path('benchmark/v026')
out=Path('.local/v026')
w=Path('.local/benchmark-v1')
archive=here/'v026.zip'
files={}
for run in ('cw026','cw026final','cw026release'):
 for ext in ['protocol.json','raw.jsonl','scores.jsonl']:
  files[run+'/'+ext]=w/(run+'.'+ext)
assert len(set(files[run+'/scores.jsonl'].read_bytes() for run in ('cw026','cw026final','cw026release')))==1
for k in ('negative.jsonl','oplog.jsonl','metrics.md','extra.jsonl','plan.jsonl','usage.jsonl','live.jsonl','transition-live.jsonl',
          'cases','gold','corpus','version','early-oplog.jsonl','early-negative.jsonl','preference-before-oplog.jsonl','shutdown-before-oplog.jsonl'):
 files['tests/'+k]=out/k
for k in ('chains.jsonl','transition.jsonl','review.md'):
 files['tests/'+k]=here/k
def digest(data):return hashlib.sha256(data).hexdigest()
def fingerprint(path):return digest(path.read_bytes())
meta={'code':{str(p):fingerprint(p) for p in sorted(Path('shared/src/jvmAndroidMain').rglob('*.kt'))},
      'tools':{p.name:fingerprint(p) for p in here.iterdir() if p.suffix in ('.py','.kt','.ps1')},
      'delivery':{p.name:fingerprint(p) for p in out.glob('ChatWith-0.2.6*')},
      'files':{name:fingerprint(p) for name,p in files.items()}}
assert len(meta['delivery'])==3
with zipfile.ZipFile(archive,'x',zipfile.ZIP_DEFLATED) as z:
 for name,p in files.items():
  blob=p.read_bytes()
  assert not re.search(rb'(?i)authorization|bearer |sk-[a-z0-9_-]{12,}',blob),name
  z.writestr(name,blob)
 z.writestr('manifest.json',json.dumps(meta,ensure_ascii=False,indent=2))
with zipfile.ZipFile(archive) as z:
 assert all(digest(z.read(k))==v for k,v in meta['files'].items())
print(archive,archive.stat().st_size,fingerprint(archive))
