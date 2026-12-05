// Rechte Spalte „Übersicht“: große Zahlen, Sprung-Status, Warnungen, Größe/Rahmen, Garnliste, Hinweise.
// Zahlen kommen bevorzugt aus den Statistiken des Servers; fehlen sie, rechnet die Oberfläche sie
// aus der Stichfolge nach (Fadenlänge, längster Stich, Pausen) — die Anzeige bleibt so nie leer.
// Die Zahlen rund um Verbindungen und Pausen sind anklickbar: sie zeigen die Stellen im Bild.

import { h, icon } from './controls.js';
import * as fmt from './format.js';

function pick(obj, ...keys) {
  if (!obj) return undefined;
  for (const k of keys) if (obj[k] !== undefined && obj[k] !== null) return obj[k];
  return undefined;
}

function kpi(label, value, unit, sub, action) {
  const v = h('span', { class: 'kpi-v' }, value, unit ? h('small', {}, unit) : null);
  const body = [h('span', { class: 'kpi-k' }, label), v, sub ? h('span', { class: 'kpi-sub' }, sub) : null];
  if (!action) return h('div', { class: 'kpi' }, body);
  return h('button', { type: 'button', class: 'kpi kpi--link', title: action.title, onclick: action.run }, body);
}

/** Dauer als [Zahl, Einheit] für eine große Anzeige: „45 s“, „20 min“, „1:05 h“. */
export function durationParts(sec) {
  if (sec < 60) return [String(Math.round(sec)), 's'];
  const m = Math.round(sec / 60);
  if (m < 60) return [String(m), 'min'];
  return [`${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}`, 'h'];
}

function note(kind, text) {
  const ic = { warn: 'warn', error: 'warn', ok: 'check', info: 'info' }[kind] || 'info';
  return h('li', { class: `note ${kind === 'info' ? '' : `is-${kind}`}` }, icon(ic), h('span', {}, text));
}

/** Kleiner Textknopf in einer Zeile der Übersicht („… mm sichtbar“ → Stellen zeigen). */
function linkBtn(content, title, run, pressed) {
  return h('button', { type: 'button', class: 'ov-link', title, 'aria-pressed': pressed === undefined ? null : String(pressed), onclick: run }, content);
}

const plural = (n, one, many) => `${fmt.int(n)} ${n === 1 ? one : many}`;

