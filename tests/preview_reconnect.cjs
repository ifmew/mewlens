// node --test tests/preview_reconnect.cjs
const assert = require('node:assert/strict');
const test = require('node:test');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const html = fs.readFileSync(path.join(__dirname, '../app/src/main/res/raw/preview.html'), 'utf8');
const script = html.match(/<script>([\s\S]+)<\/script>/)[1];
const oldPath = '/preview/11111111-1111-1111-1111-111111111111/';
const newPath = '/preview/22222222-2222-2222-2222-222222222222/';
const settle = () => new Promise(resolve => setImmediate(resolve));

// Run the shipped page with controlled HTTP replies and timers, without opening a camera.
function page(replies, env = {}) {
  let base = oldPath, frames = 0;
  const calls = [], timers = new Map(), elements = {};
  const classList = {add(){}, remove(){}};
  const get = name => elements[name] ||= {classList};
  get('canvas').getContext = () => ({clearRect(){}, drawImage(){frames++}});
  vm.runInNewContext(script, {
    window: {}, document: {querySelector: get, body:{classList}, documentElement:{classList}},
    history: {replaceState(_state, _title, url){base = url}},
    setTimeout(fn, ms){timers.set(fn, ms); return fn},
    clearTimeout(fn){timers.delete(fn)},
    fetch: async (url, options) => {
      calls.push([new URL(url, 'http://phone' + base).pathname, options.headers, options.body?.byteLength]);
      const item = replies.shift();
      if (item instanceof Response) return item;
      if (item === 'stall') return new Promise(() => {});
      if (item === 'offline') throw Error('connection refused');
      if (item === 'frame') {
        const stream = new ReadableStream({start(controller){
          controller.enqueue(Buffer.from('--lens\r\nContent-Type: image/jpeg\r\nContent-Length: 4\r\n\r\n\xff\xd8\xff\xd9\r\n','binary'));
        }});
        return new Response(stream, {headers:{'X-FieldLens-Voice':'a2bc-test-viewer'}});
      }
      return typeof item === 'number' ? new Response(null, {status:item}) : new Response(item);
    },
    AbortController, TextDecoder, Blob, URL, performance, createImageBitmap: async () => ({close(){}}), ...env
  });
  return {
    calls, get, frames: () => frames, click: () => get('#toggle').onclick(),
    async retry(){
      const fn = [...timers.keys()].find(key => timers.get(key) !== 1800);
      assert.ok(fn);
      timers.delete(fn);
      fn();
      await settle();
    }
  };
}

test('offline phone, then manual reconnect discovers the new session only on click', async () => {
  const p = page(['offline', 404, newPath, 'frame']);
  await settle();
  assert.equal(p.calls.length, 1);
  assert.match(p.get('aside').textContent, /开启 MCP/);
  p.click();
  await settle();
  assert.deepEqual(p.calls.map(x => x[0]), [oldPath+'live.mjpg',oldPath+'live.mjpg','/preview/current',newPath+'live.mjpg']);
  assert.equal(p.calls[2][1]['X-FieldLens-Preview'], 'reconnect');
  assert.equal(p.frames(), 1);
});

test('a split frame header associates only the last event and preserves the JPEG', async () => {
  const event = {action_id:9, source:'agent', type:'move', state:'sent'};
  const meta = {action_id:9, elapsed_ms:42, events:[{...event,state:'running'},event]};
  const head = '--lens\r\nContent-Type: image/jpeg\r\nContent-Length: 4\r\nX-Frame: '+JSON.stringify(meta);
  const stream = new ReadableStream({start(controller){
    controller.enqueue(Buffer.from(head.slice(0,175)));
    controller.enqueue(Buffer.from(head.slice(175)+'\r\n\r\n\xff\xd8\xff\xd9\r\n','binary'));
  }});
  const p = page([stream]);
  await settle();
  assert.equal(p.frames(), 1);
  assert.equal(p.get('#inputState').textContent, '#9 智能体 · 移动 · 已发送');
  p.click();
  assert.equal(p.get('#inputState').textContent, '');
});

