/* Shared by the authenticated local UI and independent multi-server service. */
(() => {
'use strict';
const boot=()=>{
 const temporary=document.getElementById('temporary-login');
 if(temporary){temporary.onsubmit=async e=>{e.preventDefault();const button=temporary.querySelector('button[type=submit]'),error=document.getElementById('temporary-error');button.disabled=true;error.textContent='';try{const response=await fetch('/api/remote/login',{method:'POST',credentials:'same-origin',headers:{'content-type':'application/json',accept:'application/json'},body:JSON.stringify({slug:temporary.dataset.slug,token:temporary.dataset.token,username:temporary.elements.username.value,password:temporary.elements.password.value})});const value=await response.json();if(!response.ok)throw new Error(value.error||'验证失败');location.assign(value.redirect);}catch(e){error.textContent=e.message;}finally{button.disabled=false;}};return;}
 const root=document.getElementById('management');if(!root)return;
 const base=root.dataset.api,local=root.dataset.local==='true';
 const state={connected:false,capabilities:[],tab:'overview',pending:0,renderGeneration:0};
 const names={overview:'运行概览',config:'插件配置',players:'玩家与背包',logs:'服务器日志',chat:'聊天记录',commands:'指令控制台',qq:'QQ 连接',backups:'配置备份',audit:'操作记录'};
 const permission={config:'config.read',players:'players.read',logs:'logs.read',chat:'chat.read',commands:'commands.execute',qq:'qq.read',backups:'backups.read'};
 const esc=s=>String(s??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
 const el=(tag,text,cls)=>{const e=document.createElement(tag);if(text!==undefined)e.textContent=text;if(cls)e.className=cls;return e;};
 const allowed=op=>state.connected&&(local||state.capabilities.includes(op));
 root.innerHTML=`<header class="mg-header"><div><p class="mg-eyebrow">${local?'服务器本地管理':'多服务器管理'}</p><h1 id="mg-name">正在连接</h1><p id="mg-connection" role="status"></p></div><div class="mg-actions">${local?'<a href="/">返回配置首页</a>':'<a href="/console">切换服务器</a>'}<button id="mg-refresh">刷新连接</button></div></header><p id="mg-notice" class="mg-notice" role="status"></p><div class="mg-layout"><nav id="mg-nav" aria-label="服务器管理分类"></nav><section id="mg-content" class="mg-content" aria-live="polite"></section></div>`;
 const content=root.querySelector('#mg-content'),notice=root.querySelector('#mg-notice');
 async function api(path,method='GET',data){
  const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),12000);let token='';if(local)try{token=localStorage.getItem('huhobot_token')||'';}catch{}
  try{const response=await fetch(base+path,{method,credentials:'same-origin',headers:{accept:'application/json',...(token?{authorization:'Bearer '+token}:{}),...(data!==undefined?{'content-type':'application/json'}:{})},...(data!==undefined?{body:JSON.stringify(data)}:{}),signal:controller.signal});const type=response.headers.get('content-type')||'';if(!type.includes('application/json'))throw new Error('返回内容无法读取，请重新登录。');const value=await response.json();if(!response.ok||value.ok===false)throw Object.assign(new Error(value.error||'操作未完成'),{status:response.status});return value;}catch(e){if(e.name==='AbortError')throw new Error('请求超时，操作结果尚未确认，请先核对实际状态。');throw e;}finally{clearTimeout(timer);}
 }
 function message(text,error=false){notice.textContent=text;notice.classList.toggle('mg-error',error);}
 async function rpc(operation,args={},confirm=false){
  if(!allowed(operation))throw new Error(state.connected?'服主未在本地配置中允许此功能。':'未连接到服务器，操作不可用。');
  state.pending++;message('正在等待服务器确认…');
  const requestId=crypto.randomUUID().replaceAll('-','');
  try{
   const initial=await api('/rpc','POST',{operation,arguments:args,request_id:requestId,confirm});
   if(initial.data!==undefined){message('服务器已确认');return initial.data;}
   const until=Date.now()+95000;
   while(Date.now()<until){
    await new Promise(r=>setTimeout(r,1000));const result=await api('/rpc/'+initial.id);
    if(result.result){if(!result.result.ok)throw new Error(result.result.error||'服务器未完成操作');message('服务器已确认');return result.result.data;}
   }
   throw new Error('服务器尚未确认。不要盲目重复执行，请查看实际状态与操作记录。');
  }catch(e){message(e.message,true);throw e;}finally{state.pending--;}
 }
 const button=(label,handler,disabled=false)=>{const b=el('button',label);b.type='button';b.disabled=disabled;b.onclick=async()=>{b.disabled=true;try{await handler();}catch(e){message(e.message,true);}finally{b.disabled=disabled||(!state.connected&&!b.dataset.navigation);}};return b;};
 function heading(text,description){content.replaceChildren(el('h2',text));if(description)content.append(el('p',description,'mg-muted'));}
 function unavailable(op){if(allowed(op))return false;content.append(el('p',state.connected?'服主尚未在服务器本地配置中允许此功能。':'未连接到服务器。页面可以浏览，实时数据与操作暂不可用。','mg-empty'));return true;}
 function pre(text){const p=el('pre',typeof text==='string'?text:JSON.stringify(text,null,2));p.tabIndex=0;return p;}
 function modal(title){const dialog=el('dialog');dialog.className='mg-dialog';const head=el('header'),body=el('div');const close=button('关闭',()=>dialog.close());close.dataset.navigation='true';head.append(el('h2',title),close);dialog.append(head,body);document.body.append(dialog);dialog.addEventListener('close',()=>dialog.remove());dialog.showModal();return{dialog,body};}
 function bar(label,value,max,unit=''){const box=el('div',undefined,'mg-stat');box.append(el('strong',label),el('span',value==null?'暂无数据':`${Math.round(value*100)/100}${unit}${max?' / '+Math.round(max*100)/100+unit:''}`));if(Number.isFinite(value)&&max>0){const progress=el('progress');progress.max=max;progress.value=Math.max(0,Math.min(value,max));progress.setAttribute('aria-label',label);box.append(progress);}return box;}
 function overview(){
  heading('运行概览','仅显示服务器允许同步的数据；未提供的指标不会用估算值冒充。');
  const d=state.snapshot||{},stats=el('div',undefined,'mg-stats');stats.append(bar('在线人数',d.online,d.max),bar('TPS',d.tps,20),bar('MSPT',d.mspt,null,' ms'),bar('JVM 内存',d.memoryUsed==null?null:d.memoryUsed/1048576,d.memoryMax?d.memoryMax/1048576:null,' MiB'));content.append(stats,el('p',[state.platform,state.version].filter(Boolean).join(' · '),'mg-muted'));
  if(d.uptime!=null)content.append(el('p','运行时长：'+Math.floor(d.uptime/60000)+' 分钟'));
  const details=el('details');details.append(el('summary','当前允许的远程功能'),pre(state.capabilities));content.append(details);
 }
 function getPath(obj,path){if(Object.prototype.hasOwnProperty.call(obj,path))return obj[path];return path.split('.').reduce((v,k)=>v?.[k],obj);}
 async function config(){
  heading('插件配置','只提交你修改的字段；密钥不会回显。保存需要服务器校验、备份、写入与重载确认。');if(unavailable('config.read'))return;
  const generation=state.renderGeneration,data=await rpc('config.read');if(generation!==state.renderGeneration)return;const select=el('select'),form=el('form');select.setAttribute('aria-label','配置分类');
  for(const section of data.schema||[]){const option=el('option',section.title);option.value=section.key;select.append(option);}
  content.append(select,form);
  function render(){
   const section=(data.schema||[]).find(s=>s.key===select.value);form.replaceChildren();if(!section)return;form.append(el('p',section.description,'mg-muted'));
   const changed=new Map();
   for(const field of section.fields||[]){
    const label=el('label',undefined,'mg-field');label.append(el('span',field.label));const original=getPath(data.values||{},field.path);let input;
    if(field.type==='boolean'){input=el('input');input.type='checkbox';input.checked=original===true;}
    else if(field.type==='select'){input=el('select');for(const value of field.options||[]){const o=el('option',value);o.value=value;input.append(o);}input.value=original??'';}
    else if(['list','object-list','command-map'].includes(field.type)||field.type==='textarea'){input=el('textarea');input.rows=5;input.value=field.type==='list'?(original||[]).join('\n'):field.type==='textarea'?original||'':JSON.stringify(original??(field.type==='object-list'?[]:{}),null,2);}
    else{input=el('input');input.type=field.type==='number'?'number':field.type==='password'?'password':'text';input.value=original==='••••••••'?'':original??'';input.placeholder=original==='••••••••'?'已设置；留空不修改':field.placeholder||'';input.autocomplete='off';}
    const writable=allowed('config.write')&&(local||(data.writablePaths||[]).some(p=>p===field.path||p.endsWith('.*')&&field.path.startsWith(p.slice(0,-1))));input.disabled=!writable;
    input.oninput=()=>changed.set(field.path,()=>field.type==='boolean'?input.checked:field.type==='number'?Number(input.value):field.type==='list'?input.value.split('\n').map(s=>s.trim()).filter(Boolean):['object-list','command-map'].includes(field.type)?JSON.parse(input.value):input.value);
    label.append(input,el('small',field.description||field.path));form.append(label);
   }
   const save=el('button','保存并同步');save.type='submit';save.disabled=!allowed('config.write');form.append(save);
   form.onsubmit=async e=>{e.preventDefault();save.disabled=true;try{const changes=Object.fromEntries([...changed].map(([key,read])=>[key,read()]));if(!Object.keys(changes).length){message('没有需要保存的改动。');return;}const result=await rpc('config.write',{revision:data.revision,changes});Object.assign(data,await rpc('config.read'));message('配置已由服务器确认生效；仅保留最近两份备份。');render();}catch(e){message(e.message,true);}finally{save.disabled=!allowed('config.write');}};
  }
  select.onchange=render;render();
 }
 function itemDialog(player,box,path,title){
  const modalView=modal(title||'物品信息');modalView.body.append(el('p','正在读取服务器物品数据…'));
  rpc('inventory.read',{player,box,path}).then(data=>{
   modalView.body.replaceChildren();if(data.item){modalView.body.append(el('h3',data.item.name||data.item.material),pre(data.item.info||data.item));}
   if(data.items)renderItems(modalView.body,data.items,(slot,item)=>itemDialog(player,box,[...path,slot],item.name));
  }).catch(e=>modalView.body.replaceChildren(el('p',e.message,'mg-error')));
 }
 function renderItems(target,items,onClick){
  const grid=el('div',undefined,'mg-inventory');items.forEach((item,index)=>{const b=el('button',undefined,'mg-slot');b.type='button';if(item){if(/^data:image\/png;base64,/.test(item.icon||'')){const image=el('img');image.src=item.icon;image.alt='';image.loading='lazy';b.append(image);}b.append(el('span',item.name||item.material),el('small','×'+item.amount));b.onclick=()=>onClick(index,item);}else{b.textContent='空';b.disabled=true;}grid.append(b);});target.append(grid);
 }
 function inventory(player){
  const view=modal(player+' · 背包与末影箱'),tabs=el('div',undefined,'mg-actions'),body=el('div');view.body.append(tabs,body);
  const show=async box=>{body.replaceChildren(el('p','正在读取…'));try{const data=await rpc('inventory.read',{player,box,path:[]});body.replaceChildren(el('p',data.capturedAt?'快照时间：'+new Date(data.capturedAt).toLocaleString():'','mg-muted'));for(const group of data.groups||[]){body.append(el('h3',group.label));renderItems(body,group.items,(slot,item)=>itemDialog(player,box,[group.offset+slot],item.name));}}catch(e){body.replaceChildren(el('p',e.message,'mg-error'));}};
  tabs.append(button('背包',()=>show('inventory')),button('末影箱',()=>show('ender')));show('inventory');
 }
 async function players(){
  heading('玩家与背包','按需分页读取玩家，打开弹窗时才读取背包。嵌套物品弹窗不会关闭原弹窗。');if(unavailable('players.read'))return;
  const search=el('input');search.type='search';search.placeholder='搜索玩家名称或 UUID';search.setAttribute('aria-label','搜索玩家');const list=el('div'),more=button('加载更多',()=>load());content.append(search,list,more);let next=0,loading=false,generation=0,timer;
  async function load(reset=false){if(loading&&!reset)return;const token=reset?++generation:generation;if(reset){next=0;list.replaceChildren();}if(next==null)return;loading=true;more.disabled=true;
   try{const data=await rpc('players.read',{query:search.value,offset:next,limit:30});if(token!==generation||!list.isConnected)return;for(const p of data.players||[]){const row=el('article',undefined,'mg-player'),avatar=el('span',(p.name||'?').slice(0,1).toUpperCase(),'mg-avatar');row.append(avatar,el('strong',p.name||p.uuid),el('span',[p.group,p.online?'在线':'离线',p.ping==null?'':p.ping+' ms'].filter(Boolean).join(' · '),'mg-muted'),button('查看背包',()=>inventory(p.name||p.uuid),!allowed('inventory.read')));list.append(row);}next=data.next??null;more.hidden=next===null;if(!list.childNodes.length)list.append(el('p','没有匹配的玩家。'));}finally{loading=false;more.disabled=false;}}
  search.oninput=()=>{clearTimeout(timer);timer=setTimeout(()=>load(true).catch(e=>message(e.message,true)),300);};if('IntersectionObserver'in window){const observer=new IntersectionObserver(entries=>{if(entries.some(e=>e.isIntersecting)&&next!==null&&!loading&&list.childNodes.length)load().catch(e=>message(e.message,true));});observer.observe(more);const cleanup=setInterval(()=>{if(!more.isConnected){observer.disconnect();clearInterval(cleanup);}},1000);}await load();
 }
 async function textQuery(operation,title){
  heading(title,'查询由服务器本地权限控制；只读取本次指定的有限条数。');if(unavailable(operation))return;
  const q=el('input');q.type='search';q.placeholder=operation==='chat.read'?'指定玩家名称，可留空':'筛选关键字，可留空';q.setAttribute('aria-label',q.placeholder);const output=pre('');content.append(q,button('查询',load),output);
  async function load(){const d=await rpc(operation,{query:q.value,player:q.value,limit:100});output.textContent=d.text??(d.entries||[]).map(e=>typeof e==='string'?e:new Date(e.at).toLocaleTimeString()+' '+e.name+': '+e.message).join('\n');}await load();
 }
 function commands(){heading('指令控制台','仅执行服主在本地明确允许的单条指令；执行前需要二次确认。');if(unavailable('commands.execute'))return;const form=el('form'),input=el('input'),output=pre('');input.placeholder='输入服务器指令，不支持多行';input.setAttribute('aria-label','服务器指令');const run=el('button','执行指令');form.append(input,run);form.onsubmit=async e=>{e.preventDefault();if(!input.value.trim())return;const check=modal('确认执行服务器指令');check.body.append(pre(input.value),button('确认执行',async()=>{const command=input.value;check.dialog.close();run.disabled=true;try{const d=await rpc('commands.execute',{command},true);output.textContent=d.output||'服务器已确认执行，没有文本输出。';}finally{run.disabled=!allowed('commands.execute');}}));};content.append(form,output);}
 async function backups(){heading('配置备份','每次成功保存前备份旧配置，只保留最近两份；密文不在页面直接展开。');if(unavailable('backups.read'))return;const result=local?await rpc('backups.read'):await api('/backups');if(result.remote){const d=await rpc('backups.read');result.backups=d.backups;}content.append(el('p','存储位置：'+(result.storage==='cloud'?'公共存储':'服务器本地')));for(const b of result.backups||[]){const row=el('div',undefined,'mg-player');row.append(el('p',new Date(b.created_at).toLocaleString()+' · '+b.revision.slice(0,16)),button('恢复备份',async()=>{const check=modal('确认恢复配置');check.body.append(el('p','恢复会写入允许修改的配置项，并备份当前配置。远程恢复不会扩大本地授权。'),button('确认恢复',async()=>{check.dialog.close();const current=await rpc('config.read');await rpc('backups.restore',{backup_id:b.id,revision:current.revision});await backups();}));},!allowed('backups.restore')||!allowed('config.read')));content.append(row);}if(!result.backups?.length)content.append(el('p','暂无配置备份。'));}
 async function qq(){heading('QQ 连接','当前连接状态及授权信息仅在本地允许后读取。');if(unavailable('qq.read'))return;const result=await rpc('qq.read');content.append(pre(result),button('开始扫码授权',()=>rpc('qq.write',{action:'start'}),!allowed('qq.write')),button('取消授权',()=>rpc('qq.write',{action:'cancel'}),!allowed('qq.write')));}
 async function audit(){heading('操作记录','这里只显示操作类型与确认结果，不保存指令和配置密钥。');if(local){content.append(el('p','本地操作请结合服务端日志核对。'));return;}const d=await api('/audit');for(const entry of d.entries||[])content.append(el('p',new Date(entry.created_at).toLocaleString()+' · '+entry.operation+' · '+entry.outcome));}
 async function render(){const version=++state.renderGeneration;content.replaceChildren();const f={overview,config,players,logs:()=>textQuery('logs.read','服务器日志'),chat:()=>textQuery('chat.read','聊天记录'),commands,qq,backups,audit}[state.tab];root.querySelectorAll('[data-tab]').forEach(b=>b.setAttribute('aria-current',b.dataset.tab===state.tab?'page':'false'));try{await f();}catch(e){if(version===state.renderGeneration)content.append(el('p',e.message,'mg-error'));}}
 for(const[key,label]of Object.entries(names)){const b=button(label,async()=>{state.tab=key;await render();});b.dataset.tab=key;b.dataset.navigation='true';b.disabled=false;root.querySelector('#mg-nav').append(b);}
 async function refresh(){try{const next=await api('/state');Object.assign(state,next);root.querySelector('#mg-name').textContent=next.server?.name||'服务器管理';root.querySelector('#mg-connection').textContent=next.connected?'已连接到服务器':'未连接到服务器'+(next.lastSeen?' · 上次连接 '+new Date(next.lastSeen).toLocaleString():'');root.classList.toggle('mg-offline',!next.connected);message(next.connected?'读取、写入和同步权限由服务器本地配置决定。':'未连接：所有分类仍可打开，但实时操作不可用。');await render();}catch(e){state.connected=false;message(e.status===401?'登录已失效，请返回登录页面。':e.message,true);}}
 root.querySelector('#mg-refresh').onclick=refresh;refresh();
 let timer;
 async function watch(){
  try{if(document.visibilityState!=='hidden'&&!state.pending){const next=await api('/state');const changed=next.connected!==state.connected;Object.assign(state,next);root.querySelector('#mg-connection').textContent=next.connected?'已连接到服务器':'未连接到服务器';root.classList.toggle('mg-offline',!next.connected);if(changed||state.tab==='overview')await render();}}
  catch(e){message(e.message,true);}
  finally{if(root.isConnected)timer=setTimeout(watch,15000);}
 }
 timer=setTimeout(watch,15000);window.addEventListener('pagehide',()=>clearTimeout(timer),{once:true});
};
if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',boot);else boot();
})();
