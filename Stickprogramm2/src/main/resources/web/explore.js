// Stellen, die man sich einzeln ansehen kann: sichtbare Verbindungen, zu lange Bewegungen
// („Sprünge“) und Pausen. Jede Stelle bringt ihre Lage (bbox, mm) und die Linien mit, die die
// Vorschau hervorhebt — rein rechnerisch, ohne Oberfläche, damit es sich prüfen lässt.

import { SEG, longMoves } from './stitchdata.js';
import { BARE } from './visibility.js';

function box(pts) {
  let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
  for (const [x, y] of pts) {
    x0 = Math.min(x0, x);
    y0 = Math.min(y0, y);
    x1 = Math.max(x1, x);
    y1 = Math.max(y1, y);
  }
  return { x0, y0, x1, y1 };
}

/**
 * @param d Design (decodeDesign)
 * @param vis Ergebnis von visibility.classify oder null (dann für 'visible' → null = „noch nicht da“)
 * @param type 'visible' | 'jumps' | 'pauses'
 * @param filter bei Pausen: 'color' | 'trim' | null (alle)
 * @returns {object[] | null} je Stelle {bbox, lines: [[ax, ay, bx, by, farbe]], entry, …}
 */
export function exploreItems(d, vis, type, filter = null) {
  if (!d) return [];
  if (type === 'visible') {
    if (!vis) return null;
    return vis.spots.map((s) => ({
      bbox: s.bbox,
      lines: s.pieces.map((p) => [p[0], p[1], p[2], p[3], p[4] === BARE ? 'bare' : 'ontop']),
      len: s.len,
      bare: s.bare,
      onTop: s.onTop,
      bridge: s.bridge > s.len / 2,
      entry: s.entry,
    }));
  }
  if (type === 'jumps') {
    // Direkt aufeinanderfolgende zu lange Bewegungen sind eine Stelle (etwa eine ganze Kette).
    const out = [];
    for (const m of longMoves(d, d.local.limitUnits)) {
      const line = [d.x[m.at - 1], d.y[m.at - 1], d.x[m.at], d.y[m.at], 'jump'];
      const last = out[out.length - 1];
      if (last && last.entryEnd === m.at - 1) {
        last.lines.push(line);
        last.units = Math.max(last.units, m.units);
        last.count++;
        last.entryEnd = m.at;
      } else out.push({ lines: [line], units: m.units, count: 1, entry: m.at, entryEnd: m.at });
    }
    for (const it of out) it.bbox = box(it.lines.flatMap((l) => [[l[0], l[1]], [l[2], l[3]]]));
    return out;
  }
  // Pausen: vom Halt bis dahin, wo nach dem Kurbeln weitergestickt wird.
  return d.pauses
    .filter((p) => !filter || p.type === filter)
    .map((p) => {
      let j = p.at;
      while (j + 1 < d.n && d.seg[j + 1] === SEG.PAUSE) j++;
      const pts = [];
      for (let i = Math.max(0, p.at - 1); i <= j; i++) pts.push([d.x[i], d.y[i]]);
      const lines = [];
      for (let i = 1; i < pts.length; i++) lines.push([pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1], 'pause']);
      return { bbox: box(pts), lines, marker: p.type, at: pts[pts.length - 1], pause: p, entry: p.at };
    });
}
