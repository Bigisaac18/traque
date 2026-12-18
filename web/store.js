// État persistant (localStorage), mêmes champs que Store.kt.
import { Game, ROLE_NONE, ROLE_TARGET, ROLE_HUNTER, FLAG_R0, flagCircle } from './core.js';

const DEFAULTS = {
  role: ROLE_NONE, code: 'PARTIE', name: '', emoji: '🦊', mapStyle: 'auto', keepScreenOn: true,
  ruleInterval: 5, ruleIntervalMax: 5, ruleDuration: 0, ruleFuzz: 0, ruleZone: 0, ruleHead: 5, rulePowers: 1,
  ruleZombie: false, ruleShrink: 0, ruleHunterFuzz: 150, ruleFlag: 0, ruleFlagR0: FLAG_R0,
  wantRole: ROLE_HUNTER,
  // partie
  game: null, ended: null, joinedAt: 0, gamePublished: false, targets: {}, mates: {}, trails: {}, players: {},
  seenHunters: {}, seenAt: 0, lastOk: 0, lastSlot: -1, flag: null, flagSince: 0, flagIdx: -1, flagReached: false,
  flagLevel: 0, zoneStage: 0, zoneWarned: 0, scrambleLeft: 0, skipLeft: 0, scramblePending: false, skipPending: false,
  lastMsgId: null, error: null,
};
const GAME_KEYS = ['game', 'ended', 'gamePublished', 'targets', 'mates', 'trails', 'lastOk', 'seenHunters', 'seenAt',
  'scrambleLeft', 'skipLeft', 'scramblePending', 'skipPending', 'lastSlot', 'flag', 'flagSince', 'flagIdx',
  'flagReached', 'flagLevel', 'zoneStage', 'zoneWarned'];

export const newTarget = (id, name, emoji) => ({
  id, name, emoji, history: [], caughtBy: null, caughtAt: 0, skippedAt: 0, outAlerted: false, lostAlerted: false, flags: 0,
});
export const lastPos = (t) => t.history[t.history.length - 1] ?? null;
export const isCaught = (t) => t.caughtBy != null;
const MAX_HISTORY = 200;

export class Store {
  constructor(storage = globalThis.localStorage, key = 'traque') {
    this.storage = storage;
    this.key = key;
    let saved = {};
    try { saved = JSON.parse(storage?.getItem(key) ?? '{}') ?? {}; } catch { saved = {}; }
    this.d = { ...structuredClone(DEFAULTS), ...saved };
    if (!this.d.deviceId) this.d.deviceId = 'w' + crypto.randomUUID().replace(/-/g, '').slice(0, 11);
    this._game = undefined;
    this.listeners = new Set();
    for (const k of Object.keys(DEFAULTS)) {
      if (k === 'game') continue;
      Object.defineProperty(this, k, { get: () => this.d[k], set: (v) => this.set(k, v), enumerable: true });
    }
  }
  get deviceId() { return this.d.deviceId; }
  set(k, v) {
    this.d[k] = v;
    if (k === 'game') this._game = undefined;
    this.save();
  }
  save() {
    try { this.storage?.setItem(this.key, JSON.stringify(this.d)); } catch { /* stockage plein ou interdit */ }
    for (const f of this.listeners) f();
  }
  get game() {
    if (this._game === undefined) this._game = this.d.game ? Game.fromJson(this.d.game) : null;
    return this._game;
  }
  set game(g) { this.set('game', g ? g.toJson() : null); }
  get isHost() { return this.game?.hostId === this.deviceId; }
  flagCircleNow(g) { return flagCircle(g.flagR0, this.flagLevel); }

  updateTarget(id, name, emoji, f) {
    const all = { ...this.targets };
    const cur = all[id] ?? newTarget(id, name, emoji);
    all[id] = f({ ...cur, name: name || cur.name, emoji: emoji || cur.emoji });
    this.targets = all;
  }
  addPosition(t, p) { return { ...t, history: [...t.history, p].slice(-MAX_HISTORY) }; }

  clearGameData() {
    for (const k of GAME_KEYS) this.d[k] = structuredClone(DEFAULTS[k]);
    this._game = undefined;
    this.save();
  }
  /** Entre dans une partie lancée avec le rôle donné. */
  enter(newRole, g, now = Date.now()) {
    this.role = newRole;
    if (newRole === ROLE_TARGET) {
      this.scrambleLeft = g.powers;
      this.skipLeft = g.powers;
      this.lastSlot = now < g.start + 2 * 60_000 ? -1 : g.slotIndex(now);
    }
    this.zoneStage = g.zoneStage(now);
    this.zoneWarned = this.zoneStage;
    for (const p of g.roster) if (p.role === ROLE_TARGET) this.updateTarget(p.id, p.name, p.emoji, (t) => t);
    if (newRole === ROLE_TARGET) this.updateTarget(this.deviceId, this.name, this.emoji, (t) => t);
  }
  resetGame(newRole, now = Date.now()) {
    for (const k of GAME_KEYS) this.d[k] = structuredClone(DEFAULTS[k]);
    this.d.lastMsgId = null; this.d.error = null; this.d.players = {};
    this.d.role = newRole; this.d.joinedAt = now;
    this._game = undefined;
    this.save();
  }
}
