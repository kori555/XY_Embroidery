// Selbsttest der rechnenden Teile der Oberfläche (selftest.html). Läuft ohne Server in jedem
// Browser; das Ergebnis steht auf der Seite und in window.selftest = {passed, failed, results}.

import * as fmt from './format.js';
import { decodeDesign, localStats, longMoves, stitchMix, mixShares, maxStepUnits, MAX_RECORD_UNITS, SEG, KIND } from './stitchdata.js';
import { classify, HIDDEN, ON_TOP, BARE, PIECE } from './visibility.js';
import { exploreItems } from './explore.js';
import { colorName, uniqueNames, matchOverride, LayerList } from './layers.js';
import { ApiError } from './api.js';
import { durationParts } from './overview.js';
import { exportFileName, dispositionName, ExportDialog } from './exportdlg.js';
import { mergeProfile } from './profiles.js';
import { ownsPageKeys, h } from './controls.js';

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail: ok ? '' : String(detail) });
}
const near = (a, b, eps = 1e-6) => Math.abs(a - b) <= eps;
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

// ------------------------------------------------------------------ Hilfen

const CMD = { STITCH: 0, JUMP: 1, TRIM: 2, COLOR_CHANGE: 3, END: 4 };

function b64(bytes) {
  let s = '';
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s);
}

/** Serverantwort wie /api/plan aus Datensätzen [x, y, cmd, kind, layer] (mm). */
function planResponse(recs, threads = []) {
  const n = recs.length;
  const xs = new Int32Array(n), ys = new Int32Array(n);
  const cmd = new Uint8Array(n), kind = new Uint8Array(n), layer = new Uint8Array(n);
  recs.forEach(([x, y, c, k, l], i) => {
    xs[i] = Math.round(x * 10);
    ys[i] = Math.round(y * 10);
    cmd[i] = c;
    kind[i] = k ?? 0;
    layer[i] = l ?? 0;
  });
  return { stitches: { n, x: b64(new Uint8Array(xs.buffer)), y: b64(new Uint8Array(ys.buffer)), cmd: b64(cmd), kind: b64(kind), layer: b64(layer) }, threads };
}

/** Nur Einstiche für visibility.classify: [x, y, kind, jump?]. */
function needles(pts) {
  return {
    n: pts.length,
    x: Float32Array.from(pts.map((p) => p[0])),
    y: Float32Array.from(pts.map((p) => p[1])),
    kind: Uint8Array.from(pts.map((p) => p[2])),
    jump: Uint8Array.from(pts.map((p) => (p[3] ? 1 : 0))),
  };
}

// ------------------------------------------------------------------ Zahlen

check('fmt.num deutsch', fmt.num(1234.56, 1) === '1.234,6', fmt.num(1234.56, 1));
check('fmt.int', fmt.int(15450.4) === '15.450', fmt.int(15450.4));
check('fmt.length mm/m', fmt.length(148) === '148 mm' && fmt.length(1600) === '1,6 m' && fmt.length(4.25) === '4,3 mm', [fmt.length(148), fmt.length(1600), fmt.length(4.25)]);
check('fmt.clock', fmt.clock(125) === '2:05' && fmt.clock(3725) === '1:02:05', [fmt.clock(125), fmt.clock(3725)]);
check('fmt.parse Komma/Punkt', fmt.parse('2,5') === 2.5 && fmt.parse(' 3 ') === 3 && Number.isNaN(fmt.parse('2,5mm')));
check('fmt.key', fmt.key('O') === `${fmt.MOD}O`);
check('durationParts', same(durationParts(45), ['45', 's']) && same(durationParts(1200), ['20', 'min']) && same(durationParts(3900), ['1:05', 'h']), [durationParts(45), durationParts(1200), durationParts(3900)]);

// ------------------------------------------------------------------ Stichdaten

