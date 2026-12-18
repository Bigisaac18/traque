// Moteur de partie : transposition de GameService.kt (sans arrière-plan : la page doit rester ouverte).
import {
  Game, ROLE_NONE, ROLE_LOBBY, ROLE_TARGET, ROLE_HUNTER, SHRINK_STAGES, SCRAMBLE_M, FLAG_REACH,
  terms, positionFromJson, positionToJson, playerToJson, distanceM, offsetM, randomInCircle, zoneContains,
  flagLevelAfter, hhmm, durationText, km,
} from './core.js';
import { lastPos, isCaught, newTarget } from './store.js';

const PREFIX_MS = 60_000;
export const ALERT = { POSITION: 'position', INFO: 'info', URGENT: 'urgent' };

/** Prochain n° d'envoi à traiter : après une absence, on passe directement au plus récent. */
export function catchUpSlot(g, lastSlot, now) {
  const due = g.slotIndex(now);
  return Math.max(lastSlot + 1, due);
}

/**
 * env : { now(), myFix() → {lat, lon, accuracy, time} | null, freshFix() → Promise<fix|null>,
 *         battery() → nombre, alert(kind, title, text), relay: { publish(code, o), poll(code, since) } }
 */
export class Engine {
  constructor(store, env) {
    this.s = store;
    this.env = env;
    this.lastPoll = 0; this.lastHello = 0; this.helloDue = true; this.lastHelloSig = '';
    this.lastDraftPub = 0; this.polledOnce = false; this.retryAt = 0;
    this.myLastPub = 0; this.myLastPubFix = null; this.freshPos = [];
    this.busy = false;
  }

  now() { return this.env.now(); }

  /** Spectateur : la page ne publie rien (ntfy.sh refuse les envois venant d'une page web). */
  get spectator() { return !!this.env.spectator; }

  async send(o, tries = 3) {
    if (this.spectator) return false;
    const s = this.s;
    o.from ??= s.deviceId; o.name ??= s.name; o.emo ??= s.emoji;
    for (let i = 0; i < tries; i++) {
      try { await this.env.relay.publish(s.code, o); return true; } catch {
        if (i < tries - 1) await new Promise((r) => setTimeout(r, this.env.retryDelay ?? 4000));
      }
    }
    return false;
  }

  // ---------------- boucle ----------------

  async tick() {
    if (this.busy) return;
    this.busy = true;
    try { await this._tick(); } finally { this.busy = false; }
  }

  async _tick() {
    const s = this.s;
    const role = s.role;
    if (role === ROLE_NONE || s.ended) return;
    let now = this.now();
    const g = s.game;

    if (g && s.isHost && !this.spectator) {
      if (!g.started && now - this.lastDraftPub > 4 * 60_000) s.gamePublished = false;
      if (!s.gamePublished && (await this.send({ ...g.toJson(), pub: now }))) {
        s.gamePublished = true;
        this.lastDraftPub = now;
      }
    }
    const sig = this.helloSig();
    if (sig !== this.lastHelloSig) this.helloDue = true;
    const helloEvery = role === ROLE_LOBBY ? 60_000 : 5 * 60_000;
    if (!this.spectator && (this.helloDue || now - this.lastHello > helloEvery)) await this.sayHello();

    const k = g?.started ? g.slotIndex(now) : -1;
    const burst = g && k >= 0 && now - g.slotTime(k) < 90_000;
    const pollMs = role === ROLE_LOBBY ? 5_000 : burst && role === ROLE_HUNTER ? 4_000 : role === ROLE_TARGET ? 30_000 : 15_000;
    if (now - this.lastPoll >= pollMs) {
      this.lastPoll = now;
      await this.poll();
    }
    if (s.ended) return this.finish(s.ended);

    if (s.role === ROLE_LOBBY) {
      const g2 = s.game;
      if (g2?.started) {
        const me = g2.roster.find((p) => p.id === s.deviceId);
        const myRole = me?.role ?? s.wantRole;
        s.enter(myRole, g2, now);
        this.helloDue = true;
        const t = terms(g2);
        this.env.alert(ALERT.INFO, 'La partie commence !',
          myRole === ROLE_TARGET ? `Vous êtes ${t.zombie ? 'un survivant' : 'une cible'}. Sauvez-vous !`
            : t.zombie ? 'Vous êtes un zombie. À la chasse !' : 'Vous êtes chasseur. Bonne chasse !');
      }
      return;
    }
    if (!g) return;
    now = this.now();
    this.zoneTick(g, now);
    if (now >= g.endsAt) {
      const end = { game: g.id, reason: 'time', by: '', at: g.endsAt };
      if (s.isHost) await this.send({ type: 'end', ...end });
      s.ended = end;
      return this.finish(end);
    }
    if (s.role === ROLE_TARGET) await this.targetTick(g, now);
    else {
      if (!this.spectator) await this.maybePublishMe(g);
      this.checkLost(g);
    }
  }

