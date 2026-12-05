// Einstieg der Oberfläche: Zustand, Datenfluss (Bild → Analyse → Planung), Ansicht, Tastatur,
// Ziehen & Einfügen. Jede Änderung einer Einstellung plant nach 300 ms Ruhe neu; eine neuere Anfrage
// bricht die ältere ab (hier per AbortController, auf dem Server per Cancel). Zoom und Ausschnitt
// bleiben dabei stehen, solange man selbst verschoben oder gezoomt hat — sonst wird eingepasst.

import { api, ApiError, onConnection, startHeartbeat } from './api.js';
import { Form, h, icon, ownsPageKeys } from './controls.js';
import * as fmt from './format.js';
import { decodeDesign, hoopOverflow, localStats, maxStepUnits, rectOverflow, color, luminance, stitchMix, mixShares } from './stitchdata.js';
import { classify } from './visibility.js';
import { exploreItems } from './explore.js';
import { Viewer, makeFabric } from './viewer.js';
import { Timeline } from './timeline.js';
import { Sidebar } from './sidebar.js';
import { renderOverview } from './overview.js';
import { ExportDialog } from './exportdlg.js';
import { ProfilesMenu, mergeProfile } from './profiles.js';
import { uniqueNames, matchOverride } from './layers.js';
import { showKeys } from './keys.js';

const $ = (id) => document.getElementById(id);
const clone = (o) => (o === undefined ? undefined : JSON.parse(JSON.stringify(o)));

/** Einstellungen, die das Analyseergebnis bestimmen (wie der Server-Cache). */
const ANALYSIS_KEYS = ['widthMm', 'heightMm', 'keepAspect', 'trimBorder', 'fit', 'colorMode', 'colorCount', 'autoThreshold', 'threshold', 'invert', 'removeBackground', 'backgroundRgb', 'backgroundTolerance', 'minAreaMm2', 'minWidthMm'];
const PLAN_DELAY = 300;
/**
 * Kennung dieses Fensters: Eine neue Vorschau verdrängt auf dem Server die älteren desselben
 * Fensters, auch nach einem Bildwechsel — sonst rechnet der einzige Planungs-Thread das
 * verlassene Bild zu Ende. Andere Fenster (auch mit demselben Bild) bleiben unberührt.
 */
const CLIENT = globalThis.crypto?.randomUUID?.() || `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
const AUTOSAVE_DELAY = 1000;
const FILL_SHORT = { tatami: 'Tatami', noise: 'Fluss', auto: 'Auto', centerline: 'Mittellinie', outline: 'Kontur', none: 'Aus' };
/** Kurznamen der Stichgruppen, die wirklich gestickt werden (siehe stitchMix). */
const KIND_SHORT = { fill: 'Tatami', satin: 'Satin', run: 'Linie', outline: 'Kontur' };
const KIND_LONG = { fill: 'Tatami', satin: 'Satin', run: 'Mittellinie', outline: 'Kontur' };

// --------------------------------------------------------------------- Zustand

const A = {
  info: null,
  settings: null,
  image: null,
  analysis: null,
  analysisKey: '',
  /** Für welchen Analyse-Schlüssel die Vorschaubilder (Bild, Farbflächen) geladen sind. */
  imagesKey: '',
  plan: null, // {design, stats, notes, warnings, timings, key, mix, wallMs, analyzeMs}
  file: null, // {name, design, stats, check, notes, warnings}
  mode: 'empty', // empty | image | file
  selectedRgb: null,
  picking: false,
  planError: null,
  planErrorKind: null,
  busy: false,
  view: loadView(),
  fitNext: true,
  autoLabels: false,
  /** Sichtbarkeit der Verbindungen des aktuellen Plans (visibility.classify), sobald berechnet. */
  vis: null,
  /** Offene Stellen-Ansicht: {type: 'visible'|'jumps'|'pauses', filter, items, current}. */
  explorer: null,
  /** Die Bytes des geöffneten Bildes — der Server hält nur die zuletzt geöffneten Bilder (alle Fenster). */
  imageBlob: null,
  /** Laufende Exporte (Speichern/Herunterladen). */
  exporting: 0,
};

Object.defineProperties(A, {
  design: { get: () => (A.mode === 'file' ? A.file?.design : A.plan?.design) || null },
  designStats: { get: () => (A.mode === 'file' ? A.file?.stats : A.plan?.stats) || null },
  planNotes: { get: () => (A.mode === 'file' ? A.file?.notes : A.plan?.notes) || [] },
  planWarnings: { get: () => (A.mode === 'file' ? A.file?.warnings : A.plan?.warnings) || [] },
  timings: { get: () => (A.mode === 'file' ? null : A.plan?.timings) || null },
  fileCheck: { get: () => A.file?.check || [] },
});

function loadView() {
  const def = { mode: 'stitch', connectors: false, needles: false, hoop: true, fabric: 'light', fabricCustom: '#b8a38a', speed: 10, overview: true };
  try {
    return { ...def, ...JSON.parse(localStorage.getItem('stick.view') || '{}') };
  } catch {
    return def;
  }
}
function saveView() {
  try {
    localStorage.setItem('stick.view', JSON.stringify(A.view));
  } catch {
    /* nur Komfort */
  }
}

// ------------------------------------------------------- Einstellungen lesen/setzen

/** Die Abweichung, die für die Ebene mit dieser Analysefarbe gilt (auch nach leichter Farbverschiebung). */
function findOverride(rgb) {
  return matchOverride(A.settings.layers, A.analysis?.layers, rgb);
}

function ensureOverride(rgb) {
  let o = findOverride(rgb);
  if (!o) {
    o = { rgb: String(rgb).toUpperCase(), enabled: true, order: -1, threadRgb: 'auto', name: '', style: null };
    A.settings.layers.push(o);
  }
  return o;
}

/** Stil, den die Stichart-Regler gerade zeigen: der Ebene (falls eigener) oder der Standard. */
function editStyle() {
  if (A.selectedRgb) {
    const o = findOverride(A.selectedRgb);
    if (o && o.style) return o.style;
  }
  return A.settings.style;
}

A.get = (path, defaultStyle = false) => {
  if (path === 'pullComp') return A.settings.style.pullCompMm;
  if (path.startsWith('style.')) return (defaultStyle ? A.settings.style : editStyle())[path.slice(6)];
  const v = path.split('.').reduce((o, k) => (o == null ? o : o[k]), A.settings);
  if (path === 'backgroundRgb') return v && v !== 'auto' ? v : null;
  return v;
};

function setPath(obj, path, v) {
  const ks = path.split('.');
  let o = obj;
  for (let i = 0; i < ks.length - 1; i++) o = o[ks[i]];
  o[ks[ks.length - 1]] = v;
}

function write(path, v) {
  if (path === 'pullComp') {
    // Zugausgleich hängt am Stoff, nicht an der Farbe — gilt deshalb für alle Ebenen.
    A.settings.style.pullCompMm = v;
    for (const o of A.settings.layers) if (o.style) o.style.pullCompMm = v;
  } else if (path.startsWith('style.')) {
    let st = A.settings.style;
    if (A.selectedRgb) {
      const o = ensureOverride(A.selectedRgb);
      if (!o.style) o.style = clone(A.settings.style);
      st = o.style;
    }
    st[path.slice(6)] = v;
  } else if (path === 'machine.hoopName') {
    const hp = A.info.hoops.find((x) => x.name === v);
    A.settings.machine.hoopName = v;
    if (hp) {
      A.settings.machine.hoopWidthMm = hp.widthMm;
      A.settings.machine.hoopHeightMm = hp.heightMm;
      A.settings.machine.hoopCornerMm = hp.cornerMm;
    }
  } else if (path === 'backgroundRgb') {
    A.settings.backgroundRgb = v || 'auto';
  } else {
    setPath(A.settings, path, v);
  }
}

A.set = (path, v) => {
  write(path, v);
  changed(path);
};
A.setQuiet = (path, v) => write(path, v);

function changed(path) {
  if (path && (path.startsWith('machine.') || path === 'profile')) {
    // Neue Grenze je Stich sofort zeigen; die Zahl der Sprünge folgt mit dem nächsten Plan.
    // Stickdateien behalten die Grenze, mit der der Server sie geprüft hat.
    const d = A.plan?.design;
    if (d) d.local = localStats(d, A.limitUnits());
    timeline.setSpm(A.settings.machine.spm);
    if (A.explorer?.type === 'jumps') rebuildExplorer();
  }
  cancelRetries = 0;
  if (path && path.startsWith('machine.hoop')) updateHoop();
  scheduleAutosave();
  if (A.mode === 'image') {
    // Sofort zeigen, dass die Vorschau gleich neu kommt — auch während man noch am Schieber zieht.
    markPending();
    schedulePlan();
  }
  refresh();
}

// --------------------------------------------------------------- abgeleitete Werte

A.canvasMm = () => (A.analysis ? A.analysis.canvas : null);

A.aspect = () => {
  const c = A.canvasMm();
  if (c && c.heightMm > 0) return c.widthMm / c.heightMm;
  if (A.image && A.image.heightPx) return A.image.widthPx / A.image.heightPx;
  return null;
};

A.derivedHeight = () => {
  const ar = A.aspect();
  return ar ? A.settings.widthMm / ar : null;
};

A.effectiveMode = () => (A.settings.colorMode === 'auto' ? (A.analysis ? A.analysis.modeUsed : 'auto') : A.settings.colorMode);

/** Grenze je Stich in 0,1 mm (Tempo, Sicherheit, DST-Formatgrenze, „Längster Stich“) — wie Machine.maxStepUnits. */
A.limitUnits = () => maxStepUnits(A.settings.machine.spm, A.settings.machine.safety ?? 0.95, A.settings.machine.maxStitchMm ?? 0);
A.maxStepMm = () => Math.max(0.5, (A.limitUnits() - 1) / 10);

function hoopDims() {
  const m = A.settings.machine;
  return { w: m.hoopWidthMm, h: m.hoopHeightMm, r: m.hoopCornerMm, name: m.hoopName };
}

let fitCache = { key: '', over: 0 };
A.hoopFit = () => {
  const hp = hoopDims();
  const d = A.design;
  let over;
  if (d && d.n) {
    const key = `${d.n}|${d.bbox.w}|${hp.w}|${hp.h}|${hp.r}`;
    if (fitCache.key !== key || fitCache.d !== d) fitCache = { key, d, over: hoopOverflow(d, hp) };
    over = fitCache.over;
  } else if (A.mode === 'image' && A.image) {
    const w = A.settings.widthMm;
    const hh = A.settings.keepAspect ? A.derivedHeight() : A.settings.heightMm;
    if (!hh) return { state: 'unknown', text: 'Größe offen' };
    over = rectOverflow(w, hh, hp);
  } else {
    return { state: 'unknown', text: `${fmt.num(hp.w, 0)} × ${fmt.num(hp.h, 0)} mm`, long: 'noch kein Motiv' };
  }
  if (over > 0.05) {
    const t = `ragt ${fmt.num(over, over < 10 ? 1 : 0)} mm über`;
    return { state: 'over', text: t, long: t, title: 'Das Motiv passt nicht in den Rahmen (mittig eingespannt, mit abgerundeten Ecken).' };
  }
  return { state: 'ok', text: 'passt', long: 'passt hinein', title: 'Das Motiv passt mittig eingespannt in den Rahmen.' };
};

function fillName(key) {
  return FILL_SHORT[key] || (A.info.fillTypes.find((t) => t.key === key) || {}).label || key;
}

/** Was in einer Ebene wirklich gestickt wird, als Anteile (nur wenn der Plan zur Analyse passt). */
function layerShares(index) {
  const mix = A.plan?.mix;
  return mix ? mixShares(mix.get(index)) : [];
}

let rowsCache = { key: null, rows: [] };
A.layerRows = () => {
  const a = A.analysis;
  if (!a) return [];
  const key = [a, A.plan, JSON.stringify(A.settings.layers), JSON.stringify(A.settings.style)];
  if (rowsCache.key && rowsCache.key.every((k, i) => k === key[i])) return rowsCache.rows;
  const needlesByLayer = new Map();
  const d = A.plan?.design;
  if (d) {
    d.blocks.forEach((bl) => {
      const t = d.threads[bl.index];
      if (!t) return;
      needlesByLayer.set(t.layer, (needlesByLayer.get(t.layer) || 0) + (bl.end - bl.start));
    });
  }
  const threadHexes = a.layers.map((l) => {
    const o = findOverride(l.rgb);
    return o && o.threadRgb && o.threadRgb !== 'auto' ? o.threadRgb.toUpperCase() : l.rgb.toUpperCase();
  });
  // Zwei Ebenen dürfen nicht beide „Rot“ heißen: gleich klingende Namen nach Helligkeit trennen.
  const names = uniqueNames(threadHexes);
  const rows = a.layers.map((l, i) => {
    const o = findOverride(l.rgb);
    const style = (o && o.style) || A.settings.style;
    const threadHex = threadHexes[i];
    const autoName = names[i];
    const fill = style.fill;
    let fillLabel = fillName(fill);
    let fillTitle = '';
    const shares = layerShares(l.index);
    if (fill === 'auto') {
      if (shares.length) {
        fillLabel = `Auto: ${shares.map((p) => KIND_SHORT[p.key]).join(' + ')}`;
        fillTitle = `Automatisch hat gewählt: ${shares.map((p) => `${KIND_LONG[p.key]} ${fmt.int(p.share * 100)} %`).join(', ')} (Anteil am Faden)`;
      } else if (l.suggestedFill && l.suggestedFill !== 'auto') {
        fillLabel = `Auto: ${fillName(l.suggestedFill)}`;
        fillTitle = `Voraussichtlich ${fillName(l.suggestedFill)} — genau steht es nach der Berechnung fest`;
      }
    }
    return {
      rgb: l.rgb.toUpperCase(),
      index: l.index,
      areaMm2: l.areaMm2,
      islands: l.islands,
      suggestedFill: l.suggestedFill,
      shares,
      enabled: o ? o.enabled !== false : true,
      order: o && o.order >= 0 ? o.order : -1,
      threadHex,
      name: (o && o.name) || '',
      autoName,
      displayName: (o && o.name) || autoName,
      fill,
      fillLabel,
      fillTitle,
      ownStyle: !!(o && o.style),
      needles: needlesByLayer.get(l.index) || 0,
    };
  });
  // Wie der Planer: ausdrückliche Positionen zuerst, sonst größte Fläche zuerst.
  rows.sort((x, y) => {
    const ox = x.order >= 0 ? x.order : 1e6 + x.index;
    const oy = y.order >= 0 ? y.order : 1e6 + y.index;
    return ox - oy;
  });
  rowsCache = { key, rows };
  return rows;
};

A.selectedRow = () => (A.selectedRgb ? A.layerRows().find((r) => r.rgb === A.selectedRgb) || null : null);

A.threadLabel = (c, bl) => {
  if (A.mode === 'image' && A.plan) {
    const t = A.plan.design.threads[bl.index];
    const row = t && A.layerRows().find((r) => r.index === t.layer);
    if (row) return row.displayName;
  }
  return c.name && !/^#/.test(c.name) ? c.name : uniqueNames([c.hex])[0];
};

/** Stichart eines Farbblocks, wie sie wirklich gestickt wird („Tatami + Satin“). */
A.blockKinds = (bl) => {
  const t = A.plan?.design.threads[bl.index];
  if (!t) return '';
  const row = A.layerRows().find((r) => r.index === t.layer);
  const shares = layerShares(t.layer);
  if (!shares.length) return row ? fillName(row.fill) : '';
  const fillWord = row && row.fill !== 'auto' ? fillName(row.fill) : KIND_LONG.fill;
  const names = shares.map((p) => (p.key === 'fill' ? fillWord : KIND_LONG[p.key]));
  return (row && row.fill === 'auto' ? 'Automatisch: ' : '') + names.join(' + ');
};

/** Hexfarben aus Servertexten durch die Namen der Ebenen ersetzen („#C8102E“ → „Rot“). */
A.humanize = (text) => {
  if (typeof text !== 'string' || !A.analysis) return text;
  const rows = A.layerRows();
  const byHex = new Map();
  for (const r of rows) {
    byHex.set(r.rgb, r.displayName);
    if (!byHex.has(r.threadHex)) byHex.set(r.threadHex, r.displayName);
  }
  return text.replace(/([„"]?)#([0-9A-Fa-f]{6})([“"]?)/g, (m, q1, hex, q2) => {
    const name = byHex.get(`#${hex.toUpperCase()}`);
    return name ? `„${name}“` : m;
  });
};

