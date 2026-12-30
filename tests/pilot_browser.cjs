// Offline test receiver. JSON lines in, acknowledgement or rendered PNG out.
const { chromium } = require("playwright");
const readline = require("node:readline");

const fixture = `<!doctype html><html lang="en">
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
<title>Product inventory</title>
<style>
  * { box-sizing:border-box }
  body { margin:0; background:#f1f5f8; color:#143147; font:20px Arial,sans-serif }
  h1 { padding:20px 48px; margin:0; font-size:26px; height:74px }
  input,button { position:absolute; height:48px; border:0; border-radius:5px;
                 padding:0 14px; font:20px Arial,sans-serif }
  :focus { outline:4px solid #ef861f }
  input { left:48px; top:90px; width:440px; background:#fde4df }
  input:placeholder-shown { background:#ffffff }
  input:valid { background:#d3f7e0 }
  button { left:516px; width:216px; top:90px; background:#205676; color:white }
  #rows { position:absolute; top:174px; left:48px; width:684px }
  .row { padding:12px; border-left:12px solid #177652; background:#ffffff; margin-bottom:8px }
  #next,#open { top:326px }
  #open { background:#674a90 }
  #page { position:absolute; left:48px; top:336px }
  dialog { border:0; padding:24px; width:400px; height:200px; background:#fff2cd }
  dialog::backdrop { background:rgba(16,32,45,.6) }
  #close { left:92px; top:118px; background:#9a4620 }
  #notice { position:absolute; left:48px; top:394px; background:#177652; color:white; padding:8px }
  footer { position:absolute; right:15px; bottom:10px; color:white; background:#173451;
           padding:6px 14px; font:24px Consolas,monospace }
</style>
<h1>Product inventory</h1>
<form><input id="code" required pattern="Lens42" aria-label="Code" placeholder="Product code" autofocus>
<button>Search</button></form>
<section hidden><div id="rows"></div><span id="page"></span>
<button id="next">Next page</button><button id="open" hidden>Details</button></section>
<dialog>Lens42 · Depot C<br>3 available<button id="close">Close</button></dialog>
<output id="notice" hidden>Checked Depot C</output>
<footer>ENG</footer>
<script>
  const get = name => document.querySelector(name);
  const inventory = ['Depot A   9 available', 'Depot B   7 available', 'Depot C   3 available'];
  function showPage(second) {
    get('section').hidden = false;
    get('#page').textContent = second ? 'Page 2 of 2' : 'Page 1 of 2';
    get('#next').hidden = second;
    get('#open').hidden = !second;
    get('#rows').replaceChildren(...inventory.slice(second ? 2 : 0, second ? 3 : 2).map(text=>{
      const row=document.createElement('div');
      row.className='row';
      row.textContent=get('#code').value + ' · ' + text;
      return row;
    }));
    get(second ? '#open' : '#next').focus();
  }
  get('form').onsubmit = e => {e.preventDefault(); showPage(false)};
  get('#next').onclick = () => showPage(true);
  get('#open').onclick = () => get('dialog').showModal();
  get('#close').onclick = () => {get('dialog').close(); get('#notice').hidden=false};
  get('#code').focus();
</script></html>`;

async function run() {
  const browser = await chromium.launch({channel:process.env.LENS_BROWSER || 'chrome', headless:true});
  try {
    const page = await browser.newPage({viewport:{width:800,height:480}, offline:true, serviceWorkers:'block'});
    await page.route('**/*', route=>route.abort());
    await page.setContent(fixture);
    let x=375, y=411;
    await page.mouse.move(x,y);
    const lines=readline.createInterface({input:process.stdin});
    for await (const line of lines) {
      const p=JSON.parse(line);
      if (p.action==='exit') break;
      if (p.action==='photo') {
        const png=await page.screenshot({caret:'hide'});
        console.log(JSON.stringify({png:png.toString('base64'),x,y}));
        continue;
      }
      if (p.action==='text') await page.keyboard.type(p.text);
      else if (p.action==='key') {
        const key={enter:'Enter',tab:'Tab',esc:'Escape'}[p.key.toLowerCase()];
        if (!key || p.modifiers?.length) throw Error('unhandled key');
        await page.keyboard.press(key);
      } else if (p.action==='move_pointer') {
        x+=p.dx; y+=p.dy;
        await page.mouse.move(x,y);
      } else if (p.action==='click_pointer') {
        const options={button:p.button || 'left',clickCount:p.count || 1};
        await page.mouse.down(options);
        await page.mouse.up(options);
      } else throw Error('unhandled action');
      console.log('{"ok":true}');
    }
    lines.close();
  } finally {
    await browser.close();
  }
}
run().catch(error=>{console.error(error);process.exitCode=1});
