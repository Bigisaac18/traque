// Écrans de la version web (transposés de MainActivity.kt).
import {
  Game, ROLE_NONE, ROLE_LOBBY, ROLE_TARGET, ROLE_HUNTER, MODE_CLASSIC, MODE_ZOMBIE, FLAG_STEPS, SCRAMBLE_M,
  terms, distanceM, bearingDeg, pathLength, hhmm, durationText, ago, km, mmss, hunterColor, targetColor, EMOJIS,
  zoneContains,
} from './core.js';
import * as relay from './relay.js';
import { Store, lastPos, isCaught, newTarget } from './store.js';
import { Engine, ALERT } from './engine.js';

const L = window.L;
const $ = (id) => document.getElementById(id);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
const cap = (s) => s.charAt(0).toUpperCase() + s.slice(1);
const css = (v) => getComputedStyle(document.documentElement).getPropertyValue(v).trim();
const dark = () => matchMedia('(prefers-color-scheme: dark)').matches;
const span = (text, color, bold = true) => `<span style="color:${color}${bold ? ';font-weight:700' : ''}">${esc(text)}</span>`;
/** Couleur lisible sur la carte d'infos (plus claire en thème sombre). */
function light(c) {
  if (!dark()) return c;
  const n = parseInt(c.slice(1), 16);
  const f = (x) => Math.round((x + 255) / 2);
  return `rgb(${f(n >> 16)},${f((n >> 8) & 255)},${f(n & 255)})`;
}
const WEB_URL = 'https://bigisaac18.github.io/traque/';
const isIOS = /iPad|iPhone|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
const standalone = matchMedia('(display-mode: standalone)').matches || navigator.standalone;

/**
 * ntfy.sh refuse les envois venant d'une page web (règle anti-abus du 16/12/2026) :
 * la version web suit donc les parties en spectateur, sans rien publier.
 * (Avec un serveur ntfy à soi, il suffirait de passer ceci à false.)
 */
const SPECTATOR = true;

const store = new Store();
let myFix = null; // { lat, lon, accuracy, time }

// ---------------- notifications ----------------

function toast(text, kind = '', title = '') {
  const el = document.createElement('div');
  el.className = 'toast ' + kind;
  el.innerHTML = (title ? `<b>${esc(title)}</b>` : '') + esc(text);
  $('toasts').appendChild(el);
  setTimeout(() => el.remove(), title ? 6500 : 3000);
}

function alertUser(kind, title, text) {
  toast(text, kind, title);
  const pattern = kind === ALERT.POSITION ? [120, 90, 120] : kind === ALERT.URGENT ? [450, 200, 450, 200, 450] : [250];
  try { navigator.vibrate?.(pattern); } catch { /* */ }
  if (document.hidden && 'Notification' in window && Notification.permission === 'granted') {
    try { new Notification(title, { body: text, icon: 'web/logo.svg', tag: kind }); } catch { /* iPhone : non pris en charge */ }
  }
}

// ---------------- position ----------------

let watchId = null;
function startLocation() {
  if (watchId != null || !navigator.geolocation) return;
  watchId = navigator.geolocation.watchPosition(
    (p) => { myFix = { lat: p.coords.latitude, lon: p.coords.longitude, accuracy: p.coords.accuracy, time: p.timestamp }; onFix(); },
    (e) => { if (e.code === 1) locDenied = true; },
    { enableHighAccuracy: true, maximumAge: 10_000, timeout: 60_000 },
  );
}
let locDenied = false;
function freshFix() {
  return new Promise((res) => {
    if (!navigator.geolocation) return res(null);
    navigator.geolocation.getCurrentPosition(
      (p) => { myFix = { lat: p.coords.latitude, lon: p.coords.longitude, accuracy: p.coords.accuracy, time: p.timestamp }; res(myFix); },
      () => res(null), { enableHighAccuracy: true, maximumAge: 15_000, timeout: 25_000 });
  });
}
async function battery() {
  try { const b = await navigator.getBattery?.(); return b ? Math.round(b.level * 100) : -1; } catch { return -1; }
}

const engine = new Engine(store, {
  now: () => Date.now(), myFix: () => myFix, freshFix, battery, alert: alertUser, relay, spectator: SPECTATOR,
});

// ---------------- boîtes de dialogue ----------------

function sheet(title, body, buttons = [['OK', null]]) {
  const bg = document.createElement('div');
  bg.className = 'sheet-bg';
  const sh = document.createElement('div');
  sh.className = 'sheet';
  if (title) sh.insertAdjacentHTML('beforeend', `<h3>${esc(title)}</h3>`);
  if (typeof body === 'string') sh.insertAdjacentHTML('beforeend', `<div class="msg">${esc(body)}</div>`);
  else if (body) sh.appendChild(body);
  const close = () => bg.remove();
  if (buttons.length) {
    const row = document.createElement('div');
    row.className = 'btns';
    buttons.forEach(([label, fn, cls]) => {
      const b = document.createElement('button');
      b.className = 'btn ' + (cls ?? (buttons.length > 1 && fn ? 'red' : 'grey'));
      b.textContent = label;
      b.onclick = () => { close(); fn?.(); };
      row.appendChild(b);
    });
    sh.appendChild(row);
  }
  bg.appendChild(sh);
  bg.onclick = (e) => { if (e.target === bg) close(); };
  document.body.appendChild(bg);
  return close;
}
const confirmBox = (title, msg, ok, fn) => sheet(title, msg, [['Annuler', null, 'grey'], [ok, fn, 'red']]);
function choose(title, items, fn) {
  const box = document.createElement('div');
  let close;
  items.forEach((label, i) => {
    const b = document.createElement('button');
    b.className = 'item';
    b.textContent = label;
    b.onclick = () => { close(); fn(i); };
    box.appendChild(b);
  });
  close = sheet(title, box, [['Annuler', null, 'grey']]);
}

// ---------------- accueil ----------------

function initHome() {
  const fromLink = decodeURIComponent(location.hash.slice(1));
  if (fromLink && relay.normalize(fromLink).length >= 3) {
    store.code = relay.normalize(fromLink).slice(0, 30);
    history.replaceState(null, '', location.pathname);
    setTimeout(() => toast(`Code de partie reçu : ${store.code}. Entrez votre pseudo puis « Rejoindre ».`), 400);
  }
  $('name').value = store.name;
  $('code').value = store.code;
  $('avatar').textContent = store.emoji;
  $('iosTip').classList.toggle('hidden', !(isIOS && !standalone));
  $('avatar').onclick = () => {
    const box = document.createElement('div');
    box.className = 'emojis';
    let close;
    EMOJIS.forEach((e) => {
      const b = document.createElement('button');
      b.textContent = e;
      b.onclick = () => { store.emoji = e; $('avatar').textContent = e; close(); };
      box.appendChild(b);
    });
    close = sheet('Choisissez votre avatar', box, []);
  };
  $('share').onclick = () => { if (saveCode()) showInvite(); };
  $('create').onclick = () => saveIdentity() && askLocation(false).then(() => openLobby(true));
  $('join').onclick = () => saveIdentity() && askLocation(false).then(() => openLobby(false));
  $('help').onclick = () => sheet('Comment jouer ?',
    "1. Tout le monde entre le même code de partie.\n\n" +
    "2. Une personne appuie sur « Créer une partie » et choisit les règles (mode classique ou zombie, intervalle, zone…).\n\n" +
    "3. Les autres appuient sur « Rejoindre une partie ». Dans le salon, chacun choisit son rôle : cible ou chasseur.\n\n" +
    "4. L'organisateur lance la partie : elle démarre pour tout le monde en même temps. On peut aussi rejoindre une partie déjà commencée.\n\n" +
    "👀 Sur cette page web, vous suivez la partie en spectateur : entrez le même code que les autres et appuyez sur « Suivre la partie ». " +
    "Vous voyez les positions des cibles et des chasseurs dès qu'elles sont envoyées, mais les autres ne vous voient pas. " +
    "Gardez la page ouverte : téléphone verrouillé, elle ne reçoit plus rien.");
}