test('a stale link cannot renew itself or navigate off the phone', async () => {
  const p = page([404, 404, 'https://example.org/']);
  await settle();
  assert.equal(p.calls.length, 1);
  await p.click();
  assert.equal(p.calls.length, 3);
  assert.match(p.get('aside').textContent, /live_preview/);
});

test('rapid stop/start survives a socket that has not been released yet', async () => {
  const p = page(['frame',409,409,'frame']);
  await settle();
  p.click();
  p.click();
  await settle();
  await p.retry();
  await p.retry();
  assert.equal(p.frames(), 2);
});

test('stop during backoff cancels reconnect', async () => {
  const p = page([409,'frame']);
  await settle();
  p.click();
  await p.retry();
  assert.equal(p.calls.length, 1);
  assert.equal(p.get('#toggle').textContent, '重新连接');
});

test('a real second viewer is never displaced', async () => {
  const p = page(Array(6).fill(409));
  await settle();
  for(let n=0;n<5;n++) await p.retry();
  assert.match(p.get('aside').textContent, /已有取景窗口/);
  assert.equal(p.frames(), 0);
});

const reply = state => new Response(null, {headers:{'X-Voice-State':state, 'X-Voice-Id':'9'}});
function voicePage(replies, secure = true) {
  const log = [];
  let input;
  const track = {stop(){log.push('stopped')}};
  const navigator = {mediaDevices:{async getUserMedia(){
    log.push('started');
    return {getTracks:()=>[track], getAudioTracks:()=>[track]};
  }}};
  class AudioContext {
    audioWorklet = {async addModule(){}};
    async resume(){}
    async close(){log.push('closed')}
    createMediaStreamSource(){return {connect(){}, disconnect(){}}}
  }
  class AudioWorkletNode {
    constructor(){input = this.port = {}}
    disconnect(){}
  }
  const p = page(['frame', ...replies], {
    window:{isSecureContext:secure, navigator}, navigator, AudioContext, AudioWorkletNode
  });
  return {...p, log, sample:()=>input.onmessage({data:new Int16Array(320)})};
}

test('call requires approval, local mic is opt-in, mute discards queued sound and timeout releases it', async () => {
  const p = voicePage([reply('pending'),reply('live'),reply('live'),reply('muted'),'stall',410]);
  await settle();
  const call = p.get('#call'), mic = p.get('#mic');
  await call.onclick();
  await settle();
  assert.match(p.get('#voiceState').textContent, /等待手机接听.*a2bc/);
  await mic.onclick();
  assert.deepEqual(p.log, []);
  await p.retry();
  assert.equal(call.textContent, '挂断');
  assert.deepEqual(p.log, []);
  await mic.onclick();
  p.sample();
  await p.retry();
  assert.equal(p.calls.at(-1)[2], 640);
  p.sample();
  await mic.onclick();
  await p.retry();
  assert.equal(p.calls.at(-1)[2], 0);
  assert.match(p.get('#voiceState').textContent, /手机已静音/);
  await mic.onclick();
  await p.retry();
  await p.retry();
  assert.match(p.get('#voiceState').textContent, /超时/);
  assert.deepEqual(p.log, ['started','stopped','started','stopped','closed']);
  assert.equal(p.calls.at(-1)[1]['X-Voice-Action'], 'end');
  assert.equal(p.calls.at(-1)[1]['X-Voice-Id'], '9');
});

test('LAN page is listen-only and restarting video never rejoins a call', async () => {
  const p = voicePage([reply('live'),410,'frame'], false);
  await settle();
  assert.equal(p.get('#call').textContent, '申请收听');
  await p.get('#call').onclick();
  await settle();
  assert.equal(p.get('#mic').hidden, true);
  await p.get('#mic').onclick();
  p.click();
  p.click();
  await settle();
  assert.deepEqual(p.log, ['closed']);
  assert.equal(p.frames(), 2);
  assert.deepEqual(p.calls.filter(x=>x[1]?.['X-Voice-Action']).map(x=>x[1]['X-Voice-Action']), ['join','end']);
});