export function renderOverview(root, A) {
  const d = A.design;
  const out = [];
  if (!d) {
    out.push(...analysisOnly(A));
    root.replaceChildren(...out);
    return;
  }
  if (d.n === 0) {
    root.replaceChildren(...nothingToStitch(A));
    return;
  }
  const st = A.designStats || {};
  const L = d.local;
  const spm = A.get('machine.spm');
  const needles = pick(st, 'needles') ?? d.n;
  const colorChanges = pick(st, 'colorChanges') ?? d.counts.colorChanges;
  const trims = pick(st, 'trims') ?? d.counts.trims;
  const threadMm = pick(st, 'threadMm') ?? L.threadMm;
  const seconds = (needles * 60) / spm;
  const isFile = A.mode === 'file';

  out.push(
    h(
      'div',
      { class: 'kpis' },
      kpi('Stiche', fmt.int(needles)),
      kpi('Dauer', ...durationParts(seconds), `bei ${fmt.int(spm)}/min`),
      kpi('Faden', fmt.num(threadMm / 1000, threadMm < 10000 ? 1 : 0), 'm'),
      kpi(
        'Farbwechsel',
        fmt.int(colorChanges),
        null,
        plural(d.blocks.length, 'Garnfarbe', 'Garnfarben'),
        colorChanges ? { title: 'Die Farbwechsel nacheinander im Bild zeigen', run: () => A.explore('pauses', 'color') } : null,
      ),
      kpi(
        'Schneide-Pausen',
        fmt.int(trims),
        null,
        trims ? 'Faden schneiden' : 'keine',
        trims ? { title: 'Die Schneide-Pausen nacheinander im Bild zeigen', run: () => A.explore('pauses', 'trim') } : null,
      ),
    ),
  );

  // Sprung-Status: auf dieser Maschine wird jeder Punkt genäht — ein „Sprung“ ist eine Bewegung,
  // die die Maschine nicht als Stich schafft. Bei Stickdateien zählt, wie das Backend liest (Prüfbericht).
  const limitUnits = L.limitUnits;
  const report = isFile ? A.file.report : null;
  const jumps = pick(report, 'movesOverLimit') ?? pick(st, 'movesOverLimit') ?? L.movesOverLimit;
  const maxUnits = pick(st, 'maxMoveUnits') ?? L.maxMoveUnits;
  const con = pick(st, 'connectorMm') || null;
  // Zeilen des Kastens; anklickbare Zeilen zeigen die Stellen im Bild.
  const row = (label, value, action) => {
    const body = [h('span', { class: 'jr-k' }, label), h('span', { class: 'jr-v' }, value)];
    if (!action) return h('div', { class: 'jump-row' }, body);
    return h('button', { type: 'button', class: 'jump-row is-link', title: action.title, 'aria-pressed': String(!!action.on), onclick: action.run }, body, icon('chevron', 'icon jr-go'));
  };
  const lines = [];
  if (isFile) {
    // Fremde Dateien sagen nicht, welcher Faden Verbindung ist — Brücken sind genähte Sprünge.
    lines.push(h('div', { class: 'jump-row', title: 'Genähte Verbindungen zwischen Teilen — sie bleiben sichtbar.' }, h('span', { class: 'jr-k' }, 'Brücken'), h('span', { class: 'jr-v' }, h('b', {}, fmt.length(L.bridgeMm)))));
  } else {
    const vis = A.vis;
    const hidden = vis ? vis.hiddenMm : Number(con?.hidden ?? L.travelMm) || 0;
    const visible = vis ? vis.onTopMm + vis.bareMm : con && con.hidden !== undefined ? (Number(con.onTop) || 0) + (Number(con.bare) || 0) : L.bridgeMm;
    const spots = vis ? vis.spots.length : null;
    lines.push(h('div', { class: 'jump-cap' }, 'Verbindungen zwischen den Nähten'));
    lines.push(
      row('verdeckt', h('b', {}, fmt.length(hidden)), {
        title: A.view.connectors ? 'Verbindungen wieder ausblenden (V)' : 'Liegen unter später gestickten Stichen und sind nicht zu sehen. Klicken zeigt alle Verbindungen im Bild (V).',
        on: A.view.connectors,
        run: () => A.toggleConnectors(),
      }),
    );
    lines.push(
      row(
        spots ? `sichtbar · ${plural(spots, 'Stelle', 'Stellen')}` : 'sichtbar',
        h('b', {}, fmt.length(visible)),
        visible >= 0.05 ? { title: 'Die sichtbaren Verbindungen im Bild zeigen — längste zuerst, eine nach der anderen', on: A.explorer?.type === 'visible', run: () => A.explore('visible') } : null,
      ),
    );
  }
  lines.push(h('div', { class: 'jump-line' }, 'Längster Stich ', h('b', {}, `${fmt.num(maxUnits / 10, 1)} mm`), ` (Grenze ${fmt.num(limitUnits / 10, 1)} mm)`));
  const title = jumps ? `${plural(jumps, 'Sprung', 'Sprünge')} — zu lang für die Maschine` : '0 Sprünge — alles genäht';
  out.push(
    h(
      'div',
      { class: `jump ${jumps ? 'is-bad' : ''}` },
      h('div', { class: 'jump-title' }, icon(jumps ? 'warn' : 'check'), h('span', {}, title), jumps ? linkBtn('Zeigen', 'Die zu langen Bewegungen im Bild zeigen, eine nach der anderen', () => A.explore('jumps'), A.explorer?.type === 'jumps') : null),
      lines,
    ),
  );

  // Warnungen gleich hier oben (auch bei kleinem Fenster sichtbar); Prüfung bei Stickdateien.
  const warnings = (A.planWarnings || []).map((x) => A.humanize(x));
  if (isFile) {
    const probs = A.fileCheck || [];
    out.push(h('div', { class: 'ov-sec' }, h('h3', { class: 'ov-sec-title' }, 'Prüfung für die eigene Maschine'), h('ul', { class: 'notes' }, probs.length ? probs.map((p) => note('error', p)) : [note('ok', 'Datei geprüft: keine Probleme.')])));
  }
  if (warnings.length) out.push(h('ul', { class: 'notes' }, warnings.map((x) => note('warn', x))));

  // Größe und Rahmen
  const fit = A.hoopFit();
  const w = pick(st, 'designWidthMm') ?? (d.bbox ? d.bbox.w : 0);
  const hh = pick(st, 'designHeightMm') ?? (d.bbox ? d.bbox.h : 0);
  out.push(
    h(
      'div',
      { class: 'ov-sec' },
      h('h3', { class: 'ov-sec-title' }, 'Größe & Rahmen'),
      h(
        'dl',
        { class: 'facts' },
        h('dt', {}, 'Größe'),
        h('dd', {}, `${fmt.num(w, 1)} × ${fmt.num(hh, 1)} mm`),
        h('dt', {}, 'Rahmen'),
        h('dd', { title: A.get('machine.hoopName') }, A.get('machine.hoopName')),
        h('dt', {}, 'Passt?'),
        h('dd', { class: fit.state === 'over' ? 'is-over' : fit.state === 'ok' ? 'is-ok' : '' }, fit.long || fit.text),
      ),
    ),
  );

  // Garnfarben in Stickreihenfolge, mit der Stichart, die wirklich gestickt wird
  const items = d.blocks.map((bl, i) => {
    const c = d.blockColors[bl.index];
    const mm = L.threadMmPerBlock[bl.index] || 0;
    const n = bl.end - bl.start;
    const kinds = isFile ? '' : A.blockKinds(bl);
    return h(
      'li',
      { class: 'thread' },
      h('span', { class: 'thread-no' }, String(i + 1)),
      h('span', { class: 'thread-sw', style: { '--c': c.hex } }),
      h('span', { class: 'thread-name', title: c.hex }, A.threadLabel(c, bl)),
      h('span', { class: 'thread-meta' }, `${fmt.int(n)} St. · ${fmt.num(mm / 1000, 1)} m`),
      kinds ? h('span', { class: 'thread-kinds' }, kinds) : null,
    );
  });
  out.push(h('div', { class: 'ov-sec' }, h('h3', { class: 'ov-sec-title' }, 'Garnfarben in Stickreihenfolge'), h('ol', { class: 'threads' }, items)));

  const notes = (A.planNotes || []).map((x) => A.humanize(x));
  if (notes.length) out.push(h('div', { class: 'ov-sec' }, h('h3', { class: 'ov-sec-title' }, 'Hinweise'), h('ul', { class: 'notes' }, notes.map((x) => note('info', x)))));
  const t = A.timingText();
  if (t) out.push(h('p', { class: 'timings' }, t));
  root.replaceChildren(...out);
}