function saveCode() {
  const c = relay.normalize($('code').value);
  if (c.length < 3) { toast('Code trop court (3 caractères min.)'); return false; }
  store.code = c;
  $('code').value = c;
  return true;
}
function saveIdentity() {
  if (!saveCode()) return false;
  const n = $('name').value.trim().slice(0, 20);
  if (!n) { toast('Choisissez un pseudo'); return false; }
  store.name = n;
  return true;
}

/** Demande la position (et les notifications) au bon moment : après un appui. */
async function askLocation(required) {
  if ('Notification' in window && Notification.permission === 'default') {
    try { Notification.requestPermission(); } catch { /* */ }
  }
  const f = await freshFix();
  if (f) startLocation();
  else if (required) sheet('Position nécessaire',
    "Pour être cible, la page doit connaître votre position. Autorisez la localisation pour ce site dans les réglages du navigateur (sur iPhone : Réglages › Safari › Position).");
  return f;
}

function showInvite() {
  const code = store.code;
  const url = WEB_URL + '#' + encodeURIComponent(code);
  const box = document.createElement('div');
  box.className = 'center';
  const qr = window.qrcode(0, 'M');
  qr.addData(url);
  qr.make();
  box.innerHTML = `<div class="qr">${qr.createSvgTag({ cellSize: 6, margin: 2, scalable: true })}</div>
    <div style="font:700 28px ui-monospace,monospace;margin-top:12px">${esc(code)}</div>
    <div class="small">À scanner avec l'appareil photo (iPhone) ou le bouton 📷 de l'appli Android</div>`;
  const txt = `Rejoins ma partie de Traque 🎯\nCode de la partie : ${code}\n${url}`;
  sheet('Inviter des joueurs', box, [
    ['Fermer', null, 'grey'],
    [navigator.share ? 'Partager' : 'Copier le lien', async () => {
      try {
        if (navigator.share) await navigator.share({ text: txt });
        else { await navigator.clipboard.writeText(txt); toast('Lien copié'); }
      } catch { /* annulé */ }
    }, 'red'],
  ]);
}

// ---------------- salon ----------------

let zoneCenter = null;
let rulesMap = null, rulesZone = null;
let advOpen = false;

function openLobby(host) {
  store.resetGame(ROLE_LOBBY);
  store.wantRole = host && myFix ? ROLE_TARGET : ROLE_HUNTER;
  resetMap();
  zoneCenter = myFix ? [myFix.lat, myFix.lon] : null;
  engine.polledOnce = false;
  if (host) {
    store.game = buildDraft(crypto.randomUUID().slice(0, 8), Date.now());
    store.gamePublished = false;
  }
  render();
  engine.tick();
}

function buildDraft(id, created) {
  const r = store.ruleZone;
  return new Game({
    id, start: 0, durationMin: store.ruleDuration, intervalMin: store.ruleInterval, fuzzM: store.ruleFuzz, bonus: 0,
    zone: r > 0 && zoneCenter ? { lat: zoneCenter[0], lon: zoneCenter[1], radius: r } : null,
    hostId: store.deviceId, hostName: store.name, headStartMin: store.ruleHead, powers: store.rulePowers, created,
    mode: store.ruleZombie ? MODE_ZOMBIE : MODE_CLASSIC, intervalMax: Math.max(store.ruleIntervalMax, store.ruleInterval),
    shrinkPct: store.ruleShrink, hunterFuzzM: store.ruleHunterFuzz, flagMin: store.ruleFlag, flagR0: store.ruleFlagR0,
  });
}
function updateDraft() {
  const g = store.game;
  if (!g || store.role !== ROLE_LOBBY || !store.isHost || g.started) return;
  store.game = buildDraft(g.id, g.created);
  store.gamePublished = false;
  render();
}

const RULES = [
  { key: 'mode', label: () => 'Mode de jeu', opts: [['🎯 Classique', 0], ['🧟 Zombie', 1]],
    get: () => (store.ruleZombie ? 1 : 0), set: (v) => { store.ruleZombie = v === 1; },
    note: (tm) => tm.zombie ? "Les survivants mordus deviennent zombies. Les zombies gagnent s'ils mordent tout le monde, les survivants s'ils tiennent jusqu'à la fin."
      : 'Les chasseurs doivent attraper toutes les cibles avant la fin.' },
  { key: 'int', label: () => 'Position envoyée toutes les (🎲 = au hasard)',
    opts: [['2 min', 202], ['5 min', 505], ['10 min', 1010], ['🎲 2–6', 206], ['🎲 4–10', 410]],
    get: () => store.ruleInterval * 100 + Math.max(store.ruleIntervalMax, store.ruleInterval),
    set: (v) => { store.ruleInterval = Math.floor(v / 100); store.ruleIntervalMax = v % 100; } },
  { key: 'dur', label: () => 'Durée de la partie', opts: [['Illimitée', 0], ['30 min', 30], ['1 h', 60], ['2 h', 120], ['3 h', 180]],
    get: () => store.ruleDuration, set: (v) => { store.ruleDuration = v; } },
  { key: 'zone', label: () => 'Zone de jeu (rayon)', opts: [['Aucune', 0], ['500 m', 500], ['1 km', 1000], ['2 km', 2000], ['5 km', 5000]],
    get: () => store.ruleZone, set: (v) => { store.ruleZone = v; }, map: true },
  { key: 'head', adv: true, label: (tm) => `⏳ Avance des ${tm.targets} avant la 1re position`,
    opts: [['Aucune', 0], ['5 min', 5], ['10 min', 10], ['15 min', 15]], get: () => store.ruleHead, set: (v) => { store.ruleHead = v; } },
  { key: 'fuzz', adv: true, label: () => '🎯 Précision de la position envoyée', opts: [['Exacte', 0], ['±100 m', 100], ['±300 m', 300]],
    get: () => store.ruleFuzz, set: (v) => { store.ruleFuzz = v; } },
  { key: 'hfuzz', adv: true, label: (tm) => `👀 Position des ${tm.hunters} vue par les ${tm.targets}`, opts: [['Exacte', 0], ['±150 m', 150], ['±300 m', 300]],
    get: () => store.ruleHunterFuzz, set: (v) => { store.ruleHunterFuzz = v; } },
  { key: 'pow', adv: true, label: (tm) => `🌫 Pouvoirs de chaque ${tm.target} (brouiller / sauter un envoi)`,
    opts: [['Aucun', 0], ['1 de chaque', 1], ['2 de chaque', 2]], get: () => store.rulePowers, set: (v) => { store.rulePowers = v; } },
  { key: 'shrink', adv: true, label: () => '⭕ Zone qui rétrécit (battle royale) : rayon final',
    opts: [['Non', 0], ['50 %', 50], ['25 %', 25], ['10 %', 10]], get: () => store.ruleShrink, set: (v) => { store.ruleShrink = v; },
    note: () => 'Rétrécit en 5 fois pendant la partie (il faut une zone et une durée).' },
  { key: 'flag', adv: true, label: () => '🚩 Drapeaux : un nouveau toutes les', opts: [['Non', 0], ['10 min', 10], ['15 min', 15], ['30 min', 30]],
    get: () => store.ruleFlag, set: (v) => { store.ruleFlag = v; } },
  { key: 'fr0', adv: true, only: () => store.ruleFlag > 0, label: () => '🚩 Cercle de flou au départ',
    opts: [['300 m', 300], ['600 m', 600], ['1 km', 1000]], get: () => store.ruleFlagR0, set: (v) => { store.ruleFlagR0 = v; },
    note: (tm) => `Chaque ${tm.target} doit atteindre son drapeau avant l'arrivée du suivant. Raté : son cercle de flou perd un tiers (600 → 400 → 200 → exact). Atteint : il regagne un tiers.` },
];

