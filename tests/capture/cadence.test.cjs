const {chromium}=require("playwright");
const {pathToFileURL}=require("node:url");
const path=require("node:path");
const fs=require("node:fs");
const assert=require("node:assert/strict");
const test=require("node:test");
test("60/30 fps and delayed confirmation use verified offline trace results",async()=>{
 const dir=path.join(__dirname,"../../dist/capture-0.15.2");
 const data=JSON.parse(fs.readFileSync(path.join(dir,"report.json")));
 const browser=await chromium.launch({channel:process.env.LENS_BROWSER||"chrome",headless:true});
 try{
  for(const width of [1280,390]){
   const errors=[];
   const page=await browser.newPage({viewport:{width,height:880},offline:true,serviceWorkers:"block"});
   page.on("pageerror",err=>errors.push(err.message));
   await page.goto(pathToFileURL(path.join(dir,"index.html")).href);
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),width);
   assert.equal(await page.locator("#measured tr").count(),5);
   assert.equal(await page.locator("#checks tr.bad").count(),1);
   assert.equal(await page.locator("img").evaluate(im=>im.naturalWidth),1920);
   await page.screenshot({path:path.join(dir,"../../build/cadence-final/preview-"+width+".png")});
   const value=(id)=>page.locator("#"+id).textContent();
   const check=async(fps,delay,slots,writers,prefetch)=>{
     const rows=data.budget.filter(t=>t.mode==="checked-1-fault"&&t.fps===fps&&t.feedback_ms===delay&&
       t.slots===slots&&t.writers===writers);
     assert.equal(rows.length,3);
     const time=rows.map(r=>prefetch?r.prefetch_min:r.minutes).sort((a,b)=>a-b)[1];
     assert.equal(await value("labT"),time.toFixed(2)+" 分钟");
   };
   await check(60,5,4,2,true);
   await page.locator("#prefetch").uncheck();
   await check(60,5,4,2,false);
   for (const pool of ["11","41","42"]){
     await page.locator("#pool").selectOption(pool);
     await check(60,5,+pool[0],+pool[1],false);
   }
   await page.locator("#prefetch").check();
   for (const d of ["0","8","12","20"]){
     await page.locator("#latency").selectOption(d);
     await check(60,+d,4,2,true);
   }
   await page.locator("#fps").selectOption("30");
   await check(30,5,4,2,true);
   await page.locator("#example").click();
   assert.equal(await value("appT"),(data.batches.bigFast30.minutes+7795*250/60000).toFixed(2)+" 分钟");
   for(const href of await page.locator('a').evaluateAll(a=>a.map(x=>x.getAttribute('href'))))
       assert.ok(fs.existsSync(path.join(dir,href)),href);
   assert.deepEqual(errors,[]);
   await page.close();
  }
 }finally{await browser.close()}
});
