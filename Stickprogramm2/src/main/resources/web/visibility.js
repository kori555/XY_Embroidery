// Sichtbarkeit der Verbindungen — dieselben Regeln wie stick.plan.Visibility auf dem Server, damit
// die Stellen, die man hier ansieht, genau die „… mm sichtbar“ der Übersicht ergeben.
//
// Zeitraster aus 0,1-mm-Zellen (Mitten auf dem Dateiraster). Jeder Nahtstich stempelt die Zellen,
// die sein 0,4 mm breiter Faden deckt, mit seinem Index — der späteste gewinnt. Dann wird jede
// Verbindung alle 0,05 mm abgetastet: verdeckt (später wird darüber genäht), obenauf (nur früher
// genäht — liegt auf fertiger Stickerei) oder blank (nie genäht — liegt auf dem Stoff). Dazu die
// Ausnahmen „Anschluss“ (erste 0,3 mm nach einer Naht) und „Sprenkel“ (Lücken bis 0,4 mm).
//
// Läuft als Modul im Hauptfenster oder als Worker (dann blockiert auch ein großes Muster nichts).

export const HIDDEN = 0;
export const ON_TOP = 1;
export const BARE = 2;
/** Werte je Stück in `pieces`: ax, ay, bx, by, Klasse, Art (Kind), Einstich am Ende der Strecke. */
export const PIECE = 7;

const TRAVEL = 5;
const BRIDGE = 6;
const PAUSE_TRAVEL = 8;
const CELL_MM = 0.1;
const THREAD_R = 0.2;
const JUNCTION_MM = THREAD_R + CELL_MM;
const SPECK_MM = 2 * THREAD_R;
const STEP_MM = CELL_MM / 2;
const MARGIN_MM = 1.0;
const MAX_CELLS = 16e6;
const EPS = 1e-9;

const isConnector = (k) => k === TRAVEL || k === BRIDGE || k === PAUSE_TRAVEL;

/** Raster über die Einstiche plus Rand; Zellmitten auf Vielfachen der Zellgröße. */
function raster(xs, ys, n) {
  let bx0 = Infinity, by0 = Infinity, bx1 = -Infinity, by1 = -Infinity;
  for (let i = 0; i < n; i++) {
    if (xs[i] < bx0) bx0 = xs[i];
    if (xs[i] > bx1) bx1 = xs[i];
    if (ys[i] < by0) by0 = ys[i];
    if (ys[i] > by1) by1 = ys[i];
  }
  let cell = CELL_MM;
  const area = (bx1 - bx0 + 2 * MARGIN_MM) * (by1 - by0 + 2 * MARGIN_MM);
  if (area / (cell * cell) > MAX_CELLS) cell = CELL_MM * Math.ceil(Math.sqrt(area / MAX_CELLS) / CELL_MM);
  const i0 = Math.floor((bx0 - MARGIN_MM) / cell);
  const j0 = Math.floor((by0 - MARGIN_MM) / cell);
  const w = Math.ceil((bx1 + MARGIN_MM) / cell) - i0 + 1;
  const h = Math.ceil((by1 + MARGIN_MM) / cell) - j0 + 1;
  return { x0: (i0 - 0.5) * cell, y0: (j0 - 0.5) * cell, cell, w, h };
}

function cellIndex(g, x, y) {
  const i = Math.floor((x - g.x0) / g.cell);
  const j = Math.floor((y - g.y0) / g.cell);
  return i >= 0 && j >= 0 && i < g.w && j < g.h ? j * g.w + i : -1;
}

