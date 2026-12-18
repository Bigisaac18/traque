// Logique pure de Traque, transposée de Model.kt.
// Tout ce qui doit donner le même résultat sur tous les téléphones (calendrier des
// envois, zone qui rétrécit) reproduit exactement les calculs Java/Kotlin.

export const ROLE_NONE = 'none', ROLE_LOBBY = 'lobby', ROLE_TARGET = 'target', ROLE_HUNTER = 'hunter';
export const MODE_CLASSIC = 'classic', MODE_ZOMBIE = 'zombie';
export const SHRINK_STAGES = 5, FLAG_R0 = 600, FLAG_STEPS = 3, FLAG_REACH = 40;
export const SCRAMBLE_M = 1000;
const MIN = 60_000;

/** String.hashCode() de Java. */
export function javaHashCode(s) {
  let h = 0;
  for (let i = 0; i < s.length; i++) h = (Math.imul(31, h) + s.charCodeAt(i)) | 0;
  return h;
}

const U64 = (x) => BigInt.asUintN(64, x);

/** Nombre dans [0, 1) identique sur tous les téléphones pour une même graine (splitmix64). */
export function seeded(seed) {
  let z = U64(BigInt(seed) - 0x61c8864680b583ebn);
  z = U64((z ^ (z >> 30n)) * U64(-0x40a7b892e31b1a47n));
  z = U64((z ^ (z >> 27n)) * U64(-0x6b2fb644ecceee15n));
  z = z ^ (z >> 31n);
  return Number(z >> 11n) / 2 ** 53;
}

/** java.util.Random (même suite de nombres que la JVM). */
export class JavaRandom {
  constructor(seed) {
    this.mask = (1n << 48n) - 1n;
    this.seed = (U64(BigInt(seed)) ^ 0x5deece66dn) & this.mask;
  }
  next(bits) {
    this.seed = (this.seed * 0x5deece66dn + 0xbn) & this.mask;
    return Number(BigInt.asIntN(32, this.seed >> BigInt(48 - bits)));
  }
  nextDouble() {
    return (this.next(26) * 2 ** 27 + this.next(27)) / 2 ** 53;
  }
}

const rad = (d) => (d * Math.PI) / 180;

