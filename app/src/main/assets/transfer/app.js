'use strict';
// Incremental SHA-256: bounded memory even for multi-gigabyte files.
class Sha256 {
 constructor(){this.h=new Uint32Array([0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19]);this.b=new Uint8Array(64);this.n=0;this.bytes=0;}
 block(b){const k=[0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2];
 const r=(v,n)=>(v>>>n)|(v<<(32-n));const w=new Uint32Array(64);for(let i=0;i<16;i++)w[i]=((b[i*4]<<24)|(b[i*4+1]<<16)|(b[i*4+2]<<8)|b[i*4+3])>>>0;
 for(let i=16;i<64;i++){const x=w[i-15],y=w[i-2];w[i]=(w[i-16]+(r(x,7)^r(x,18)^(x>>>3))+w[i-7]+(r(y,17)^r(y,19)^(y>>>10)))>>>0;}
 let [a,c,d,e,f,g,h,j]=this.h;for(let i=0;i<64;i++){const t=(j+(r(f,6)^r(f,11)^r(f,25))+((f&g)^(~f&h))+k[i]+w[i])>>>0;const u=((r(a,2)^r(a,13)^r(a,22))+((a&c)^(a&d)^(c&d)))>>>0;j=h;h=g;g=f;f=(e+t)>>>0;e=d;d=c;c=a;a=(t+u)>>>0;}[a,c,d,e,f,g,h,j].forEach((v,i)=>this.h[i]=(this.h[i]+v)>>>0);
 }
 update(data){this.bytes+=data.length;let i=0;while(i<data.length){const n=Math.min(64-this.n,data.length-i);this.b.set(data.subarray(i,i+n),this.n);this.n+=n;i+=n;if(this.n===64){this.block(this.b);this.n=0;}}return this;}
 hex(){const length=this.bytes;this.update(new Uint8Array([128]));while(this.n!==56)this.update(new Uint8Array([0]));const tail=new Uint8Array(8),view=new DataView(tail.buffer);view.setUint32(0,Math.floor(length/0x20000000));view.setUint32(4,(length*8)>>>0);this.update(tail);return Array.from(this.h,v=>v.toString(16).padStart(8,'0')).join('');}
}
if(typeof module!=='undefined')module.exports={Sha256};
if(typeof document!=='undefined'){
 const $=id=>document.getElementById(id);let token='',busy=false,abort=null,cancelled=false,current=null;
 history.replaceState(null,'',location.pathname);
 const status=t=>{if($('status').textContent!==t)$('status').textContent=t;};
 const size=b=>b<1024?b+' Б':b<1048576?Math.round(b/1024)+' КБ':b<1073741824?(b/1048576).toFixed(1)+' МБ':(b/1073741824).toFixed(2)+' ГБ';
 const time=s=>s>=60?Math.floor(s/60)+' мин '+Math.round(s%60)+' с':Math.max(1,Math.round(s))+' с';
 async function api(path,method='GET',body=null,headers={}){const response=await fetch(path,{method,body,headers:{...headers,...(token?{Authorization:'Bearer '+token}:{})},signal:abort?.signal,cache:'no-store'});const value=await response.json();if(!response.ok)throw Error(value.error||'Ошибка');return value;}
 const pause=(ms=1000)=>new Promise(r=>setTimeout(r,ms));
 function device(){const u=navigator.userAgent;return /Android/.test(u)?'Телефон (браузер)':/iPhone|iPad/.test(u)?'iPhone (браузер)':/Windows/.test(u)?'Компьютер Windows':/Mac/.test(u)?'Mac':'Браузер';}
 async function connect(){
  try{
   const p=await api('/pair','POST',JSON.stringify({name:device(),code:''}));
   status('Разрешите подключение на телефоне или ТВ.');
   for(let i=0;i<120;i++){
    const s=await api('/pair/'+p.id);
    if(s.token){token=s.token;$('session').hidden=false;status('Подключено');await list();return;}
    await pause();
   }
   status('Время ожидания истекло. Обновите страницу для повторного запроса.');
  }catch(e){status((e.message||'Нет связи')+'. Для повторного запроса обновите страницу.');}
 }
 let pendingBatch=null;
 const chosen=()=>[...$('pick').files,...$('folder').files];
 const sendLabel=$('send').textContent;
 function showChosen(){const f=pendingBatch?.files||chosen();$('chosen').textContent=f.length?'Выбрано: '+f.length+' · '+size(f.reduce((a,x)=>a+x.size,0)):'Ничего не выбрано';$('send').disabled=busy||!f.length;$('send').textContent=pendingBatch&&!busy?'Продолжить':sendLabel;
  for(const input of [$('pick'),$('folder')]){input.disabled=busy||!!pendingBatch;input.parentElement.classList.toggle('is-disabled',input.disabled);}}
 function selectionChanged(){if(!busy&&!pendingBatch)$('job').hidden=true;showChosen();}
 $('pick').onchange=selectionChanged;$('folder').onchange=selectionChanged;
 async function list(){const data=await api('/files');$('files').replaceChildren();if(!data.files.length){const p=document.createElement('p');p.textContent='На устройстве ничего не выбрано для отправки.';$('files').append(p);}for(const f of data.files){const button=document.createElement('button');button.textContent='Скачать '+f.name+' · '+size(f.size);button.onclick=async()=>{try{const ticket=await api('/ticket/'+f.id,'POST');const a=document.createElement('a');a.href=ticket.url;a.download=f.name.replaceAll('/','_');document.body.append(a);a.click();a.remove();status('Скачивание: '+f.name);}catch(e){status(e.message);}};$('files').append(button);}}
 $('refresh').onclick=()=>list().catch(e=>status(e.message));
 // Блоки по 4 МиБ прямо из файла, без пересчёта сумм в JS (это и тормозило); после обрыва отправка сама продолжается.
 const CHUNK=4194304;
 async function upload(c,shown){let s=await api('/upload/'+c.id);if(s.done){shown(c.file.size);return;}let offset=s.offset,failures=0;shown(offset);
  while(offset<c.file.size){if(cancelled)throw Error('cancel');
   try{const r=await api('/upload/'+c.id,'PUT',c.file.slice(offset,offset+CHUNK),{'X-Offset':String(offset)});offset=r.offset;failures=0;shown(offset);}
   catch(e){while(true){if(cancelled)throw Error('cancel');if(++failures>6)throw Error('Связь потеряна. Проверьте Wi-Fi.');status('Связь прервалась — продолжаю…');await pause(1500);try{const state=await api('/upload/'+c.id);if(state.done){shown(c.file.size);return;}offset=state.offset;shown(offset);break;}catch(_){}}}}
  for(let attempt=0;;attempt++){
   if(cancelled)throw Error('cancel');
   try{await api('/upload/'+c.id,'POST');return;}
   catch(e){if(cancelled||attempt>=4)throw e;try{if((await api('/upload/'+c.id)).done)return;}catch(_){}await pause(1000);}
  }}
 $('send').onclick=async()=>{
  if(busy)return;const files=pendingBatch?.files||chosen();if(!files.length)return;
  const state=pendingBatch||(pendingBatch={files,batch:null,index:0,before:0,current:null});
  busy=true;cancelled=false;abort=new AbortController();showChosen();$('job').hidden=false;$('job').dataset.state='active';$('cancel').hidden=false;$('jobname').textContent='Подготовка отправки…';$('jobinfo').textContent='';status('Подготовка отправки…');
  const total=files.reduce((a,f)=>a+f.size,0),started=Date.now();let baseline=null;
  function showProgress(all){if(baseline===null)baseline=all;const speed=Math.max(0,all-baseline)/Math.max((Date.now()-started)/1000,0.5);$('progress').value=all/Math.max(total,1);$('jobinfo').textContent=Math.floor(all*100/Math.max(total,1))+'% · '+size(all)+' из '+size(total)+(all<total&&speed>0?' · '+size(speed)+'/с':'');}
  $('progress').value=state.before/Math.max(total,1);
  try{
   if(!state.batch)state.batch=(await api('/batch','POST')).id;
   while(state.index<files.length){
    if(cancelled)throw Error('cancel');
    const i=state.index,file=files[i],name=file.webkitRelativePath||file.name;
    $('jobname').textContent=(files.length>1?'Файл '+(i+1)+' из '+files.length+': ':'')+name;
    if(!state.current){const offer=await api('/offer','POST',JSON.stringify({name,size:file.size,sha256:'',batch:state.batch}));state.current={id:offer.id,file};}
    current=state.current;
    await upload(current,sent=>{status('Отправка…');showProgress(state.before+sent);});
    state.before+=file.size;state.index++;state.current=null;current=null;showProgress(state.before);
   }
   pendingBatch=null;$('progress').value=1;$('job').dataset.state='done';$('jobname').textContent='Готово';$('jobinfo').textContent='Отправлено: '+files.length+' · '+size(total);status('Устройство подтвердило получение файлов.');$('pick').value='';$('folder').value='';
  }catch(e){
   if(cancelled){pendingBatch=null;$('pick').value='';$('folder').value='';status('Отправка отменена');$('job').dataset.state='cancelled';$('jobname').textContent='Отменено';$('jobinfo').textContent='';}
   else{status('Передача прервана. Нажмите «Продолжить».');$('job').dataset.state='error';$('jobname').textContent='Приостановлено';$('jobinfo').textContent='Проверьте связь с устройством.';}
  }finally{busy=false;abort=null;current=null;$('cancel').hidden=!pendingBatch;showChosen();}
 };
 $('cancel').onclick=async()=>{
  cancelled=true;abort?.abort();const c=pendingBatch?.current||current;pendingBatch=null;current=null;$('pick').value='';$('folder').value='';
  if(!busy){$('cancel').hidden=true;$('job').dataset.state='cancelled';$('jobname').textContent='Отменено';$('jobinfo').textContent='';status('Отправка отменена');showChosen();}
  if(c){try{await fetch('/upload/'+c.id,{method:'DELETE',headers:{Authorization:'Bearer '+token}});}catch(_){}}
 };
 showChosen();connect();
}
