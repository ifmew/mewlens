const {chromium} = require('playwright');
const {pathToFileURL} = require('node:url');
const path = require('node:path');
const fs = require('node:fs');
const assert = require('node:assert/strict');
const test = require('node:test');

test('offline density report validates budget, quality gates and source crops',async()=>{
  const dir=path.join(__dirname,'../../dist/capture-0.15.1');
  const data=JSON.parse(fs.readFileSync(path.join(dir,'report.json')));
  const browser=await chromium.launch({channel:process.env.LENS_BROWSER||'chrome',headless:true});
  try{
    for (const width of [1280,390]){
      const errors=[];
      const page=await browser.newPage({viewport:{width,height:900},offline:true,serviceWorkers:'block'});
      page.on('pageerror',e=>errors.push(e.message));
      await page.goto(pathToFileURL(path.join(dir,'index.html')).href);
      assert.equal(await page.locator('#timings tr').count(),8);
      assert.equal(await page.locator('#matrix tr').count(),6);
      assert.match(await page.locator('#readback').textContent(),/4000\/4000.*640\/640/);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),width);
      await page.screenshot({path:path.join(__dirname,'../../build/density/screen-'+width+'.png')});
      for(const delay of [0,250,500,5000]){
        await page.locator('[data-ms="'+delay+'"]').click();
        const expected=data.budget.scenarios.filter(s=>s.extra_ms===delay)[1];
        assert.equal(await page.locator('#total').textContent(),expected.minutes.toFixed(1)+' 分钟');
        assert.equal(await page.locator('#gap').textContent(),expected.gap.toFixed(2)+' 倍');
      }
      await page.locator('#delay').fill("100");
      assert.match(await page.locator('#total').textContent(),/^72\.4 /);
      await page.locator('#height').selectOption('720');
      assert.doesNotMatch(await page.locator('#gate').textContent(),/48 行/);
      await page.locator('#height').selectOption('900');
      assert.match(await page.locator('#gate').textContent(),/48 行 · 加大/);
      for(const level of ['0','1','2']){
        await page.locator('#level').selectOption(level);
        for(const option of ['30-std','36-std','40-std','48-std','48-large','48-tight']){
          await page.locator('#preview').selectOption(option);
          await page.locator('#crop').evaluate(im=>im.decode());
          assert.equal(await page.locator('#crop').evaluate(im=>im.naturalWidth),1664);
        }
      }
      assert.match(await page.locator('#gate').textContent(),/没有一档/);
      for (const href of await page.locator('a').evaluateAll(a=>a.map(v=>v.getAttribute('href'))))
        assert.ok(fs.existsSync(path.join(dir,href)),href);
      assert.deepEqual(errors,[]);
      await page.close();
    }
  }finally{await browser.close()}
});