/** „Berechnet in 1,2 s (Bild 0,35 s, Stiche 0,8 s)“ — Bild nur, wenn es neu aufbereitet wurde. */
A.timingText = () => {
  const p = A.mode === 'image' ? A.plan : null;
  if (!p || !p.timings) return '';
  const s = (ms) => (ms < 1000 ? `${fmt.int(ms)} ms` : `${fmt.num(ms / 1000, 1)} s`);
  const parts = [];
  if (p.analyzeMs > 0) parts.push(`Bild ${s(p.analyzeMs)}`);
  if (p.timings.planMs !== undefined) parts.push(`Stiche ${s(p.timings.planMs)}`);
  const total = p.wallMs || (p.analyzeMs || 0) + (p.timings.planMs || 0);
  return `Berechnet in ${fmt.num(total / 1000, 1)} s${parts.length ? ` (${parts.join(', ')})` : ''}`;
};

A.exportHint = () => {
  if (!A.plan) return A.planError ? `Hinweis: ${A.planError}` : 'Noch keine Stiche berechnet — beim Speichern wird zuerst gerechnet.';
  if (A.plan.key !== JSON.stringify(A.settings)) return 'Die Einstellungen sind neuer als die Vorschau — beim Speichern wird neu gerechnet.';
  return '';
};

// ------------------------------------------------------------------- Ebenen

A.selectLayer = (rgb, reveal = false) => {
  A.selectedRgb = rgb;
  refresh();
  if (reveal) sidebar.reveal('style');
};

A.setLayerProp = (rgb, prop, value, live = false) => {
  const o = ensureOverride(rgb);
  o[prop] = value;
  if (prop === 'threadRgb') recolor(rgb, value);
  cleanupOverride(o);
  if (live) return;
  changed(`layers.${prop}`);
};

A.resetLayerStyle = (rgb) => {
  const o = findOverride(rgb);
  if (!o) return;
  o.style = null;
  cleanupOverride(o);
  changed('layers.style');
};

A.reorderLayers = (order) => {
  order.forEach((rgb, i) => {
    ensureOverride(rgb).order = i;
  });
  changed('layers.order');
};

/** Leere Abweichungen entfernen, damit Profile und Autosave schlank bleiben. */
function cleanupOverride(o) {
  const empty = o.enabled !== false && (o.order ?? -1) < 0 && (!o.threadRgb || o.threadRgb === 'auto') && !o.name && !o.style;
  if (empty) A.settings.layers = A.settings.layers.filter((x) => x !== o);
}