function buildHostRules() {
  const box = $('hostRules');
  box.innerHTML = '<div class="headline" style="margin-top:18px">Règles de la partie</div>';
  const basic = document.createElement('div');
  const adv = document.createElement('div');
  for (const r of RULES) {
    const c = document.createElement('div');
    c.className = 'choice';
    c.dataset.key = r.key;
    c.innerHTML = `<div class="lbl"></div><div class="chips">${r.opts.map(([t, v]) => `<button data-v="${v}">${esc(t)}</button>`).join('')}</div>` +
      (r.note ? '<div class="small note" style="margin-top:4px"></div>' : '');
    c.querySelectorAll('button').forEach((b) => {
      b.onclick = () => { r.set(Number(b.dataset.v)); updateDraft(); if (r.map) drawRulesZone(true); };
    });
    (r.adv ? adv : basic).appendChild(c);
    if (r.map) {
      const m = document.createElement('div');
      m.id = 'zoneBox';
      m.innerHTML = '<div class="small" style="margin-top:6px">Touchez la carte pour placer le centre de la zone (par défaut : votre position).</div><div id="rulesmap" class="rulesmap"></div>';
      basic.appendChild(m);
    }
  }
  const tog = document.createElement('button');
  tog.className = 'adv-toggle';
  tog.id = 'advToggle';
  tog.onclick = () => { advOpen = !advOpen; render(); };
  adv.id = 'advPanel';
  box.append(basic, tog, adv);
}

function paintHostRules(tm) {
  for (const r of RULES) {
    const c = document.querySelector(`.choice[data-key="${r.key}"]`);
    if (!c) continue;
    c.querySelector('.lbl').textContent = r.label(tm);
    c.querySelectorAll('button').forEach((b) => b.classList.toggle('on', Number(b.dataset.v) === r.get()));
    const n = c.querySelector('.note');
    if (n) n.textContent = r.note(tm);
    if (r.only) c.classList.toggle('hidden', !r.only());
  }
  $('zoneBox').classList.toggle('hidden', store.ruleZone === 0);
  if (store.ruleZone > 0) ensureRulesMap();
  $('advPanel').classList.toggle('hidden', !advOpen);
  const on = [];
  if (store.ruleHead > 0) on.push(`avance ${store.ruleHead} min`);
  if (store.ruleFuzz > 0) on.push(`flou ±${store.ruleFuzz} m`);
  if (store.rulePowers > 0) on.push('pouvoirs');
  if (store.ruleShrink > 0) on.push('battle royale');
  if (store.ruleFlag > 0) on.push('drapeaux');
  $('advToggle').innerHTML = `⚙ Options avancées ${advOpen ? '▴' : '▾'}` + (!advOpen && on.length ? `<small>${esc(on.join(' · '))}</small>` : '');
}

function ensureRulesMap() {
  if (rulesMap) { rulesMap.invalidateSize(); return; }
  rulesMap = L.map('rulesmap', { zoomControl: false, attributionControl: true }).setView(zoneCenter ?? [46.6, 2.4], zoneCenter ? 14 : 5);
  applyTiles(rulesMap);
  rulesMap.on('click', (e) => { zoneCenter = [e.latlng.lat, e.latlng.lng]; updateDraft(); drawRulesZone(false); });
  drawRulesZone(true);
}
function drawRulesZone(fit) {
  if (!rulesMap) return;
  rulesZone?.remove();
  rulesZone = null;
  if (!zoneCenter && myFix) { zoneCenter = [myFix.lat, myFix.lon]; updateDraft(); }
  if (!zoneCenter || store.ruleZone === 0) return;
  rulesZone = L.circle(zoneCenter, { radius: store.ruleZone, color: css('--orange'), weight: 3, fillOpacity: 0.12 }).addTo(rulesMap);
  if (fit) rulesMap.fitBounds(rulesZone.getBounds(), { padding: [10, 10] });
  else rulesMap.panTo(zoneCenter);
}

function rulesText(g) {
  const tm = terms(g);
  let s = `Mode : ${g.zombie ? '🧟 zombie (les survivants mordus deviennent zombies)' : '🎯 classique'}\n`;
  s += `Organisée par : ${g.hostName}` + (g.started ? ` (début à ${hhmm(g.start)})` : '');
  s += g.randomInterval ? `\nPosition au hasard toutes les ${g.intervalMin} à ${g.intervalMax} min (en même temps pour tous)\n`
    : `\nPosition toutes les ${g.intervalMin} min (en même temps pour tous)\n`;
  s += `Avance des ${tm.targets} : ${g.headStartMin === 0 ? 'aucune' : `${g.headStartMin} min`}\n`;
  s += `Durée : ${g.durationMin === 0 ? 'illimitée' : durationText(g.durationMin * 60_000)}\n`;
  s += `Précision : ${g.fuzzM === 0 ? 'exacte' : `floue (±${g.fuzzM} m)`}\n`;
  s += `Pouvoirs de chaque ${tm.target} : ${g.powers === 0 ? 'aucun' : `${g.powers} brouillage(s) et ${g.powers} envoi(s) sauté(s)`}\n`;
  s += `Zone : ${g.zone ? `rayon ${km(g.zone.radius)}` : 'aucune'}` + (g.shrinks ? `, rétrécit jusqu'à ${g.shrinkPct} % (battle royale)` : '') + '\n';
  if (g.flagMin > 0) s += `🚩 Un drapeau toutes les ${g.flagMin} min. Cercle de ±${g.flagR0} m au départ, −${Math.trunc(g.flagR0 / FLAG_STEPS)} m par drapeau manqué, +${Math.trunc(g.flagR0 / FLAG_STEPS)} m par drapeau atteint\n`;
  s += `Les ${tm.targets} voient les ${tm.hunters} à chaque envoi de leur position` + (g.hunterFuzzM > 0 ? ` (à ±${g.hunterFuzzM} m près).` : '.');
  return s;
}

function lobbyPlayers(g) {
  const now = Date.now();
  return Object.values(store.players).filter((p) => p.game === g.id && p.id !== store.deviceId && now - p.t < 3 * 60_000);
}

function renderLobby() {
  const g = store.game;
  const tm = terms(g);
  const host = store.isHost;
  const me = store.deviceId;
  $('lobbyTitle').textContent = g?.zombie ? '🧟 Salon · mode zombie' : '🎯 Salon';
  let t = `Partie ${span(store.code, css('--red'))}<br>`;
  if (!g) t += SPECTATOR ? "⏳ En attente de la partie… L'organisateur doit la créer dans l'appli Android avec ce même code."
    : "⏳ En attente de l'organisateur… Il doit créer la partie avec ce même code.";
  else if (host) t += 'Vous organisez la partie. Choisissez les règles, attendez les joueurs, puis lancez-la.';
  else if (g.started) t += span('▶ La partie a commencé, vous la rejoignez…', css('--orange'));
  else if (SPECTATOR) t += `⏳ ${esc(g.hostName)} prépare la partie. Vous la suivrez ici en spectateur dès qu'elle sera lancée.`;
  else t += `⏳ ${esc(g.hostName)} prépare la partie. Choisissez votre rôle : la partie démarrera toute seule ici quand ${esc(g.hostName)} la lancera.`;
  $('lobbyText').innerHTML = t;

  const want = store.wantRole;
  for (const [id, r] of [['roleT', ROLE_TARGET], ['roleH', ROLE_HUNTER]]) {
    $(id).textContent = `${tm.roleIcon(r)} ${cap(tm.role(r))}`;
    $(id).classList.toggle('on', want === r);
  }
  $('webTargetWarn').classList.toggle('hidden', want !== ROLE_TARGET);
  $('webTargetWarn').innerHTML = `⚠ <b>${cap(tm.target)} sur la version web :</b> votre position ne part que si cette page reste ouverte, écran allumé. Si vous verrouillez le téléphone, les ${tm.hunters} ne vous voient plus.` +
    (isIOS ? '' : ' Sur Android, préférez l\'appli.');

  $('roleCard').classList.toggle('hidden', SPECTATOR);
  const ps = SPECTATOR ? [] : [{ id: me, name: store.name, emoji: store.emoji, role: want }];
  if (g) {
    if (g.started) ps.push(...g.roster.filter((p) => p.id !== me), ...lobbyPlayers(g).filter((p) => !g.roster.some((x) => x.id === p.id)));
    else ps.push(...lobbyPlayers(g));
  }
  let pl = '';
  for (const r of [ROLE_TARGET, ROLE_HUNTER]) {
    const list = ps.filter((p) => p.role === r);
    pl += (pl ? '\n' : '') + span(`${tm.roleIcon(r)} ${cap(r === ROLE_TARGET ? tm.targets : tm.hunters)} (${list.length})`, css('--sub'));
    if (!list.length) pl += '\n   personne pour l\'instant';
    for (const p of list) pl += `\n   ${esc(p.emoji)} ${esc(p.name)}${p.id === me ? ' (vous)' : ''}${g && p.id === g.hostId ? ' 👑' : ''}`;
  }
  $('players').innerHTML = pl;

  const showRules = host && !g?.started;
  $('hostRules').classList.toggle('hidden', !showRules);
  if (showRules) paintHostRules(tm);
  $('rulesSummary').classList.toggle('hidden', !(g && !host));
  if (g && !host) $('rulesSummary').textContent = rulesText(g);
  $('launch').classList.toggle('hidden', !(g && host));
  $('leave').textContent = host ? 'Annuler' : SPECTATOR ? 'Quitter' : 'Quitter le salon';
}