const T1 = planResponse(
  [
    [0, 0, CMD.STITCH, KIND.FILL, 0],
    [1, 0, CMD.STITCH, KIND.FILL, 0],
    [2, 0, CMD.STITCH, KIND.TRAVEL, 0],
    [3, 0, CMD.STITCH, KIND.BRIDGE, 0],
    [3, 0, CMD.COLOR_CHANGE, KIND.PAUSE_TRAVEL, 0],
    [10, 0, CMD.STITCH, KIND.PAUSE_TRAVEL, 1],
    [11, 0, CMD.STITCH, KIND.SATIN, 1],
    [11, 0, CMD.TRIM, KIND.FILL, 1],
    [20, 0, CMD.JUMP, KIND.PAUSE_TRAVEL, 1],
    [21, 0, CMD.STITCH, KIND.RUN, 1],
    [25, 0, CMD.STITCH, KIND.FILL, 1],
    [25, 0, CMD.END, 0, 1],
  ],
  [{ rgb: '#C8102E', name: 'Rot', layer: 0 }, { rgb: '#FFD100', name: 'Gelb', layer: 1 }],
);
const d1 = decodeDesign(T1, maxStepUnits(600));
check('decode: Einstiche', d1.n === 9, d1.n);
check('decode: Segmentarten', same([...d1.seg], [SEG.START, SEG.THREAD, SEG.TRAVEL, SEG.BRIDGE, SEG.PAUSE, SEG.THREAD, SEG.PAUSE, SEG.THREAD, SEG.THREAD]), [...d1.seg]);
check('decode: Pausen', same(d1.pauses, [{ at: 4, type: 'color', block: 1 }, { at: 6, type: 'trim', block: 1 }]), JSON.stringify(d1.pauses));
check('decode: Farbblöcke', same(d1.blocks, [{ start: 0, end: 4, index: 0 }, { start: 4, end: 9, index: 1 }]), JSON.stringify(d1.blocks));
check('decode: Zähler', d1.counts.colorChanges === 1 && d1.counts.trims === 1, JSON.stringify(d1.counts));
check('decode: Art, Ebene, Sprung je Einstich', same([...d1.kind], [0, 0, 5, 6, 8, 3, 8, 4, 0]) && same([...d1.layer], [0, 0, 0, 0, 1, 1, 1, 1, 1]) && same([...d1.jump], [0, 0, 0, 0, 0, 0, 1, 0, 0]), [[...d1.kind], [...d1.layer], [...d1.jump]]);
const L1 = localStats(d1, maxStepUnits(600));
check('localStats: Grenze 3,5 mm bei 600/min', L1.limitUnits === 35, L1.limitUnits);
check('localStats: Faden, Verbindung, Brücke', near(L1.threadMm, 9) && near(L1.travelMm, 1) && near(L1.bridgeMm, 1), JSON.stringify(L1));
check('localStats: längste Bewegung, zu lang', L1.maxMoveUnits === 40 && L1.movesOverLimit === 1, [L1.maxMoveUnits, L1.movesOverLimit]);
check('longMoves', same(longMoves(d1, 35), [{ at: 8, units: 40 }]), JSON.stringify(longMoves(d1, 35)));
check('longMoves bei 300/min (Grenze 7,1 mm): keine', longMoves(d1, localStats(d1, maxStepUnits(300)).limitUnits).length === 0);