export function distanceM(lat1, lon1, lat2, lon2) {
  const dLat = rad(lat2 - lat1), dLon = rad(lon2 - lon1);
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(rad(lat1)) * Math.cos(rad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * 6371008.8 * Math.asin(Math.min(1, Math.sqrt(a)));
}

/** Cap en degrés (0 = nord) de A vers B. */
export function bearingDeg(lat1, lon1, lat2, lon2) {
  const y = Math.sin(rad(lon2 - lon1)) * Math.cos(rad(lat2));
  const x = Math.cos(rad(lat1)) * Math.sin(rad(lat2)) - Math.sin(rad(lat1)) * Math.cos(rad(lat2)) * Math.cos(rad(lon2 - lon1));
  return ((Math.atan2(y, x) * 180) / Math.PI + 360) % 360;
}

export const pathLength = (pts) =>
  pts.slice(1).reduce((s, p, i) => s + distanceM(pts[i][0], pts[i][1], p[0], p[1]), 0);

/** Point à `dist` mètres de (lat, lon) dans la direction `bearing` (radians). */
export function offsetM(lat, lon, dist, bearing) {
  return [lat + (dist * Math.cos(bearing)) / 111_320, lon + (dist * Math.sin(bearing)) / (111_320 * Math.cos(rad(lat)))];
}

export function randomInCircle(lat, lon, r, rnd = Math.random) {
  return offsetM(lat, lon, Math.sqrt(rnd()) * r, rnd() * 2 * Math.PI);
}

export const flagCircle = (base, level) =>
  Math.trunc((base * (FLAG_STEPS - Math.min(FLAG_STEPS, Math.max(0, level)))) / FLAG_STEPS);
export const flagLevelAfter = (level, reached) => (reached ? Math.max(0, level - 1) : Math.min(FLAG_STEPS, level + 1));

export const zoneContains = (z, la, lo) => distanceM(la, lo, z.lat, z.lon) <= z.radius;

/** Règles d'une partie (mêmes champs JSON que Game.toJson côté Android). */
export class Game {
  constructor(f) {
    Object.assign(this, {
      id: '', start: 0, durationMin: 0, intervalMin: 5, fuzzM: 0, bonus: 0, zone: null,
      hostId: '', hostName: '', headStartMin: 0, powers: 0, created: 0, mode: MODE_CLASSIC,
      roster: [], intervalMax: 0, shrinkPct: 0, hunterFuzzM: 0, flagMin: 0, flagR0: FLAG_R0,
    }, f);
    if (!this.created) this.created = this.start;
    if (this.intervalMax < this.intervalMin) this.intervalMax = this.intervalMin;
    this._gaps = [];
  }
  get started() { return this.start > 0; }
  get zombie() { return this.mode === MODE_ZOMBIE; }
  get endsAt() { return this.durationMin > 0 ? this.start + this.durationMin * MIN : Infinity; }
  get firstPosAt() { return this.start + this.headStartMin * MIN; }
  get randomInterval() { return this.intervalMax > this.intervalMin; }

  gap(k) {
    const min = this.intervalMin * MIN, max = Math.max(this.intervalMax, this.intervalMin) * MIN;
    if (max === min) return min;
    if (this._gaps[k] === undefined) {
      const seed = BigInt(javaHashCode(this.id)) * 1_000_003n + BigInt(k);
      this._gaps[k] = min + Math.floor(Math.trunc(seeded(seed) * (max - min)) / 1000) * 1000;
    }
    return this._gaps[k];
  }
  slotTime(k) {
    let t = this.firstPosAt;
    for (let i = 1; i <= k; i++) t += this.gap(i);
    return t;
  }
  slotIndex(t) {
    if (t < this.firstPosAt) return -1;
    let k = 0, s = this.firstPosAt;
    for (;;) {
      const n = s + this.gap(k + 1);
      if (n > t) return k;
      s = n; k++;
    }
  }
  nextWindow(t) {
    const k = this.slotIndex(t);
    if (k < 0) return [this.firstPosAt, this.firstPosAt];
    const last = this.slotTime(k);
    return [last + this.intervalMin * MIN, last + Math.max(this.intervalMax, this.intervalMin) * MIN];
  }
  flagIndex(t) { return this.flagMin <= 0 || t < this.firstPosAt ? -1 : Math.floor((t - this.firstPosAt) / (this.flagMin * MIN)); }
  flagTime(k) { return this.firstPosAt + k * this.flagMin * MIN; }

  get shrinks() { return this.shrinkPct >= 1 && this.shrinkPct <= 99 && this.zone != null && this.durationMin > 0; }
  shrinkTime(s) { return this.firstPosAt + Math.floor((s * (this.endsAt - this.firstPosAt)) / (SHRINK_STAGES + 1)); }
  zoneStage(t) {
    if (!this.shrinks) return 0;
    let n = 0;
    for (let s = 1; s <= SHRINK_STAGES; s++) if (this.shrinkTime(s) <= t) n++;
    return n;
  }
  zoneForStage(st) {
    const z = this.zone;
    if (!z) return null;
    if (!this.shrinks || st <= 0) return z;
    const rEnd = (z.radius * this.shrinkPct) / 100;
    const r = new JavaRandom(BigInt(javaHashCode(this.id)) * 7_919n + 17n);
    const d = Math.sqrt(r.nextDouble()) * (z.radius - rEnd) * 0.9;
    const [clat, clon] = offsetM(z.lat, z.lon, d, r.nextDouble() * 2 * Math.PI);
    const f = st / SHRINK_STAGES;
    return { lat: z.lat + (clat - z.lat) * f, lon: z.lon + (clon - z.lon) * f, radius: Math.trunc(z.radius - (z.radius - rEnd) * f) };
  }
  zoneAt(t) { return this.zoneForStage(this.zoneStage(t)); }
  nextZone(t) {
    const st = this.zoneStage(t);
    if (!this.shrinks || st >= SHRINK_STAGES) return null;
    return [this.shrinkTime(st + 1), this.zoneForStage(st + 1)];
  }

  toJson() {
    const o = {
      type: 'game', game: this.id, start: this.start, dur: this.durationMin, int: this.intervalMin,
      fuzz: this.fuzzM, bonus: this.bonus, host: this.hostId, tname: this.hostName, head: this.headStartMin,
      pow: this.powers, created: this.created, mode: this.mode, roster: this.roster.map(playerToJson),
      imax: this.intervalMax, shrink: this.shrinkPct, hfuzz: this.hunterFuzzM, flag: this.flagMin, fr0: this.flagR0,
    };
    if (this.zone) Object.assign(o, { zlat: this.zone.lat, zlon: this.zone.lon, zr: this.zone.radius });
    return o;
  }
  static fromJson(o) {
    return new Game({
      id: o.game, start: o.start, durationMin: o.dur, intervalMin: o.int, fuzzM: o.fuzz, bonus: o.bonus ?? 0,
      zone: o.zr != null ? { lat: o.zlat, lon: o.zlon, radius: o.zr } : null,
      hostId: o.host ?? o.from ?? '', hostName: o.tname ?? 'La cible', headStartMin: o.head ?? 0, powers: o.pow ?? 0,
      created: o.created ?? o.start, mode: o.mode ?? MODE_CLASSIC, roster: (o.roster ?? []).map(playerFromJson),
      intervalMax: o.imax ?? o.int, shrinkPct: o.shrink ?? 0, hunterFuzzM: o.hfuzz ?? 0, flagMin: o.flag ?? 0,
      flagR0: o.fr0 ?? FLAG_R0,
    });
  }
}

export const playerToJson = (p) => ({ from: p.id, name: p.name, emo: p.emoji, role: p.role, t: p.t, game: p.game ?? '' });
export const playerFromJson = (o) => ({
  id: o.from, name: o.name ?? '?', emoji: o.emo ?? '🙂', role: o.role ?? ROLE_HUNTER, t: o.t ?? 0, game: o.game ?? '',
});

export const positionFromJson = (o) => ({
  lat: o.lat, lon: o.lon, accuracy: o.acc, fixTime: o.t, battery: o.bat ?? -1, sent: o.sent ?? o.t,
  outOfZone: !!o.out, scrambled: !!o.scr,
});
export const positionToJson = (p, gameId) => ({
  type: 'pos', game: gameId, lat: p.lat, lon: p.lon, acc: p.accuracy, t: p.fixTime, bat: p.battery,
  sent: p.sent, out: p.outOfZone, scr: p.scrambled,
});

/** Les mots du jeu selon le mode. */
export function terms(g) {
  const z = !!g?.zombie;
  const t = {
    zombie: z,
    target: z ? 'survivant' : 'cible', targets: z ? 'survivants' : 'cibles',
    hunter: z ? 'zombie' : 'chasseur', hunters: z ? 'zombies' : 'chasseurs',
    targetIcon: z ? '🧍' : '🎯', hunterIcon: z ? '🧟' : '🔎',
    caught: z ? 'mordu·e' : 'attrapé·e',
    caughtBtnHunter: z ? '🧟 Mordu !' : '✋ Attrapé !', caughtBtnTarget: z ? '🧟 Mordu·e' : '✋ Attrapé·e',
  };
  t.role = (r) => (r === ROLE_TARGET ? t.target : t.hunter);
  t.roleIcon = (r) => (r === ROLE_TARGET ? t.targetIcon : t.hunterIcon);
  return t;
}

// ---- textes ----
export const pad2 = (n) => String(n).padStart(2, '0');
export const hhmm = (t) => { const d = new Date(t); return `${pad2(d.getHours())}:${pad2(d.getMinutes())}`; };
export function durationText(ms) {
  const m = Math.max(0, Math.floor(ms / MIN));
  return m < 60 ? `${m} min` : `${Math.floor(m / 60)} h ${pad2(m % 60)}`;
}
export const ago = (t, now = Date.now()) => (now - t < MIN ? "à l'instant" : `il y a ${durationText(now - t)}`);
export const km = (m) => (m < 1000 ? `${Math.trunc(m)} m` : `${(m / 1000).toFixed(1).replace('.', ',')} km`);
export function mmss(ms) {
  const s = Math.max(0, Math.floor(ms / 1000));
  return s >= 3600 ? durationText(ms) : `${Math.floor(s / 60)}:${pad2(s % 60)}`;
}

const HUNTER_COLORS = ['#1565C0', '#2E7D32', '#6A1B9A', '#00838F', '#283593', '#6D4C41', '#AD1457', '#827717'];
const TARGET_COLORS = ['#C62828', '#E65100', '#AD1457', '#BF360C'];
const absHash = (id) => Math.abs(javaHashCode(id)) % 2 ** 31; // abs(MIN_VALUE) reste négatif en Java : cas ignoré
export const hunterColor = (id) => HUNTER_COLORS[absHash(id) % HUNTER_COLORS.length];
export const targetColor = (id) => TARGET_COLORS[absHash(id) % TARGET_COLORS.length];
export const EMOJIS = ['🦊', '🐺', '🐻', '🐯', '🦁', '🐸', '🐵', '🐼', '🐨', '🐙', '🦉', '🐗', '🐰', '🦄', '🐲', '👻'];
