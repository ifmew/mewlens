// Runs only on generated local results. Uses the same offline browser harness as pilot_browser.
const { chromium } = require('playwright');
const { pathToFileURL } = require('node:url');
const path = require('node:path');
const assert = require('node:assert/strict');
const test = require('node:test');

test('inspect original tiles and jump across seams on desktop and mobile', async () => {
  const browser = await chromium.launch({ channel:process.env.LENS_BROWSER || 'chrome', headless:true });
  try {
    for (const viewport of [{width:1400,height:900},{width:390,height:844}]) {
      const page = await browser.newPage({ viewport, offline:true, serviceWorkers:'block' });
      await page.goto(pathToFileURL(path.join(__dirname,'../../dist/capture-0.15.0/index.html')).href);
      assert.equal(await page.locator('img').count(),5);
      assert.deepEqual(await page.locator('img').evaluateAll(all=>all.map(i=>i.naturalHeight)),[7200,7200,7200,7200,1200]);
      await page.getByLabel('行号',{exact:true}).fill('240');
      await page.getByText('定位',{exact:true}).click();
      await page.getByText('下一行',{exact:true}).click();
      assert.match(await page.locator('output').textContent(),/第 241 行.*源帧/);
      assert.equal((await page.locator('#marker').boundingBox()).height,30);
      await page.getByText('适应宽度',{exact:true}).click();
      await page.locator('input').fill('1000');
      await page.locator('input').press('Enter');
      assert.match(await page.locator('output').textContent(),/第 1000 行/);
      const marker = await page.locator('#marker').boundingBox();
      const area = await page.locator('#view').boundingBox();
      assert.ok(marker.y>=area.y && marker.y<area.y+area.height);
      assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
      await page.close();
    }
  } finally { await browser.close(); }
});
