// Stichdaten des Servers entpacken und für Vorschau, Ablauf und Übersicht aufbereiten.
//
// Der Server schickt die Stichliste spaltenweise (Base64): x/y als Int32 in 0,1 mm, Befehl, Art und
// Ebene als Bytes. Hier wird daraus eine reine Nadelfolge: jeder Einstich (STITCH oder JUMP) bekommt
// die Art des Fadens, der zu ihm führt. Pausen (Farbwechsel, Schnitt) werden zu Markierungen.

const CMD = { STITCH: 0, JUMP: 1, TRIM: 2, COLOR_CHANGE: 3, END: 4 };
export const KIND = { FILL: 0, UNDERLAY: 1, OUTLINE: 2, SATIN: 3, RUN: 4, TRAVEL: 5, BRIDGE: 6, TIE: 7, PAUSE_TRAVEL: 8 };

/** Art des Fadenstücks, das zu einem Einstich führt. */
export const SEG = { START: 0, THREAD: 1, TRAVEL: 2, BRIDGE: 3, PAUSE: 4 };

const LITTLE_ENDIAN = new Uint8Array(new Uint32Array([1]).buffer)[0] === 1;

function bytesOf(b64) {
  const s = atob(b64 || '');
  const out = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
  return out;
}

function int32Of(b64, n) {
  const b = bytesOf(b64);
  if (LITTLE_ENDIAN && b.byteOffset % 4 === 0) return new Int32Array(b.buffer, 0, Math.min(n, b.length >> 2));
  const dv = new DataView(b.buffer);
  const out = new Int32Array(Math.min(n, b.length >> 2));
  for (let i = 0; i < out.length; i++) out[i] = dv.getInt32(i * 4, true);
  return out;
}

/** „#RRGGBB“ oder Zahl → {hex, r, g, b}. */
export function color(v) {
  let n = 0x808080;
  if (typeof v === 'number') n = v & 0xffffff;
  else if (typeof v === 'string') {
    const t = v.replace('#', '');
    if (/^[0-9a-f]{6}$/i.test(t)) n = parseInt(t, 16);
  }
  const hex = '#' + n.toString(16).padStart(6, '0').toUpperCase();
  return { hex, r: (n >> 16) & 255, g: (n >> 8) & 255, b: n & 255 };
}