// Grenze je Stich: Sicherheit der Maschine und die Formatgrenze (größter DST-Schritt 12,1 mm).
check('maxStepUnits: 600/min 3,5 mm, Sicherheit 0,8 → 3,0 mm', maxStepUnits(600) === 35 && maxStepUnits(600, 0.8) === 30, [maxStepUnits(600), maxStepUnits(600, 0.8)]);
check('maxStepUnits: Längster Stich 2,5 mm begrenzt, 0 = nur Tempo, nie über das Tempo', maxStepUnits(600, 0.95, 2.5) === 25 && maxStepUnits(600, 0.95, 0) === 35 && maxStepUnits(600, 0.95, 8) === 35, [maxStepUnits(600, 0.95, 2.5), maxStepUnits(600, 0.95, 0), maxStepUnits(600, 0.95, 8)]);
check('maxStepUnits: höchstens ein DST-Datensatz (121)', MAX_RECORD_UNITS === 121 && maxStepUnits(100) === 121 && maxStepUnits(100, 0.5) === 112, [maxStepUnits(100), maxStepUnits(100, 0.5)]);
check('localStats: Grenze mit Sicherheit 0,8 (Befund: sonst 3,5 mm)', localStats(d1, maxStepUnits(600, 0.8)).limitUnits === 30);
// Die Grenze, die der Server nennt (mit der er geplant/geprüft hat), gilt auch für „Zeigen“.
const dSrv = decodeDesign({ ...T1, stats: { maxStepUnits: 45 } }, 35);
check('decode: Grenze aus stats.maxStepUnits', dSrv.local.limitUnits === 45 && dSrv.local.movesOverLimit === 0 && exploreItems(dSrv, null, 'jumps').length === 0, [dSrv.local.limitUnits, dSrv.local.movesOverLimit]);
check('decode: ohne Servergrenze die übergebene', decodeDesign(T1, 30).local.limitUnits === 30);
const mix = stitchMix(d1);
check('stitchMix je Ebene', near(mix.get(0).fill, 1) && near(mix.get(0).total, 1) && near(mix.get(1).fill, 4) && near(mix.get(1).satin, 1) && near(mix.get(1).run, 1), JSON.stringify([...mix]));
check('mixShares: größte zuerst', same(mixShares(mix.get(1)).map((p) => p.key), ['fill', 'satin', 'run']), JSON.stringify(mixShares(mix.get(1))));
check('mixShares: kleine Anteile fallen weg', same(mixShares({ fill: 95, satin: 5, run: 0, outline: 0, total: 100 }).map((p) => p.key), ['fill']));
check('mixShares: leer', mixShares(undefined).length === 0);

// Drei Sprünge nach einem Stich liest das Backend als Schneide-Pause.
const d2 = decodeDesign(
  planResponse([
    [0, 0, CMD.STITCH, KIND.FILL],
    [1, 0, CMD.STITCH, KIND.FILL],
    [2, 0, CMD.JUMP, KIND.BRIDGE],
    [3, 0, CMD.JUMP, KIND.BRIDGE],
    [4, 0, CMD.JUMP, KIND.BRIDGE],
    [5, 0, CMD.STITCH, KIND.FILL],
  ]),
  maxStepUnits(600),
);
check('decode: 3 Sprünge = Schneide-Pause', d2.counts.trims === 1 && same([...d2.seg], [SEG.START, SEG.THREAD, SEG.PAUSE, SEG.PAUSE, SEG.PAUSE, SEG.THREAD]) && d2.pauses[0].type === 'trim' && d2.pauses[0].at === 2, [[...d2.seg], JSON.stringify(d2.pauses)]);

// ------------------------------------------------------------------ Stellen

const pz = exploreItems(d1, null, 'pauses');
check('Stellen: Pausen', pz.length === 2 && pz[0].marker === 'color' && pz[1].marker === 'trim', JSON.stringify(pz.map((p) => p.marker)));
check('Stellen: Farbwechsel vom Halt bis zum Neubeginn', same(pz[0].lines, [[3, 0, 10, 0, 'pause']]) && same(pz[0].at, [10, 0]) && pz[0].bbox.x0 === 3 && pz[0].bbox.x1 === 10, JSON.stringify(pz[0]));
check('Stellen: nur Schneide-Pausen', exploreItems(d1, null, 'pauses', 'trim').length === 1);
const jz = exploreItems(d1, null, 'jumps');
check('Stellen: Sprünge', jz.length === 1 && jz[0].entry === 8 && jz[0].units === 40 && jz[0].count === 1 && same(jz[0].lines, [[21, 0, 25, 0, 'jump']]), JSON.stringify(jz));
// Aufeinanderfolgende zu lange Bewegungen bilden eine Stelle, getrennte zwei.
const d3 = decodeDesign(planResponse([[0, 0, CMD.STITCH], [5, 0, CMD.STITCH], [10, 0, CMD.STITCH], [11, 0, CMD.STITCH], [16, 0, CMD.STITCH]]), maxStepUnits(600));
const j3 = exploreItems(d3, null, 'jumps');
check('Stellen: Sprungketten zusammengefasst', j3.length === 2 && j3[0].count === 2 && j3[0].entry === 1 && j3[0].entryEnd === 2 && j3[1].count === 1 && j3[1].entry === 4 && j3[0].bbox.x0 === 0 && j3[0].bbox.x1 === 10, JSON.stringify(j3.map((j) => [j.count, j.entry, j.entryEnd, j.bbox])));
check('Stellen: sichtbar ohne Sichtbarkeit = noch offen', exploreItems(d1, null, 'visible') === null);