async function chooseRole(r) {
  if (r === ROLE_TARGET && !myFix && !(await askLocation(true))) return;
  store.wantRole = r;
  render();
}

function onLaunch() {
  const g = store.game;
  if (!g || !store.isHost) return;
  if (store.wantRole === ROLE_TARGET && !myFix) return chooseRole(ROLE_TARGET);
  if (store.ruleZone > 0 && !zoneCenter) return toast('Touchez la carte pour placer la zone de jeu');
  if (store.ruleShrink > 0 && (store.ruleZone === 0 || store.ruleDuration === 0)) return toast('La zone qui rétrécit demande une zone de jeu et une durée');
  const tm = terms(g);
  const roster = [...lobbyPlayers(g).map((p) => ({ ...p, game: g.id })),
    { id: store.deviceId, name: store.name, emoji: store.emoji, role: store.wantRole, t: Date.now(), game: g.id }];
  const nT = roster.filter((p) => p.role === ROLE_TARGET).length;
  const nH = roster.length - nT;
  if (nT === 0) return toast(`Il faut au moins un·e ${tm.target}`);
  confirmBox('Lancer la partie ?',
    `${nT} ${nT > 1 ? tm.targets : tm.target} et ${nH} ${nH > 1 ? tm.hunters : tm.hunter}.` +
    (nH === 0 ? `\n\nAucun ${tm.hunter} pour l'instant : ils pourront rejoindre la partie en cours.` : '') +
    '\n\nLes retardataires pourront rejoindre la partie une fois lancée.', 'Lancer', () => {
      engine.launch(buildDraft(g.id, g.created), roster);
      resetMap();
      render();
      engine.tick();
    });
}

function leaveLobby() {
  const g = store.game;
  const host = store.isHost && g;
  confirmBox(null, host ? 'Annuler la partie ? Les joueurs du salon seront prévenus.' : 'Quitter le salon ?', host ? 'Annuler la partie' : 'Quitter', () => {
    engine.send(host ? { type: 'end', game: g.id, reason: 'stopped', by: store.name, at: Date.now() } : { type: 'bye', game: g?.id ?? '' }, 2);
    backHome();
  });
}

// ---------------- carte ----------------

const TILE = {
  standard: ['https://tile.openstreetmap.org/{z}/{x}/{y}.png', '© les contributeurs d\'OpenStreetMap'],
  satellite: ['https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', 'Imagerie © Esri'],
};
const STYLES = [['auto', 'Automatique (suit le thème)'], ['standard', 'Plan'], ['dark', 'Plan sombre'], ['satellite', 'Satellite']];
function applyTiles(m) {
  const st = store.mapStyle === 'auto' ? (dark() ? 'dark' : 'standard') : store.mapStyle;
  const [url, attr] = st === 'satellite' ? TILE.satellite : TILE.standard;
  if (m._traqueUrl !== url) {
    m._traqueLayer?.remove();
    m._traqueLayer = L.tileLayer(url, { maxZoom: 19, attribution: attr }).addTo(m);
    m._traqueUrl = url;
  }
  m.getContainer().classList.toggle('dark-tiles', st === 'dark');
}

let map = null, dyn = null, meLayer = null, mapSig = '', centeredOn = '', selectedTarget = null, endMap = null, endSig = '';

function ensureMap() {
  if (map) return;
  map = L.map('map', { zoomControl: false }).setView([46.6, 2.4], 5);
  map.attributionControl.setPrefix(false);
  dyn = L.layerGroup().addTo(map);
  meLayer = L.layerGroup().addTo(map);
  applyTiles(map);
}
function resetMap() {
  dyn?.clearLayers();
  mapSig = ''; centeredOn = ''; endSig = ''; selectedTarget = null;
}

function dot(layer, lat, lon, color, label, popup, small = false) {
  const m = L.circleMarker([lat, lon], { radius: small ? 4 : 9, color: '#fff', weight: small ? 1 : 3, fillColor: color, fillOpacity: 1 }).addTo(layer);
  if (label) m.bindTooltip(esc(label), { permanent: true, direction: 'right', offset: [10, 0], className: 'lbl-tip' });
  if (popup) m.bindPopup(esc(popup));
  return m;
}

function renderMap() {
  ensureMap();
  const role = store.role, g = store.game, targets = store.targets, mates = store.mates;
  const now = Date.now();
  const sig = [role, g?.id, g?.zoneStage(now), JSON.stringify(store.flag), store.flagReached, store.mapStyle,
    Object.values(targets).map((t) => t.id + (lastPos(t)?.sent ?? '') + isCaught(t)).join(),
    Object.values(mates).map((m) => m.id + m.t).join(), store.seenAt, Math.floor(now / 60_000)].join('|');
  if (sig === mapSig) return;
  mapSig = sig;
  applyTiles(map);
  dyn.clearLayers();
  const orange = css('--orange');
  const z = g?.zoneAt(now);
  if (z) L.circle([z.lat, z.lon], { radius: z.radius, color: orange, weight: 3, fillOpacity: 0.06, interactive: false }).addTo(dyn);
  const nz = g?.nextZone(now);
  if (nz) L.circle([nz[1].lat, nz[1].lon], { radius: nz[1].radius, color: dark() ? '#fff' : '#212121', weight: 2, dashArray: '8 8', fill: false, interactive: false }).addTo(dyn);
  if (role === ROLE_TARGET && !store.flagReached && store.flag) dot(dyn, store.flag[0], store.flag[1], orange, '🚩 Drapeau', 'Votre drapeau : allez-y !');

  const visible = role === ROLE_TARGET ? Object.values(targets).filter((t) => t.id === store.deviceId) : Object.values(targets);
  if (role === ROLE_HUNTER) {
    for (const m of Object.values(mates)) {
      const fresh = now - m.t < 10 * 60_000;
      dot(dyn, m.lat, m.lon, fresh ? hunterColor(m.id) : css('--grey'), `${m.emoji} ${m.name}`, `${m.name} · ${hhmm(m.t)} (${ago(m.t)})`);
    }
  }
  if (role === ROLE_TARGET) {
    for (const m of Object.values(store.seenHunters)) {
      if (m.accuracy > 30) L.circle([m.lat, m.lon], { radius: m.accuracy, color: hunterColor(m.id), weight: 1, dashArray: '4 4', fillOpacity: 0.12, interactive: false }).addTo(dyn);
      dot(dyn, m.lat, m.lon, hunterColor(m.id), `${m.emoji} ${m.name}`, `${m.name} · vu à ${hhmm(store.seenAt)} (${ago(store.seenAt)})`);
    }
  }
  const tm = terms(g);
  for (const t of visible) {
    const col = isCaught(t) ? css('--grey') : targetColor(t.id);
    const hist = t.history;
    if (role === ROLE_HUNTER && hist.length > 1) {
      const recent = hist.slice(-30);
      L.polyline(recent.map((p) => [p.lat, p.lon]), { color: col, weight: 4, opacity: 0.55 }).addTo(dyn);
      recent.slice(0, -1).forEach((p) => dot(dyn, p.lat, p.lon, col, null, `${t.name} à ${hhmm(p.fixTime)}`, true));
    }
    const p = lastPos(t);
    if (!p) continue;
    if (!isCaught(t)) L.circle([p.lat, p.lon], { radius: Math.max(p.accuracy, 5), color: col, weight: 1, fillOpacity: 0.15, interactive: false }).addTo(dyn);
    const lbl = role === ROLE_TARGET ? `Vue par les ${tm.hunters} ${hhmm(p.fixTime)}`
      : isCaught(t) ? `${t.emoji} ${t.name} ${tm.zombie ? '🧟' : '✋'}`
        : `${t.emoji} ${t.name} ${hhmm(p.fixTime)}` + (p.scrambled ? ' 🌫' : '');
    dot(dyn, p.lat, p.lon, col, lbl, lbl);
  }
  // cadrage une seule fois en début de partie
  const key = g?.id ?? '';
  if (key && key !== centeredOn) {
    const newest = visible.filter((t) => !isCaught(t)).map(lastPos).filter(Boolean).sort((a, b) => b.sent - a.sent)[0];
    if (newest) { centeredOn = key; map.setView([newest.lat, newest.lon], Math.max(map.getZoom(), 16)); }
    else if (z) { centeredOn = key; fitZone(z); }
    else if (myFix) { centeredOn = key; map.setView([myFix.lat, myFix.lon], 16); }
  }
}
const fitZone = (z) => map.fitBounds(L.latLng(z.lat, z.lon).toBounds(z.radius * 2), { padding: [20, 20] });