  helloRole() { return this.s.role === ROLE_LOBBY ? this.s.wantRole : this.s.role; }
  helloSig() { const s = this.s; return [this.helloRole(), s.name, s.emoji, s.game?.id ?? '', s.role === ROLE_LOBBY].join('|'); }

  async sayHello() {
    const s = this.s;
    const now = this.now();
    const sig = this.helloSig();
    const ok = await this.send({ type: 'hello', role: this.helloRole(), game: s.game?.id ?? '', t: now, lobby: s.role === ROLE_LOBBY }, 1);
    this.lastHello = ok ? now : now - 4 * 60_000;
    this.helloDue = false;
    this.lastHelloSig = sig;
  }

  finish(end) {
    if (this.finished === end.at) return;
    this.finished = end.at;
    const t = terms(this.s.game);
    const text = end.reason === 'quit' ? null
      : end.reason === 'caught' && this.s.role === ROLE_TARGET ? `Vous avez été attrapé·e par ${end.by} !`
        : end.reason === 'caught' && t.zombie ? 'Tous les survivants ont été mordus : victoire des zombies !'
          : end.reason === 'caught' ? 'Toutes les cibles ont été attrapées !'
            : end.reason === 'time' && t.zombie ? 'Temps écoulé : les survivants ont gagné !'
              : end.reason === 'time' ? 'Temps écoulé : fin de la partie !'
                : `${end.by} a arrêté la partie.`;
    if (text) this.env.alert(ALERT.URGENT, 'Partie terminée', text);
  }

  // ---------------- réception ----------------

  async poll() {
    const s = this.s;
    const catchUp = s.lastMsgId == null && !this.polledOnce;
    let msgs;
    try {
      msgs = await this.env.relay.poll(s.code, s.lastMsgId ?? '12h');
    } catch {
      s.error = 'Réseau indisponible';
      return;
    }
    this.polledOnce = true;
    if (s.error === 'Réseau indisponible') s.error = null;
    this.freshPos = [];
    for (const [, o] of msgs) {
      try { this.process(o, catchUp); } catch (e) { console.warn(e); }
    }
    if (msgs.length) s.lastMsgId = msgs[msgs.length - 1][0];
    this.notifyFreshPositions();
  }

  notifyFreshPositions() {
    const s = this.s;
    if (!this.freshPos.length || s.role !== ROLE_HUNTER) return;
    const ts = s.targets;
    const seen = new Set();
    const list = this.freshPos.filter(([id]) => !seen.has(id) && seen.add(id));
    this.freshPos = [];
    const tm = terms(s.game);
    const title = list.length === 1
      ? `📍 Nouvelle position de ${ts[list[0][0]]?.name ?? '?'}` + (list[0][1].scrambled ? ' (brouillée)' : '')
      : `📍 ${list.length} nouvelles positions`;
    const text = list.map(([id, p]) => `${ts[id]?.emoji ?? tm.targetIcon} ${ts[id]?.name ?? '?'} ±${Math.trunc(p.accuracy)} m` + (p.scrambled ? ' 🌫' : '')).join(' · ');
    this.env.alert(ALERT.POSITION, title, text);
  }