// ------------------------------------------------------------------ Sichtbarkeit

// Verbindung über blanken Stoff: nur der Anschluss (0,25 mm) gilt als verdeckt.
const v1 = classify(needles([[0, 0, KIND.FILL], [2, 0, KIND.FILL], [2, 3, KIND.TRAVEL], [2, 6, KIND.TRAVEL]]));
check('Sichtbarkeit: blanker Stoff', near(v1.hiddenMm, 0.25) && near(v1.bareMm, 5.75) && near(v1.onTopMm, 0) && near(v1.longestVisibleMm, 5.75), JSON.stringify([v1.hiddenMm, v1.onTopMm, v1.bareMm, v1.longestVisibleMm]));
check('Sichtbarkeit: eine Stelle, ganz blank', v1.spots.length === 1 && near(v1.spots[0].len, 5.75) && near(v1.spots[0].bare, 5.75) && v1.spots[0].entry === 2, JSON.stringify(v1.spots.map((s) => [s.len, s.bare, s.entry])));
check('Sichtbarkeit: Stücke (7 Werte)', v1.pieces.length % PIECE === 0 && v1.pieces.length / PIECE === 3, v1.pieces.length);
const v1spot = exploreItems(d1, v1, 'visible');
check('Stellen: sichtbare Verbindung', v1spot.length === 1 && v1spot[0].lines.every((l) => l[4] === 'bare'), JSON.stringify(v1spot));

// Später übernäht: alles verdeckt.
const v2 = classify(needles([[-1, 0, KIND.FILL], [0, 0, KIND.FILL], [4, 0, KIND.TRAVEL], [0, 0, KIND.FILL], [4, 0, KIND.FILL]]));
check('Sichtbarkeit: später übernäht', near(v2.hiddenMm, 4) && near(v2.bareMm, 0) && near(v2.onTopMm, 0) && v2.spots.length === 0, JSON.stringify([v2.hiddenMm, v2.onTopMm, v2.bareMm]));

// Auf fertiger Stickerei: obenauf, bis auf den Anschluss (0,3 mm).
const v3 = classify(needles([[0, 0, KIND.FILL], [4, 0, KIND.FILL], [4, 1, KIND.FILL], [4, 0, KIND.TRAVEL], [0, 0, KIND.TRAVEL]]));
check('Sichtbarkeit: obenauf', near(v3.hiddenMm, 0.3) && near(v3.onTopMm, 4.7) && near(v3.bareMm, 0), JSON.stringify([v3.hiddenMm, v3.onTopMm, v3.bareMm]));
check('Sichtbarkeit: obenauf = eine Stelle', v3.spots.length === 1 && near(v3.spots[0].onTop, 4.7), JSON.stringify(v3.spots.map((s) => [s.len, s.onTop])));

// Sprenkel: 0,1 mm Lücke zwischen zwei späteren Nähten zählt als verdeckt.
const v4 = classify(needles([[-1, 0, KIND.FILL], [0, 0, KIND.FILL], [6, 0, KIND.TRAVEL], [3.1, 0, KIND.FILL], [2.5, 0, KIND.FILL, 1], [0, 0, KIND.FILL]]));
check('Sichtbarkeit: Sprenkel geschlossen', near(v4.hiddenMm, 6) && near(v4.bareMm + v4.onTopMm, 0), JSON.stringify([v4.hiddenMm, v4.onTopMm, v4.bareMm]));