/** Garnfarbe sofort in der Vorschau zeigen — die Neuplanung bestätigt sie danach. */
function recolor(rgb, hex) {
  const d = A.plan?.design;
  const l = A.analysis?.layers.find((x) => x.rgb.toUpperCase() === String(rgb).toUpperCase());
  if (!d || !l) return;
  let hit = false;
  d.blocks.forEach((bl) => {
    const t = d.threads[bl.index];
    if (t && t.layer === l.index) {
      d.blockColors[bl.index] = { ...color(hex), name: d.blockColors[bl.index].name };
      hit = true;
    }
  });
  if (hit && A.mode === 'image') {
    viewer.recolor();
    timeline.draw();
    renderOverview($('overviewBody'), A);
  }
}

// ------------------------------------------------------------ Profile & Zustand

A.applyProfile = (s, { full }) => {
  mergeProfile(A.settings, s, { full });
  A.selectedRgb = null;
  updateHoop();
  changed('profile');
};

let autosaveTimer = 0;
function scheduleAutosave() {
  clearTimeout(autosaveTimer);
  autosaveTimer = setTimeout(() => api.post('/api/state', { settings: A.settings }).catch(() => {}), AUTOSAVE_DELAY);
}

/**
 * Den Stand sofort sichern. Profile und Import wirken auf die zuletzt gesendeten Einstellungen
 * des Servers — ohne das kämen etwa ein eben geändertes Tempo oder die Werte eines anderen
 * Fensters zurück.
 */
A.flushSettings = async () => {
  clearTimeout(autosaveTimer);
  try {
    await api.post('/api/state', { settings: A.settings });
  } catch {
    /* Profil lädt trotzdem */
  }
};

/** Gespeicherte Einstellungen über die Voreinstellungen legen — tolerant gegen fehlende Felder. */
function mergeSettings(base, saved) {
  if (!saved || typeof saved !== 'object') return base;
  const out = clone(base);
  for (const [k, v] of Object.entries(saved)) {
    if (!(k in out)) continue;
    if (out[k] && typeof out[k] === 'object' && !Array.isArray(out[k]) && v && typeof v === 'object') out[k] = { ...out[k], ...v };
    else out[k] = v;
  }
  return out;
}

// ------------------------------------------------------------------- Planung

let planTimer = 0;
let seq = 0;
let ctrl = null;
/** Wie oft die Vorschau in Folge von außen abgebrochen wurde (Export, anderes Fenster). */
let cancelRetries = 0;
const MAX_CANCEL_RETRIES = 4;
/** Eine Vorschau wartet auf das Ende eines Exports — ältere Server brechen sonst einer den anderen ab. */
let planDeferred = false;
/** Nummer der Vorschau, deren Bildaufbereitung gerade läuft (-1: keine) — ensureImages wartet dann auf sie. */
let analyzingSeq = -1;

function analysisKey(s) {
  return JSON.stringify(ANALYSIS_KEYS.map((k) => s[k])) + (A.image ? A.image.imageId || A.image.name : '');
}

/** Braucht die Ansicht gerade die Bilder der Analyse (Bild, Farbflächen, Pipette)? */
function wantImages() {
  return A.view.mode !== 'stitch' || A.picking;
}

function schedulePlan(delay = PLAN_DELAY) {
  clearTimeout(planTimer);
  if (A.mode !== 'image' || !A.image) return;
  planTimer = setTimeout(runPipeline, delay);
}

/** Einstellung geändert, Berechnung folgt gleich: Vorschau leicht abblenden, Status sagt es. */
function markPending() {
  if (A.busy) return;
  const vp = $('viewport');
  vp.classList.toggle('is-stale', !!A.design);
  setStatus('pending', 'Geändert …', 'Die Vorschau wird gleich neu berechnet.');
}

// ------------------------------------------------------------ Bild auf dem Server

const imageGone = () => new ApiError('Ein anderes Fenster hat inzwischen ein anderes Bild geöffnet.', 409, { code: 'imageGone' });

let reuploading = null;
/** Das Bild dieses Fensters noch einmal hochladen (gleiche Bytes → gleiche Kennung). */
function reupload(img, blob) {
  if (!img || !blob) return Promise.resolve(false);
  if (!reuploading || reuploading.id !== img.imageId) {
    const p = api
      .upload('/api/image', blob, img.name)
      .then((r) => !!r && r.imageId === img.imageId)
      .catch(() => false)
      .finally(() => {
        if (reuploading === p) reuploading = null;
      });
    p.id = img.imageId;
    reuploading = p;
  }
  return reuploading;
}

/**
 * Anfrage für das Bild, das dieses Fenster zeigt: `fn(imageId)` schickt die Kennung mit. Der
 * Server hält nur die zuletzt geöffneten Bilder aller Fenster; kennt er dieses nicht mehr
 * („imageGone“, nach Neustart „noImage“) oder antwortet er für ein anderes (ältere Server mit
 * einem Bild für alle Fenster), wird es einmal neu hochgeladen und die Anfrage wiederholt.
 */
function forImage(fn) {
  const img = A.image;
  const blob = A.imageBlob;
  const run = async () => {
    const r = await fn(img.imageId);
    if (r && typeof r.imageId === 'string' && img.imageId && r.imageId !== img.imageId) throw imageGone();
    return r;
  };
  return run().catch(async (e) => {
    if (!(e.imageGone || e.noImage) || !(await reupload(img, blob))) throw e;
    return run();
  });
}
A.forImage = forImage;

/** Export läuft: Vorschau-Planungen warten so lange und kommen danach. */
A.exportRun = async (fn) => {
  A.exporting++;
  try {
    return await fn();
  } finally {
    A.exporting--;
    if (!A.exporting && planDeferred) {
      planDeferred = false;
      schedulePlan(0);
    }
  }
};

/** Die Vorschau wurde von außen abgebrochen (Export, anderes Fenster): mit wachsendem Abstand nachholen. */
function retryCancelled() {
  if (A.exporting) {
    planDeferred = true;
    return;
  }
  if (cancelRetries >= MAX_CANCEL_RETRIES) {
    setStatus('warn', 'Unterbrochen', 'Die Berechnung wurde mehrmals von einer anderen abgebrochen (etwa aus einem zweiten Fenster). Die nächste Änderung startet sie neu.');
    return;
  }
  schedulePlan(PLAN_DELAY * 2 ** cancelRetries++);
}

async function runPipeline() {
  if (A.mode !== 'image' || !A.image) return;
  if (A.exporting) {
    planDeferred = true;
    return;
  }
  if (ctrl) ctrl.abort();
  ctrl = new AbortController();
  const my = ++seq;
  const signal = ctrl.signal;
  const settings = clone(A.settings);
  const settingsKey = JSON.stringify(settings);
  const t0 = performance.now();
  let analyzeMs = 0;
  setBusy(true, 'Bild wird aufbereitet …');
  try {
    const aKey = analysisKey(settings);
    if (aKey !== A.analysisKey || !A.analysis) {
      analyzingSeq = my;
      let a;
      try {
        a = await forImage((imageId) => api.post('/api/analyze', { imageId, settings, images: wantImages() }, { signal }));
      } finally {
        if (analyzingSeq === my) analyzingSeq = -1;
      }
      if (my !== seq || !(await applyAnalysis(a, aKey, my, settings))) return;
      analyzeMs = a.timings && !a.timings.cachedAnalysis ? a.timings.analyzeMs || 0 : 0;
    }
    if (A.exporting) {
      planDeferred = true;
      return;
    }
    setBusy(true, 'Stiche werden geplant …');
    const r = await forImage((imageId) => api.post('/api/plan', { imageId, settings, client: CLIENT }, { signal }));
    if (my !== seq) return;
    if (!analyzeMs && r.timings && !r.timings.cachedAnalysis) analyzeMs = r.timings.analyzeMs || 0;
    applyPlan(r, settingsKey, { wallMs: performance.now() - t0, analyzeMs });
    cancelRetries = 0;
    setStatus('ok', 'Aktuell', 'Die Vorschau entspricht den Einstellungen.');
  } catch (e) {
    if (my !== seq || e.name === 'AbortError') return;
    if (e.cancelled) {
      // Nicht durch eine eigene neuere Anfrage ersetzt (dann wäre my !== seq), sondern von außen.
      retryCancelled();
      return;
    }
    if (e.status === 503 || e.code === 'plannerMissing') {
      A.plan = null;
      A.vis = null;
      // Der Server sagt, was fehlt; das Bild bleibt nutzbar (Farbflächen).
      A.planError = `${e.message || 'Die Stichplanung ist noch nicht verfügbar'}. Zu sehen sind das aufbereitete Bild und die erkannten Farbflächen — eine andere Stichart kann helfen.`;
      A.planErrorKind = 'warn';
      setStatus('warn', 'Nur Farbflächen', A.planError);
      if (A.view.mode === 'stitch' && !A.autoLabels) {
        A.autoLabels = true;
        setViewMode('labels', false);
      }
      viewer.setDesign(null);
      timeline.setDesign(null, A.settings.machine.spm);
      closeExplorer();
    } else if (e.offline) {
      setStatus('error', 'Keine Verbindung', e.message);
    } else if ((e.noImage || e.imageGone) && !A.imageBlob) {
      imageLost();
      return;
    } else {
      A.planError = e.message;
      A.planErrorKind = 'error';
      setStatus('error', 'Fehler', e.message);
    }
    refresh();
  } finally {
    if (my === seq) setBusy(false);
  }
}