function onFix() {
  if (!meLayer || !myFix) return;
  meLayer.clearLayers();
  L.circle([myFix.lat, myFix.lon], { radius: myFix.accuracy, color: '#1E88E5', weight: 1, fillOpacity: 0.12, interactive: false }).addTo(meLayer);
  L.circleMarker([myFix.lat, myFix.lon], { radius: 8, color: '#fff', weight: 3, fillColor: '#1E88E5', fillOpacity: 1 }).bindPopup('Vous').addTo(meLayer);
  if (!centeredOn && store.game && map) { centeredOn = store.game.id; map.setView([myFix.lat, myFix.lon], 16); }
}

function focusTarget() {
  const ts = Object.values(store.targets).filter((t) => !isCaught(t) && lastPos(t));
  return ts.find((t) => t.id === selectedTarget) ?? ts.sort((a, b) => lastPos(b).sent - lastPos(a).sent)[0];
}
function centerOnTarget(cycle) {
  const ts = Object.values(store.targets).filter((t) => !isCaught(t) && lastPos(t));
  if (!ts.length) return toast('Pas encore de position de cible');
  let t = focusTarget();
  if (cycle && ts.length > 1) {
    const c = map.getCenter();
    const p = lastPos(t);
    if (distanceM(c.lat, c.lng, p.lat, p.lon) < 30) t = ts[(ts.indexOf(t) + 1) % ts.length];
  }
  selectedTarget = t.id;
  const p = lastPos(t);
  map.setView([p.lat, p.lon], Math.max(map.getZoom(), 16));
  if (ts.length > 1) toast(`${t.emoji} ${t.name}`);
  updateCompass();
}

// ---------------- boussole ----------------

let heading = null;
function onOrientation(e) {
  let h = null;
  if (e.webkitCompassHeading != null) h = e.webkitCompassHeading;
  else if (e.absolute && e.alpha != null) h = 360 - e.alpha;
  if (h == null) return;
  heading = h;
  applyCompass();
}
let orientationOn = false;
async function enableOrientation() {
  if (orientationOn) return;
  try {
    if (typeof DeviceOrientationEvent !== 'undefined' && DeviceOrientationEvent.requestPermission) {
      if ((await DeviceOrientationEvent.requestPermission()) !== 'granted') return;
    }
    window.addEventListener('deviceorientationabsolute', onOrientation);
    window.addEventListener('deviceorientation', onOrientation);
    orientationOn = true;
  } catch { /* refusé */ }
}
let targetBearing = null;
function applyCompass() {
  const a = targetBearing == null ? null : targetBearing - (heading ?? 0);
  $('compass').querySelector('.arrow').style.transform = a == null ? '' : `rotate(${a}deg)`;
  $('arrowPath').style.opacity = a == null ? 0.3 : 1;
}
function updateCompass() {
  const flag = store.role === ROLE_TARGET && !store.flagReached ? store.flag : null;
  const show = (store.role === ROLE_HUNTER || flag) && store.game;
  $('compass').classList.toggle('hidden', !show);
  if (!show) return;
  let label, color;
  if (flag) {
    color = css('--orange');
    if (!myFix) { targetBearing = null; label = '🚩 ?'; } else {
      targetBearing = bearingDeg(myFix.lat, myFix.lon, flag[0], flag[1]);
      label = '🚩 ' + km(distanceM(myFix.lat, myFix.lon, flag[0], flag[1]));
    }
  } else {
    const t = focusTarget();
    const p = t && lastPos(t);
    color = t ? targetColor(t.id) : css('--red');
    if (!p) { targetBearing = null; label = 'Pas de cible'; } else if (!myFix) { targetBearing = null; label = `${t.emoji} ?`; } else {
      targetBearing = bearingDeg(myFix.lat, myFix.lon, p.lat, p.lon);
      label = `${t.emoji} ${km(distanceM(myFix.lat, myFix.lon, p.lat, p.lon))}`;
    }
  }
  $('compassLbl').textContent = label;
  $('arrowPath').setAttribute('fill', color);
  applyCompass();
}

// ---------------- écran de partie ----------------

let detailsOpen = false;

function nextPing(g, now) {
  const [a, b] = g.nextWindow(now);
  if (store.role === ROLE_TARGET) return 'Prochain envoi : ' + span('surprise 🎲', light(css('--orange')));
  if (a === b && a > now) return 'Prochaine position dans ' + span(mmss(a - now), light(css('--red')));
  if (a === b) return 'Positions en cours d\'envoi…';
  if (now < a) return 'Prochaine : ' + span(`${hhmm(a)} – ${hhmm(b)}`, light(css('--red')));
  return 'Prochaine : ' + span('imminente', light(css('--orange'))) + ` (avant ${hhmm(b)})`;
}
function zoneLine(g, now) {
  if (!g.shrinks || now < g.start) return null;
  const nz = g.nextZone(now);
  if (!nz) return `⭕ Zone finale (${km(g.zoneAt(now).radius)})`;
  return '⭕ La zone rétrécit dans ' + span(mmss(nz[0] - now), light(nz[0] - now < 120_000 ? css('--red') : css('--orange'))) + ` → ${km(nz[1].radius)}`;
}

