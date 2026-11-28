// End-to-end checks of the app's screens in headless Chromium, with sample data (tests/fixtures)
// and a fake Android layer (window.Native). Run by GitHub Actions before every build.
const test = require('node:test');
const assert = require('node:assert');
const {chromium} = require('playwright');
const {start} = require('../server');

let server, browser, base;

test.before(async () => {
  server = await start(0);
  base = `http://127.0.0.1:${server.address().port}/index.html`;
  browser = await chromium.launch();
});
test.after(async () => { await browser.close(); server.close(); });

// Fake Android bridge: records calls, lets tests push native events.
function fakeNative() {
  window.__calls = [];
  const rec = name => (...a) => { window.__calls.push([name, ...a]); return true; };
  window.Native = {
    ready: rec('ready'), toast: rec('toast'), speak: rec('speak'), stopSpeaking: rec('stopSpeaking'),
    listen: rec('listen'), scan: rec('scan'), openUrl: rec('openUrl'), checkClipboard: rec('checkClipboard'),
    stopLensWatch: rec('stopLensWatch'), downloadUpdate: rec('downloadUpdate'), installUpdate: rec('installUpdate'),
    clearCache: () => '0', cacheSize: () => '0', version: () => '1.0.99', buildNumber: () => '99',
    copy: t => { window.__copied = t; },
    checkUpdate: q => setTimeout(() => window.onNative({type: 'update', quiet: q, latest: 100, current: 99, available: true,
      url: 'https://github.com/htiekk0k/Pokedex/releases/download/build-100/Pokedex.apk', size: 1048576, notes: 'Test release'}), 20),
  };
}

async function page(hash = '') {
  const p = await browser.newPage({viewport: {width: 390, height: 844}});
  const errors = [];
  p.on('pageerror', e => errors.push(e.message));
  await p.addInitScript(fakeNative);
  await p.goto(base + hash);
  await p.waitForSelector(hash ? '#detailBody .tabs' : '#list .dex-row', {timeout: 10000});
  p.errors = errors;
  return p;
}
const names = p => p.$$eval('.dex-row .nm', x => x.map(e => e.childNodes[0].textContent.trim()));
const native = (p, ev) => p.evaluate(e => window.onNative(e), ev);

test('home list loads every Pokémon and forms', async () => {
  const p = await page();
  const count = await p.textContent('#count');
  assert.match(count, /^\d+ Pokémon/);
  const list = await names(p);
  assert.ok(list.includes('Charizard'));
  assert.ok(list.includes('Mega Charizard X'), 'forms are listed');
  assert.ok(!list.includes('Syclant'), 'CAP Pokémon are excluded');
  assert.deepStrictEqual(p.errors, []);
  await p.close();
});

test('search by name and number', async () => {
  const p = await page();
  await p.fill('#q', 'char');
  assert.deepStrictEqual((await names(p)).slice(0, 3), ['Charmander', 'Charmeleon', 'Charizard']);
  await p.fill('#q', '#133');
  assert.deepStrictEqual(await names(p), ['Eevee']);
  await p.close();
});

test('type chips combine (Fire + Flying)', async () => {
  const p = await page();
  await p.click('#typeFilter [data-type=Fire]');
  await p.click('#typeFilter [data-type=Flying]');
  assert.deepStrictEqual(await names(p), ['Charizard', 'Gigantamax Charizard']);
  await p.close();
});

test('filters panel: category, evolution, sort', async () => {
  const p = await page();
  await p.click('[data-act=filters]');
  await p.click('[data-f=cats][data-v=legendary]');
  await p.click('[data-f=cats][data-v=mythical]');
  await p.click('[data-f=sort][data-v=spe]');
  assert.match(await p.textContent('#fShow'), /Show 2 Pokémon/);
  await p.click('#fShow');
  assert.deepStrictEqual(await names(p), ['Mewtwo', 'Mew']);
  await p.close();
});

test('Pokémon page: tabs, entry, base stats before type defenses', async () => {
  const p = await page('#p-charizard');
  const tabs = await p.$$eval('.tabs button', x => x.map(e => e.textContent));
  assert.deepStrictEqual(tabs, ['Entry', 'Moves', 'Smogon', 'Evolution']);
  const cards = await p.$$eval('#pane .card h3', x => x.map(e => e.childNodes[0].textContent.trim()));
  assert.ok(cards.indexOf('Base stats') >= 0 && cards.indexOf('Base stats') < cards.indexOf('Type defenses'));
  const hp = await p.$eval('.stat', e => e.innerText.replace(/\s+/g, ' '));
  assert.match(hp, /HP 78 266–360/);
  assert.match(await p.textContent('.entry-text'), /\S/);
  assert.deepStrictEqual(p.errors, []);
  await p.close();
});

test('read entry aloud sends name, category and entry', async () => {
  const p = await page('#p-charizard');
  await p.click('#speakBtn');
  const call = (await p.evaluate(() => window.__calls)).find(c => c[0] === 'speak');
  assert.ok(call, 'speak was called');
  assert.match(call[1], /^Charizard\. The Flame Pokémon\. /);
  await p.close();
});