/** Pipette beenden, ohne die Ansicht zurückzuschalten (neues Bild, Bild weg). */
function stopPicking() {
  A.picking = false;
  A.viewBeforePick = null;
  viewer.setPicking(false);
}

/** Der Server kennt das Bild nicht mehr und die Bytes sind nicht da (Seite neu geladen) — ehrlich sagen. */
function imageLost() {
  const name = A.image ? A.image.name : '';
  A.mode = 'empty';
  A.image = null;
  A.imageBlob = null;
  A.analysis = null;
  A.analysisKey = '';
  A.imagesKey = '';
  A.plan = null;
  A.vis = null;
  A.planError = null;
  A.selectedRgb = null;
  stopPicking();
  closeExplorer();
  viewer.setDesign(null);
  viewer.setImages({ working: null, labels: null, canvasMm: null });
  timeline.setDesign(null, A.settings.machine.spm);
  showEmptyNote(`„${name}“ ist im Programm nicht mehr geladen — es wurde neu gestartet, oder in anderen Fenstern sind inzwischen viele andere Bilder geöffnet worden. Bitte das Bild noch einmal öffnen; die Einstellungen sind erhalten.`);
  setStatus('idle', 'Bereit');
  refresh();
}

function showEmptyNote(text) {
  const last = $('emptyLast');
  last.textContent = text;
  last.hidden = !text;
}

async function loadImage(src) {
  if (!src) return null;
  const img = new Image();
  img.src = src;
  try {
    await img.decode();
  } catch {
    return null;
  }
  return img;
}

/**
 * @param settings die Einstellungen, mit denen die Analyse entstand (für das Nachladen der Bilder)
 * @returns false, wenn inzwischen eine neuere Anfrage läuft (dann wird nichts übernommen).
 */
async function applyAnalysis(a, key, my, settings) {
  const withImages = !!(a.workingPng || a.labelsPng);
  const [working, labels] = withImages ? await Promise.all([loadImage(a.workingPng), loadImage(a.labelsPng)]) : [null, null];
  if (my !== seq) return false;
  const canvasChanged = !A.analysis || A.analysis.canvas.widthMm !== a.canvas.widthMm || A.analysis.canvas.heightMm !== a.canvas.heightMm;
  let selected = A.selectedRgb;
  if (selected && !a.layers.some((l) => l.rgb.toUpperCase() === selected)) {
    // Die Analysefarbe hat sich leicht verschoben: der Ebene mit derselben Abweichung folgen.
    const o = findOverride(selected);
    const next = o && a.layers.find((l) => l.override && String(l.override).toUpperCase() === String(o.rgb).toUpperCase());
    selected = next ? next.rgb.toUpperCase() : null;
  }
  A.analysis = a;
  A.analysisKey = key;
  A.analysisSettings = settings;
  A.workingPixels = null;
  A.selectedRgb = selected;
  if (withImages) A.imagesKey = key;
  // Bilder einer älteren Analyse passen nicht mehr zur neuen Größe — dann lieber keine als verzerrte.
  const imgs = withImages ? { working, labels } : A.imagesKey === key ? viewer.images : { working: null, labels: null };
  const refit = (A.fitNext && !A.plan) || (A.view.mode !== 'stitch' && canvasChanged && !viewer.userMoved);
  viewer.setImages({ working: imgs.working, labels: imgs.labels, canvasMm: a.canvas }, { fit: refit });
  if (A.view.mode !== 'stitch') A.fitNext = false;
  updateHoop();
  refresh();
  if (!withImages && wantImages()) ensureImages();
  return true;
}

/** Bild und Farbflächen nachladen, wenn die Ansicht sie braucht (die Analyse liegt im Server-Zwischenspeicher). */
let imagesPending = null;
async function ensureImages() {
  // Während die Vorschau neu aufbereitet, kommen die Bilder mit deren Ergebnis (applyAnalysis).
  if (A.mode !== 'image' || !A.analysis || A.imagesKey === A.analysisKey || analyzingSeq === seq) return;
  const key = A.analysisKey;
  if (imagesPending === key) return;
  imagesPending = key;
  const wasBusy = A.busy;
  if (!wasBusy) setStatus('busy', 'Bild wird geladen …');
  try {
    // Mit den Einstellungen der vorhandenen Analyse — die liegt im Zwischenspeicher des Servers.
    const settings = A.analysisSettings || clone(A.settings);
    const a = await forImage((imageId) => api.post('/api/analyze', { imageId, settings, images: true }));
    const [working, labels] = await Promise.all([loadImage(a.workingPng), loadImage(a.labelsPng)]);
    if (A.analysisKey !== key) return;
    A.imagesKey = key;
    A.workingPixels = null;
    viewer.setImages({ working, labels, canvasMm: A.analysis.canvas }, { fit: !A.plan && A.fitNext });
  } catch (e) {
    if ((e.noImage || e.imageGone) && !A.imageBlob && A.analysisKey === key) imageLost();
  } finally {
    imagesPending = null;
    if (!wasBusy && !A.busy && $('status').dataset.state === 'busy') restoreStatus();
  }
}

/** Hat sich das Muster so verändert, dass die bisherige Ansicht nicht mehr passt? */
function bboxChanged(a, b) {
  if (!a || !b) return true;
  const size = Math.max(a.w, a.h, 1);
  return Math.abs(a.w - b.w) > 0.03 * size || Math.abs(a.h - b.h) > 0.03 * size || Math.hypot(a.cx - b.cx, a.cy - b.cy) > 0.05 * size;
}

function applyPlan(r, key, extra = {}) {
  const design = decodeDesign(r, A.limitUnits());
  const old = A.plan?.design?.bbox || null;
  A.plan = { design, stats: r.stats || {}, notes: r.notes || [], warnings: r.warnings || [], timings: r.timings || null, key, mix: stitchMix(design), ...extra };
  // Die Plan-Antwort bringt die Ebenen mit der Stichart-Schätzung für den aktuellen Stil mit.
  if (Array.isArray(r.layers) && A.analysis && r.layers.length === A.analysis.layers.length) A.analysis.layers = r.layers;
  A.planError = null;
  if (A.autoLabels && A.view.mode === 'labels') setViewMode('stitch', false);
  A.autoLabels = false;
  // Einpassen beim ersten Plan eines Bildes, sonst nur, wenn man die Ansicht nicht selbst verändert
  // hat und das Muster anders groß geworden ist (sonst ragt es nach einer Größenänderung aus dem Bild).
  const fit = A.fitNext || (!viewer.userMoved && bboxChanged(old, design.bbox));
  viewer.setDesign(design, { fit });
  A.fitNext = false;
  timeline.setDesign(design, A.settings.machine.spm);
  updateHoop();
  computeVis(design);
  if (A.explorer) rebuildExplorer();
  refresh();
  suggestFabric(design);
}

// ------------------------------------------------------------ Sichtbarkeit (Worker)

let visWorker = null;
let visSeq = 0;
const visWaiting = new Map();

/** Sichtbarkeit der Verbindungen im Hintergrund nachrechnen (gleiche Regeln wie der Server). */
function computeVis(design) {
  A.vis = null;
  const my = ++visSeq;
  if (!design || !design.n || A.mode !== 'image') return;
  const payload = { n: design.n, x: design.x, y: design.y, kind: design.kind, jump: design.jump };
  const done = (res) => {
    visWaiting.delete(my);
    if (my !== visSeq || A.design !== design) return;
    A.vis = res;
    viewer.setVis(res);
    if (A.explorer?.type === 'visible') rebuildExplorer();
    renderOverview($('overviewBody'), A);
  };
  const local = () => setTimeout(() => done(classify(payload)), 0);
  if (!visWorker && visWorker !== false) {
    try {
      visWorker = new Worker(new URL('./visibility.js', import.meta.url), { type: 'module' });
      visWorker.onmessage = (e) => visWaiting.get(e.data.id)?.(e.data.r);
      visWorker.onerror = (e) => {
        // Ohne Modul-Worker (ältere Browser): im Hauptfenster rechnen — dauert bei 60 000 Stichen ~40 ms.
        e.preventDefault?.();
        visWorker = false;
        for (const [id, fn] of visWaiting) if (id === visSeq) fn(classify(payload));
        visWaiting.clear();
      };
    } catch {
      visWorker = false;
    }
  }
  if (!visWorker) {
    local();
    return;
  }
  visWaiting.set(my, done);
  visWorker.postMessage({ id: my, d: payload });
}

// ------------------------------------------------------------ Stellen ansehen

const EXPLORE = {
  visible: { one: 'Sichtbare Verbindung', none: 'Keine sichtbaren Verbindungen — alles liegt unter späteren Stichen.', minMm: 12 },
  jumps: { one: 'Sprungstelle', none: 'Keine Bewegung ist zu lang für die Maschine.', minMm: 16 },
  color: { one: 'Farbwechsel', none: 'Keine Farbwechsel.', minMm: 30 },
  trim: { one: 'Schneide-Pause', none: 'Keine Schneide-Pausen.', minMm: 30 },
};

A.explore = (type, filter = null) => {
  if (!A.design) return;
  if (A.explorer && A.explorer.type === type && A.explorer.filter === filter) {
    closeExplorer();
    return;
  }
  if (A.view.mode !== 'stitch') setViewMode('stitch');
  A.explorer = { type, filter, items: [], current: 0 };
  rebuildExplorer(true);
  refresh();
};

