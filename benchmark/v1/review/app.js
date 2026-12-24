"use strict";
const $=id=>document.getElementById(id), cases=bank.cases, key='ChatWith/'+bank.edition, statusNames={'':'请选择',PASS:'通过',PARTIAL:'部分满足',FAIL:'明确错误',ACCEPTABLE:'合理替代',AMBIGUOUS:'有歧义',INSUFFICIENT:'证据不足',INVALID:'设计无效',REVIEW:'再议',NOT_APPLICABLE:'不适用'};
const reasons={T1:'歧义',T2:'答案不全',T3:'其他合理答案',T4:'证据不可见',T5:'近期指代',T6:'自然推断',T7:'自然联想',T11:'证据不足',M1:'提取',M2:'错误提案',M3:'解析',M4:'执行',M6:'注入',M7:'理解',M8:'无据细节',M11:'服务'};
const fields=['memory','natural','note'], all=new Set(cases.map(x=>x.code)), say=t=>$('msg').textContent=t;
let selected, reviews={}, subset=[], warning='';
function validate(data){
 if(data.edition!==bank.edition || !data.reviews || Array.isArray(data.reviews)||typeof data.reviews!=='object')throw Error('数据集不符');
 for(const [id,v]of Object.entries(data.reviews)){
  if(!all.has(id)||!v||typeof v.note!=='string'||![v.memory,v.natural].every(t=>typeof t==='string'&&Object.hasOwn(statusNames,t)))throw Error('未知样本或无效评分');
 }
 return data.reviews;
}
try{let cached=localStorage.getItem(key);if(cached){let d=JSON.parse(cached);reviews=validate(d);selected=d.cursor}}
catch{warning='无法读取缓存，当前仅使用内存，离开前请导出'}
const blob=()=>JSON.stringify({edition:bank.edition,reviews,cursor:selected},null,2);
function persist(){
 if(!warning)try{localStorage.setItem(key,blob())}catch{warning='本地存储受限，请先导出'}
 say(warning||'已保存在此浏览器');
}
for(const id of fields.slice(0,2))for(const [k,v] of Object.entries(statusNames))$(id).add(new Option(v,k));
for(const v of new Set(cases.map(x=>x.type)))$('type').add(new Option(v,v));
for(const v of [...new Set(cases.flatMap(x=>x.tags))].sort())$('tag').add(new Option(v+' '+(reasons[v]||''),v));
const done=x=>!!(reviews[x.code]?.memory&&reviews[x.code]?.natural);
function counts(){
 const n=cases.filter(done).length;
 $('progress').textContent='已完成 '+n+' / '+cases.length;$('bar').value=n/cases.length;
}
function drawList(){
 counts();$('list').replaceChildren();
 $('count').textContent=subset.length+' 条匹配';
 for(const x of subset){
  const a=document.createElement('button');a.textContent=(done(x)?'✓ ':'')+($('show').checked?x.id+' · ':'')+x.question;a.title=a.textContent;
  if(selected===x.code)a.className='on';
  a.onclick=()=>openCase(x);$('list').append(a);
 }
}
function openCase(x){
 const main=$('center');main.replaceChildren();$('editor').hidden=!x;
 if(!x){main.textContent='没有匹配的样本';drawList();return}
 selected=x.code;drawList();persist();
 for(const f of fields)$(f).value=reviews[selected]?.[f]||'';
 const put=(parent,tag,t='',cls='')=>{let e=document.createElement(tag);e.className=cls;e.textContent=t;parent.append(e);return e};
 const box=put(main,'article'), reveal=$('show').checked;
 put(box,'small',x.type+'　/　'+(reveal?x.id:selected.slice(0,7))+'　·　'+(subset.indexOf(x)+1)+' / '+subset.length);
 put(box,'h2',x.question).id='title';
 const dec=s=>{try{return JSON.parse(s)}catch{return null}};
 const pretty=v=>typeof v==='string'?v:JSON.stringify(v,null,2);
 const messages=x.context?.messages||[];
 const role=messages[0]?.content.split('\n').find(t=>t.includes('角色设定')||t.startsWith('角色：'));
 if(role)put(box,'small',role);
 const talk=(p,a,right)=>put(p,'div',a,'line'+(right?' you':''));
 if(messages.length){
  const h=messages.slice(1,-1);
  const pane=put(box,'details');put(pane,'summary','请求中的历史 · '+h.length+' 条');
  for(const row of h)talk(pane,dec(row.content)?.messages?.join('\n')||row.content,row.role==='user');
  if(x.question.length<300)talk(box,x.question,true);
  const ans=dec(x.raw)?.messages||[];
  if(ans.length)for(const s of ans)talk(box,s,false);
  else put(box,'small','无对话正文，见原始输出或整理记录');
  if(x.sent)put(box,'small','实际送达 '+x.sent.length+' 个气泡');
 }else put(box,'small',x.history?'上文　'+x.history:'独立题面，未调用模型');
 function panel(title,v,opened=false){
  const p=put(main,'details');p.open=opened;put(p,'summary',title);put(p,'pre',pretty(v??'未留存或不适用'));return p
 }
 if(x.context){
  panel('本轮实际输入 · 含注入',messages.at(-1).content,true);
  panel('完整请求 · 角色设定及全部消息',x.context);
  panel('原始输出 · 含建议操作',x.raw);
  panel('送达与操作结果',{送达:x.sent,执行:x.events,状态:x.versions.state});
 }
 const history=panel('历史与本次可见范围',x.history);
 if(x.history?.重建首轮||x.history?.按脚本重建的首轮){
  const view=put(history,'details');put(view,'summary','按测试脚本展开完整合成历史');
  view.ontoggle=()=>{
   if(!view.open||view.querySelector('pre'))return;
   const h=x.history,out=[];
   if(h.重建首轮){
    out.push(h.重建首轮);
    for(let j=0;j<h.轮数;j++)out.push([h.循环五句[j%5].repeat(h.每句连续重复),h.逐轮回复]);
   }else{
    const a='这事儿我听到了';out.push([h.按脚本重建的首轮,a]);
    for(let j=1;j<=200;j++)out.push(['路过公园第'+j+'次，今天也没有看到那只黑色的鸟。',a]);
    out.push([h.最后,a]);
   }
   put(view,'pre',out.map(([q,a])=>'我　'+q+'\n她　'+a).join('\n\n'));
  };
 }
 panel('相关记忆',x.memory,!x.context);
 if(x.context)panel('数据库前后及版本 · 只读探针无写回',x.versions);
 if(reveal){
  panel('必要信息及允许答案',x.rubric,true);
  panel('候选、排除及策略',x.candidates);
  panel('原评与本轮复核',{原记录:x.original,状态:x.status,理由:x.reason,归因:x.tags},true).id='grade';
 }else put(main,'small','盲评中。勾选顶部的揭示选项可查看目标、候选和复核理由。');
 window.scrollTo(0,0);
}
function filter(){
 let s=$('state').value,t=$('type').value,g=$('tag').value,f=$('search').value.trim().toLowerCase();
 subset=cases.filter(x=>(!t||x.type===t)&&(!g||x.tags.includes(g))&&(!s||(s==='只看待裁决'?x.status==='REVIEW':s==='争议与异常'?x.flag:s==='已完成'?done(x):!done(x)))&&(!f||(x.question+' '+(x.raw||'')+($('show').checked?' '+x.id:'')).toLowerCase().includes(f)));
 openCase(subset.find(x=>x.code===selected)||subset[0]);
}
for(const f of fields)$(f).oninput=()=>{
 reviews[selected]=Object.fromEntries(fields.map(k=>[k,$(k).value]));
 persist();counts();
 const chosen=document.querySelector('#list .on');if(chosen)chosen.textContent=(done({code:selected})?'✓ ':'')+chosen.textContent.replace(/^✓ /,'');
};
for(const f of ['state','tag','type','show','search'])$(f).oninput=filter;
function move(delta,pending=false){
 const i=subset.findIndex(x=>x.code===selected);
 for(let j=1;j<=subset.length;j++){
  const x=subset[(i+j*delta+subset.length)%subset.length];
  if(!pending||!done(x)){openCase(x);document.querySelector('.on')?.scrollIntoView({block:'nearest'});return}
 }
 say('当前列表已完成');
}
$('next').onclick=()=>move(1);$('prev').onclick=()=>move(-1);$('advance').onclick=()=>move(1,true);
$('export').onclick=()=>{
 const a=document.createElement('a');a.href=URL.createObjectURL(new Blob([blob()],{type:'application/json'}));a.download='cw-review-'+Date.now()+'.json';a.click();setTimeout(()=>URL.revokeObjectURL(a.href),5000)
};
$('import').onclick=()=>$('file').click();
$('file').onchange=async e=>{
 try{
  const d=JSON.parse(await e.target.files[0].text()),a=validate(d);
  for(const [k,v]of Object.entries(a))if(reviews[k]&&fields.some(f=>reviews[k][f]!==v[f]))throw Error('与现有意见冲突，未导入');
  Object.assign(reviews,a);if(all.has(d.cursor))selected=d.cursor;persist();filter();say('已导入 '+Object.keys(a).length+' 条。'+warning)
 }catch(err){say('导入失败　'+err.message)}
 e.target.value='';
};
filter();