  process(o, catchUp) {
    const s = this.s;
    const role = s.role;
    const me = s.deviceId;
    const from = o.from ?? '';
    const name = o.name ?? '?';
    const emo = o.emo ?? '';
    const type = o.type;
    const mine = from === me;
    const now = this.now();

    if (type === 'hello') {
      if (!from) return;
      const p = { id: from, name, emoji: emo || '🙂', role: o.role ?? ROLE_HUNTER, t: o.t ?? now, game: o.game ?? '' };
      s.players = { ...s.players, [from]: p };
      const g = s.game;
      if (p.role === ROLE_TARGET && !o.lobby && g?.started && p.game === g.id) s.updateTarget(from, name, emo, (t) => t);
      return;
    }
    if (type === 'bye') {
      const ps = { ...s.players }; delete ps[from]; s.players = ps;
      return;
    }
    if (type === 'game') {
      if (role !== ROLE_LOBBY || s.isHost) return;
      const gm = Game.fromJson(o);
      if (gm.started && now > gm.endsAt) return;
      if (!gm.started && now - (o.pub ?? gm.created) > 10 * 60_000) return;
      const cur = s.game;
      if (!cur || gm.id === cur.id || gm.created > cur.created) {
        if (cur && gm.id !== cur.id) s.clearGameData();
        s.game = gm;
      }
      return;
    }
    const g = s.game;
    if (!g || o.game !== g.id) return;
    const tm = terms(g);

    switch (type) {
      case 'end': {
        const end = { game: o.game, reason: o.reason ?? 'stopped', by: o.by ?? '?', at: o.at ?? 0 };
        if (role === ROLE_LOBBY || (!s.isHost && end.at < s.joinedAt)) {
          s.clearGameData();
          if (role === ROLE_LOBBY && !catchUp && !g.started) this.env.alert(ALERT.INFO, 'Partie annulée', `${end.by} a annulé la partie.`);
        } else s.ended = end;
        break;
      }
      case 'pos': {
        const p = positionFromJson(o);
        let isNew = false, outAlert = false;
        s.updateTarget(from, name, emo, (t) => {
          const last = lastPos(t);
          if (last && p.sent <= last.sent) return t;
          isNew = true;
          outAlert = p.outOfZone && !t.outAlerted;
          return { ...s.addPosition(t, p), lostAlerted: false, outAlerted: p.outOfZone };
        });
        if (isNew && role === ROLE_HUNTER && !catchUp) {
          if (outAlert) this.env.alert(ALERT.URGENT, `⚠ ${name} est sorti·e de la zone !`, `Position de ${hhmm(p.fixTime)} en dehors de la zone de jeu.`);
          this.freshPos.push([from, p]);
        }
        if (isNew && role === ROLE_HUNTER) s.lastOk = now;
        break;
      }
      case 'skip':
        s.updateTarget(from, name, emo, (t) => ({ ...t, skippedAt: o.t ?? now, lostAlerted: false }));
        if (role === ROLE_HUNTER && !catchUp) this.env.alert(ALERT.INFO, `🙈 ${name} a utilisé un pouvoir`, 'Pas de position pour cet envoi : rendez-vous au suivant.');
        break;
      case 'flag':
      case 'flagmiss': {
        const hit = type === 'flag';
        const c = o.circle ?? 0;
        if (hit) s.updateTarget(from, name, emo, (t) => ({ ...t, flags: o.n ?? t.flags + 1 }));
        if (role === ROLE_HUNTER && !catchUp) this.env.alert(ALERT.INFO,
          hit ? `🚩 ${name} a atteint son drapeau` : `🚩 ${name} a raté son drapeau !`,
          c > 0 ? `Sa position est maintenant floue à ±${c} m.` : 'Sa position est maintenant exacte !');
        break;
      }
      case 'hpos': {
        const m = { id: from, name, emoji: emo || '🔎', lat: o.lat, lon: o.lon, accuracy: o.acc ?? 0, t: o.t };
        if (!mine) s.mates = { ...s.mates, [from]: m };
        const pts = s.trails[from] ?? [];
        const l = pts[pts.length - 1];
        if (!l || l[0] !== m.lat || l[1] !== m.lon) s.trails = { ...s.trails, [from]: [...pts, [m.lat, m.lon]].slice(-300) };
        break;
      }
      case 'caught': {
        const tid = o.target;
        const quit = !!o.quit;
        const at = o.at ?? now;
        const by = o.by ?? name;
        s.updateTarget(tid, o.tname ?? '', o.temo ?? '', (t) => (isCaught(t) ? t : { ...t, caughtBy: quit ? '' : by, caughtAt: at }));
        let r = role;
        if (tid === me && role === ROLE_TARGET) {
          if (!g.zombie || quit) {
            s.ended = { game: g.id, reason: quit ? 'quit' : 'caught', by, at };
            return;
          }
          s.role = ROLE_HUNTER; r = ROLE_HUNTER;
          s.scramblePending = false; s.skipPending = false;
          this.helloDue = true;
          this.env.alert(ALERT.URGENT, `🧟 Vous avez été mordu·e par ${by}`, 'Vous êtes maintenant un zombie : à vous de chasser les survivants !');
        } else if (r === ROLE_HUNTER && !catchUp && !mine) {
          const tname = s.targets[tid]?.name ?? `Une ${tm.target}`;
          const n = Object.values(s.targets).filter((t) => !isCaught(t)).length;
          this.env.alert(ALERT.URGENT,
            quit ? `${tname} a abandonné` : tm.zombie ? `🧟 ${tname} a été mordu·e par ${by} !` : `✋ ${tname} attrapé·e par ${by} !`,
            n === 0 ? `Plus aucun·e ${tm.target} en jeu.` : `Encore ${n} ${n > 1 ? tm.targets : tm.target} en jeu.`);
        } else if (r === ROLE_TARGET && tm.zombie && !quit && !catchUp) {
          this.env.alert(ALERT.URGENT, `🧟 ${s.targets[tid]?.name ?? 'Un survivant'} a été mordu·e !`, 'Un zombie de plus… Restez sur vos gardes.');
        }
        const all = Object.values(s.targets);
        if (r === ROLE_HUNTER && all.length && all.every(isCaught)) s.ended = { game: g.id, reason: 'caught', by, at };
        break;
      }
    }
  }