// Fahrt nach Pause zählt getrennt.
const v5 = classify(needles([[0, 0, KIND.FILL], [1, 0, KIND.FILL], [9, 0, KIND.PAUSE_TRAVEL, 1], [10, 0, KIND.FILL]]));
check('Sichtbarkeit: Fahrt nach Pause getrennt', near(v5.pauseMm, 8) && near(v5.hiddenMm + v5.onTopMm + v5.bareMm, 0) && v5.spots.length === 0, JSON.stringify([v5.pauseMm, v5.hiddenMm, v5.bareMm]));
check('Sichtbarkeit: Klassen', HIDDEN === 0 && ON_TOP === 1 && BARE === 2);

// ------------------------------------------------------------------ Namen

check('colorName', colorName('#C8102E') === 'Rot' && colorName('#FFFFFF') === 'Weiß' && colorName('#101010') === 'Schwarz', [colorName('#C8102E'), colorName('#FFFFFF'), colorName('#101010')]);
check('uniqueNames: drei Rottöne', same(uniqueNames(['#924544', '#704248', '#BB4840', '#4E404B']), ['Rot', 'Dunkelrot', 'Hellrot', 'Dunkelgrau']), uniqueNames(['#924544', '#704248', '#BB4840', '#4E404B']));
check('uniqueNames: zwei Weiß → nummeriert', same(uniqueNames(['#FFFFFF', '#F4F4F2']), ['Weiß 2', 'Weiß 1']), uniqueNames(['#FFFFFF', '#F4F4F2']));
check('uniqueNames: verschieden bleibt', same(uniqueNames(['#C8102E', '#0033A0']), ['Rot', 'Blau']), uniqueNames(['#C8102E', '#0033A0']));

// ------------------------------------------------------------------ Fehler vom Server

const eNo = new ApiError('Es ist kein Bild geladen.', 400, { error: 'x', code: 'noImage' });
check('ApiError: Kennung noImage', eNo.code === 'noImage' && eNo.noImage && !eNo.cancelled);
check('ApiError: alter Server ohne Kennung', new ApiError('Es ist kein Bild geladen.', 400, {}).noImage);
check('ApiError: abgebrochen (neu und alt)', new ApiError('x', 409, { code: 'cancelled' }).cancelled && new ApiError('x', 409, { cancelled: true }).cancelled);
check('ApiError: Endpunkt unbekannt', new ApiError('x', 404, {}).notFound && new ApiError('x', 404, { code: 'notFound' }).notFound && !eNo.notFound);
check('ApiError: Bild nicht mehr im Speicher (imageGone)', new ApiError('x', 409, { code: 'imageGone' }).imageGone && !new ApiError('x', 409, { code: 'imageGone' }).cancelled && !eNo.imageGone);

// ------------------------------------------------------------------ Export-Dateiname

const EXTS = ['dst', 'exp', 'pes', 'jef', 'svg', 'png'];
const en = (n, f = 'dst', img = 'logo.png') => exportFileName(n, img, f, EXTS);
check('Exportname: Endung ergänzt', en('Rose') === 'Rose.dst' && en('  Karpfen ') === 'Karpfen.dst', [en('Rose'), en('  Karpfen ')]);
check('Exportname: andere Formatendung ersetzt', en('Rose.pes') === 'Rose.dst' && en('muster.png') === 'muster.dst' && en('muster.dst', 'pes') === 'muster.pes', [en('Rose.pes'), en('muster.png'), en('muster.dst', 'pes')]);
check('Exportname: wie der Server', en('Rose.DST') === 'Rose.DST' && en('Rose.v2') === 'Rose.v2.dst' && en('') === 'logo.dst' && en('', 'dst', 'con.png') === 'stickmuster.dst', [en('Rose.DST'), en('Rose.v2'), en(''), en('', 'dst', 'con.png')]);
check('Content-Disposition: filename* vor filename', dispositionName(`attachment; filename="Gr__e.dst"; filename*=UTF-8''Gr%C3%BC%C3%9Fe.dst`) === 'Grüße.dst', dispositionName(`attachment; filename="Gr__e.dst"; filename*=UTF-8''Gr%C3%BC%C3%9Fe.dst`));
check('Content-Disposition: nur filename, ohne Angabe', dispositionName('attachment; filename="Rose.dst"') === 'Rose.dst' && dispositionName('attachment; filename=Rose.dst') === 'Rose.dst' && dispositionName(null) === '' && dispositionName('attachment') === '');

