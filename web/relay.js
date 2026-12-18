// Relais ntfy.sh, compatible avec Relay.kt : même topic, même clé, même format chiffré.
export const SERVER = 'https://ntfy.sh';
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

/** Publie un objet (chiffré). Paramètres en query : pas de requête CORS « préliminaire ». */
export async function publish(code, obj) {
  const r = await fetch(`${SERVER}/${await topic(code)}?cache=yes&firebase=no`, {
    method: 'POST', body: await encrypt(code, JSON.stringify(obj)),
  });
  if (!r.ok) throw new Error('HTTP ' + r.status);
}

/** Messages depuis `since` (id ntfy ou "12h"), du plus ancien au plus récent : [[id, objet], …]. */
export async function poll(code, since) {
  const r = await fetch(`${SERVER}/${await topic(code)}/json?poll=1&since=${encodeURIComponent(since)}`);
  if (!r.ok) throw new Error('HTTP ' + r.status);
  const out = [];
  for (const line of (await r.text()).split('\n')) {
    if (!line.trim()) continue;
    try {
      const o = JSON.parse(line);
      if (o.event === 'message') out.push([o.id, JSON.parse(await decrypt(code, o.message))]);
    } catch { /* message illisible : ignoré */ }
  }
  return out;
}