  // ---------------- cible ----------------

  async currentFix() {
    const f = this.env.myFix();
    if (f && this.now() - f.time < 30_000) return f;
    return (await this.env.freshFix()) ?? f;
  }

  async targetTick(g, now0) {
    const s = this.s;
    if (g.flagMin > 0) await this.flagTick(g, now0);
    let now = now0;
    if (now < this.retryAt) return;
    const k = catchUpSlot(g, s.lastSlot, now);
    const t = g.slotTime(k);
    if (now < t - PREFIX_MS) return;
    if (now < t) {
      if (this.preFixSlot !== k) { this.preFix = await this.currentFix(); this.preFixSlot = k; }
      now = this.now();
      if (t - now > 6_000) return; // le prochain passage de la boucle s'en chargera
      if (now < t) await new Promise((r) => setTimeout(r, t - now));
    }
    if (s.skipPending) {
      if (await this.send({ type: 'skip', game: g.id, t, slot: k })) {
        s.skipPending = false;
        s.lastSlot = k;
        s.updateTarget(s.deviceId, s.name, s.emoji, (x) => ({ ...x, skippedAt: t }));
      } else this.retryAt = this.now() + 30_000;
      return;
    }
    const fix = (this.preFixSlot === k ? this.preFix : null) ?? (await this.currentFix());
    await this.sendPosition(g, k, fix);
  }