/** Export-Dialog ohne Server: Formatwechsel, Abbrechen während des Speicherns, Bildwechsel. */
async function exportDialogChecks() {
  const dlg = document.createElement('dialog');
  document.body.append(dlg);
  let release;
  const fakeA = {
    info: { formats: EXTS.map((ext) => ({ ext, label: ext.toUpperCase() })), exportFolder: '/tmp' },
    image: { name: 'logo.png', imageId: 'a' },
    settings: {},
    exportHint: () => '',
    exportRun: (fn) => fn(),
    forImage: () => new Promise((r) => (release = r)),
  };
  const d = new ExportDialog(dlg, fakeA);
  try {
    d.open();
    d.fileName = 'Rose 1.5 cm breit';
    d.setFormat('pes');
    const a = d.fileName;
    d.fileName = 'muster.dst';
    d.setFormat('pes');
    check('Export: Formatwechsel ersetzt nur eine Format-Endung', a === 'Rose 1.5 cm breit.pes' && d.fileName === 'muster.pes', [a, d.fileName]);

    d.format = 'dst';
    const saving = d.save(false);
    const cancel = new Event('cancel', { cancelable: true });
    dlg.dispatchEvent(cancel);
    const btns = [...dlg.querySelectorAll('button')].filter((b) => /Abbrechen|Fertig/.test(b.textContent) || b.getAttribute('aria-label') === 'Schließen');
    check('Export: während des Speicherns kein Abbrechen', cancel.defaultPrevented && btns.length === 2 && btns.every((b) => b.disabled), btns.map((b) => b.disabled));
    // Trotzdem geschlossen (etwa doppeltes Esc) und neu geöffnet: das alte Ergebnis bleibt draußen.
    dlg.close();
    d.open();
    release({ path: '/tmp/alt.dst', bytes: 1, problems: [] });
    await saving;
    check('Export: altes Ergebnis nicht im neu geöffneten Dialog', d.result === null && d.busy === null, JSON.stringify({ result: d.result, busy: d.busy }));

    fakeA.image = { name: 'drache.png', imageId: 'b' };
    // Nicht ewig warten: ohne Schutz hinge save am (nie fertigen) Export.
    await Promise.race([d.save(false), new Promise((r) => setTimeout(r, 200))]);
    check('Export: nach Bildwechsel nicht unter altem Namen speichern', d.busy === null && d.result === null && /anderes Bild/.test(d.error || ''), d.error);
  } finally {
    if (dlg.open) dlg.close();
    dlg.remove();
  }
}
await exportDialogChecks();

// ------------------------------------------------------------------ Ebenen-Abweichungen

// Die Analysefarbe verschiebt sich um eine Stufe (Farbanzahl 4 → 5): die Abweichung folgt über den Schlüssel des Servers.
const OV = [{ rgb: '#E4B06D', enabled: false }, { rgb: '#CE5A62', name: 'Madeira 1147' }];
const LY = [{ rgb: '#CF5A62', override: '#CE5A62' }, { rgb: '#E3B16D', override: '#E4B06D' }, { rgb: '#A58D53', override: null }];
check('Abweichung folgt der Ebene (Schlüssel „override“)', matchOverride(OV, LY, '#E3B16D') === OV[0] && matchOverride(OV, LY, '#cf5a62') === OV[1] && matchOverride(OV, LY, '#A58D53') === null);
check('Abweichung: exakt gleiche Farbe zuerst, alte Server ohne „override“', matchOverride([...OV, { rgb: '#E3B16D' }], LY, '#E3B16D').rgb === '#E3B16D' && matchOverride(OV, [{ rgb: '#E3B16D' }], '#E3B16D') === null && matchOverride(OV, null, '#E4B06D') === OV[0]);