test('moves: game picker lists every generation', async () => {
  const p = await page('#p-charizard');
  await p.click('[data-tab=moves]');
  await p.waitForSelector('[data-act=pick-vg]');
  await p.click('[data-act=pick-vg]');
  const groups = await p.$$eval('#sheetBody h3', x => x.map(e => e.textContent));
  assert.ok(groups.includes('Gen IX') && groups.includes('Gen I'), groups.join(','));
  await p.click('[data-pickval="red-blue"]');
  assert.match(await p.textContent('[data-act=pick-vg]'), /Red \/ Blue/);
  await p.close();
});

test('smogon: four move boxes, OR between options, details and priority', async () => {
  const p = await page('#p-charizard');
  await p.click('[data-tab=smogon]');
  await p.waitForSelector('.set-moves');
  const set = await p.$('.setcard');
  assert.strictEqual((await set.$$('li.slot')).length, 4);
  assert.strictEqual((await set.$$('.or')).length, 3);
  const protect = await p.textContent('.smove[data-smove=protect]');
  assert.match(protect, /Priority \+4/);
  const blast = await p.textContent('.smove[data-smove=fire-blast]');
  assert.match(blast, /Special · Power 110 · Accuracy 85% · PP 5/);
  await p.close();
});

test('smogon: copy for Showdown with chosen options', async () => {
  const p = await page('#p-charizard');
  await p.click('[data-tab=smogon]');
  await p.waitForSelector('[data-copyset="0"]');
  await p.click('[data-copyset="0"]');
  await p.click('[data-xk=item][data-xi="1"]');
  await p.click('[data-xk=m1][data-xi="1"]');
  await p.click('[data-xk=m2][data-xi="2"]');
  await p.click('[data-act=export-copy]');
  const copied = await p.evaluate(() => window.__copied);
  assert.strictEqual(copied, [
    'Charizard @ Heavy-Duty Boots', 'Ability: Solar Power', 'Tera Type: Fire', 'EVs: 252 SpA / 4 SpD / 252 Spe',
    'Timid Nature', '- Fire Blast', '- Air Slash', '- Roost', '- Protect'].join('\n'));
  await p.close();
});

test('smogon: rules picker switches to Champions', async () => {
  const p = await page('#p-charizard');
  await p.click('[data-tab=smogon]');
  await p.waitForSelector('[data-srules=champions]');
  await p.click('[data-srules=champions]');
  await p.waitForSelector('.setcard h4');
  assert.strictEqual(await p.textContent('.setcard h4'), 'Mega Y Sun');
  await p.close();
});

test('name matching from card text, voice and shared links', async () => {
  const p = await page();
  await native(p, {type: 'ocr', lines: [{t: 'BASIC', h: 20}, {t: 'Alolan Ninetales ex', h: 60}, {t: 'Evolves from Alolan Vulpix', h: 15}]});
  await p.waitForFunction(() => location.hash === '#p-ninetalesalola');
  await p.evaluate(() => { location.hash = ''; });
  await native(p, {type: 'voice', results: ['eve', 'Eevee']});
  await p.waitForFunction(() => location.hash === '#p-eevee');
  await p.evaluate(() => { location.hash = ''; });
  await native(p, {type: 'text', source: 'share', text: 'Mr Mime - Google Search https://www.google.com/search?q=mr+mime'});
  await p.waitForFunction(() => location.hash === '#p-mrmime');
  await p.close();
});

test('lens: waiting sheet and non-Pokémon text', async () => {
  const p = await page();
  await native(p, {type: 'lensBack'});
  assert.match(await p.textContent('#sheetBody h2'), /Waiting for a name/);
  await native(p, {type: 'text', source: 'lens', text: 'hello world'});
  assert.match(await p.textContent('#sheetBody h2'), /isn’t a Pokémon name/);
  await p.close();
});

test('updates: check, banner, download and permission flow', async () => {
  const p = await page();
  await p.click('#settingsBtn');
  await p.click('[data-act=update-check]');
  await p.waitForSelector('[data-act=update-go]');
  assert.match(await p.textContent('#sheetBody'), /Build 100/);
  await p.click('[data-act=update-go]');
  const call = (await p.evaluate(() => window.__calls)).find(c => c[0] === 'downloadUpdate');
  assert.ok(call && call[1].startsWith('https://github.com/htiekk0k/Pokedex/'));
  await native(p, {type: 'updateProgress', pct: 50, done: 524288, total: 1048576});
  assert.match(await p.textContent('#updLabel'), /50%/);
  await native(p, {type: 'updatePermission'});
  assert.match(await p.textContent('#sheetBody h2'), /One-time permission/);
  await native(p, {type: 'updateError', message: 'The download was damaged'});
  assert.match(await p.textContent('#sheetBody'), /damaged/);
  await p.close();
});

test('settings: voice and Smogon defaults are saved', async () => {
  const p = await page();
  await p.click('#settingsBtn');
  await p.selectOption('#fmtSel', 'ubers');
  await p.selectOption('#rulesSel', 'champions');
  const saved = JSON.parse(await p.evaluate(() => localStorage.getItem('dex.settings')));
  assert.strictEqual(saved.format, 'ubers');
  assert.strictEqual(saved.smogonRules, 'champions');
  await p.close();
});