function rebuildExplorer(go = false) {
  const x = A.explorer;
  if (!x) return;
  const items = exploreItems(A.design, A.vis, x.type, x.filter);
  x.pending = items === null;
  x.items = items || [];
  x.current = Math.min(x.current, Math.max(0, x.items.length - 1));
  viewer.setFocus(x.items.length ? { items: x.items, current: x.current } : null);
  renderExplorer();
  if ((go || x.goWhenReady) && x.items.length) {
    x.goWhenReady = false;
    gotoItem(x.current);
  } else if (go && x.pending) x.goWhenReady = true;
}

function gotoItem(i) {
  const x = A.explorer;
  if (!x || !x.items.length) return;
  x.current = (i + x.items.length) % x.items.length;
  const it = x.items[x.current];
  viewer.setFocus({ items: x.items, current: x.current });
  viewer.zoomTo(it.bbox, EXPLORE[x.type === 'pauses' ? it.marker : x.type].minMm);
  // Pausen gehören in den Ablauf: der Zeitpunkt der Pause zeigt, was bis dahin gestickt ist.
  if (x.type === 'pauses') timeline.seek(it.pause.at);
  renderExplorer();
}

function closeExplorer() {
  if (!A.explorer) return;
  A.explorer = null;
  viewer.setFocus(null);
  renderExplorer();
  renderOverview($('overviewBody'), A);
}

function renderExplorer() {
  const bar = $('explorer');
  const x = A.explorer;
  bar.hidden = !x;
  if (!x) return;
  const kind = x.type === 'pauses' ? x.filter || 'color' : x.type;
  const E = EXPLORE[kind];
  const n = x.items.length;
  const it = x.items[x.current];
  const d = A.design;
  let head, detail = [];
  if (x.pending) {
    head = 'Sichtbare Verbindungen';
    detail = ['werden gesucht …'];
  } else if (!n) {
    head = E.none;
  } else {
    head = `${x.type === 'pauses' && !x.filter ? (it.marker === 'trim' ? 'Schneide-Pause' : 'Farbwechsel') : E.one} ${fmt.int(x.current + 1)} von ${fmt.int(n)}`;
    if (x.type === 'visible') {
      const parts = [];
      if (it.bare >= 0.05) parts.push(h('span', { class: 'xp-bare' }, `${fmt.num(it.bare, 1)} mm auf dem Stoff`));
      if (it.onTop >= 0.05) parts.push(h('span', { class: 'xp-ontop' }, `${fmt.num(it.onTop, 1)} mm auf der Stickerei`));
      detail = [`${fmt.num(it.len, 1)} mm${it.bridge ? ' · Brücke' : ''}`, ...parts, `bei Stich ${fmt.int(it.entry)}`];
      if (x.current === 0 && n > 1) detail.push('längste zuerst');
    } else if (x.type === 'jumps') {
      const what = it.count > 1 ? `${fmt.int(it.count)} Sprünge hintereinander, bis ${fmt.num(it.units / 10, 1)} mm je Stich` : `ein Sprung: ${fmt.num(it.units / 10, 1)} mm in einem Stich`;
      detail = [`${what} (Grenze ${fmt.num(d.local.limitUnits / 10, 1)} mm)`, `bei Stich ${fmt.int(it.entry)}`];
    } else {
      const p = it.pause;
      const sec = (p.at * 60) / A.settings.machine.spm;
      if (p.type === 'color') detail = [`weiter mit ${A.threadLabel(d.blockColors[p.block], { index: p.block })}`, `nach Stich ${fmt.int(p.at)} · ${fmt.clock(sec)} min`];
      else detail = ['anhalten, Faden abschneiden, zur nächsten Stelle kurbeln', `nach Stich ${fmt.int(p.at)} · ${fmt.clock(sec)} min`];
    }
  }
  const nav = n > 1;
  const inTimeline = n && x.type !== 'pauses'
    ? h('button', { type: 'button', class: 'link-btn', title: 'Den Ablauf bis zu dieser Stelle zeigen', onclick: () => timeline.seek(it.entry) }, 'Im Ablauf zeigen')
    : null;
  const parts = [
    h('button', { type: 'button', class: 'xp-btn', 'aria-label': 'Vorige Stelle (Bild ↑)', title: 'Vorige Stelle (Bild ↑)', disabled: !nav || null, onclick: () => gotoItem(x.current - 1) }, icon('chevron', 'icon xp-prev')),
    h('div', { class: 'xp-text', role: 'status', 'aria-live': 'polite' }, h('b', {}, head), detail.length ? h('span', { class: 'xp-detail' }, detail.flatMap((t, i) => (i ? [' · ', t] : [t]))) : null),
    inTimeline,
    h('button', { type: 'button', class: 'xp-btn', 'aria-label': 'Nächste Stelle (Bild ↓)', title: 'Nächste Stelle (Bild ↓)', disabled: !nav || null, onclick: () => gotoItem(x.current + 1) }, icon('chevron', 'icon xp-next')),
    h('button', { type: 'button', class: 'xp-btn xp-close', 'aria-label': 'Schließen (Esc)', title: 'Schließen (Esc)', onclick: closeExplorer }, icon('x')),
  ];
  bar.replaceChildren(...parts.filter(Boolean));
}

A.toggleConnectors = () => {
  A.view.connectors = !A.view.connectors;
  viewer.setOptions({ connectors: A.view.connectors });
  if (A.view.connectors && A.view.mode !== 'stitch') setViewMode('stitch');
  saveView();
  updateToolbar();
  renderOverview($('overviewBody'), A);
};

// ------------------------------------------------------------ Bilder & Dateien

A.openFile = () => $('fileInput').click();

/** Fehlermeldung beim Öffnen — ohne den Dateinamen doppelt zu nennen, wenn der Server ihn schon sagt. */
function openError(name, e, verb) {
  return e.message && e.message.includes(name) ? e.message : `„${name}“ ließ sich nicht ${verb}: ${e.message}`;
}

/**
 * Zählt jedes Öffnen (Bild, Stickdatei, Wiederherstellen nach dem Neuladen): Nur das zuletzt
 * begonnene darf das Fenster übernehmen — ein langsameres früheres (großes Bild) kommt sonst
 * nach dem späteren an und ersetzt es.
 */
let openGen = 0;

/**
 * Der Export-Dialog gehört zum geöffneten Bild: vor einem neuen Bild schließen — sonst
 * speicherte er das neue Muster unter dem alten Namen. Während ein Export läuft, abweisen.
 */
function closeExportForOpen() {
  const dlg = $('exportDialog');
  if (!dlg.open) return true;
  if (exportDlg.busy) {
    A.toast('Der Export läuft noch — bitte warten, bis er fertig ist, dann neu öffnen.', 'warn');
    return false;
  }
  dlg.close();
  return true;
}

async function openAny(file, nameOverride) {
  const name = nameOverride || file.name || 'Bild.png';
  if (!closeExportForOpen()) return;
  if (/\.dst$/i.test(name)) return openStitchFile(file, name);
  if (file.type && !file.type.startsWith('image/') && !/\.(png|jpe?g|gif|bmp)$/i.test(name)) {
    A.toast(`„${name}“ ist kein unterstütztes Bild. Möglich sind PNG, JPEG, GIF, BMP oder eine DST-Stickdatei.`, 'warn');
    return;
  }
  const my = ++openGen;
  setBusy(true, 'Bild wird geladen …');
  try {
    const r = await api.upload('/api/image', file, name);
    if (my !== openGen) return; // inzwischen etwas anderes geöffnet
    if (!closeExportForOpen()) {
      setBusy(false);
      return;
    }
    if (ctrl) ctrl.abort();
    seq++;
    A.image = r;
    // Die Bytes bleiben hier: fällt das Bild aus dem Speicher des Servers, wird es neu hochgeladen.
    A.imageBlob = file;
    A.mode = 'image';
    A.file = null;
    A.analysis = null;
    A.analysisKey = '';
    A.imagesKey = '';
    A.plan = null;
    A.vis = null;
    A.planError = null;
    A.selectedRgb = null;
    A.fitNext = true;
    A.autoLabels = false;
    // Eine offene Pipette gehört zum alten Bild — sonst setzt der nächste Klick in die Vorschau den Hintergrund.
    stopPicking();
    closeExplorer();
    showEmptyNote('');
    // Ebenen-Abweichungen und die gepickte Hintergrundfarbe gehören zum alten Bild.
    A.settings.layers = [];
    A.settings.backgroundRgb = 'auto';
    viewer.setDesign(null);
    viewer.setImages({ working: null, labels: null, canvasMm: null });
    timeline.setDesign(null, A.settings.machine.spm);
    if (A.view.mode === 'labels' || A.view.mode === 'image') setViewMode('stitch', false);
    refresh();
    scheduleAutosave();
    await runPipeline();
  } catch (e) {
    if (my !== openGen) return;
    setBusy(false);
    A.toast(openError(name, e, 'öffnen'), 'warn');
  }
}

