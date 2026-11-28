// Unit tests for the static game data (type chart, games, labels) in data.js.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ctx = {window: {}};
vm.runInNewContext(fs.readFileSync(path.join(__dirname, '..', '..', 'app/src/main/assets/www/data.js'), 'utf8'), ctx);
const D = ctx.window.DEXDATA;

test('type chart: modern matchups', () => {
  assert.strictEqual(D.effectiveness('Fire', ['Grass', 'Steel'], 9), 4);
  assert.strictEqual(D.effectiveness('Electric', ['Ground'], 9), 0);
  assert.strictEqual(D.effectiveness('Water', ['Water', 'Dragon'], 9), 0.25);
  assert.strictEqual(D.effectiveness('Dragon', ['Fairy'], 9), 0);
  assert.strictEqual(D.effectiveness('Rock', ['Fire', 'Flying'], 9), 4);
});

test('type chart: older generations', () => {
  assert.strictEqual(D.effectiveness('Ghost', ['Psychic'], 1), 0, 'Gen 1 Ghost did nothing to Psychic');
  assert.strictEqual(D.effectiveness('Bug', ['Poison'], 1), 2);
  assert.strictEqual(D.effectiveness('Ice', ['Fire'], 1), 1);
  assert.strictEqual(D.effectiveness('Dark', ['Steel'], 5), 0.5, 'Steel resisted Dark before Gen 6');
  assert.strictEqual(D.effectiveness('Dark', ['Steel'], 6), 1);
  assert.deepStrictEqual([...D.typesForGen(1)].includes('Steel'), false);
  assert.strictEqual(D.typesForGen(5).length, 17);
  assert.strictEqual(D.typesForGen(9).length, 18);
});

test('generations and games', () => {
  assert.strictEqual(D.genOfNum(151), 1);
  assert.strictEqual(D.genOfNum(152), 2);
  assert.strictEqual(D.genOfNum(1025), 9);
  assert.strictEqual(D.VG_GEN['scarlet-violet'], 9);
  assert.strictEqual(D.VG_GEN['red-blue'], 1);
  assert.strictEqual(D.VG_GEN['champions'], 9);
  assert.strictEqual(D.VERSION_GEN['legends-za'], 9);
});

test('Smogon format labels', () => {
  assert.strictEqual(D.tierLabel('ou'), 'OU (OverUsed)');
  assert.strictEqual(D.tierLabel('vgc2026'), 'VGC 2026');
  assert.strictEqual(D.tierLabel('battlestadiumsingles'), 'Battle Stadium Singles');
  assert.strictEqual(D.tierLabel('somethingnew'), 'SOMETHINGNEW');
});
