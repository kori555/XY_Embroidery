// Deutsche Zahlen- und Zeitformate für die ganze Oberfläche.
// Einheitlich über Intl, damit Tausenderpunkte und Dezimalkommas überall gleich aussehen.

const cache = new Map();

/** Läuft die Seite auf einem Mac? Dann heißen die Kürzel ⌘…, sonst Strg+… */
export const IS_MAC = /Mac|iPhone|iPad/.test(globalThis.navigator?.platform || '');
/** Befehlstaste für Kürzel in Texten: „⌘“ oder „Strg+“. */
export const MOD = IS_MAC ? '⌘' : 'Strg+';

/** Kürzel für die Anzeige: „⌘O“ auf dem Mac, „Strg+O“ sonst. */
export function key(k) {
  return `${MOD}${k}`;
}

function nf(digits, minDigits = 0) {
  const key = digits * 10 + minDigits;
  let f = cache.get(key);
  if (!f) {
    f = new Intl.NumberFormat('de-DE', { maximumFractionDigits: digits, minimumFractionDigits: minDigits });
    cache.set(key, f);
  }
  return f;
}

/** Zahl mit höchstens `digits` Nachkommastellen, deutsch. */
export function num(v, digits = 1, minDigits = 0) {
  if (v === null || v === undefined || !Number.isFinite(v)) return '–';
  return nf(digits, minDigits).format(v);
}

/** Ganze Zahl mit Tausenderpunkt. */
export function int(v) {
  return num(Math.round(v), 0);
}

/** Länge: unter 1 m in mm, darüber in m. */
export function length(mm) {
  if (!Number.isFinite(mm)) return '–';
  if (Math.abs(mm) < 1000) return `${num(mm, mm < 10 ? 1 : 0)} mm`;
  return `${num(mm / 1000, 1)} m`;
}

/** Dauer m:ss bzw. h:mm:ss. */
export function clock(seconds) {
  if (!Number.isFinite(seconds) || seconds < 0) seconds = 0;
  const s = Math.floor(seconds % 60);
  const m = Math.floor(seconds / 60) % 60;
  const h = Math.floor(seconds / 3600);
  const ss = String(s).padStart(2, '0');
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`;
}

/** Deutsche Zahleneingabe lesen („2,5“, „2.5“, „ 3 “); NaN, wenn es keine Zahl ist. */
export function parse(text) {
  if (typeof text === 'number') return text;
  const t = String(text).trim().replace(/\s/g, '').replace(',', '.');
  if (t === '' || !/^[-+]?(\d+\.?\d*|\.\d+)$/.test(t)) return NaN;
  return Number(t);
}

/** Bytes lesbar. */
export function bytes(n) {
  if (!Number.isFinite(n)) return '–';
  if (n < 1024) return `${n} Bytes`;
  if (n < 1024 * 1024) return `${num(n / 1024, 1)} KB`;
  return `${num(n / 1024 / 1024, 1)} MB`;
}
