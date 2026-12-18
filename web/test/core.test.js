import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Game, javaHashCode, seeded, flagCircle, flagLevelAfter } from '../core.js';
import { topic, encrypt, decrypt, keyPrefix, startKey } from '../relay.js';

// Valeurs produites par l'appli Android (WebVectorsTest.kt).
const start = 1_700_000_000_000;
const g = new Game({ id: 'ab12cd34', start, durationMin: 120, intervalMin: 2, intervalMax: 6,
  zone: { lat: 48.8566, lon: 2.3522, radius: 2000 }, headStartMin: 5, shrinkPct: 25 });

test('hashCode Java', () => assert.equal(javaHashCode('ab12cd34'), -218023036));
test('splitmix64', () => assert.equal(seeded(123456789n), 0.13373499206310924));
test('calendrier des envois identique à l’appli', () => {
  assert.deepEqual([0, 1, 2, 3, 4, 5].map((k) => g.slotTime(k)),
    [1700000300000, 1700000490000, 1700000839000, 1700001157000, 1700001344000, 1700001604000]);
  assert.equal(g.slotIndex(1700000839000), 2);
  assert.equal(g.slotIndex(1700000838999), 1);
  assert.equal(g.slotIndex(start), -1);
});
test('zone qui rétrécit identique à l’appli', () => {
  assert.equal(g.shrinkTime(3), 1700003750000);
  const z = g.zoneForStage(5);
  assert.equal(z.radius, 500);
  assert.ok(Math.abs(z.lat - 48.854519302514646) < 1e-12);
  assert.ok(Math.abs(z.lon - 2.356142025576388) < 1e-12);
  assert.equal(g.zoneForStage(2).radius, 1400);
});
test('drapeaux : 600 → 400 → 200 → exact', () => {
  assert.deepEqual([0, 1, 2, 3, 4].map((l) => flagCircle(600, l)), [600, 400, 200, 0, 0]);
  assert.equal(flagLevelAfter(0, true), 0);
  assert.equal(flagLevelAfter(3, false), 3);
});
test('JSON de partie aller-retour', () => {
  const back = Game.fromJson(JSON.parse(JSON.stringify(g.toJson())));
  assert.equal(back.slotTime(4), g.slotTime(4));
  assert.deepEqual(back.zone, g.zone);
});
test('même canal que l’appli', async () =>
  assert.equal(await topic(' loup-7342 '), 'traque_731afc8398d176be1fe9485abac11f4a'));
test('lit un message chiffré par l’appli', async () =>
  assert.equal(await decrypt('loup-7342', 'R/yOkw2Cz4cAEtghSk8FaOjJK6tp9UjJV+VQxMb/hJrc8XRkFcCaDyL4oFGkHzgKK+BV3+pBz8PRZVI='),
    '{"type":"pos","from":"android"}'));
test('chiffrer puis déchiffrer', async () =>
  assert.equal(await decrypt('A', await encrypt('a', 'é🦊')), 'é🦊'));

test('clés Firebase identiques à l’appli et au serveur', () => {
  assert.equal(keyPrefix(1_700_000_000_000), '-NjEtLV-');
  assert.equal(keyPrefix(1_797_584_685_315), '-P97ONZ2'); // vraie clé : -P97ONZ2upcOYPJdyB7a
  assert.equal(startKey('12h', 1_700_000_000_000 + 12 * 3600_000), '-NjEtLV-');
  assert.equal(startKey(null, 1_700_000_000_000 + 12 * 3600_000), '-NjEtLV-');
  assert.equal(startKey('-P97ONZ2upcOYPJdyB7a', 0), '-P97ONZ2upcOYPJdyB7a');
});