  async sendPosition(g, k, loc) {
    const s = this.s;
    let now = this.now();
    if (!loc) {
      s.error = 'Pas de position GPS — nouvel essai dans 30 s';
      this.retryAt = now + 30_000;
      return;
    }
    await this.poll();
    if (s.role !== ROLE_TARGET || s.ended) return;
    now = this.now();
    const zone = g.zoneAt(now);
    const out = zone ? !zoneContains(zone, loc.lat, loc.lon) : false;
    const scramble = s.scramblePending;
    const flagFuzz = g.flagMin > 0 ? s.flagCircleNow(g) : 0;
    const fuzz = Math.max(g.fuzzM, flagFuzz, scramble ? SCRAMBLE_M : 0);
    let { lat, lon, accuracy: acc } = loc;
    if (fuzz > 0) {
      [lat, lon] = randomInCircle(lat, lon, fuzz);
      acc = Math.max(acc, fuzz);
    }
    const p = { lat, lon, accuracy: acc, fixTime: loc.time, battery: await this.env.battery(), sent: now, outOfZone: out, scrambled: scramble };
    if (await this.send({ ...positionToJson(p, g.id), slot: k })) {
      let alertOut = false;
      s.updateTarget(s.deviceId, s.name, s.emoji, (t) => {
        alertOut = out && !t.outAlerted;
        return { ...s.addPosition(t, p), outAlerted: out };
      });
      s.lastOk = now; s.lastSlot = k; s.error = null;
      if (scramble) s.scramblePending = false;
      const hf = g.hunterFuzzM;
      const seen = {};
      for (const [id, m] of Object.entries(s.mates)) {
        if (now - m.t >= 15 * 60_000 || (s.targets[id] && !isCaught(s.targets[id]))) continue;
        if (hf <= 0) seen[id] = m;
        else {
          const [la, lo] = randomInCircle(m.lat, m.lon, hf);
          seen[id] = { ...m, lat: la, lon: lo, accuracy: Math.max(m.accuracy, hf) };
        }
      }
      s.seenHunters = seen;
      s.seenAt = now;
      if (alertOut) this.env.alert(ALERT.URGENT, '⚠ Vous êtes hors zone !', `Les ${terms(g).hunters} sont prévenus. Revenez dans la zone de jeu.`);
    } else {
      s.error = 'Envoi impossible (réseau ?) — nouvel essai dans 30 s';
      this.retryAt = now + 30_000;
    }
  }

  // ---------------- drapeaux ----------------

  async flagTick(g, now) {
    const s = this.s;
    const k = g.flagIndex(now);
    if (k < 0) return;
    const me = this.env.myFix();
    if (k > s.flagIdx) {
      if (s.flagIdx >= 0 && !s.flagReached) {
        s.flagLevel = flagLevelAfter(s.flagLevel, false);
        const c = s.flagCircleNow(g);
        this.env.alert(ALERT.URGENT, '🚩 Drapeau manqué !',
          c > 0 ? `Pénalité : votre cercle perd un tiers, il passe à ±${c} m.` : 'Pénalité : votre position est maintenant envoyée exacte !');
        s.flagReached = true; // pénalité comptée une seule fois
        await this.send({ type: 'flagmiss', game: g.id, circle: c }, 1);
      }
      if (!me) return;
      s.flagIdx = k;
      s.flagReached = false;
      s.flag = this.placeFlag(g, me, now);
      s.flagSince = now;
      this.env.alert(ALERT.INFO, '🚩 Nouveau drapeau !', `Atteignez-le avant ${hhmm(g.flagTime(k + 1))}, sinon votre cercle se resserre.`);
      return;
    }
    const f = s.flag;
    if (!f || s.flagReached || !me) return;
    if (me.accuracy <= 60 && distanceM(me.lat, me.lon, f[0], f[1]) <= FLAG_REACH) {
      let n = 0;
      s.updateTarget(s.deviceId, s.name, s.emoji, (t) => { n = t.flags + 1; return { ...t, flags: n }; });
      s.flagLevel = flagLevelAfter(s.flagLevel, true);
      const c = s.flagCircleNow(g);
      s.flagReached = true;
      s.flag = null;
      this.env.alert(ALERT.INFO, '🚩 Drapeau atteint !', `Votre cercle passe à ±${c} m. Prochain drapeau à ${hhmm(g.flagTime(k + 1))}.`);
      await this.send({ type: 'flag', game: g.id, n, circle: c });
    }
  }

  placeFlag(g, me, now) {
    const zone = g.nextZone(now)?.[1] ?? g.zoneAt(now);
    for (let i = 0; i < 80; i++) {
      const p = offsetM(me.lat, me.lon, 300 + Math.random() * 500, Math.random() * 2 * Math.PI);
      if (!zone || distanceM(p[0], p[1], zone.lat, zone.lon) <= zone.radius - 40) return p;
    }
    return zone ? randomInCircle(zone.lat, zone.lon, zone.radius * 0.8) : offsetM(me.lat, me.lon, 500, Math.random() * 2 * Math.PI);
  }