/** Jede Zelle, deren Mitte höchstens r von der Strecke a–b liegt, bekommt `time` (zeilenweise). */
function capsule(g, last, time, ax, ay, bx, by, r) {
  const rr = r + EPS;
  const cell = g.cell;
  const j0 = Math.max(0, Math.ceil((Math.min(ay, by) - rr - g.y0) / cell - 0.5));
  const j1 = Math.min(g.h - 1, Math.floor((Math.max(ay, by) + rr - g.y0) / cell - 0.5));
  const dx = bx - ax, dy = by - ay;
  const len2 = dx * dx + dy * dy;
  const len = Math.sqrt(len2);
  for (let j = j0; j <= j1; j++) {
    const sy = g.y0 + (j + 0.5) * cell - ay;
    let lo = Infinity, hi = -Infinity;
    const ca = rr * rr - sy * sy;
    if (ca >= 0) {
      const s = Math.sqrt(ca);
      lo = ax - s;
      hi = ax + s;
    }
    const sb = sy - dy;
    const cb = rr * rr - sb * sb;
    if (cb >= 0) {
      const s = Math.sqrt(cb);
      lo = Math.min(lo, bx - s);
      hi = Math.max(hi, bx + s);
    }
    if (len2 > 0) {
      let mLo = -Infinity, mHi = Infinity;
      if (dx !== 0) {
        const u = (-sy * dy) / dx, v = (len2 - sy * dy) / dx;
        mLo = ax + Math.min(u, v);
        mHi = ax + Math.max(u, v);
      } else if (sy * dy < 0 || sy * dy > len2) {
        mLo = Infinity;
      }
      if (dy !== 0) {
        const u = (sy * dx - rr * len) / dy, v = (sy * dx + rr * len) / dy;
        mLo = Math.max(mLo, ax + Math.min(u, v));
        mHi = Math.min(mHi, ax + Math.max(u, v));
      } else if (Math.abs(sy) > rr) {
        mLo = Infinity;
      }
      if (mLo <= mHi) {
        lo = Math.min(lo, mLo);
        hi = Math.max(hi, mHi);
      }
    }
    if (lo > hi) continue;
    const i0 = Math.max(0, Math.ceil((lo - g.x0) / cell - 0.5));
    const i1 = Math.min(g.w - 1, Math.floor((hi - g.x0) / cell - 0.5));
    if (i0 <= i1) last.fill(time, j * g.w + i0, j * g.w + i1 + 1);
  }
}

/**
 * Verbindungen einer Stichfolge einteilen.
 * @param {{n:number, x:ArrayLike<number>, y:ArrayLike<number>, kind:ArrayLike<number>, jump:ArrayLike<number>}} d
 *   nur Einstiche; x/y in mm (auf 0,1 mm), kind je Einstich, jump = 1 für JUMP-Datensätze
 * @returns {{hiddenMm:number, onTopMm:number, bareMm:number, pauseMm:number, longestVisibleMm:number,
 *   pieces: Float32Array, spots: object[]}} pieces: je 7 Werte ax, ay, bx, by, Klasse, Art, Einstich;
 *   spots: zusammenhängend sichtbare Stücke (nur Verbindung und Brücke), längste zuerst
 */
