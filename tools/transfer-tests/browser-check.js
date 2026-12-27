const {chromium}=require('playwright');const fs=require('fs');const assert=require('assert');
(async()=>{
 const root=process.argv[2],port=fs.readFileSync(root+'/port','utf8');
 const browser=await chromium.launch({...(process.env.CHROMIUM?{executablePath:process.env.CHROMIUM}:{}),headless:true,args:['--no-sandbox','--ignore-certificate-errors']});
 try{
 const context=await browser.newContext({ignoreHTTPSErrors:true,acceptDownloads:true});
 const page=await context.newPage();const errors=[];page.on('pageerror',e=>errors.push(e.message));
 await page.goto('https://127.0.0.1:'+port);await page.locator('#session').waitFor({state:'visible'});
 const crypto=require('node:crypto'),total=290*1024*1024+23;
 fs.mkdirSync(root+'/input',{recursive:true});const source=root+'/input/fixture.bin';
 const fd=fs.openSync(source,'w'),block=Buffer.alloc(256*1024);for(let i=0;i<block.length;i++)block[i]=i%251;
 try{for(let left=total;left>0;){const n=Math.min(left,block.length);fs.writeSync(fd,block,0,n);left-=n;}}finally{fs.closeSync(fd);}
 async function digest(path){const h=crypto.createHash('sha256');for await(const chunk of fs.createReadStream(path))h.update(chunk);return h.digest('hex');}
 const expected=await digest(source),started=Date.now();
 await page.locator('#pick').setInputFiles(source);
 let interrupted=false,pausedBeforeUpload=false,offers=0,deletes=0;
 page.on('request',req=>{const p=new URL(req.url()).pathname;if(p==='/offer'&&req.method()==='POST')offers++;if(p.startsWith('/upload/')&&req.method()==='DELETE')deletes++;});
 await page.route('**/upload/fixture-upload',async route=>{
  if(route.request().method()==='GET'&&!pausedBeforeUpload){pausedBeforeUpload=true;await route.abort();}
  else if(route.request().method()==='PUT'&&!interrupted){interrupted=true;await route.abort();}
  else await route.continue();
 });
 await page.locator('#send').click();await page.locator('#job[data-state=error]').waitFor({timeout:15000});
 assert.equal(await page.locator('#send').textContent(),'Продолжить');assert(await page.locator('#pick').isDisabled());
 await page.locator('#send').click();await page.waitForFunction(()=>document.querySelector('#job')?.dataset.state==='done',{},{timeout:180000});
 assert(pausedBeforeUpload&&interrupted,'both interruption paths exercised');
 assert.equal(offers,1,'must reuse original upload');assert.equal(deletes,0,'transient failure must not delete upload');
 assert.match(await page.locator('#jobinfo').textContent(),/Отправлено: 1/);
 const received=fs.readFileSync(root+'/result-path','utf8');
 assert.equal(fs.statSync(received).size,total);assert.equal(await digest(received),expected);
 await page.locator('#refresh').click();
 const [download]=await Promise.all([page.waitForEvent('download'),page.locator('#files button').click()]);const path=await download.path();assert.equal(fs.statSync(path).size,total);assert.equal(await digest(path),expected);
 assert.deepStrictEqual(errors,[]);await page.screenshot({path:root+'/browser.png',fullPage:true});console.log('PASS browser resume + exact upload/download 290MiB+23 SHA256='+expected+' bytes='+total+' elapsed_ms='+(Date.now()-started)+'; fixture pairing, not household bandwidth.');
 }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exit(1)});
