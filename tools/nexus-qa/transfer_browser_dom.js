// Optional real browser UI against the exact signed disposable receiver.
// Only runs if the runner already has Playwright and a browser; no package install.
const {chromium}=require("playwright");
const fs=require("node:fs");
const assert=require("node:assert/strict");
(async()=>{
  const [url,file,capture,exe]=process.argv.slice(2);
  const browser=await chromium.launch({executablePath:exe,headless:true,args:["--no-sandbox"]});
  try {
    const page=await browser.newPage({viewport:{width:960,height:680}});
    const errors=[];
    page.on("pageerror",error=>errors.push(error.message));
    await page.goto(url,{waitUntil:"domcontentloaded"});
    await page.waitForFunction(()=>document.querySelector("#status")?.textContent.includes("Разрешите подключение"));
    assert.equal(await page.locator("#session").isVisible(),false);
    await page.locator("#session").waitFor({state:"visible",timeout:35000});
    assert.equal(await page.title(),"Передача файлов");
    assert.equal(new URL(page.url()).hash, "", "Browser did not clean native QR fragment");
    await page.locator("#pick").setInputFiles(file);
    assert.match(await page.locator("#chosen").textContent(),/Выбрано: 1/);
    await page.locator("#send").click();
    await page.waitForFunction(()=>document.querySelector("#status")?.textContent.startsWith("Готово."),{},{timeout:30000});
    assert.match(await page.locator("#jobinfo").textContent(),/Отправлено: 1/);
    assert.deepEqual(errors,[]);
    await page.screenshot({path:capture,fullPage:true});
    console.log("PASS actual browser DOM authorized, file picker and upload completed");
  } finally {await browser.close();}
})().catch(error=>{console.error(error.message);process.exit(1);})