async function openStitchFile(file, name) {
  // Eine laufende Bildberechnung darf die Dateiansicht nicht überschreiben; sie wird beim Zurückkehren neu gestartet.
  clearTimeout(planTimer);
  if (ctrl) ctrl.abort();
  seq++;
  const my = ++openGen;
  setBusy(true, 'Stickdatei wird gelesen …');
  try {
    // Geprüft wird für die Maschine dieses Fensters — nicht mit den zuletzt irgendwo gesendeten Einstellungen.
    const machine = encodeURIComponent(JSON.stringify({ machine: A.settings.machine }));
    const r = await api.upload(`/api/stitchfile?settings=${machine}`, file, name);
    if (my !== openGen) return; // inzwischen etwas anderes geöffnet
    // Eine während des Lesens angestoßene Bildberechnung darf die Dateiansicht nicht überschreiben.
    clearTimeout(planTimer);
    if (ctrl) ctrl.abort();
    seq++;
    // Die Grenze nennt der Server (stats.maxStepUnits) — dieselbe, mit der er die Datei geprüft hat.
    const design = decodeDesign(r, A.limitUnits());
    const check = Array.isArray(r.check) ? r.check : (r.check && r.check.problems) || [];
    A.file = { name, design, stats: r.stats || {}, check, report: Array.isArray(r.check) ? null : r.check, notes: r.notes || [], warnings: r.warnings || [] };
    A.mode = 'file';
    stopPicking();
    closeExplorer();
    setViewMode('stitch', false);
    viewer.setDesign(design, { fit: true });
    timeline.setDesign(design, A.settings.machine.spm);
    updateHoop();
    const k = A.file.check.length;
    setStatus(k ? 'warn' : 'ok', k ? `${k} ${k === 1 ? 'Problem' : 'Probleme'}` : 'Geprüft', 'Ergebnis der Prüfung für die eigene Maschine');
    refresh();
  } catch (e) {
    if (my !== openGen) return;
    A.toast(openError(name, e, 'lesen'), 'warn');
    schedulePlan(0);
  } finally {
    if (my === openGen) setBusy(false, null, A.mode === 'file');
  }
}

function backToImage() {
  A.mode = A.image ? 'image' : 'empty';
  A.file = null;
  closeExplorer();
  const d = A.plan?.design || null;
  viewer.setDesign(d, { fit: true });
  if (d) viewer.setVis(A.vis);
  timeline.setDesign(d, A.settings.machine.spm);
  updateHoop();
  if (A.mode === 'image') {
    if (!A.plan || A.plan.key !== JSON.stringify(A.settings)) schedulePlan(0);
    restoreStatus();
    if (A.planErrorKind === 'warn' && !A.plan) setViewMode('labels', false);
  } else setStatus('idle', 'Bereit');
  refresh();
}

/** Status nach Laden/Abbruch wieder auf den Stand der Vorschau setzen. */
function restoreStatus() {
  if (A.mode === 'file') return;
  if (A.plan && A.plan.key === JSON.stringify(A.settings)) setStatus('ok', 'Aktuell', 'Die Vorschau entspricht den Einstellungen.');
  else if (A.planError) setStatus(A.planErrorKind === 'error' ? 'error' : 'warn', A.planErrorKind === 'error' ? 'Fehler' : 'Nur Farbflächen', A.planError);
  else if (A.plan) setStatus('pending', 'Geändert …', 'Die Vorschau wird gleich neu berechnet.');
  else setStatus('idle', 'Bereit');
}

// ------------------------------------------------------------ Hintergrund wählen

A.pickBackground = (on) => {
  A.picking = on;
  viewer.setPicking(on);
  if (on) {
    A.viewBeforePick = A.view.mode;
    setViewMode('image', false);
    A.toast('Ins Bild klicken, um die Hintergrundfarbe zu wählen. Esc bricht ab.', 'pipette');
  } else if (A.viewBeforePick) {
    setViewMode(A.viewBeforePick, false);
    A.viewBeforePick = null;
  }
  refresh();
};

function samplePixel(xMm, yMm) {
  const a = A.analysis;
  const img = viewer.images.working;
  if (!a || !img) return null;
  if (!A.workingPixels) {
    const cv = document.createElement('canvas');
    cv.width = img.naturalWidth;
    cv.height = img.naturalHeight;
    const g = cv.getContext('2d', { willReadFrequently: true });
    g.drawImage(img, 0, 0);
    A.workingPixels = g;
  }
  const px = Math.floor((xMm / a.canvas.widthMm) * img.naturalWidth);
  const py = Math.floor((yMm / a.canvas.heightMm) * img.naturalHeight);
  if (px < 0 || py < 0 || px >= img.naturalWidth || py >= img.naturalHeight) return null;
  const [r, g, b, al] = A.workingPixels.getImageData(px, py, 1, 1).data;
  if (al < 128) return null;
  return '#' + [r, g, b].map((v) => v.toString(16).padStart(2, '0')).join('').toUpperCase();
}

// ----------------------------------------------------------------- Oberfläche

let viewer, timeline, sidebar, exportDlg, form;

function refresh() {
  const app = $('app');
  app.dataset.mode = A.mode;
  sidebar.refresh();
  renderOverview($('overviewBody'), A);
  const docName = $('docName');
  if (A.mode === 'file') docName.textContent = `${A.file.name} — nur ansehen`;
  else docName.textContent = A.image ? A.image.name : 'Kein Bild geöffnet';
  docName.title = docName.textContent;
  $('fileMode').hidden = A.mode !== 'file';
  const back = $('backToImageBtn');
  back.hidden = !A.image;
  back.querySelector('span').textContent = A.image ? `Zurück zu ${A.image.name}` : 'Zurück zum Bild';
  $('sidebarBody').inert = A.mode === 'file';
  const exp = $('exportBtn');
  exp.disabled = A.mode !== 'image';
  exp.title = A.mode === 'file' ? 'Stickdateien werden hier nur angesehen' : A.mode === 'empty' ? 'Zuerst ein Bild öffnen' : `Exportieren (${fmt.key('E')})`;
  updateViewMessage();
  updateToolbar();
  const row = A.mode === 'image' ? A.selectedRow() : null;
  viewer.setFocusLayer(row ? row.index : null);
  document.querySelector('[data-speed="1"]').title = `Wie die Maschine: ${fmt.int(A.settings.machine.spm)} Stiche/min`;
}

function updateHoop() {
  const hp = hoopDims();
  viewer.setHoop(hp, A.hoopFit().state === 'over' ? overflowAmount() : 0);
}

function overflowAmount() {
  const d = A.design;
  if (d && d.n) return hoopOverflow(d, hoopDims());
  const w = A.settings.widthMm;
  const hh = A.settings.keepAspect ? A.derivedHeight() : A.settings.heightMm;
  return hh ? rectOverflow(w, hh, hoopDims()) : 0;
}

let progressTimer = 0;
function setBusy(on, message, keepStatus = false) {
  A.busy = on;
  const vp = $('viewport');
  vp.classList.toggle('is-busy', on);
  vp.classList.toggle('is-stale', on && !!A.design && A.mode === 'image');
  clearInterval(progressTimer);
  if (on) {
    setStatus('busy', message || 'Berechne …');
    setProgress(0.02);
    progressTimer = setInterval(pollProgress, 250);
  } else if (!keepStatus && ['busy', 'pending'].includes($('status').dataset.state)) {
    restoreStatus();
  }
  updateViewMessage();
}

async function pollProgress() {
  try {
    const p = await api.get('/api/progress');
    if (!A.busy || !p || !p.running) return;
    const pct = Math.round((p.fraction || 0) * 100);
    setStatus('busy', `Berechne … ${pct} %`, p.message || '');
    setProgress(p.fraction || 0);
  } catch {
    /* Fortschritt ist nur Anzeige */
  }
}

function setProgress(f) {
  const w = `${Math.max(2, Math.min(100, f * 100))}%`;
  $('status').querySelector('.status-bar > span').style.setProperty('--p', w);
  $('busyBar').querySelector('span').style.setProperty('--p', w);
}

function setStatus(state, text, title = '') {
  const s = $('status');
  s.dataset.state = state;
  s.querySelector('.status-text').textContent = text;
  s.title = title || text;
  if (state !== 'pending' && state !== 'busy') $('viewport').classList.remove('is-stale');
}

function updateViewMessage() {
  const m = $('viewMessage');
  let content = null;
  let kind = '';
  if (A.mode === 'image' && A.view.mode === 'stitch' && !A.plan) {
    if (A.planError) {
      kind = A.planErrorKind === 'error' ? 'is-error' : 'is-warn';
      const actions = h('p', {}, h('button', { type: 'button', class: 'btn btn-small', onclick: () => setViewMode('labels') }, 'Farbflächen zeigen'));
      content = [icon(kind === 'is-error' ? 'warn' : 'info'), h('div', {}, h('b', {}, kind === 'is-error' ? 'Die Stiche ließen sich nicht berechnen' : 'Noch keine Stiche'), h('p', {}, A.planError), actions)];
    } else if (A.busy) {
      content = [icon('stitch'), h('div', {}, h('b', {}, 'Stiche werden berechnet …'), h('p', {}, 'Einen Moment — die Vorschau erscheint gleich hier.'))];
    }
  } else if (A.mode === 'image' && A.view.mode === 'stitch' && A.plan && A.plan.design.n === 0) {
    content = [icon('info'), h('div', {}, h('b', {}, 'Nichts zu sticken'), h('p', {}, 'Alle Ebenen sind ausgeblendet oder stehen auf „Nicht sticken“. In der Ebenenliste lassen sie sich wieder einschalten.'))];
  }
  if (A.mode === 'image' && A.view.mode !== 'stitch' && !A.analysis && !A.busy && A.planErrorKind === 'error') {
    kind = 'is-error';
    content = [icon('warn'), h('div', {}, h('b', {}, 'Das Bild ließ sich nicht aufbereiten'), h('p', {}, A.planError || ''))];
  }
  m.hidden = !content;
  m.className = `view-message ${kind}`;
  if (content) m.replaceChildren(...content);
}

