// Kleine Stichbilder für die Kacheln der Sticharten — von Hand gezeichnet, damit man die Wirkung
// erkennt, bevor man rechnet. Alle Striche in currentColor; Maße im viewBox 0 0 64 40.

const W = 64, H = 40;
let clipSeq = 0;

/** Weiche Blob-Form, in die Flächenfüllungen geschnitten werden. */
const BLOB = 'M8 20C8 10 16 5 28 6c9 1 13-3 21-1 8 2 10 9 9 15-1 7-6 13-17 14-10 1-13-3-22-1-8 1-11-6-11-13z';

function rows(step, fn) {
  const out = [];
  for (let k = -H; k <= W + H; k += step) out.push(fn(k));
  return out.join('');
}

function line(x1, y1, x2, y2, extra = '') {
  return `<line x1="${x1.toFixed(1)}" y1="${y1.toFixed(1)}" x2="${x2.toFixed(1)}" y2="${y2.toFixed(1)}"${extra}/>`;
}

function poly(points) {
  return `<polyline points="${points.map((p) => `${p[0].toFixed(1)},${p[1].toFixed(1)}`).join(' ')}"/>`;
}

/** Diagonale Reihen mit versetzten Einstichen (Lücken). */
function diagonal(angleDeg, step, dash) {
  const a = (angleDeg * Math.PI) / 180;
  const dx = Math.cos(a), dy = -Math.sin(a);
  const nx = -dy, ny = dx;
  let i = 0;
  return rows(step, (k) => {
    const cx = 32 + nx * (k - 32), cy = 20 + ny * (k - 32);
    const off = ((i++ % 4) * dash) / 4;
    return line(cx - dx * 60, cy - dy * 60, cx + dx * 60, cy + dy * 60, ` stroke-dasharray="${dash - 1.4} 1.4" stroke-dashoffset="${off.toFixed(1)}"`);
  });
}

function wavy(step, fn) {
  const out = [];
  for (let y = -4; y <= H + 4; y += step) {
    const pts = [];
    for (let x = -2; x <= W + 2; x += 2) pts.push([x, y + fn(x, y)]);
    out.push(poly(pts));
  }
  return out.join('');
}

const DRAW = {
  tatami: () => diagonal(35, 3.6, 9),
  cross: () => diagonal(45, 5, 40) + diagonal(135, 5, 40),
  wave: () => wavy(3.8, (x) => 2.6 * Math.sin((x / 64) * Math.PI * 4)),
  zigzag: () =>
    wavy(3.8, (x) => {
      const t = ((x / 16) % 1 + 1) % 1;
      return (t < 0.5 ? t * 4 - 1 : 3 - t * 4) * 2.4;
    }),
  noise: () => wavy(3.6, (x, y) => 3.2 * Math.sin(x / 9 + y / 7) + 1.6 * Math.sin(x / 4.5 - y / 11)),
  concentric: () => {
    const out = [];
    for (let k = 0; k < 6; k++) {
      const i = 3 + k * 3.2;
      out.push(`<rect x="${(4 + i).toFixed(1)}" y="${(i - 1).toFixed(1)}" width="${(56 - 2 * i).toFixed(1)}" height="${(42 - 2 * i).toFixed(1)}" rx="${Math.max(1, 12 - k * 1.7).toFixed(1)}"/>`);
    }
    return out.join('');
  },
  spiral: () => {
    const pts = [];
    for (let t = 0; t < 26; t += 0.12) {
      const r = 1 + t * 0.92;
      pts.push([32 + Math.cos(t) * r * 1.55, 20 + Math.sin(t) * r]);
    }
    return poly(pts);
  },
};

function areaSvg(key) {
  const id = `pc${++clipSeq}`;
  return (
    `<defs><clipPath id="${id}"><path d="${BLOB}"/></clipPath></defs>` +
    `<path d="${BLOB}" class="pat-shape"/>` +
    `<g clip-path="url(#${id})" class="pat-stitch">${DRAW[key]()}</g>`
  );
}

function satinSvg() {
  // Geschwungene Säule, Stiche quer von Kante zu Kante.
  const out = [];
  const c = (t) => [8 + t * 48, 20 + 9 * Math.sin(t * Math.PI * 1.6 - 0.6)];
  for (let t = 0; t <= 1.0001; t += 0.034) {
    const [x, y] = c(t);
    const [x2, y2] = c(Math.min(1, t + 0.01));
    let tx = x2 - x, ty = y2 - y;
    const L = Math.hypot(tx, ty) || 1;
    tx /= L;
    ty /= L;
    const w = 5.2;
    const flip = Math.round(t / 0.034) % 2 ? 1 : -1;
    out.push(line(x - ty * w + tx * 0.6 * flip, y + tx * w + ty * 0.6 * flip, x + ty * w - tx * 0.6 * flip, y - tx * w - ty * 0.6 * flip));
  }
  return `<g class="pat-stitch pat-satin">${out.join('')}</g>`;
}

function centerlineSvg() {
  return (
    '<path d="M6 30C14 30 14 10 24 10s8 22 18 22 8-18 16-18" class="pat-ghost"/>' +
    '<path d="M6 30C14 30 14 10 24 10s8 22 18 22 8-18 16-18" class="pat-run"/>'
  );
}

function outlineSvg() {
  return `<path d="${BLOB}" class="pat-run"/>`;
}

function noneSvg() {
  return `<path d="${BLOB}" class="pat-shape pat-none"/><line x1="14" y1="34" x2="50" y2="6" class="pat-slash"/>`;
}

function autoSvg() {
  // Drei Zonen wie die Automatik: breite Fläche = Reihen, schmaler Streifen = Satin, Strich = Linie.
  const id = `pc${++clipSeq}`;
  const wide = 'M5 9c4-4 13-4 16 0 3 4 2 20-2 23-4 3-11 2-13-2-2-4-3-17-1-21z';
  const rowsInside = [];
  for (let k = 0; k < 14; k++) rowsInside.push(line(0, 4 + k * 3, 26, -6 + k * 3, ' stroke-dasharray="7 1.3"'));
  const satin = [];
  for (let x = 27; x <= 42; x += 1.3) satin.push(line(x, 13, x + 1.1, 27));
  return (
    `<defs><clipPath id="${id}"><path d="${wide}"/></clipPath></defs>` +
    `<path d="${wide}" class="pat-shape"/><g clip-path="url(#${id})" class="pat-stitch">${rowsInside.join('')}</g>` +
    `<g class="pat-stitch pat-satin">${satin.join('')}</g>` +
    '<path d="M46 30c3-10 7-18 13-20" class="pat-run"/>'
  );
}

/** SVG-Markup für eine Stichart (Schlüssel wie FillType.key). */
export function patternSvg(key) {
  let body;
  if (DRAW[key]) body = areaSvg(key);
  else if (key === 'satin') body = satinSvg();
  else if (key === 'centerline') body = centerlineSvg();
  else if (key === 'outline') body = outlineSvg();
  else if (key === 'none') body = noneSvg();
  else body = autoSvg();
  return `<svg viewBox="0 0 ${W} ${H}" class="pat" aria-hidden="true" focusable="false">${body}</svg>`;
}