function renderGame() {
  const role = store.role, g = store.game, now = Date.now(), targets = store.targets;
  const tm = terms(g);
  const isTarget = role === ROLE_TARGET;
  const lines = [];
  let hl = '';
  const orange = light(css('--orange')), red = light(css('--red'));
  $('cardTop').textContent = (SPECTATOR ? `👀 Spectateur · partie ${store.code}`
    : `${isTarget ? tm.targetIcon : tm.hunterIcon} ${store.emoji} ${store.name} · ${cap(isTarget ? tm.target : tm.hunter)} · partie ${store.code}`) +
    (g && g.durationMin > 0 ? `  ·  ⏱ Reste ${durationText(g.endsAt - now)}` : '');
  if (!g) hl = 'En attente du lancement…';
  else if (isTarget) {
    const mine = targets[store.deviceId];
    const out = lastPos(mine ?? newTarget())?.outOfZone === true;
    if (out) hl = span('⚠ Vous êtes hors zone !', orange);
    else if (now < g.firstPosAt) hl = '⏳ Fuyez ! 1re position dans ' + span(mmss(g.firstPosAt - now), orange);
    else hl = '📡 ' + nextPing(g, now);
    if (store.lastOk > 0) lines.push(`📤 Dernier envoi à ${hhmm(store.lastOk)}`);
    if (out) lines.push(`Les ${tm.hunters} le savent : revenez dans la zone.`);
    if (store.scramblePending) lines.push('🌫 Votre prochaine position sera brouillée');
    if (store.skipPending) lines.push('🙈 Votre prochain envoi sera sauté');
    if (g.flagMin > 0) {
      const k = g.flagIndex(now), f = store.flag;
      if (k < 0) lines.push(`🚩 1er drapeau à ${hhmm(g.flagTime(0))}`);
      else if (store.flagReached || !f) lines.push(`🚩 Drapeau atteint ✓ · prochain à ${hhmm(g.flagTime(k + 1))}`);
      else {
        const left = g.flagTime(k + 1) - now;
        lines.push('🚩 Drapeau' + (myFix ? ` à <b>${km(distanceM(myFix.lat, myFix.lon, f[0], f[1]))}</b>` : '') + ' · reste ' + span(mmss(left), left < 180_000 ? red : orange));
      }
      const c = store.flagCircleNow(g);
      const n = mine?.flags ?? 0;
      lines.push('🔵 Votre cercle : ' + span(c > 0 ? `±${c} m` : 'exact !', c < g.flagR0 / 2 ? red : orange) + (n > 0 ? ` · 🚩 ${n} atteint${n > 1 ? 's' : ''}` : ''));
    }
    const seen = Object.values(store.seenHunters);
    if (store.seenAt > 0) {
      if (!seen.length) lines.push(`👀 Aucun ${tm.hunter} repéré à ${hhmm(store.seenAt)}`);
      else {
        let l = `👀 ${seen.length} ${seen.length > 1 ? tm.hunters : tm.hunter} vu${seen.length > 1 ? 's' : ''} à ${hhmm(store.seenAt)}`;
        const mp = mine && lastPos(mine);
        if (mp) {
          const d = Math.min(...seen.map((m) => distanceM(mp.lat, mp.lon, m.lat, m.lon)));
          l += ' · le plus proche à ~' + span(km(d), d < 300 ? red : orange);
        }
        lines.push(l);
      }
    } else if (now >= g.firstPosAt) lines.push(`👀 Vous verrez les ${tm.hunters} à chaque envoi`);
    const zl = zoneLine(g, now); if (zl) lines.push(zl);
    const others = Object.values(targets).filter((t) => t.id !== store.deviceId && !isCaught(t)).length;
    if (others > 0) lines.push(`👥 ${others} autre${others > 1 ? 's' : ''} ${others > 1 ? tm.targets : tm.target} en jeu`);
  } else {
    hl = now < g.firstPosAt ? `⏳ Avance des ${tm.targets} : ` + span(mmss(g.firstPosAt - now), orange) : '📡 ' + nextPing(g, now);
    const ts = Object.values(targets);
    if (!ts.length) lines.push(`${tm.targetIcon} Aucun·e ${tm.target} encore connecté·e`);
    if (tm.zombie) {
      const alive = ts.filter((t) => !isCaught(t)).length;
      const bit = ts.filter((t) => isCaught(t) && t.caughtBy).length;
      lines.push(`🧍 ${alive} survivant${alive > 1 ? 's' : ''} · 🧟 ${bit} mordu${bit > 1 ? 's' : ''}`);
    }
    for (const t of ts.sort((a, b) => isCaught(a) - isCaught(b))) {
      let l = span(`${t.emoji} ${t.name}`, light(targetColor(t.id)));
      const p = lastPos(t);
      if (isCaught(t)) l += t.caughtBy ? ` · ${tm.zombie ? '🧟' : '✋'} ${tm.caught} par ${esc(t.caughtBy)}` : ' · a abandonné';
      else if (!p) l += ' · pas encore de position';
      else {
        l += ` · ${ago(p.fixTime)}`;
        if (myFix) l += ` · <b>${km(distanceM(myFix.lat, myFix.lon, p.lat, p.lon))}</b>`;
        l += ` · ±${Math.trunc(p.accuracy)} m`;
        if (p.battery >= 0) l += ` · 🔋${p.battery} %`;
        if (p.scrambled) l += ' · 🌫';
        if (t.flags > 0) l += ` · 🚩${t.flags}`;
        if (p.outOfZone) l += ' · ' + span('HORS ZONE', orange);
        const ref = Math.max(p.sent, t.skippedAt);
        const dueK = g.slotIndex(now - 10 * 60_000);
        if (dueK >= 0 && ref < g.slotTime(dueK) - 60_000) l += ' · ' + span(`⚠ muet depuis ${durationText(now - ref)}`, orange);
      }
      lines.push(l);
    }
    const zl = zoneLine(g, now); if (zl) lines.push(zl);
  }
  if (SPECTATOR && g && !Object.values(store.mates).length) lines.push(`👀 Vous suivez la partie : les ${tm.hunters} apparaîtront sur la carte dès qu'ils bougent`);
  if (store.error) lines.push(span('⚠ ' + store.error, orange));
  if (locDenied) lines.push(span('📍 Localisation refusée : autorisez-la pour ce site dans les réglages du navigateur', orange));
  $('headline').innerHTML = hl;
  $('details').innerHTML = lines.join('\n');
  $('details').classList.toggle('hidden', !lines.length);
  const folded = !detailsOpen && lines.length > 3;
  $('details').classList.toggle('folded', folded);
  $('more').classList.toggle('hidden', lines.length <= 3);
  $('more').textContent = folded ? '▾ Plus de détails' : '▴ Moins';
  $('webWarn').classList.toggle('hidden', !isTarget);
  $('webWarn').textContent = '🌐 Gardez la page ouverte et l’écran allumé';

  $('powers').classList.toggle('hidden', !(isTarget && (g?.powers ?? 0) > 0));
  $('fabTarget').classList.toggle('hidden', isTarget);
  $('fabTarget').textContent = tm.targetIcon;
  $('mainBtn').textContent = isTarget ? tm.caughtBtnTarget : tm.caughtBtnHunter;
  $('mainBtn').classList.toggle('hidden', SPECTATOR);
  $('scramble').textContent = `🌫 Brouiller (${store.scrambleLeft})`;
  $('scramble').classList.toggle('off', !(store.scrambleLeft > 0 && !store.scramblePending));
  $('skip').textContent = `🙈 Sauter un envoi (${store.skipLeft})`;
  $('skip').classList.toggle('off', !(store.skipLeft > 0 && !store.skipPending));
  // la boussole et les boutons sous la carte d'infos
  const h = $('infocard').getBoundingClientRect().bottom + 10;
  $('compass').style.top = h + 'px';
  $('fabs').style.top = h + 'px';
  renderMap();
  updateCompass();
}

// ---------------- actions de jeu ----------------

async function publish(o) { return engine.send(o, 2); }

function caughtAsHunter() {
  const g = store.game;
  if (!g) return toast("La partie n'a pas encore commencé");
  const tm = terms(g);
  const ts = Object.values(store.targets).filter((t) => !isCaught(t));
  if (!ts.length) return toast(`Aucun·e ${tm.target} en jeu`);
  const confirmT = (t) => confirmBox(`${t.emoji} ${t.name} ${tm.zombie ? 'est mordu·e' : 'est attrapé·e'} ?`,
    ts.length === 1 ? `C'était ${tm.zombie ? 'le dernier survivant' : 'la dernière cible'} : la partie s'arrête.`
      : tm.zombie ? `${t.name} devient un zombie et chasse avec vous.` : `${t.name} sort de la partie, les autres cibles continuent.`,
    tm.zombie ? 'Oui, mordu·e !' : 'Oui, attrapé·e !',
    async () => toast((await publish(engine.caughtMsg(g, t, store.name))) ? 'Bravo ! Tout le monde est prévenu.' : "Échec de l'envoi (réseau ?)"));
  if (ts.length === 1) confirmT(ts[0]);
  else choose(tm.zombie ? 'Qui avez-vous mordu ?' : 'Quelle cible est attrapée ?', ts.map((t) => `${t.emoji} ${t.name}`), (i) => confirmT(ts[i]));
}

function caughtAsTarget() {
  const g = store.game;
  if (!g) return toast("La partie n'a pas encore commencé");
  const tm = terms(g);
  const me = store.targets[store.deviceId] ?? newTarget(store.deviceId, store.name, store.emoji);
  const hunters = [...new Set([
    ...g.roster.filter((p) => p.role === ROLE_HUNTER).map((p) => p.name),
    ...Object.values(store.players).filter((p) => p.role === ROLE_HUNTER).map((p) => p.name),
    ...Object.values(store.targets).filter((t) => isCaught(t) && t.caughtBy && t.id !== store.deviceId).map((t) => t.name),
  ])].filter((n) => n !== store.name);
  const choices = [...hunters, 'Je ne sais pas'];
  choose(tm.zombie ? 'Qui vous a mordu·e ?' : 'Qui vous a attrapé·e ?', choices, async (i) => {
    const by = i === choices.length - 1 ? `un ${tm.hunter}` : choices[i];
    const msg = engine.caughtMsg(g, me, by);
    if (!g.zombie) return endMyGame(msg, { game: g.id, reason: 'caught', by, at: Date.now() });
    engine.becomeZombie(by);
    resetMap();
    toast('🧟 Vous êtes maintenant un zombie !');
    render();
    if (!(await publish(msg))) toast('Réseau indisponible : les autres n\'ont peut-être pas été prévenus');
  });
}

