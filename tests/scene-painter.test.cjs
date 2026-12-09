const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');

const source = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/extensions/pt-scene-painter/index.js'), 'utf8');
function fixture(raw, avatar = '') {
  const callbacks = {}, inserts = [], requests = [], hidden = [];
  const context = { chatFileName: 'chat-a', characterKey: 'bae.png',
    character: { name: 'Bae', description: 'Purple hair' },
    recentMessages: [
      {index: 0, text: 'I am sitting on the couch in pink pajamas.', isUser: false},
      {index: 1, text: 'Send me a picture.', isUser: true},
      {index: 2, text: 'Now I am in a parked car.', isUser: false}
    ] };
  let resolveImage;
  const PT = {
    extension_settings: {}, getContext: () => context, log() {}, saveSettings() {},
    setStatus() {}, registerMessageActions() {}, getCharacterAvatar: () => avatar,
    eventSource: { on: (event, cb) => {callbacks[event] = cb;} },
    events: {MESSAGE_LONG_PRESSED: 'long', CHAT_CHANGED: 'chat', CHARACTER_CHANGED: 'character', BUTTON_CLICKED: 'click', GENERATION_STOPPED: 'stopped'},
    generateHidden: async prompt => {hidden.push(prompt); return raw;},
    generateImage: (prompt, options) => {requests.push({prompt, options}); return new Promise(resolve => {resolveImage=resolve;});},
    insertMessage: (text, options) => inserts.push(options)
  };
  vm.runInNewContext(source, {PT});
  const flush = () => new Promise(resolve => setImmediate(resolve));
  return {context, inserts, requests, hidden, callbacks, flush, settings: PT.extension_settings['pt-scene-painter'], finishImage: () => resolveImage('image-bytes'),
    start(index) {callbacks.long({messageIndex:index});callbacks.click({action:'sp_portrait'});} };
}

test('historical snapshot excludes later messages and sends structured scene', async () => {
  const f = fixture(JSON.stringify({appearance:'purple hair',location:'living room couch',outfit:'pink pajamas',unknown:'ignored'}));
  f.start(1); await f.flush();
  assert.match(f.hidden[0], /living|couch/);
  assert.doesNotMatch(f.hidden[0], /parked car/);
  assert.match(f.requests[0].prompt, /living room couch/);
  assert.match(f.requests[0].prompt, /pink pajamas/);
  assert.doesNotMatch(f.requests[0].prompt, /ignored/);
  f.finishImage(); await f.flush();
  assert.equal(f.inserts.length,1);
  assert.equal(f.inserts[0].chatFileName,'chat-a');
});

test('malformed extraction does not submit an image', async () => {
  const f = fixture('not json');
  f.start(1); await f.flush();
  assert.equal(f.requests.length,0);
});

test('late result after chat change is not inserted in another chat', async () => {
  const f = fixture('{"location":"couch"}');
  f.start(1); await f.flush();
  f.context.chatFileName='chat-b'; f.callbacks.chat();
  f.finishImage(); await f.flush();
  assert.equal(f.inserts.length,0);
});

test('repeated clicks during active generation submit once', async () => {
  const f = fixture('{"location":"couch"}');
  f.start(1); f.start(1); await f.flush();
  assert.equal(f.requests.length,1);
  f.finishImage(); await f.flush();
  assert.equal(f.inserts.length,1);
});


test('opt-in direct photo requests trigger after a reply, only once', async () => {
  const f = fixture('{"location":"parked car"}');
  f.settings.naturalRequests = true;
  f.callbacks.stopped(); f.callbacks.stopped(); await f.flush();
  assert.equal(f.requests.length,1);
  f.finishImage(); await f.flush();
  f.callbacks.stopped(); await f.flush();
  assert.equal(f.requests.length,1);
  assert.equal(f.inserts.length,1);
});

test('direct photo requests are disabled by default', async () => {
  const f = fixture('{"location":"couch"}');
  f.callbacks.stopped(); await f.flush();
  assert.equal(f.requests.length,0);
});

test('ordinary conversation does not start an automatic photo', async () => {
  const f = fixture('{"location":"couch"}');
  f.settings.naturalRequests = true;
  f.context.recentMessages[1].text = 'What are you doing?';
  f.callbacks.stopped(); await f.flush();
  assert.equal(f.requests.length,0);
});

test('avatar stays private unless reference mode explicitly enabled', async () => {
  const f = fixture('{"location":"couch"}', 'example-avatar');
  f.start(1); await f.flush();
  assert.equal(f.requests[0].options.sourceImageBase64, undefined);
  f.finishImage(); await f.flush();
});

test('reference mode attaches selected avatar and variation strength', async () => {
  const f = fixture('{"location":"couch"}', 'example-avatar');
  f.settings.useAvatarReference = true;
  f.settings.denoisingStrength = 0.6;
  f.start(1); await f.flush();
  assert.equal(f.requests[0].options.sourceImageBase64, 'example-avatar');
  assert.equal(f.requests[0].options.denoisingStrength, 0.6);
  f.finishImage(); await f.flush();
});

test('reference mode does not silently fall back if avatar is missing', async () => {
  const f = fixture('{"location":"couch"}');
  f.settings.useAvatarReference = true;
  f.start(1); await f.flush();
  assert.equal(f.requests.length, 0);
});


test('scene memory carries established location into later requests', async () => {
  const f = fixture('{"location":"couch","outfit":"pink pajamas"}');
  f.start(1); await f.flush(); f.finishImage(); await f.flush();
  f.context.recentMessages.push({index:3,text:'Another angle',isUser:true});
  f.start(3); await f.flush();
  const snap = JSON.parse(f.hidden[1].split('\nSnapshot:\n')[1]);
  assert.equal(snap.priorScene.location,'couch');
  assert.equal(snap.priorScene.outfit,'pink pajamas');
  f.finishImage(); await f.flush();
});

test('edited history invalidates remembered scene', async () => {
  const f = fixture('{"location":"couch"}');
  f.start(1); await f.flush(); f.finishImage(); await f.flush();
  f.context.recentMessages[0].text = 'I was actually in the kitchen.';
  f.start(2); await f.flush();
  const snap = JSON.parse(f.hidden[1].split('\nSnapshot:\n')[1]);
  assert.equal(snap.priorScene,null);
  f.finishImage(); await f.flush();
});

test('different chat cannot inherit scene memory', async () => {
  const f = fixture('{"location":"couch"}');
  f.start(1); await f.flush(); f.finishImage(); await f.flush();
  f.context.chatFileName='chat-b'; f.callbacks.chat();
  f.start(2); await f.flush();
  const snap = JSON.parse(f.hidden[1].split('\nSnapshot:\n')[1]);
  assert.equal(snap.priorScene,null);
  f.finishImage(); await f.flush();
});