/** Alle Ebenen ausgelassen oder „Nicht sticken“: ehrlich sagen, statt Nullen zu zeigen. */
function nothingToStitch(A) {
  return [
    h('div', { class: 'jump is-empty' }, h('div', { class: 'jump-title' }, icon('info'), h('span', {}, 'Nichts zu sticken')), h('div', { class: 'jump-line' }, 'Alle Ebenen sind ausgeblendet oder stehen auf „Nicht sticken“. Das Auge in der Ebenenliste oder eine andere Stichart ändert das.')),
    ...((A.planWarnings || []).length ? [h('ul', { class: 'notes' }, A.planWarnings.map((x) => note('warn', A.humanize(x))))] : []),
  ];
}

/** Ohne Stiche (Fehler oder noch kein Bild): was die Analyse schon weiß. */
function analysisOnly(A) {
  const a = A.analysis;
  if (!a) {
    return [h('p', { class: 'ov-empty' }, A.image ? 'Wird berechnet …' : 'Sobald ein Bild geöffnet ist, stehen hier Stichzahl, Dauer, Garnverbrauch und ob alles ohne Sprünge genäht werden kann.')];
  }
  const fit = A.hoopFit();
  const c = a.canvas;
  const out = [
    h(
      'div',
      { class: 'ov-sec' },
      h('h3', { class: 'ov-sec-title' }, 'Bild erkannt'),
      h(
        'dl',
        { class: 'facts' },
        h('dt', {}, 'Größe'),
        h('dd', {}, `${fmt.num(c.widthMm, 1)} × ${fmt.num(c.heightMm, 1)} mm`),
        h('dt', {}, 'Farben'),
        h('dd', {}, `${a.layers.length} · ${a.modeUsed === 'mono' ? 'einfarbig' : 'mehrfarbig'}`),
        h('dt', {}, 'Rahmen'),
        h('dd', { class: fit.state === 'over' ? 'is-over' : fit.state === 'ok' ? 'is-ok' : '' }, fit.long || fit.text),
      ),
    ),
  ];
  const notes = [];
  if (A.planError) notes.push(note(A.planErrorKind || 'warn', A.planError));
  for (const n of a.notes || []) notes.push(note('info', A.humanize(n)));
  if (notes.length) out.push(h('div', { class: 'ov-sec' }, h('h3', { class: 'ov-sec-title' }, 'Hinweise'), h('ul', { class: 'notes' }, notes)));
  return out;
}