function setViewMode(mode, remember = true) {
  if (remember) A.autoLabels = false;
  A.view.mode = mode;
  viewer.setMode(mode);
  if (mode !== 'stitch') {
    timeline.stop();
    closeExplorer();
    ensureImages();
  }
  // Automatische Wechsel (Planer fehlt, Pipette) werden nicht gemerkt — sonst startet die nächste Sitzung darin.
  if (remember) saveView();
  updateToolbar();
  updateViewMessage();
}

function updateToolbar() {
  for (const b of document.querySelectorAll('[data-view]')) {
    const on = b.dataset.view === A.view.mode;
    b.setAttribute('aria-checked', String(on));
    b.tabIndex = on ? 0 : -1;
    b.disabled = A.mode === 'file' && b.dataset.view !== 'stitch';
  }
  for (const b of document.querySelectorAll('[data-opt]')) {
    b.setAttribute('aria-pressed', String(!!A.view[b.dataset.opt]));
    b.disabled = b.dataset.opt !== 'hoop' && A.view.mode !== 'stitch';
  }
  for (const b of document.querySelectorAll('[data-fabric]')) b.setAttribute('aria-checked', String(b.dataset.fabric === A.view.fabric));
  $('fabricColor').value = A.view.fabricCustom;
  const fabricKey = `${A.view.fabric}|${A.view.fabricCustom}|${devicePixelRatio}`;
  if (timeline.fabric !== fabricKey) timeline.setFabric(fabricKey, makeFabric(A.view.fabric, A.view.fabricCustom, devicePixelRatio || 1));
  const legend = $('legend');
  legend.hidden = !(A.view.connectors && A.view.mode === 'stitch' && A.design);
  // Mit Sichtbarkeit (eigene Pläne) nach „verdeckt/sichtbar“, bei fremden Dateien nach Art.
  legend.classList.toggle('is-file', A.mode === 'file');
  $('ovToggle').setAttribute('aria-expanded', String(A.view.overview));
  $('ovToggle').setAttribute('aria-label', A.view.overview ? 'Übersicht einklappen' : 'Übersicht ausklappen');
  $('app').classList.toggle('ov-collapsed', !A.view.overview);
}

A.toast = (text, ic = 'info', list = null, action = null) => {
  const btn = action ? h('button', { type: 'button', class: 'toast-btn', onclick: () => (action.run(), t.remove()) }, action.label) : null;
  const t = h('div', { class: 'toast', role: 'status' }, icon(ic), h('div', {}, text, list && list.length ? h('ul', {}, list.slice(0, 6).map((x) => h('li', {}, x))) : null), btn);
  $('toasts').append(t);
  setTimeout(() => t.remove(), action ? 9000 : list && list.length ? 9000 : 4500);
};

/** Helles Garn auf hellem Stoff sieht man kaum: einmal je Bild dunklen Stoff anbieten. */
function suggestFabric(design) {
  if (!design || !design.n || A.fabricHintFor === A.image?.imageId) return;
  const lightFabric = A.view.fabric === 'light' || (A.view.fabric === 'custom' && luminance(color(A.view.fabricCustom)) > 0.5);
  if (!lightFabric || !design.blockColors.every((c) => luminance(c) > 0.7)) return;
  A.fabricHintFor = A.image?.imageId;
  A.toast('Helles Garn ist auf hellem Stoff schwer zu sehen.', 'info', null, {
    label: 'Dunklen Stoff zeigen',
    run: () => {
      A.view.fabric = 'dark';
      viewer.setOptions({ fabric: 'dark' });
      saveView();
      updateToolbar();
    },
  });
}

A.confirm = ({ title, text, ok = 'OK', danger = false }) =>
  new Promise((resolve) => {
    const dlg = $('confirmDialog');
    const done = (v) => {
      dlg.close();
      resolve(v);
    };
    dlg.replaceChildren(
      h(
        'div',
        { class: 'dlg' },
        h('div', { class: 'dlg-head' }, h('h2', { class: 'dlg-title', id: 'confirmTitle' }, title)),
        h('div', { class: 'dlg-body' }, h('p', { class: 'dlg-text' }, text)),
        h('div', { class: 'dlg-foot' }, h('span', { class: 'spacer' }), h('button', { type: 'button', class: 'btn', onclick: () => done(false) }, 'Abbrechen'), h('button', { type: 'button', class: `btn btn-primary ${danger ? 'btn-danger-fill' : ''}`, onclick: () => done(true) }, ok)),
      ),
    );
    dlg.onclose = () => resolve(false);
    dlg.showModal();
    dlg.querySelector('.btn-primary').focus();
  });

// ------------------------------------------------------------------ Farbschema

const THEMES = ['system', 'light', 'dark'];
function applyTheme(t) {
  const root = document.documentElement;
  if (t === 'system') delete root.dataset.theme;
  else root.dataset.theme = t;
  const dark = t === 'dark' || (t === 'system' && matchMedia('(prefers-color-scheme: dark)').matches);
  root.dataset.resolvedTheme = dark ? 'dark' : 'light';
  const btn = $('themeBtn');
  btn.replaceChildren(icon(t === 'system' ? 'auto' : t === 'light' ? 'sun' : 'moon'));
  const label = { system: 'wie das System', light: 'hell', dark: 'dunkel' }[t];
  btn.setAttribute('aria-label', `Farbschema: ${label} — klicken zum Wechseln`);
  btn.title = `Farbschema: ${label}`;
  try {
    if (t === 'system') localStorage.removeItem('stick.theme');
    else localStorage.setItem('stick.theme', t);
  } catch {
    /* nur Komfort */
  }
  viewer?.readTheme();
  timeline?.readTheme();
}
function currentTheme() {
  const t = document.documentElement.dataset.theme;
  return t === 'light' || t === 'dark' ? t : 'system';
}

// ------------------------------------------------------------------ Verdrahtung

/** Kürzel in Titeln und Tastenschildern: auf dem Mac „⌘“, sonst „Strg+“. */
function platformKeys() {
  if (fmt.IS_MAC) return;
  for (const el of document.querySelectorAll('[title*="⌘"], [aria-label*="⌘"]')) {
    for (const a of ['title', 'aria-label']) if (el.hasAttribute(a)) el.setAttribute(a, el.getAttribute(a).replaceAll('⌘', 'Strg+'));
  }
  for (const k of document.querySelectorAll('kbd, [data-kbd]')) k.textContent = k.textContent.replaceAll('⌘', 'Strg+');
}

function wire() {
  $('openBtn').addEventListener('click', A.openFile);
  $('emptyOpenBtn').addEventListener('click', A.openFile);
  $('fileOpenImageBtn').addEventListener('click', A.openFile);
  $('backToImageBtn').addEventListener('click', backToImage);
  $('keysBtn').addEventListener('click', () => showKeys($('keysDialog')));
  $('fileInput').addEventListener('change', (e) => {
    const f = e.target.files[0];
    e.target.value = '';
    if (f) openAny(f);
  });
  $('exportBtn').addEventListener('click', () => {
    if (A.mode === 'image') exportDlg.open();
  });
  $('themeBtn').addEventListener('click', () => applyTheme(THEMES[(THEMES.indexOf(currentTheme()) + 1) % THEMES.length]));
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => applyTheme(currentTheme()));
  $('ovToggle').addEventListener('click', () => {
    A.view.overview = !A.view.overview;
    saveView();
    updateToolbar();
  });

  // Ansicht
  const viewBtns = [...document.querySelectorAll('[data-view]')];
  viewBtns.forEach((b, i) => {
    b.addEventListener('click', () => setViewMode(b.dataset.view));
    b.addEventListener('keydown', (e) => {
      const d = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
      if (!d) return;
      e.preventDefault();
      const next = viewBtns[(i + d + viewBtns.length) % viewBtns.length];
      if (!next.disabled) {
        setViewMode(next.dataset.view);
        next.focus();
      }
    });
  });
  for (const b of document.querySelectorAll('[data-opt]')) {
    b.addEventListener('click', () => {
      const k = b.dataset.opt;
      if (k === 'connectors') {
        A.toggleConnectors();
        return;
      }
      A.view[k] = !A.view[k];
      viewer.setOptions({ [k]: A.view[k] });
      saveView();
      updateToolbar();
    });
  }
  for (const b of document.querySelectorAll('button[data-fabric]')) {
    b.addEventListener('click', () => {
      A.view.fabric = b.dataset.fabric;
      viewer.setOptions({ fabric: A.view.fabric });
      saveView();
      updateToolbar();
    });
  }
  $('fabricColor').addEventListener('input', (e) => {
    A.view.fabric = 'custom';
    A.view.fabricCustom = e.target.value;
    viewer.setOptions({ fabric: 'custom', fabricCustom: e.target.value });
    saveView();
    updateToolbar();
  });
  $('zoomIn').addEventListener('click', () => viewer.zoomCenter(1.25));
  $('zoomOut').addEventListener('click', () => viewer.zoomCenter(0.8));
  $('zoomFit').addEventListener('click', () => viewer.fit());

  viewer.onZoom = (p) => {
    $('zoomVal').textContent = `${p < 10 ? fmt.num(p, 1) : fmt.int(p)} %`;
  };
  viewer.onCursor = (x, y) => {
    $('cursorReadout').textContent = x === null ? '' : `x ${fmt.num(x, 1)}  y ${fmt.num(y, 1)} mm`;
  };
  viewer.onPick = (x, y) => {
    const hex = samplePixel(x, y);
    if (!hex) {
      A.toast('Dort ist kein Bild — bitte auf eine Stelle des Hintergrunds klicken.', 'info');
      return;
    }
    A.pickBackground(false);
    A.set('backgroundRgb', hex);
  };

  // Tastatur
  document.addEventListener('keydown', onKey);

  // Einfügen (Bildschirmfotos!)
  document.addEventListener('paste', (e) => {
    if (isTyping(e.target)) return;
    const items = [...(e.clipboardData?.items || [])];
    const item = items.find((it) => it.kind === 'file' && it.type.startsWith('image/'));
    if (!item) {
      const tip = fmt.IS_MAC ? 'Tipp: Bildschirmfoto mit ⌘⇧4 und gedrückter ctrl-Taste landet direkt in der Zwischenablage.' : 'Tipp: Bildschirmfoto mit Windows+Umschalt+S landet direkt in der Zwischenablage.';
      A.toast(`In der Zwischenablage ist kein Bild. ${tip}`, 'info');
      return;
    }
    e.preventDefault();
    const file = item.getAsFile();
    const stamp = new Date().toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' }).replace(':', '.');
    const ext = (file.type.split('/')[1] || 'png').replace('jpeg', 'jpg');
    openAny(file, `Eingefügtes Bild ${stamp}.${ext}`);
  });

  // Ziehen & Ablegen, überall im Fenster
  let depth = 0;
  const hasFiles = (e) => [...(e.dataTransfer?.types || [])].includes('Files');
  addEventListener('dragenter', (e) => {
    if (!hasFiles(e)) return;
    e.preventDefault();
    depth++;
    $('dropOverlay').hidden = false;
    $('app').classList.add('is-dragover');
  });
  addEventListener('dragover', (e) => {
    if (!hasFiles(e)) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = 'copy';
  });
  addEventListener('dragleave', () => {
    depth = Math.max(0, depth - 1);
    if (!depth) {
      $('dropOverlay').hidden = true;
      $('app').classList.remove('is-dragover');
    }
  });
  addEventListener('drop', (e) => {
    if (!hasFiles(e)) return;
    e.preventDefault();
    depth = 0;
    $('dropOverlay').hidden = true;
    $('app').classList.remove('is-dragover');
    const f = e.dataTransfer.files[0];
    if (f) openAny(f);
  });

  $('retryBtn').addEventListener('click', async () => {
    try {
      await api.get('/api/info');
      if (A.mode === 'image') runPipeline();
    } catch {
      A.toast('Immer noch keine Verbindung.', 'warn');
    }
  });
  onConnection((online) => {
    $('banner').hidden = online;
  });
}