/** Relative Helligkeit 0…1 (für Kontrast von Schrift und Konturen). */
export function luminance({ r, g, b }) {
  const f = (c) => {
    c /= 255;
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
}

/**
 * Antwort von /api/plan bzw. /api/stitchfile → Design.
 * @param {object} resp Serverantwort
 * @param {number} limitUnits Grenze je Stich (0,1 mm), falls die Antwort keine nennt (stats.maxStepUnits)
 */
export function decodeDesign(resp, limitUnits) {
  const st = resp.stitches || { n: 0 };
  const n = st.n | 0;
  const xs = int32Of(st.x, n);
  const ys = int32Of(st.y, n);
  const cmd = bytesOf(st.cmd);
  const kind = bytesOf(st.kind);
  const layerCol = bytesOf(st.layer);

  // Erster Durchlauf: Anzahl der Einstiche.
  let needles = 0;
  for (let i = 0; i < n; i++) if (cmd[i] === CMD.STITCH || cmd[i] === CMD.JUMP) needles++;

  const x = new Float32Array(needles);
  const y = new Float32Array(needles);
  const seg = new Uint8Array(needles);
  const block = new Uint16Array(needles);
  // Art (Kind) und Ebene je Einstich, JUMP-Merker: für Sichtbarkeit und „was hat Automatisch gewählt“.
  const nk = new Uint8Array(needles);
  const nl = new Uint8Array(needles);
  const jump = new Uint8Array(needles);
  const pauses = [];
  const blocks = [];

  let j = 0;
  let b = 0;
  let pending = null; // 'color' | 'trim'
  let inChain = true; // Sprünge am Dateianfang und nach Pausen werden von Hand gekurbelt
  let colorChanges = 0;
  let trims = 0;
  let blockStart = 0;

  for (let i = 0; i < n; i++) {
    const c = cmd[i];
    if (c === CMD.END) break;
    if (c === CMD.TRIM) {
      if (pending !== 'color') pending = 'trim';
      trims++;
      continue;
    }
    if (c === CMD.COLOR_CHANGE) {
      pending = 'color';
      colorChanges++;
      if (j > blockStart || blocks.length === 0) {
        blocks.push({ start: blockStart, end: j, index: b });
      }
      b++;
      blockStart = j;
      continue;
    }
    if (c !== CMD.STITCH && c !== CMD.JUMP) continue;

    x[j] = xs[i] / 10;
    y[j] = ys[i] / 10;
    block[j] = b;
    nk[j] = kind[i] ?? KIND.FILL;
    nl[j] = layerCol[i] ?? 0;
    jump[j] = c === CMD.JUMP ? 1 : 0;

    let s;
    if (j === 0) {
      s = SEG.START;
    } else if (pending) {
      s = SEG.PAUSE;
      pauses.push({ at: j, type: pending, block: b });
      pending = null;
      inChain = true;
    } else if (c === CMD.JUMP && inChain) {
      s = SEG.PAUSE;
    } else if (c === CMD.JUMP && runOfJumps(cmd, i, n) >= 3) {
      // Drei und mehr Sprünge nach einem Stich liest das Backend als Schneide-Pause (pyembroidery).
      s = SEG.PAUSE;
      pauses.push({ at: j, type: 'trim', block: b });
      trims++;
      inChain = true;
    } else if (kind[i] === KIND.PAUSE_TRAVEL) {
      s = SEG.PAUSE;
    } else if (kind[i] === KIND.TRAVEL) {
      s = SEG.TRAVEL;
    } else if (kind[i] === KIND.BRIDGE) {
      s = SEG.BRIDGE;
    } else {
      s = SEG.THREAD;
    }
    if (c === CMD.STITCH) inChain = false;
    seg[j] = s;
    j++;
  }
  blocks.push({ start: blockStart, end: j, index: b });

  const threads = (resp.threads || []).map((t, i) => ({
    ...color(t.rgb),
    name: t.name || color(t.rgb).hex,
    layer: t.layer ?? i,
  }));
  // Jeder Farbblock braucht eine Garnfarbe, auch wenn die Datei mehr Blöcke hat als Farben bekannt sind.
  const blockColors = [];
  for (let k = 0; k <= b; k++) blockColors.push(threads[k] || threads[k % Math.max(1, threads.length)] || color('#555555'));

  const design = {
    n: needles,
    x, y, seg, block,
    kind: nk,
    layer: nl,
    jump,
    blocks: blocks.filter((bl) => bl.end > bl.start),
    blockColors,
    threads,
    pauses,
    canvas: resp.canvas || null,
    bbox: bbox(x, y, needles),
    counts: { colorChanges, trims },
  };
  // Die Grenze, mit der der Server geplant bzw. geprüft hat — sonst zählen Übersicht und „Zeigen“ verschieden.
  const serverLimit = resp.stats && resp.stats.maxStepUnits;
  design.local = localStats(design, Number.isInteger(serverLimit) && serverLimit > 0 ? serverLimit : limitUnits);
  return design;
}

function runOfJumps(cmd, i, n) {
  let k = 0;
  while (i + k < n && cmd[i + k] === CMD.JUMP) k++;
  return k;
}

function bbox(x, y, n) {
  if (n === 0) return null;
  let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
  for (let i = 0; i < n; i++) {
    const a = x[i], b = y[i];
    if (a < x0) x0 = a;
    if (a > x1) x1 = a;
    if (b < y0) y0 = b;
    if (b > y1) y1 = b;
  }
  return { x0, y0, x1, y1, w: x1 - x0, h: y1 - y0, cx: (x0 + x1) / 2, cy: (y0 + y1) / 2 };
}

/** Größter Schritt, den ein DST-Datensatz fasst (0,1 mm); EXP/JEF schaffen 127, PES mehr. */
export const MAX_RECORD_UNITS = 121;

/**
 * Größte Bewegung je Stich auf dem 0,1-mm-Raster (wie Machine.maxStepUnits, mit der Formatgrenze).
 * maxStitchMm > 0 („Längster Stich“) begrenzt zusätzlich — es gilt die kleinere Grenze.
 */
export function maxStepUnits(spm, safety = 0.95, maxStitchMm = 0) {
  const tempo = Math.min(MAX_RECORD_UNITS, Math.floor((2250 / Math.max(1, spm)) * 10 * safety + 1e-9));
  return maxStitchMm > 0 ? Math.min(tempo, Math.floor(maxStitchMm * 10 + 1e-9)) : tempo;
}

/**
 * Kennzahlen, die sich aus der Stichfolge selbst ergeben — Rückfall, falls der Server sie
 * (noch) nicht liefert, und Grundlage für Fadenlängen je Farbe.
 * @param {number} limit Grenze je Stich in 0,1 mm (maxStepUnits mit Tempo und Sicherheit der Maschine)
 */
export function localStats(d, limit) {
  const perBlock = new Float64Array(d.blockColors.length);
  let thread = 0, travel = 0, bridge = 0;
  let maxMove = 0, over = 0;
  for (let i = 0; i < d.n; i++) {
    const s = d.seg[i];
    // Fahrten nach Pausen kurbelt man von Hand; sie zählen weder als Faden noch gegen die Grenze.
    if (s === SEG.START || s === SEG.PAUSE) continue;
    const dx = d.x[i] - d.x[i - 1];
    const dy = d.y[i] - d.y[i - 1];
    const len = Math.hypot(dx, dy);
    perBlock[d.block[i]] += len;
    thread += len;
    if (s === SEG.TRAVEL) travel += len;
    else if (s === SEG.BRIDGE) bridge += len;
    const cheb = Math.round(Math.max(Math.abs(dx), Math.abs(dy)) * 10);
    if (cheb > maxMove) maxMove = cheb;
    if (cheb > limit) over++;
  }
  return {
    limitUnits: limit,
    threadMm: thread,
    threadMmPerBlock: Array.from(perBlock),
    travelMm: travel,
    bridgeMm: bridge,
    maxMoveUnits: maxMove,
    movesOverLimit: over,
  };
}

/**
 * Bewegungen über der Grenze je Stich („Sprünge“): Index des Einstichs, zu dem die Bewegung
 * führt, und ihre Länge (Chebyshev, 0,1-mm-Einheiten). Fahrten nach Pausen kurbelt man von Hand.
 */
export function longMoves(d, limitUnits) {
  const out = [];
  for (let i = 1; i < d.n; i++) {
    const s = d.seg[i];
    if (s === SEG.START || s === SEG.PAUSE) continue;
    const cheb = Math.round(Math.max(Math.abs(d.x[i] - d.x[i - 1]), Math.abs(d.y[i] - d.y[i - 1])) * 10);
    if (cheb > limitUnits) out.push({ at: i, units: cheb });
  }
  return out;
}

/** Stichgruppen, nach denen „Automatisch“ beschrieben wird (Fadenlänge in mm je Gruppe). */
export const MIX_KEYS = ['fill', 'satin', 'run', 'outline'];
const MIX_OF_KIND = { [KIND.FILL]: 'fill', [KIND.SATIN]: 'satin', [KIND.RUN]: 'run', [KIND.OUTLINE]: 'outline' };

/**
 * Was wirklich gestickt wird: Fadenlänge je Stichgruppe (Füllung, Satin, Linie, Kontur) für jede
 * Ebene der Analyse. Unterlage, Vernähstiche und Verbindungen zählen nicht — sie sagen nichts
 * über die gewählte Stichart.
 * @returns {Map<number, {fill:number, satin:number, run:number, outline:number, total:number}>}
 */
export function stitchMix(d) {
  const out = new Map();
  if (!d || !d.kind) return out;
  for (let i = 1; i < d.n; i++) {
    const s = d.seg[i];
    if (s !== SEG.THREAD) continue;
    const key = MIX_OF_KIND[d.kind[i]];
    if (!key) continue;
    const len = Math.hypot(d.x[i] - d.x[i - 1], d.y[i] - d.y[i - 1]);
    let m = out.get(d.layer[i]);
    if (!m) out.set(d.layer[i], (m = { fill: 0, satin: 0, run: 0, outline: 0, total: 0 }));
    m[key] += len;
    m.total += len;
  }
  return out;
}

/**
 * Anteile einer Mischung, größte zuerst; Gruppen unter `minShare` fallen weg (außer der größten).
 * @returns {{key:string, share:number}[]}
 */
export function mixShares(m, minShare = 0.12) {
  if (!m || !(m.total > 0)) return [];
  const parts = MIX_KEYS.map((k) => ({ key: k, share: m[k] / m.total })).filter((p) => p.share > 0);
  parts.sort((a, b) => b.share - a.share || MIX_KEYS.indexOf(a.key) - MIX_KEYS.indexOf(b.key));
  return parts.filter((p, i) => i === 0 || p.share >= minShare);
}

/**
 * Wie weit ragen die Einstiche über den Rahmen (abgerundetes Rechteck, mittig auf das Muster
 * gesetzt)? 0 = passt. Geprüft wird jeder Einstich, nicht nur das umschließende Rechteck —
 * ein rundes Motiv passt auch in die abgerundeten Ecken.
 */
export function hoopOverflow(d, hoop) {
  if (!d || !d.bbox || !hoop) return 0;
  const hw = hoop.w / 2, hh = hoop.h / 2;
  const r = Math.min(hoop.r || 0, hw, hh);
  const { cx, cy } = d.bbox;
  let worst = 0;
  for (let i = 0; i < d.n; i++) {
    const px = Math.abs(d.x[i] - cx), py = Math.abs(d.y[i] - cy);
    worst = Math.max(worst, outside(px, py, hw, hh, r));
  }
  return worst;
}

/** Abstand eines Punkts (im ersten Quadranten, relativ zur Mitte) außerhalb des abgerundeten Rechtecks. */
function outside(px, py, hw, hh, r) {
  const ix = hw - r, iy = hh - r;
  if (px > ix && py > iy) return Math.max(0, Math.hypot(px - ix, py - iy) - r);
  return Math.max(0, px - hw, py - hh);
}

/** Überstand eines Rechtecks w×h im Rahmen (Schätzung vor der Planung). */
export function rectOverflow(w, h, hoop) {
  if (!hoop) return 0;
  return outside(w / 2, h / 2, hoop.w / 2, hoop.h / 2, Math.min(hoop.r || 0, hoop.w / 2, hoop.h / 2));
}