  // ---------------- battle royale ----------------

  zoneTick(g, now) {
    const s = this.s;
    if (!g.shrinks) return;
    const st = g.zoneStage(now);
    const tm = terms(g);
    if (st > s.zoneStage) {
      s.zoneStage = st;
      s.zoneWarned = Math.max(s.zoneWarned, st);
      const z = g.zoneForStage(st);
      const f = this.env.myFix();
      const out = s.role === ROLE_TARGET && f && !zoneContains(z, f.lat, f.lon);
      this.env.alert(ALERT.URGENT, '⭕ La zone a rétréci' + (st === SHRINK_STAGES ? ' (zone finale)' : ''),
        out ? `Vous êtes dehors : rentrez vite, les ${tm.hunters} le verront !` : `Nouveau rayon : ${km(z.radius)}.`);
    }
    const nz = g.nextZone(now);
    if (nz && nz[0] - now <= 2 * 60_000 && s.zoneWarned < st + 1) {
      s.zoneWarned = st + 1;
      this.env.alert(ALERT.INFO, `⭕ La zone rétrécit à ${hhmm(nz[0])}`, `Nouveau rayon : ${km(nz[1].radius)} (en pointillés sur la carte).`);
    }
  }

  // ---------------- chasseur ----------------

  async maybePublishMe(g) {
    const s = this.s;
    const f = this.env.myFix();
    if (!f) return;
    const now = this.now();
    const since = now - this.myLastPub;
    const moved = this.myLastPubFix ? distanceM(this.myLastPubFix.lat, this.myLastPubFix.lon, f.lat, f.lon) : Infinity;
    const next = g.slotTime(g.slotIndex(now) + 1);
    const preSlot = next - now >= 0 && next - now <= 45_000 && now - this.myLastPub > 60_000;
    if (preSlot || (since >= 60_000 && moved >= 25) || since >= 5 * 60_000) {
      const o = { type: 'hpos', game: g.id, from: s.deviceId, name: s.name, emo: s.emoji, lat: f.lat, lon: f.lon, acc: f.accuracy, t: f.time };
      if (await this.send(o, 1)) { this.myLastPub = now; this.myLastPubFix = f; }
    }
  }

  checkLost(g) {
    const s = this.s;
    const now = this.now();
    const k = g.slotIndex(now - 10 * 60_000);
    if (k < 0) return;
    const due = g.slotTime(k);
    for (const t of Object.values(s.targets)) {
      if (isCaught(t) || t.lostAlerted) continue;
      const ref = Math.max(lastPos(t)?.sent ?? 0, t.skippedAt, g.firstPosAt);
      if (ref < due - 60_000) {
        s.updateTarget(t.id, t.name, t.emoji, (x) => ({ ...x, lostAlerted: true }));
        this.env.alert(ALERT.URGENT, `Pas de nouvelles de ${t.name}`, `Aucune position depuis ${durationText(now - ref)} (batterie vide, plus de réseau ?)`);
      }
    }
  }

  // ---------------- actions du joueur ----------------

  caughtMsg(g, t, by, quit = false) {
    return { type: 'caught', game: g.id, target: t.id, tname: t.name, temo: t.emoji, by, at: this.now(), quit };
  }

  /** L'organisateur lance la partie : les joueurs du salon y entrent avec le rôle choisi. */
  launch(draft, roster) {
    const s = this.s;
    const g = new Game({ ...draft, start: this.now(), roster });
    s.game = g;
    s.gamePublished = false;
    s.enter(s.wantRole, g, this.now());
    return g;
  }

  /** Mode zombie : la cible déclarée mordue devient zombie sur ce téléphone. */
  becomeZombie(by) {
    const s = this.s;
    s.updateTarget(s.deviceId, s.name, s.emoji, (t) => ({ ...t, caughtBy: by, caughtAt: this.now() }));
    s.scramblePending = false; s.skipPending = false;
    s.role = ROLE_HUNTER;
    this.helloDue = true;
  }
}

export { lastPos, isCaught, newTarget, playerToJson };
