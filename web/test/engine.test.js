import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Game, ROLE_TARGET, ROLE_HUNTER, MODE_ZOMBIE } from '../core.js';
import { Store, lastPos } from '../store.js';
import { Engine, catchUpSlot } from '../engine.js';

const mem = () => { const m = new Map(); return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, v) }; };
const start = 1_700_000_000_000;
function setup({ role = ROLE_HUNTER, mode } = {}) {
  const s = new Store(mem());
  s.name = 'Web'; s.code = 'TEST';
  const g = new Game({ id: 'g1', start, durationMin: 60, intervalMin: 5, hostId: 'h', hostName: 'H', mode,
    roster: [{ id: 'a', name: 'Ana', emoji: '🐯', role: ROLE_TARGET, t: start, game: 'g1' },
             { id: 'b', name: 'Bob', emoji: '🐸', role: ROLE_TARGET, t: start, game: 'g1' }] });
  s.game = g;
  s.enter(role, g, start);
  const sent = [], alerts = [];
  let now = start + 6 * 60_000;
  const e = new Engine(s, {
    now: () => now, myFix: () => null, freshFix: async () => null, battery: async () => -1,
    alert: (k, t) => alerts.push(t), retryDelay: 0,
    relay: { publish: async (c, o) => sent.push(o), poll: async () => [] },
  });
  return { s, g, e, sent, alerts, setNow: (t) => { now = t; } };
}
const pos = (from, sent) => ({ type: 'pos', game: 'g1', from, name: from, lat: 48, lon: 2, acc: 10, t: sent, sent, bat: 50 });

test('une position reçue s’ajoute à l’historique, une fois', () => {
  const { s, e } = setup();
  e.process(pos('a', start + 5 * 60_000), false);
  e.process(pos('a', start + 5 * 60_000), false);
  assert.equal(s.targets.a.history.length, 1);
  assert.equal(lastPos(s.targets.a).battery, 50);
  assert.equal(e.freshPos.length, 1);
});

test('rattrapage : après une absence, la cible envoie seulement le plus récent', () => {
  const g = new Game({ id: 'g1', start, intervalMin: 5 });
  assert.equal(catchUpSlot(g, 0, start + 31 * 60_000), 6);
  assert.equal(catchUpSlot(g, 5, start + 26 * 60_000), 6);
});

test('mode zombie : la cible mordue devient zombie', () => {
  const { s, e, alerts } = setup({ role: ROLE_TARGET, mode: MODE_ZOMBIE });
  e.process({ type: 'caught', game: 'g1', target: s.deviceId, by: 'Zed', from: 'z', at: start + 7e5 }, false);
  assert.equal(s.role, ROLE_HUNTER);
  assert.equal(s.ended, null);
  assert.match(alerts[0], /mordu/);
});

test('toutes les cibles attrapées : fin pour le chasseur', () => {
  const { s, e } = setup();
  e.process({ type: 'caught', game: 'g1', target: 'a', by: 'X', from: 'x' }, false);
  assert.equal(s.ended, null);
  e.process({ type: 'caught', game: 'g1', target: 'b', by: 'X', from: 'x' }, false);
  assert.equal(s.ended.reason, 'caught');
});

test('la cible envoie sa position à l’heure commune', async () => {
  const { s, e, sent, setNow } = setup({ role: ROLE_TARGET });
  e.env.myFix = () => ({ lat: 48.1, lon: 2.1, accuracy: 8, time: start + 5 * 60_000 });
  setNow(start + 5 * 60_000 + 1000);
  await e.tick();
  const p = sent.find((o) => o.type === 'pos');
  assert.ok(p, 'position envoyée');
  assert.equal(p.slot, 1); // pas d'avance : envoi n° 0 au départ, n° 1 à 5 min
  assert.equal(s.lastSlot, 1);
});

test('spectateur : suit la partie sans jamais rien publier', async () => {
  const { s, e, sent, setNow } = setup();
  e.env.spectator = true;
  e.env.myFix = () => ({ lat: 48.1, lon: 2.1, accuracy: 8, time: start });
  e.env.relay.poll = async () => [['m1', pos('a', start + 5 * 60_000)]];
  setNow(start + 6 * 60_000);
  await e.tick();
  assert.equal(sent.length, 0);
  assert.equal(s.targets.a.history.length, 1);
  assert.equal(await e.send({ type: 'hello' }), false);
});

test('l’état survit au rechargement de la page', () => {
  const store = mem();
  const a = new Store(store);
  a.name = 'Léa';
  a.updateTarget('x', 'X', '🦊', (t) => ({ ...t, flags: 2 }));
  const b = new Store(store);
  assert.equal(b.name, 'Léa');
  assert.equal(b.targets.x.flags, 2);
  assert.equal(b.deviceId, a.deviceId);
});