async function endMyGame(msg, end) {
  toast('Envoi aux autres joueurs…');
  if (!(await publish(msg))) toast('Réseau indisponible : les autres n\'ont peut-être pas été prévenus');
  store.ended = end;
  render();
}

function showMenu() {
  const isTarget = store.role === ROLE_TARGET;
  const tm = terms(store.game);
  const items = [
    [`🗺 Fond de carte : ${STYLES.find((s) => s[0] === store.mapStyle)[1]}`, () => choose('Fond de carte', STYLES.map((s) => s[1]), (i) => {
      store.mapStyle = STYLES[i][0]; mapSig = ''; endSig = ''; render();
    })],
    [`💡 Écran toujours allumé : ${store.keepScreenOn ? 'oui' : 'non'}`, () => { store.keepScreenOn = !store.keepScreenOn; wakeLock(); }],
    ['👥 Joueurs', showPlayers],
  ];
  if (store.game) items.push(['📋 Règles de la partie', () => sheet('Règles de la partie', rulesText(store.game))]);
  items.push(['📤 Inviter des joueurs', showInvite]);
  if (!isTarget) items.push([`🧭 Ouvrir la ${tm.target} dans Plans / Maps`, () => {
    const t = focusTarget();
    if (!t) return toast('Pas encore de position de cible');
    const p = lastPos(t);
    window.open(isIOS ? `https://maps.apple.com/?q=${p.lat},${p.lon}` : `https://www.google.com/maps/search/?api=1&query=${p.lat},${p.lon}`, '_blank');
  }]);
  if (SPECTATOR) items.push(['🚪 Arrêter de suivre la partie', () => confirmBox(null, 'Arrêter de suivre la partie ?', 'Quitter', backHome)]);
  else if (store.isHost) items.push(['🛑 Arrêter la partie (pour tous)', () => confirmBox(null, "Arrêter la partie ? Elle s'arrête pour tout le monde.", 'Arrêter', () => {
    const g = store.game;
    if (!g) return backHome();
    const end = { game: g.id, reason: 'stopped', by: store.name, at: Date.now() };
    endMyGame({ type: 'end', ...end }, end);
  })]);
  else if (isTarget) items.push(['🏳 Abandonner', () => confirmBox(null, 'Abandonner ? Vous sortez de la partie, les autres continuent.', 'Abandonner', () => {
    const g = store.game;
    if (!g) return backHome();
    const me = store.targets[store.deviceId] ?? newTarget(store.deviceId, store.name, store.emoji);
    endMyGame(engine.caughtMsg(g, me, '', true), { game: g.id, reason: 'quit', by: '', at: Date.now() });
  })]);
  else items.push(['🚪 Quitter la partie', () => confirmBox(null, 'Quitter la partie sur ce téléphone ? Les autres continuent.', 'Quitter', backHome)]);
  choose(null, items.map((i) => i[0]), (i) => items[i][1]());
}

function showPlayers() {
  const now = Date.now(), targets = store.targets, tm = terms(store.game);
  const box = document.createElement('div');
  box.className = 'players';
  let h = `<b>${tm.targetIcon} ${cap(tm.targets)}</b>\n`;
  const ts = Object.values(targets);
  if (!ts.length) h += "   personne pour l'instant\n";
  for (const t of ts) {
    h += '   ' + span(`${t.emoji} ${t.name}`, targetColor(t.id)) + (t.id === store.deviceId ? ' (vous)' : '') +
      (isCaught(t) ? (t.caughtBy ? ` · ${tm.caught} par ${esc(t.caughtBy)}` : ' · a abandonné') : lastPos(t) ? ` · vue ${ago(lastPos(t).sent)}` : '') + '\n';
  }
  const hs = Object.values(store.players).filter((p) => p.role === ROLE_HUNTER && !targets[p.id] && now - p.t < 30 * 60_000);
  h += `\n<b>${tm.hunterIcon} ${cap(tm.hunters)}${tm.zombie ? ' de départ' : ''}</b>\n`;
  if (!hs.length) h += "   personne pour l'instant\n";
  for (const p of hs) h += '   ' + span(`${p.emoji} ${p.name}`, hunterColor(p.id)) + (p.id === store.deviceId ? ' (vous)' : '') + ` · actif ${ago(Math.max(p.t, store.mates[p.id]?.t ?? 0))}\n`;
  box.innerHTML = h;
  sheet('Joueurs', box);
}

function useScramble() {
  if (!store.game) return;
  if (store.scramblePending) return toast('Le brouillage est déjà activé pour le prochain envoi');
  if (store.scrambleLeft <= 0) return toast('Plus de brouillage disponible');
  confirmBox('🌫 Brouiller votre prochaine position ?',
    `Elle sera envoyée avec une imprécision d'environ ${SCRAMBLE_M / 1000} km. Les ${terms(store.game).hunters} verront qu'elle est brouillée.`, 'Brouiller', () => {
      store.scrambleLeft -= 1; store.scramblePending = true; toast('Prochaine position brouillée');
    });
}
function useSkip() {
  const g = store.game;
  if (!g) return;
  if (store.skipPending) return toast('Déjà en cours');
  if (store.skipLeft <= 0) return toast("Plus d'envoi sauté disponible");
  confirmBox('🙈 Sauter votre prochain envoi ?',
    `Votre prochaine position arrivera ${g.intervalMin} min plus tard que prévu. Les ${terms(g).hunters} sont prévenus que vous avez utilisé ce pouvoir.`, 'Sauter', () => {
      store.skipLeft -= 1; store.skipPending = true; toast('Prochain envoi sauté');
    });
}

function backHome() {
  store.resetGame(ROLE_NONE);
  resetMap();
  render();
}

// ---------------- fin ----------------

