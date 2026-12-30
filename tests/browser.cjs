/* Test fixture only. Launch the offline page in a fresh profile. No DOM or answer inspection. */
const { chromium } = require("playwright");
const path = require("node:path");
const {pathToFileURL} = require("node:url");
const readline = require("node:readline");
const output = process.argv[2];
const file = pathToFileURL(path.resolve("desktop/FieldLens-Lab.html")).href;
async function fixture() {
  const browser = await chromium.launch({channel:process.env.LENS_BROWSER || "chrome", headless:true});
  try {
    const page = await browser.newPage({viewport:{width:1920,height:1080}});
    page.on("pageerror", e=>console.error(e));
    await page.route(/^https?:/, r=>r.abort());
    await page.goto(file);
    await page.bringToFront();
    const lines = readline.createInterface({input:process.stdin});
    for await (const line of lines) {
      const cmd=line.trim();
      if (cmd==="START") {
        await page.reload();
        await page.mouse.click(960,880);
      } else if (cmd==="CLICK") {
        await page.mouse.down();
        await page.mouse.up();
      } else if (cmd==="MOVE") {
        await page.mouse.move(600,400);
      } else if (["1","2","3"].includes(cmd)) {
        await page.keyboard.press(["", "ArrowLeft","ArrowUp","ArrowRight"][Number(cmd)]);
      } else if (/^(?:raw|intro|opened|paused|selected)$/.test(cmd)) {
        await page.screenshot({path:path.join(output,cmd+".png")});
      } else if (cmd==="EXIT") break;
      else throw new Error("Unsupported fixture action");
      console.log("ok");
    }
    lines.close();
  } finally {
    await browser.close();
  }
}
fixture().catch(error=>{console.error(error);process.exitCode=1;});
