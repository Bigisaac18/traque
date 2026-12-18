// Relais Firebase Realtime Database (API REST), compatible avec Relay.kt :
// même canal, même clé, même format chiffré. games/<canal>/<clé> = { t: heure serveur, d: contenu chiffré }.
export const DB = 'https://traque-51f5c-default-rtdb.europe-west1.firebasedatabase.app';
const PUSH_CHARS = '-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz';
export const normalize = (code) => code.trim().toUpperCase();

const enc = new TextEncoder();
const sha256 = async (s) => new Uint8Array(await crypto.subtle.digest('SHA-256', enc.encode(s)));
const hex = (b) => [...b].map((x) => x.toString(16).padStart(2, '0')).join('');
const b64 = (b) => btoa(String.fromCharCode(...b));
const unb64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

export const topic = async (code) => 'traque_' + hex(await sha256('topic:' + normalize(code))).slice(0, 32);

const keys = new Map();
async function key(code) {
  const c = normalize(code);
  if (!keys.has(c)) keys.set(c, crypto.subtle.importKey('raw', await sha256('key:' + c), 'AES-GCM', false, ['encrypt', 'decrypt']));
  return keys.get(c);
}

export async function encrypt(code, text) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv, tagLength: 128 }, await key(code), enc.encode(text)));
  const out = new Uint8Array(12 + ct.length);
  out.set(iv); out.set(ct, 12);
  return b64(out);
}

export async function decrypt(code, blob) {
  const raw = unb64(blob);
  const pt = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: raw.slice(0, 12), tagLength: 128 }, await key(code), raw.slice(12));
  return new TextDecoder().decode(pt);
}

/** Début d'une clé Firebase (les 8 caractères de l'heure) : les clés se trient par ordre d'envoi. */
export function keyPrefix(ms) {
  let t = ms; let out = '';
  for (let i = 0; i < 8; i++) { out = PUSH_CHARS[t % 64] + out; t = Math.floor(t / 64); }
  return out;
}

/** Point de départ d'une lecture : la dernière clé lue, ou les 12 dernières heures. */
export const startKey = (since, now) =>
  (since && since.length >= 8 && since.startsWith('-')) ? since : keyPrefix(now - 12 * 3600_000);

const q = (s) => encodeURIComponent(JSON.stringify(s));

/** Publie un objet (chiffré). Corps en text/plain : pas de requête CORS « préliminaire ». */
export async function publish(code, obj) {
  const body = JSON.stringify({ t: { '.sv': 'timestamp' }, d: await encrypt(code, JSON.stringify(obj)) });
  const r = await fetch(`${DB}/games/${await topic(code)}.json`, { method: 'POST', body });
  if (!r.ok) throw new Error('HTTP ' + r.status);
}

/** Messages après la clé `since` (ou des 12 dernières heures), du plus ancien au plus récent : [[clé, objet], …]. */
export async function poll(code, since) {
  const start = startKey(since, Date.now());
  const r = await fetch(`${DB}/games/${await topic(code)}.json?orderBy=${q('$key')}&startAt=${q(start)}&limitToFirst=300`);
  if (!r.ok) throw new Error('HTTP ' + r.status);
  const all = (await r.json()) || {};
  const out = [];
  for (const k of Object.keys(all).sort()) {
    if (k === since) continue;
    try { out.push([k, JSON.parse(await decrypt(code, all[k].d))]); } catch { /* message illisible : ignoré */ }
  }
  return out;
}