function renderEnd() {
  const e = store.ended, g = store.game, targets = store.targets;
  const isTarget = store.role === ROLE_TARGET;
  const tm = terms(g);
  const left = Object.values(targets).filter((t) => !isCaught(t));
  const [emo, title, color] =
    e.reason === 'quit' ? ['🏳', 'Vous avez abandonné', css('--slate')]
      : e.reason === 'caught' && isTarget ? ['✋', 'Vous avez été attrapé·e !', css('--slate')]
        : e.reason === 'caught' && tm.zombie ? ['🧟', 'Victoire des zombies !', '#2E7D32']
          : e.reason === 'caught' ? ['🎉', 'Toutes les cibles attrapées !', css('--red')]
            : e.reason === 'time' && tm.zombie && left.length ? ['🏆', 'Les survivants ont gagné !', '#1565C0']
              : e.reason === 'time' && left.length ? ['🏆', 'Les cibles ont tenu !', '#1565C0']
                : e.reason === 'time' ? ['⏱', 'Temps écoulé !', css('--orange')] : ['🛑', 'Partie arrêtée', css('--slate')];
  $('hero').style.background = `linear-gradient(135deg, ${color}, color-mix(in srgb, ${color} 65%, black))`;
  $('endEmoji').textContent = emo;
  $('endTitle').textContent = title;
  const sub = [];
  if (e.reason === 'caught' && isTarget) sub.push(`Attrapé·e par ${e.by}`);
  else if (e.reason === 'caught' && tm.zombie) sub.push('Tous les survivants ont été mordus');
  else if (e.reason === 'stopped') sub.push(`${e.by} a arrêté la partie`);
  else if (e.reason === 'time' && left.length) sub.push(left.map((t) => `${t.emoji} ${t.name}`).join(', '));
  if (g) sub.push(`⏱ ${durationText(e.at - g.start)} de jeu`);
  $('endSub').textContent = sub.join('\n');

  let html = '';
  const section = (t, body) => { html += `<div class="card endsec"><div class="cap">${esc(t)}</div><div class="body">${body}</div></div>`; };
  if (g && tm.zombie) {
    const bitten = Object.values(targets).filter((t) => isCaught(t) && t.caughtBy).sort((a, b) => a.caughtAt - b.caughtAt);
    if (bitten.length) {
      const count = {};
      bitten.forEach((t) => { count[t.caughtBy] = (count[t.caughtBy] ?? 0) + 1; });
      const [who, n] = Object.entries(count).sort((a, b) => b[1] - a[1])[0];
      section('🧟 Contamination', `🏅 Meilleur zombie : <b>${esc(who)} (${n} morsure${n > 1 ? 's' : ''})</b><br>` +
        bitten.map((t) => `${hhmm(t.caughtAt)} ${span(`${t.emoji} ${t.name}`, light(targetColor(t.id)))} ← ${esc(t.caughtBy)}`).join('<br>'));
    }
  }
  if (g && Object.keys(targets).length) {
    const rows = Object.values(targets).sort((a, b) => (isCaught(b) ? b.caughtAt : e.at) - (isCaught(a) ? a.caughtAt : e.at)).map((t) => {
      const surv = (isCaught(t) ? t.caughtAt : e.at) - g.start;
      let d = isCaught(t) ? (t.caughtBy ? `${cap(tm.caught)} par ${esc(t.caughtBy)} après ${durationText(surv)}` : `Abandon après ${durationText(surv)}`) : `A tenu ${durationText(surv)}`;
      d += ` · 👣 ${km(pathLength(t.history.map((p) => [p.lat, p.lon])))}` + (t.flags > 0 ? ` · 🚩 ${t.flags}` : '');
      return span(`${t.emoji} ${t.name}`, light(targetColor(t.id))) + (isCaught(t) ? '' : ' 🏆') + `<br><span class="sub">${d}</span>`;
    });
    section(tm.zombie ? '🧍 Survivants de départ' : `${tm.targetIcon} ${cap(tm.targets)}`, rows.join('<br>'));
  }
  const trails = Object.entries(store.trails).filter(([id]) => !targets[id]);
  if (g && trails.length) {
    trails.sort((a, b) => pathLength(b[1]) - pathLength(a[1]));
    section(`${tm.hunterIcon} ${cap(tm.hunters)} · distance parcourue`, trails.map(([id, pts], i) => {
      const p = store.players[id] ?? store.mates[id];
      return (i === 0 && trails.length > 1 ? '🥇 ' : '') + span(`${p?.emoji ?? '🔎'} ${p?.name ?? '?'}`, light(hunterColor(id))) + ` <span class="sub">👣 ${km(pathLength(pts))}</span>`;
    }).join('<br>'));
  }
  $('endSections').innerHTML = html;
  renderEndMap();
}

function renderEndMap() {
  if (!endMap) {
    endMap = L.map('endmap', { zoomControl: false }).setView([46.6, 2.4], 5);
    endMap.attributionControl.setPrefix(false);
    endMap._dyn = L.layerGroup().addTo(endMap);
  }
  const g = store.game, targets = store.targets, trails = store.trails;
  const sig = [g?.id, Object.keys(targets).length, Object.values(trails).reduce((s, t) => s + t.length, 0), store.mapStyle].join('|');
  setTimeout(() => endMap.invalidateSize(), 50);
  if (sig === endSig) return;
  endSig = sig;
  applyTiles(endMap);
  const layer = endMap._dyn;
  layer.clearLayers();
  const all = [];
  if (g?.zone) L.circle([g.zone.lat, g.zone.lon], { radius: g.zone.radius, color: css('--orange'), weight: 3, fillOpacity: 0.06 }).addTo(layer);
  for (const [id, pts] of Object.entries(trails)) {
    if (targets[id]) continue;
    all.push(...pts);
    const col = hunterColor(id);
    if (pts.length > 1) L.polyline(pts, { color: col, weight: 4, opacity: 0.7 }).addTo(layer);
    const last = pts[pts.length - 1];
    const p = store.players[id];
    const near = Object.values(targets).some((t) => lastPos(t) && distanceM(lastPos(t).lat, lastPos(t).lon, last[0], last[1]) < 150);
    if (last) dot(layer, last[0], last[1], col, near || !p ? null : `${p.emoji} ${p.name}`, p?.name ?? '');
  }
  for (const t of Object.values(targets)) {
    const pts = t.history.map((p) => [p.lat, p.lon]);
    all.push(...pts);
    const col = targetColor(t.id);
    if (pts.length > 1) L.polyline(pts, { color: col, weight: 5, opacity: 0.85 }).addTo(layer);
    if (pts.length) dot(layer, ...pts[pts.length - 1], col, `${t.emoji} ${t.name}`, t.name);
  }
  if (all.length) endMap.fitBounds(L.latLngBounds(all), { padding: [30, 30], maxZoom: 17 });
  else if (g?.zone) endMap.fitBounds(L.latLng(g.zone.lat, g.zone.lon).toBounds(g.zone.radius * 2));
}

// ---------------- affichage ----------------

let current = null;
let lock = null;
async function wakeLock() {
  const want = store.keepScreenOn && store.role !== ROLE_NONE && !store.ended && !document.hidden;
  try {
    if (want && !lock && navigator.wakeLock) { lock = await navigator.wakeLock.request('screen'); lock.addEventListener('release', () => { lock = null; }); }
    else if (!want && lock) { await lock.release(); lock = null; }
  } catch { lock = null; }
}

function render() {
  const role = store.role;
  const screen = role !== ROLE_NONE && store.ended ? 'end' : role === ROLE_LOBBY ? 'lobby' : role !== ROLE_NONE ? 'game' : 'home';
  if (screen !== current) {
    for (const s of ['home', 'lobby', 'game', 'end']) $(s).classList.toggle('hidden', s !== screen);
    if (screen === 'game') { ensureMap(); setTimeout(() => { map.invalidateSize(); mapSig = ''; renderMap(); }, 30); onFix(); }
    current = screen;
    wakeLock();
  }
  if (screen === 'lobby') renderLobby();
  else if (screen === 'game') renderGame();
  else if (screen === 'end') renderEnd();
}

function init() {
  initHome();
  buildHostRules();
  $('roleT').onclick = () => chooseRole(ROLE_TARGET);
  $('roleH').onclick = () => chooseRole(ROLE_HUNTER);
  $('invite').onclick = showInvite;
  $('launch').onclick = onLaunch;
  $('leave').onclick = leaveLobby;
  $('infocard').onclick = () => { detailsOpen = !detailsOpen; render(); };
  $('fabTarget').onclick = () => centerOnTarget(true);
  $('fabMe').onclick = () => { if (myFix) map.setView([myFix.lat, myFix.lon], Math.max(map.getZoom(), 16)); else askLocation(false).then(() => myFix && map.setView([myFix.lat, myFix.lon], 16)); };
  $('fabZone').onclick = () => { const z = store.game?.zoneAt(Date.now()); if (z) fitZone(z); else toast('Pas de zone de jeu'); };
  $('fabMenu').onclick = showMenu;
  $('compass').onclick = () => {
    enableOrientation();
    const f = store.flag;
    if (store.role === ROLE_TARGET && f) map.setView(f, Math.max(map.getZoom(), 16));
    else centerOnTarget(false);
  };
  $('mainBtn').onclick = () => (store.role === ROLE_TARGET ? caughtAsTarget() : caughtAsHunter());
  $('scramble').onclick = useScramble;
  $('skip').onclick = useSkip;
  $('home').onclick = backHome;
  document.addEventListener('visibilitychange', () => { if (!document.hidden) { engine.lastPoll = 0; engine.tick().then(render); } wakeLock(); });
  matchMedia('(prefers-color-scheme: dark)').addEventListener?.('change', () => { mapSig = ''; endSig = ''; render(); });
  if (store.role !== ROLE_NONE && store.role !== ROLE_LOBBY) startLocation();
  else if (navigator.permissions) navigator.permissions.query({ name: 'geolocation' }).then((p) => { if (p.state === 'granted') startLocation(); }).catch(() => {});
  if (store.role === ROLE_TARGET || store.role === ROLE_HUNTER) enableOrientation();
  render();
  engine.tick().then(render);
  setInterval(() => engine.tick().then(render), 5_000);
  setInterval(render, 1_000);
}

init();