export function classify(d) {
  const n = d.n | 0;
  const res = { hiddenMm: 0, onTopMm: 0, bareMm: 0, pauseMm: 0, longestVisibleMm: 0, pieces: new Float32Array(0), spots: [] };
  if (n < 2) return res;
  // Auf das 0,1-mm-Raster zurückrunden: Float32 aus der Übertragung trifft die Zellgrenzen sonst knapp anders.
  const xs = new Float64Array(n), ys = new Float64Array(n);
  for (let i = 0; i < n; i++) {
    xs[i] = Math.round(d.x[i] * 10) / 10;
    ys[i] = Math.round(d.y[i] * 10) / 10;
  }
  const g = raster(xs, ys, n);
  const last = new Int32Array(g.w * g.h).fill(-1);
  for (let i = 1; i < n; i++) {
    if (!d.jump[i] && !isConnector(d.kind[i])) capsule(g, last, i, xs[i - 1], ys[i - 1], xs[i], ys[i], THREAD_R);
  }

  const pieces = [];
  let cls = new Uint8Array(1024), step = new Float64Array(1024);
  let segFrom = [], segTo = [], first = [0];
  let junction = false, jx = 0, jy = 0;
  let run = 0;

  const grow = (need) => {
    if (need <= cls.length) return;
    const cap = Math.max(need, cls.length * 2);
    const c2 = new Uint8Array(cap), s2 = new Float64Array(cap);
    c2.set(cls);
    s2.set(step);
    cls = c2;
    step = s2;
  };

  const sample = (a, b) => {
    const ax = xs[a], ay = ys[a], dx = xs[b] - ax, dy = ys[b] - ay;
    const len = Math.hypot(dx, dy);
    const m = Math.max(1, Math.ceil(len / STEP_MM - 1e-9));
    const base = first[first.length - 1];
    grow(base + m);
    segFrom.push(a);
    segTo.push(b);
    first.push(base + m);
    for (let q = 0; q < m; q++) {
      const t = (q + 0.5) / m;
      const px = ax + dx * t, py = ay + dy * t;
      const c = cellIndex(g, px, py);
      let k = c < 0 || last[c] < 0 ? BARE : last[c] > b ? HIDDEN : ON_TOP;
      if (k === ON_TOP && junction && Math.hypot(px - jx, py - jy) <= JUNCTION_MM) k = HIDDEN;
      cls[base + q] = k;
      step[base + q] = len / m;
    }
  };

  const flush = () => {
    const segs = segFrom.length;
    if (!segs) return;
    const total = first[segs];
    run = 0;
    // Sprenkel: sichtbare Stücke bis 0,4 mm, beidseits verdeckt, gelten als verdeckt.
    for (let q = 0; q < total; ) {
      if (cls[q] === HIDDEN) {
        q++;
        continue;
      }
      const a = q;
      let l = 0;
      while (q < total && cls[q] !== HIDDEN) l += step[q++];
      if (a > 0 && q < total && l <= SPECK_MM + 1e-9) cls.fill(HIDDEN, a, q);
    }
    let spot = null;
    const endSpot = () => {
      if (spot) res.spots.push(spot);
      spot = null;
    };
    for (let s = 0; s < segs; s++) {
      const from = segFrom[s], to = segTo[s];
      const kind = d.kind[to];
      const counts = kind === TRAVEL || kind === BRIDGE;
      const q0 = first[s], q1 = first[s + 1], m = q1 - q0;
      const ax = xs[from], ay = ys[from], dx = xs[to] - ax, dy = ys[to] - ay;
      let start = q0;
      for (let q = q0; q < q1; q++) {
        const c = cls[q];
        if (!counts) res.pauseMm += step[q];
        else if (c === HIDDEN) res.hiddenMm += step[q];
        else if (c === ON_TOP) res.onTopMm += step[q];
        else res.bareMm += step[q];
        run = counts && c !== HIDDEN ? run + step[q] : 0;
        if (run > res.longestVisibleMm) res.longestVisibleMm = run;
        if (q + 1 === q1 || cls[q + 1] !== c) {
          const t0 = (start - q0) / m, t1 = (q + 1 - q0) / m;
          const p = [ax + dx * t0, ay + dy * t0, ax + dx * t1, ay + dy * t1, c, counts ? kind : PAUSE_TRAVEL, to];
          pieces.push(p);
          if (counts && c !== HIDDEN) {
            if (!spot) spot = { len: 0, bare: 0, onTop: 0, bridge: 0, entry: to, entryEnd: to, pieces: [] };
            const l = step[q] * (q + 1 - start);
            spot.len += l;
            if (c === BARE) spot.bare += l;
            else spot.onTop += l;
            if (kind === BRIDGE) spot.bridge += l;
            spot.entryEnd = to;
            spot.pieces.push(p);
          } else endSpot();
          start = q + 1;
        }
      }
    }
    endSpot();
    segFrom = [];
    segTo = [];
    first = [0];
  };

  let prevSeam = false;
  for (let i = 0; i < n; i++) {
    if (i > 0 && isConnector(d.kind[i])) {
      if (!segFrom.length) {
        junction = prevSeam;
        jx = xs[i - 1];
        jy = ys[i - 1];
      }
      sample(i - 1, i);
    } else {
      flush();
      prevSeam = i > 0 && !d.jump[i];
    }
  }
  flush();

  const flat = new Float32Array(pieces.length * PIECE);
  pieces.forEach((p, k) => flat.set(p, k * PIECE));
  res.pieces = flat;
  for (const s of res.spots) {
    let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
    for (const p of s.pieces) {
      x0 = Math.min(x0, p[0], p[2]);
      y0 = Math.min(y0, p[1], p[3]);
      x1 = Math.max(x1, p[0], p[2]);
      y1 = Math.max(y1, p[1], p[3]);
    }
    s.bbox = { x0, y0, x1, y1 };
  }
  res.spots.sort((a, b) => b.len - a.len || a.entry - b.entry);
  return res;
}

// Als Worker: Stichfolge empfangen, Ergebnis zurückschicken (Stücke als übertragbarer Puffer).
if (typeof WorkerGlobalScope !== 'undefined' && self instanceof WorkerGlobalScope) {
  self.onmessage = (e) => {
    const { id, d } = e.data;
    const r = classify(d);
    self.postMessage({ id, r }, [r.pieces.buffer]);
  };
}