function isTyping(t) {
  return !!t && (t.matches?.('input:not([type=range]):not([type=checkbox]):not([type=radio]):not([type=color]), textarea, select, [contenteditable]') ?? false);
}

function onKey(e) {
  const mod = e.metaKey || e.ctrlKey;
  const k = e.key;
  if (mod && (k === 'o' || k === 'O')) {
    e.preventDefault();
    A.openFile();
    return;
  }
  if (mod && (k === 'e' || k === 'E')) {
    e.preventDefault();
    if (A.mode === 'image' && !$('exportDialog').open) exportDlg.open();
    return;
  }
  if (mod && k === '0') {
    e.preventDefault();
    viewer.fit();
    return;
  }
  if (mod && (k === '+' || k === '=')) {
    e.preventDefault();
    viewer.zoomCenter(1.25);
    return;
  }
  if (mod && k === '-') {
    e.preventDefault();
    viewer.zoomCenter(0.8);
    return;
  }
  if (document.querySelector('dialog[open]')) return;
  if (k === 'Escape' && A.picking) {
    A.pickBackground(false);
    return;
  }
  if (k === 'Escape' && A.explorer) {
    closeExplorer();
    return;
  }
  if (mod || e.altKey || isTyping(e.target)) return;
  const t = e.target;
  const ownArrows = t.closest?.('[role=radiogroup], [role=slider]:not(.seam), .dial, .layer, .tiles, input[type=range]');
  if (k === '?') {
    e.preventDefault();
    showKeys($('keysDialog'));
  } else if (k === ' ' && (t === document.body || t.id === 'view' || t.classList?.contains('seam'))) {
    e.preventDefault();
    if (A.view.mode !== 'stitch' && A.design) setViewMode('stitch');
    timeline.toggle();
  } else if ((k === 'ArrowLeft' || k === 'ArrowRight') && !ownArrows) {
    if (!A.design) return;
    e.preventDefault();
    timeline.step((k === 'ArrowLeft' ? -1 : 1) * (e.shiftKey ? 100 : 1));
  } else if ((k === 'Home' || k === 'End') && !ownArrows && !t.classList?.contains('seam')) {
    if (!A.design) return;
    e.preventDefault();
    timeline.stop();
    timeline.seek(k === 'Home' ? 0 : timeline.total);
  } else if ((k === 'PageDown' || k === 'PageUp') && !ownsPageKeys(t)) {
    // Bild ↓/↑: nächste/vorige Stelle in der Stellen-Ansicht, sonst nächste/vorige Pause im Ablauf.
    if (!A.design) return;
    e.preventDefault();
    const dir = k === 'PageDown' ? 1 : -1;
    if (A.explorer && A.explorer.items.length) gotoItem(A.explorer.current + dir);
    else if (!timeline.jumpPause(dir)) A.toast(dir > 0 ? 'Danach kommt keine Pause mehr.' : 'Davor liegt keine Pause.', 'info');
  } else if (['1', '2', '3'].includes(k) && !t.closest?.('input')) {
    const mode = ['stitch', 'image', 'labels'][Number(k) - 1];
    if (A.mode === 'file' && mode !== 'stitch') return;
    setViewMode(mode);
  } else if ((k === 'v' || k === 'V') && !t.closest?.('input')) {
    if (A.design) A.toggleConnectors();
  }
}

// --------------------------------------------------------------------- Start

async function connect() {
  for (;;) {
    try {
      return await api.get('/api/info');
    } catch (e) {
      $('banner').hidden = false;
      await new Promise((r) => setTimeout(r, 2500));
    }
  }
}

async function boot() {
  platformKeys();
  viewer = new Viewer($('viewport'));
  timeline = new Timeline($('timeline'), {
    onSeek: (p) => viewer.setSim(p),
    onPlayState: (playing) => {
      if (playing && A.view.mode !== 'stitch') setViewMode('stitch');
    },
    // Klick auf eine Pausenmarke: die Stelle im Bild zeigen (Garnrolle oder Schere mit Ring).
    onPause: (p) => {
      if (A.view.mode !== 'stitch') setViewMode('stitch');
      const type = p.type;
      if (!A.explorer || A.explorer.type !== 'pauses' || A.explorer.filter !== null) {
        A.explorer = { type: 'pauses', filter: null, items: [], current: 0 };
        rebuildExplorer();
      }
      const i = A.explorer.items.findIndex((it) => it.pause.at === p.at && it.pause.type === type);
      if (i >= 0) gotoItem(i);
      renderOverview($('overviewBody'), A);
    },
  });
  timeline.colorName = (block) => {
    const d = A.design;
    return d ? A.threadLabel(d.blockColors[block], { index: block }) : '';
  };
  applyTheme(currentTheme());
  viewer.setOptions({ connectors: A.view.connectors, needles: A.view.needles, hoop: A.view.hoop, fabric: A.view.fabric, fabricCustom: A.view.fabricCustom });
  viewer.setMode(A.view.mode === 'stitch' ? 'stitch' : A.view.mode);
  timeline.setSpeed(A.view.speed);
  for (const b of document.querySelectorAll('[data-speed]')) {
    b.addEventListener('click', () => {
      A.view.speed = Number(b.dataset.speed);
      saveView();
    });
  }

  A.info = await connect();
  $('banner').hidden = true;
  A.settings = clone(A.info.defaults);
  let state = null;
  try {
    state = await api.get('/api/state');
    if (state && state.settings) A.settings = mergeSettings(A.settings, state.settings);
  } catch {
    /* ohne gespeicherten Stand: Voreinstellungen */
  }
  if (!Array.isArray(A.settings.layers)) A.settings.layers = [];

  form = new Form((k) => A.get(k), (k, v) => A.set(k, v));
  A.form = form;
  sidebar = new Sidebar($('sidebarBody'), A);
  exportDlg = new ExportDialog($('exportDialog'), A);
  new ProfilesMenu($('profilesBtn'), $('profilesMenu'), A);
  wire();
  updateHoop();
  refresh();
  startHeartbeat();

  // Nach einem Neuladen hält der Server das Bild oft noch; sonst freundlich zum Öffnen einladen.
  if (state && state.imageName) {
    $('app').classList.add('is-restoring');
    $('docName').textContent = `${state.imageName} wird geöffnet …`;
    const my = openGen;
    try {
      const settings = clone(A.settings);
      // Ohne Vorschaubild vom Server (ältere Version) dient das Arbeitsbild als Daumennagel.
      const a = await api.post('/api/analyze', { imageId: state.image?.imageId, settings, images: wantImages() || !state.image });
      // Während des Wiederherstellens selbst ein Bild oder eine Datei geöffnet: das gilt.
      if (my !== openGen) throw new Error('superseded');
      A.image = state.image || { name: state.imageName, thumb: a.workingPng, widthPx: a.canvas.wPx, heightPx: a.canvas.hPx, imageId: a.imageId || state.imageName };
      A.mode = 'image';
      await applyAnalysis(a, analysisKey(settings), seq, settings);
      runPipeline();
    } catch {
      if (my === openGen) showEmptyNote(`Zuletzt geöffnet: ${state.imageName}. Bilder werden nicht gespeichert — bitte noch einmal öffnen.`);
    }
    $('app').classList.remove('is-restoring');
    refresh();
  }
}

boot();