// ------------------------------------------------------------------ Profile

const cur = { widthMm: 80, machine: { spm: 800, safety: 0.95 }, style: { fill: 'tatami', pullCompMm: 0.5 }, layers: [{ rgb: '#1F4E78', style: { fill: 'satin', pullCompMm: 0.5 } }, { rgb: '#000000', style: null }] };
mergeProfile(cur, { widthMm: 120, style: { fill: 'auto', pullCompMm: 0.2 }, layers: [], unknown: 1 }, { full: false });
check('Profil: Zugausgleich gilt auch für Ebenen mit eigenem Stil', cur.layers[0].style.pullCompMm === 0.2 && cur.layers[0].style.fill === 'satin' && cur.style.pullCompMm === 0.2, JSON.stringify(cur.layers));
check('Profil: Bildwerte, Ebenen und Unbekanntes bleiben', cur.widthMm === 80 && cur.layers.length === 2 && !('unknown' in cur) && cur.machine.spm === 800, JSON.stringify(cur));

// ------------------------------------------------------------------ Tasten

const range = h('input', { type: 'range' });
const dial = h('div', { class: 'dial', role: 'slider', tabindex: '0' }, h('span'));
const seam = h('div', { class: 'seam', role: 'slider' });
check('Bild ↑/↓: Schieber und Winkelrad behalten sie, Zeitleiste und Seite nicht', ownsPageKeys(range) && ownsPageKeys(dial.firstChild) && !ownsPageKeys(seam) && !ownsPageKeys(document.body) && !ownsPageKeys(null));

// ------------------------------------------------------------------ Ebenenliste

/**
 * Klick in die Liste, während das Namensfeld beim Wegklicken speichert: die Liste darf die Knöpfe
 * erst nach dem Loslassen neu aufbauen, sonst geht der Klick verloren (Befund „Auge verschluckt“).
 */
async function layerListKeepsClick() {
  let rows = ['#111111', '#EEEEEE'].map((rgb, i) => ({ rgb, threadHex: rgb, name: '', autoName: `E${i}`, displayName: `E${i}`, enabled: true, fillLabel: 'Tatami', fillTitle: '', ownStyle: false, needles: 0, areaMm2: 10, islands: 1 }));
  const fake = {
    selectedRgb: null,
    image: {},
    layerRows: () => rows,
    setLayerProp(rgb, prop, v) {
      rows = rows.map((r) => (r.rgb === rgb ? { ...r, [prop]: v } : r));
      list.render();
    },
    selectLayer() {},
    reorderLayers() {},
  };
  const list = new LayerList(fake);
  document.body.append(list.el);
  list.render();
  const name = list.el.querySelector('.layer-name');
  const eye = list.el.querySelectorAll('.eye')[1];
  eye.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }));
  name.value = 'Himmel';
  name.dispatchEvent(new Event('change'));
  const stillThere = eye.isConnected;
  eye.dispatchEvent(new PointerEvent('pointerup', { bubbles: true }));
  eye.click();
  await new Promise((r) => setTimeout(r, 20));
  const els = list.el.querySelectorAll('.layer');
  check('Ebenenliste: Klick nach Namensänderung kommt an', stillThere && rows[0].name === 'Himmel' && rows[1].enabled === false && els[0].querySelector('.layer-name').value === 'Himmel' && els[1].classList.contains('is-off'), JSON.stringify({ stillThere, rows: rows.map((r) => [r.name, r.enabled]) }));
  list.el.remove();
}
await layerListKeepsClick();

// ------------------------------------------------------------------ Ausgabe

const failed = results.filter((r) => !r.ok);
window.selftest = { passed: results.length - failed.length, failed: failed.length, results };
document.getElementById('out').textContent =
  `${results.length - failed.length} von ${results.length} Prüfungen bestanden\n\n` +
  results.map((r) => `${r.ok ? 'ok  ' : 'FEHL'}  ${r.name}${r.ok ? '' : `\n      ${r.detail}`}`).join('\n');
