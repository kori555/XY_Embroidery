// Linke Seitenleiste: Bild & Größe, Farben (mit Ebenenliste), Stichart, Maschine.
// Jede Einstellung hat eine Zeile Erklärung in Alltagssprache — keine Fachbegriffe ohne Übersetzung.

import { h, icon } from './controls.js';
import * as fmt from './format.js';
import { patternSvg } from './patterns.js';
import { LayerList } from './layers.js';
import { maxStepUnits, MAX_RECORD_UNITS } from './stitchdata.js';

/** Helligkeit wie auf dem Server (ColorUtil.luma), 0…255. */
function luma(hex) {
  const n = parseInt(String(hex).replace('#', ''), 16) || 0;
  return Math.floor((299 * ((n >> 16) & 255) + 587 * ((n >> 8) & 255) + 114 * (n & 255)) / 1000);
}

const KIND_NAME = { fill: 'Tatami', satin: 'Satin', run: 'Mittellinie', outline: 'Kontur' };

/** Welche Stichart welche Regler braucht (Reihenfolge = Anzeige). */
const PARAMS = {
  auto: ['angle', 'spacing', 'stitch', 'autoLimits'],
  tatami: ['angle', 'spacing', 'stitch', 'stagger'],
  cross: ['angle', 'angle2', 'spacing', 'stitch', 'stagger'],
  wave: ['angle', 'spacing', 'stitch', 'waveAmp', 'waveLength'],
  zigzag: ['angle', 'spacing', 'stitch', 'waveAmp', 'waveLength'],
  noise: ['angle', 'spacing', 'stitch', 'noiseScale', 'noiseAmp', 'seed'],
  concentric: ['spacing', 'stitch'],
  spiral: ['spacing', 'stitch'],
  satin: ['satinSpacing'],
  centerline: ['runStitch', 'runRepeats'],
  outline: ['runStitch', 'runRepeats'],
  none: [],
};

const FILL_ORDER = ['auto', 'tatami', 'cross', 'wave', 'zigzag', 'noise', 'concentric', 'spiral', 'satin', 'centerline', 'outline', 'none'];
const SHORT_LABEL = { tatami: 'Tatami', noise: 'Fluss' };

export class Sidebar {
  constructor(root, A) {
    this.root = root;
    this.A = A;
    this.form = A.form;
    this.collapsed = loadCollapsed();
    const info = A.info;
    this.fillTypes = FILL_ORDER.map((k) => info.fillTypes.find((t) => t.key === k)).filter(Boolean);
    for (const t of info.fillTypes) if (!this.fillTypes.includes(t)) this.fillTypes.push(t);

    root.append(
      this.section('image', 'Bild & Größe', this.imageSection()),
      this.section('colors', 'Farben', this.colorSection()),
      this.section('style', 'Stichart', this.styleSection()),
      this.section('machine', 'Maschine', this.machineSection(), true),
    );
  }

  refresh() {
    this.form.refresh();
    this.layerList.render();
  }

  section(id, title, body, collapsedByDefault = false) {
    const collapsed = this.collapsed[id] ?? collapsedByDefault;
    const bodyEl = h('div', { class: 'sec-body', id: `sec-${id}` }, body);
    bodyEl.hidden = collapsed;
    const sub = h('span', { class: 'sec-sub', id: `sec-${id}-sub` });
    const head = h('button', { type: 'button', class: 'sec-head', 'aria-expanded': String(!collapsed), 'aria-controls': `sec-${id}` }, icon('chevron'), title, sub);
    head.addEventListener('click', () => {
      const open = head.getAttribute('aria-expanded') !== 'true';
      head.setAttribute('aria-expanded', String(open));
      bodyEl.hidden = !open;
      this.collapsed[id] = !open;
      saveCollapsed(this.collapsed);
    });
    this.sections = this.sections || {};
    this.sections[id] = { head, body: bodyEl, sub };
    return h('section', { class: 'sec', 'data-sec': id }, head, bodyEl);
  }

  /** Abschnitt öffnen und hinscrollen (z. B. nach Klick auf den Stichart-Chip einer Ebene). */
  reveal(id) {
    const s = this.sections[id];
    if (!s) return;
    if (s.body.hidden) s.head.click();
    s.head.scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'start' });
  }

  // ------------------------------------------------------------ Bild & Größe

  imageSection() {
    const A = this.A;
    const f = this.form;

    const thumb = h('img', { class: 'image-thumb', alt: '' });
    const name = h('div', { class: 'image-name' });
    const sub = h('div', { class: 'image-sub' });
    const card = h(
      'div',
      { class: 'image-card' },
      thumb,
      h('div', { class: 'image-meta' }, name, sub, h('div', { class: 'image-actions' }, h('button', { type: 'button', class: 'link-btn', onclick: () => A.openFile() }, 'Anderes Bild …'))),
    );
    const drop = h(
      'button',
      { type: 'button', class: 'dropzone', onclick: () => A.openFile() },
      icon('open'),
      h('span', {}, h('b', {}, 'Bild öffnen'), ` — oder hineinziehen, oder mit ${fmt.key('V')} einfügen`),
    );
    const imageField = f.custom({}, h('div', {}, card, drop), () => {
      const img = A.image;
      card.hidden = !img;
      drop.hidden = !!img;
      if (img) {
        if (thumb.src !== img.thumb) thumb.src = img.thumb || '';
        name.textContent = img.name;
        name.title = img.name;
        sub.textContent = `${fmt.int(img.widthPx)} × ${fmt.int(img.heightPx)} Pixel`;
      }
    });

    // Breite und Höhe mit Seitenverhältnis-Schloss.
    const w = f.numberInput({ key: 'widthMm', min: 5, max: 1000, step: 1, digits: 1, unit: 'mm', label: 'Breite', wide: true });
    const hBox = f.numberInput({
      label: 'Höhe',
      min: 5,
      max: 1000,
      step: 1,
      digits: 1,
      unit: 'mm',
      wide: true,
      read: () => (A.get('keepAspect') ? A.derivedHeight() : A.get('heightMm')),
      write: (v) => {
        if (A.get('keepAspect')) {
          const ar = A.aspect();
          if (ar) A.set('widthMm', Math.round(v * ar * 10) / 10);
        } else A.set('heightMm', v);
      },
    });
    const lock = h('button', { type: 'button', class: 'lock-btn', 'aria-label': 'Seitenverhältnis beibehalten' });
    lock.addEventListener('click', () => {
      const keep = !A.get('keepAspect');
      if (!keep) A.setQuiet('heightMm', Math.round((A.derivedHeight() || A.get('heightMm')) * 10) / 10);
      A.set('keepAspect', keep);
    });
    const sizeGrid = h(
      'div',
      { class: 'size-grid' },
      h('label', {}, h('span', { class: 'mini-label' }, 'Breite'), w),
      lock,
      h('label', {}, h('span', { class: 'mini-label' }, 'Höhe'), hBox),
    );
    const sizeHelp = h('p', { class: 'help' });
    const sizeField = f.custom({}, h('div', { class: 'field' }, h('div', { class: 'field-head' }, h('span', { class: 'field-label' }, 'Größe auf dem Stoff')), sizeGrid, sizeHelp), () => {
      const keep = A.get('keepAspect');
      lock.setAttribute('aria-pressed', String(keep));
      lock.replaceChildren(icon(keep ? 'link' : 'unlink'));
      lock.title = keep ? 'Seitenverhältnis bleibt erhalten — klicken zum Lösen' : 'Breite und Höhe frei — klicken zum Koppeln';
      sizeHelp.textContent = keep
        ? 'Die Höhe folgt dem Motiv. Beide Maße meinen das Motiv selbst, ohne leeren Rand.'
        : 'Breite und Höhe sind frei. Wie das Motiv in dieses Format kommt, bestimmt „Einpassung“.';
    });

    const fit = f.segmented({
      key: 'fit',
      label: 'Einpassung',
      options: A.info.fitModes.map((m) => ({ value: m.key, label: m.label })),
      when: () => !A.get('keepAspect'),
      helpText: () =>
        ({
          contain: 'Das ganze Motiv passt hinein, ohne Verzerrung; es bleibt Rand.',
          cover: 'Das Format wird ganz gefüllt, ohne Verzerrung; überstehende Teile fallen weg.',
          stretch: 'Das Motiv wird auf genau dieses Format gezogen und dabei verzerrt.',
        })[A.get('fit')] || '',
      help: ' ',
    });

    const trim = f.toggle({
      key: 'trimBorder',
      label: 'Leeren Rand abschneiden',
      help: 'Transparente oder einfarbige Ränder zählen nicht zur Größe.',
    });

    // Rahmen mit Passt-Anzeige.
    const badge = h('span', { class: 'fit-badge' });
    const hoopSel = f.select({
      key: 'machine.hoopName',
      label: 'Rahmen',
      options: () => A.info.hoops.map((x) => ({ value: x.name, label: x.name === 'Eigene Größe' ? 'Eigene Größe …' : `${x.name} — ${fmt.num(x.widthMm, 0)} × ${fmt.num(x.heightMm, 0)} mm` })),
      extra: () => badge,
    });
    f.bindings.push(() => {
      const fit = A.hoopFit();
      badge.className = `fit-badge ${fit.state === 'over' ? 'is-over' : fit.state === 'unknown' ? 'is-unknown' : ''}`;
      badge.replaceChildren(icon(fit.state === 'over' ? 'warn' : fit.state === 'ok' ? 'check' : 'hoop'), fit.text);
      badge.title = fit.title || '';
    });
    const custom = h(
      'div',
      { class: 'row2-plain' },
      f.number({ key: 'machine.hoopWidthMm', label: 'Breite', unit: 'mm', min: 20, max: 1000, step: 1, digits: 1 }),
      f.number({ key: 'machine.hoopHeightMm', label: 'Höhe', unit: 'mm', min: 20, max: 1000, step: 1, digits: 1 }),
    );
    const customField = f.custom({ when: () => A.get('machine.hoopName') === 'Eigene Größe' }, h('div', { class: 'field' }, custom, f.number({ key: 'machine.hoopCornerMm', label: 'Eckenradius', unit: 'mm', min: 0, max: 500, step: 1, digits: 1, help: 'Abgerundete Ecken des Rahmens; 0 = eckig.' })));

    return [imageField, sizeField, fit, trim, hoopSel, customField];
  }

  // ------------------------------------------------------------ Farben

  colorSection() {
    const A = this.A;
    const f = this.form;

    const detected = h('p', { class: 'detected' });
    const mode = f.segmented({
      key: 'colorMode',
      label: 'Farben erkennen',
      options: A.info.colorModes.map((m) => ({ value: m.key, label: m.label })),
    });
    const det = f.custom({ when: () => A.get('colorMode') === 'auto' && !!A.analysis }, detected, () => {
      const a = A.analysis;
      if (!a) return;
      const m = a.modeUsed === 'mono' ? 'einfarbig' : 'mehrfarbig';
      const more = a.modeUsed === 'mono' ? ' — eine Garnfarbe, getrennt nach hell und dunkel' : ` — ${a.layers.length} Garnfarben`;
      detected.replaceChildren(icon('info', 'icon icon-sm'), h('span', {}, 'Erkannt: ', h('b', {}, m), more));
    });
    const count = f.stepper({
      key: 'colorCount',
      label: 'Anzahl Garnfarben',
      min: 2,
      max: 12,
      when: () => A.effectiveMode() === 'multi',
      help: 'Höchstens so viele Farben. Weniger Farben bedeuten weniger Garnwechsel.',
    });
    const threshold = f.slider({
      key: 'threshold',
      label: 'Schwelle',
      min: 0,
      max: 255,
      step: 1,
      digits: 0,
      when: () => A.effectiveMode() === 'mono',
      read: () => (A.get('autoThreshold') && A.analysis && A.analysis.thresholdUsed >= 0 ? A.analysis.thresholdUsed : A.get('threshold')),
      auto: {
        get: () => A.get('autoThreshold'),
        set: (on) => {
          if (!on && A.analysis && A.analysis.thresholdUsed >= 0) A.setQuiet('threshold', A.analysis.thresholdUsed);
          A.set('autoThreshold', on);
        },
      },
      helpText: () => (inkIsDark() ? 'Alles, was dunkler ist als die Schwelle, wird gestickt.' : 'Alles, was heller ist als die Schwelle, wird gestickt.'),
      help: ' ',
    });
    // Wie der Server (Prepare.monoMask): gestickt wird die Seite der Schwelle gegenüber dem Grund;
    // „Umkehren“ nimmt die andere. Ohne Grundfarbe (transparent) gilt: dunkel wird gestickt.
    const inkIsDark = () => {
      const a = A.analysis;
      const t = A.get('autoThreshold') && a && a.thresholdUsed >= 0 ? a.thresholdUsed : A.get('threshold');
      const bg = a && !a.transparentBackground && a.backgroundRgb ? luma(a.backgroundRgb) : -1;
      const dark = bg < 0 || bg >= t;
      return A.get('invert') ? !dark : dark;
    };
    // Schieben schaltet die Automatik ab — der Nutzer will dann offensichtlich selbst bestimmen.
    threshold.querySelector('.range').addEventListener('input', () => {
      if (A.get('autoThreshold')) A.setQuiet('autoThreshold', false);
    });
    threshold.querySelector('.num-input').addEventListener('change', () => {
      if (A.get('autoThreshold')) A.set('autoThreshold', false);
    });
    const invert = f.toggle({
      key: 'invert',
      label: 'Umkehren (hell statt dunkel)',
      when: () => A.effectiveMode() === 'mono',
      help: ' ',
      helpText: () =>
        A.get('invert')
          ? 'Gestickt wird der Grund, die Grafik bleibt als Stoff frei — wie ein Negativ.'
          : 'Gestickt wird die Grafik. Helle Schrift auf dunklem Grund erkennt das Programm selbst; Umkehren stickt stattdessen den Grund.',
    });

    // Hintergrund
    const removeBg = f.toggle({ key: 'removeBackground', label: 'Hintergrund weglassen', help: 'Die Farbe am Bildrand wird nicht gestickt — der Stoff bleibt dort frei.' });
    const swatch = h('span', { class: 'bg-swatch' });
    const bgName = h('b');
    const bgHex = h('span');
    const pipette = h('button', { type: 'button', class: 'icon-btn', 'aria-pressed': 'false', title: 'Hintergrundfarbe im Bild wählen', 'aria-label': 'Hintergrundfarbe im Bild wählen' }, icon('pipette'));
    pipette.addEventListener('click', () => A.pickBackground(!A.picking));
    const autoBtn = h('button', { type: 'button', class: 'link-btn', onclick: () => A.set('backgroundRgb', null) }, icon('reset'), 'Automatisch');
    const bgRow = f.custom(
      { when: () => A.get('removeBackground') },
      h('div', { class: 'bg-row' }, swatch, h('div', { class: 'bg-text' }, bgName, bgHex), autoBtn, pipette),
      () => {
        const picked = A.get('backgroundRgb');
        const a = A.analysis;
        const transparent = a && a.transparentBackground && !picked;
        const hex = picked || (a && a.backgroundRgb) || null;
        swatch.style.background = hex || '';
        bgName.textContent = picked ? 'Selbst gewählt' : transparent ? 'Transparent' : hex ? 'Automatisch erkannt' : 'Automatisch';
        bgHex.textContent = transparent ? 'wird nie gestickt' : hex ? hex.toUpperCase() : a ? 'kein einheitlicher Rand' : 'wird am Bildrand erkannt';
        autoBtn.hidden = !picked;
        pipette.setAttribute('aria-pressed', String(!!A.picking));
        pipette.disabled = !A.image;
      },
    );
    const tol = f.slider({
      key: 'backgroundTolerance',
      label: 'Toleranz',
      min: 0,
      max: 100,
      step: 1,
      digits: 0,
      when: () => A.get('removeBackground') && !(A.analysis && A.analysis.transparentBackground && !A.get('backgroundRgb')),
      help: 'Wie ähnlich eine Farbe dem Hintergrund sein darf, um mit wegzufallen. Höher = mehr fällt weg.',
    });

    // Ebenenliste
    this.layerList = new LayerList(A);
    const layersHead = h('div', { class: 'layers-head' }, h('p', { class: 'subgroup-title' }, 'Ebenen in Stickreihenfolge'));
    const layers = h('div', { class: 'subgroup' }, layersHead, this.layerList.el, h('p', { class: 'help' }, 'Ziehen ändert die Reihenfolge. Farbkreis = Garnfarbe wählen. Zeile anklicken, um nur diese Ebene anders zu sticken.'));

    const fine = h(
      'div',
      { class: 'subgroup' },
      h('p', { class: 'subgroup-title' }, 'Aufräumen'),
      f.slider({ key: 'minAreaMm2', label: 'Kleinste Fläche', min: 0, max: 50, sliderMax: 10, step: 0.1, digits: 1, unit: 'mm²', help: 'Kleinere Flecken gehen in der Nachbarfarbe auf — sie wären gestickt nur Knötchen.' }),
      f.slider({ key: 'minWidthMm', label: 'Schmalster Saum', min: 0, max: 2, step: 0.05, digits: 2, unit: 'mm', help: 'Schmalere Farbsäume an Kanten (vom Kantenglätten) werden der Nachbarfarbe zugeschlagen.' }),
    );

    return [
      mode,
      det,
      count,
      threshold,
      invert,
      h('div', { class: 'subgroup' }, h('p', { class: 'subgroup-title' }, 'Hintergrund'), removeBg, bgRow, tol),
      layers,
      fine,
    ];
  }

  // ------------------------------------------------------------ Stichart

  styleSection() {
    const A = this.A;
    const f = this.form;
    const out = [];

    // Geltungsbereich: Standard für alle Ebenen oder eine ausgewählte Ebene.
    const scopeSw = h('span', { class: 'scope-swatch' });
    const scopeText = h('span', { class: 'scope-text' });
    const toDefault = h('button', { type: 'button', class: 'link-btn', onclick: () => A.selectLayer(null) }, 'Standard für alle');
    const resetBtn = h('button', { type: 'button', class: 'link-btn', onclick: () => A.resetLayerStyle(A.selectedRgb) }, icon('reset'), 'Wie Standard');
    const scope = h('div', { class: 'scope' }, scopeSw, scopeText, h('span', { class: 'scope-actions' }, resetBtn, toDefault));
    out.push(
      f.custom({}, scope, () => {
        const row = A.selectedRow();
        scope.classList.toggle('is-layer', !!row);
        scopeSw.hidden = !row;
        toDefault.hidden = !row;
        resetBtn.hidden = !(row && row.ownStyle);
        if (row) {
          scopeSw.style.setProperty('--c', row.threadHex);
          scopeText.replaceChildren(
            h('span', {}, 'Nur für ', h('b', {}, row.displayName)),
            h('small', {}, row.ownStyle ? 'Eigene Einstellungen für diese Ebene' : 'Noch wie Standard — Änderungen gelten nur hier'),
          );
        } else {
          scopeText.replaceChildren(h('span', {}, h('b', {}, 'Standard für alle Ebenen')), h('small', {}, 'Eine Ebene anklicken, um nur sie anders zu sticken'));
        }
        const sub = this.sections?.style?.sub;
        if (sub) sub.textContent = row ? row.displayName : '';
      }),
    );

    // Kacheln
    const tiles = h('div', { class: 'tiles', role: 'radiogroup', 'aria-label': 'Stichart' });
    const tileEls = this.fillTypes.map((t) => {
      const b = h('button', { type: 'button', role: 'radio', class: 'tile', 'data-fill': t.key, title: t.hint }, h('span', { html: patternSvg(t.key) }).firstChild, SHORT_LABEL[t.key] || t.label);
      b.addEventListener('click', () => A.set('style.fill', t.key));
      b.addEventListener('keydown', (e) => {
        const i = tileEls.indexOf(b);
        const d = { ArrowRight: 1, ArrowLeft: -1, ArrowDown: 3, ArrowUp: -3 }[e.key];
        if (!d) return;
        e.preventDefault();
        const j = Math.max(0, Math.min(tileEls.length - 1, i + d));
        A.set('style.fill', this.fillTypes[j].key);
        tileEls[j].focus();
      });
      return b;
    });
    tiles.append(...tileEls);
    const hint = h('p', { class: 'fill-hint' });
    out.push(
      f.custom({}, h('div', { class: 'field' }, tiles, hint), () => {
        const cur = A.get('style.fill');
        tileEls.forEach((b, i) => {
          const on = this.fillTypes[i].key === cur;
          b.setAttribute('aria-checked', String(on));
          b.tabIndex = on ? 0 : -1;
        });
        const t = this.fillTypes.find((x) => x.key === cur);
        const row = A.selectedRow();
        let extra = '';
        if (cur === 'auto') extra = autoChoice(row);
        hint.replaceChildren(h('b', {}, t ? SHORT_LABEL[t.key] || t.label : cur), ' — ', t ? t.hint : '', extra ? h('span', { class: 'fill-choice' }, extra) : null);
      }),
    );

    /** Was „Automatisch“ tatsächlich gewählt hat — für die ausgewählte Ebene oder alle mit Automatik. */
    const autoChoice = (row) => {
      const describe = (r) => (r.shares.length ? r.shares.map((p) => `${KIND_NAME[p.key]}${r.shares.length > 1 ? ` ${fmt.int(p.share * 100)} %` : ''}`).join(', ') : '');
      if (row) {
        const t = describe(row);
        return t ? `Gewählt für ${row.displayName}: ${t}.` : '';
      }
      const rows = A.layerRows().filter((r) => r.fill === 'auto' && r.enabled && r.shares.length);
      if (!rows.length) return '';
      return `Gewählt: ${rows.map((r) => `${r.displayName} → ${describe(r)}`).join(' · ')}.`;
    };

    // Parameter je Stichart
    const uses = (p) => () => (PARAMS[A.get('style.fill')] || []).includes(p);
    const maxStep = () => A.maxStepMm();
    out.push(
      f.angle({ key: 'style.angleDeg', label: 'Winkel der Reihen', when: uses('angle'), help: 'Gegen den Uhrzeigersinn ab waagerecht. Glanz und Wirkung ändern sich mit der Richtung.' }),
      f.angle({ key: 'style.angle2Deg', label: 'Zweiter Winkel', when: uses('angle2'), help: 'Richtung der zweiten Lage.' }),
      f.slider({ key: 'style.spacingMm', label: 'Reihenabstand', min: 0.15, max: 5, sliderMax: 1.5, step: 0.05, digits: 2, unit: 'mm', when: uses('spacing'), help: '0,4 mm deckt normales Garn. Größer wirkt lichter und geht schneller.' }),
      f.slider({
        key: 'style.stitchMm',
        label: 'Stichlänge',
        min: 0.8,
        max: 12,
        sliderMax: 6,
        step: 0.1,
        digits: 1,
        unit: 'mm',
        when: uses('stitch'),
        help: ' ',
        helpText: () => {
          const v = A.get('style.stitchMm');
          const m = maxStep();
          return v > m
            ? `Länger als die Maschine je Stich schafft (${fmt.num(m, 1)} mm) — solche Stiche werden geteilt.`
            : 'Länger wirkt glatter und glänzender, kürzer fester.';
        },
      }),
      f.stepper({ key: 'style.stagger', label: 'Versatz der Einstiche', min: 1, max: 8, when: uses('stagger'), help: 'Nach so vielen Reihen wiederholt sich das Einstichmuster — verhindert sichtbare Rillen.' }),
      f.slider({ key: 'style.waveAmpMm', label: 'Ausschlag', min: 0, max: 10, step: 0.1, digits: 1, unit: 'mm', when: uses('waveAmp'), help: 'Wie weit die Reihen seitlich ausschwingen.' }),
      f.slider({ key: 'style.waveLengthMm', label: 'Wellenlänge', min: 1, max: 100, sliderMax: 40, step: 0.5, digits: 1, unit: 'mm', when: uses('waveLength'), help: 'Abstand von einem Wellenberg zum nächsten.' }),
      f.slider({ key: 'style.noiseScaleMm', label: 'Größe der Strömung', min: 1, max: 100, sliderMax: 40, step: 0.5, digits: 1, unit: 'mm', when: uses('noiseScale'), help: 'Große Werte ergeben weite, ruhige Bögen; kleine ein unruhiges Muster.' }),
      f.slider({ key: 'style.noiseAmpMm', label: 'Stärke', min: 0, max: 10, step: 0.1, digits: 1, unit: 'mm', when: uses('noiseAmp'), help: 'Wie stark die Reihen verbogen werden.' }),
    );
    const seedNo = h('span', { class: 'seed-no' });
    out.push(
      f.custom(
        { when: uses('seed') },
        h(
          'div',
          { class: 'field' },
          h('div', { class: 'field-head' }, h('span', { class: 'field-label' }, 'Muster'), h('span', { class: 'seed-row' }, seedNo, h('button', { type: 'button', class: 'btn btn-small', onclick: () => A.set('style.seed', 1 + Math.floor(Math.random() * 99999)) }, icon('dice'), 'Neu würfeln'))),
          h('p', { class: 'help' }, 'Gleiche Nummer, gleiches Muster — so bleibt ein gutes Ergebnis wiederholbar.'),
        ),
        () => {
          seedNo.textContent = `Nr. ${A.get('style.seed')}`;
        },
      ),
      f.slider({ key: 'style.satinSpacingMm', label: 'Dichte der Satinstiche', min: 0.2, max: 1.5, step: 0.05, digits: 2, unit: 'mm', when: uses('satinSpacing'), help: 'Abstand der Stiche entlang der Säule. 0,4 mm deckt dicht und glänzt.' }),
      f.slider({ key: 'style.runStitchMm', label: 'Stichlänge der Linie', min: 0.8, max: 5, step: 0.1, digits: 1, unit: 'mm', when: uses('runStitch'), help: 'Kürzer folgt Kurven genauer, länger wirkt ruhiger.' }),
      f.toggle({ key: 'style.runRepeats', values: [1, 3], label: 'Dreifachstich', when: uses('runRepeats'), help: 'Jede Linie vor, zurück und wieder vor — kräftiger und gut sichtbar.' }),
    );
    const limits = h(
      'div',
      { class: 'row2-plain' },
      f.number({ key: 'style.centerlineMaxWidthMm', label: 'Linie bis', unit: 'mm', min: 0, max: 5, step: 0.1, digits: 1 }),
      f.number({ key: 'style.satinMaxWidthMm', label: 'Satin bis', unit: 'mm', min: 0, max: 12, step: 0.5, digits: 1 }),
    );
    out.push(
      f.custom(
        { when: uses('autoLimits') },
        h('div', { class: 'field' }, limits, h('p', { class: 'help' }, 'Striche bis zur ersten Breite werden als Linie auf der Mitte gestickt, schmale längliche Flächen bis zur zweiten als Satin, alles Breitere als Füllung.')),
      ),
    );

    // Unterlage — nur für deckende Sticharten.
    const covers = () => {
      const t = this.fillTypes.find((x) => x.key === A.get('style.fill'));
      return !!(t && t.covers);
    };
    const underlayShort = { none: 'Keine', edge: 'Kante', fill: 'Fläche', both: 'Beides' };
    out.push(
      f.custom(
        { when: covers },
        h(
          'div',
          { class: 'subgroup' },
          f.segmented({
            key: 'style.underlay',
            label: 'Unterlage',
            small: true,
            options: A.info.underlayTypes.map((u) => ({ value: u.key, label: underlayShort[u.key] || u.label, title: u.label })),
            help: 'Eine lockere Stützlage unter der Füllung hält den Stoff glatt; kostet etwas mehr Stiche.',
          }),
          h(
            'div',
            { class: 'row2-plain' },
            f.number({ key: 'style.underlayInsetMm', label: 'Abstand zum Rand', unit: 'mm', min: 0, max: 3, step: 0.1, digits: 1, when: () => A.get('style.underlay') !== 'none' }),
            f.number({ key: 'style.underlaySpacingMm', label: 'Reihenabstand', unit: 'mm', min: 0.8, max: 10, step: 0.1, digits: 1, when: () => ['fill', 'both'].includes(A.get('style.underlay')) }),
          ),
        ),
      ),
    );

    // Rand
    const outlineShort = { none: 'Kein', run: 'Laufstich', triple: 'Dreifach', satin: 'Satin' };
    out.push(
      f.custom(
        { when: () => !['none', 'outline', 'centerline'].includes(A.get('style.fill')) },
        h(
          'div',
          { class: 'subgroup' },
          f.segmented({
            key: 'style.outline',
            label: 'Rand',
            small: true,
            options: A.info.outlineTypes.map((u) => ({ value: u.key, label: outlineShort[u.key] || u.label, title: u.label })),
            help: 'Ein Rand nach der Füllung macht Kanten sauber und betont die Form.',
          }),
          f.slider({ key: 'style.outlineWidthMm', label: 'Breite des Satinrands', min: 0.5, max: 6, step: 0.1, digits: 1, unit: 'mm', when: () => A.get('style.outline') === 'satin' }),
        ),
      ),
    );
    return out;
  }

  // ------------------------------------------------------------ Maschine

  machineSection() {
    const A = this.A;
    const f = this.form;
    const derived = h('p', { class: 'help' });
    const spm = f.slider({ key: 'machine.spm', label: 'Tempo', min: 100, max: 1500, step: 50, digits: 0, unit: 'Stiche/min', bubble: (v) => `${v}/min` });
    const spmField = f.custom({}, h('div', { class: 'field' }, spm, derived), () => {
      const s = A.get('machine.spm');
      const u = maxStepUnits(s, A.get('machine.safety') ?? 0.95);
      const capped = u >= MAX_RECORD_UNITS;
      derived.replaceChildren('Daraus folgt: höchstens ', h('b', {}, `${fmt.num(u / 10, 1)} mm`), ' Rahmenweg je Stich. ', capped ? 'Mehr fasst ein Stich in der DST-Datei nicht.' : 'Schneller heißt kürzere Stiche.');
      // Kopfzeile: die Grenze, die wirklich gilt (Tempo und „Längster Stich“).
      if (this.sections?.machine) this.sections.machine.sub.textContent = `${s}/min · max. ${fmt.num(A.limitUnits() / 10, 1)} mm`;
    });
    // „Längster Stich“: 0 = automatisch (nur das Tempo zählt). Sonst gilt die kleinere
    // Grenze; längere Stiche teilt das Programm, bei Satin entsteht ein Zwischenstich.
    const tempoMm = () => maxStepUnits(A.get('machine.spm'), A.get('machine.safety') ?? 0.95) / 10;
    const maxStitch = f.slider({
      key: 'machine.maxStitchMm',
      label: 'Längster Stich',
      min: 1,
      max: 12,
      step: 0.1,
      digits: 1,
      unit: 'mm',
      read: () => (A.get('machine.maxStitchMm') > 0 ? A.get('machine.maxStitchMm') : tempoMm()),
      auto: {
        get: () => !(A.get('machine.maxStitchMm') > 0),
        set: (on) => A.set('machine.maxStitchMm', on ? 0 : Math.max(1, Math.min(12, tempoMm()))),
      },
      help: ' ',
      helpText: () => {
        const m = A.get('machine.maxStitchMm');
        if (!(m > 0)) return `Automatisch: Die Grenze folgt dem Tempo (${fmt.num(tempoMm(), 1)} mm). Längere Stiche werden geteilt.`;
        if (m > tempoMm()) return `Das Tempo erlaubt nur ${fmt.num(tempoMm(), 1)} mm — diese Grenze gilt. Längere Stiche werden geteilt.`;
        return 'Längere Stiche werden geteilt — bei Satin mit einem Zwischenstich in der Säule. Kürzer hängt der Stoff seltener fest.';
      },
    });
    return [
      spmField,
      maxStitch,
      f.toggle({ key: 'machine.ties', label: 'Vernähen', help: 'Fadenanfang und -ende mit kleinen Stichen sichern — die Maschine tut es nicht selbst.' }),
      f.number({ key: 'machine.tieMm', label: 'Länge der Vernähstiche', unit: 'mm', min: 0.3, max: 2, step: 0.1, digits: 1, inline: true, when: () => A.get('machine.ties') }),
      f.slider({
        key: 'machine.maxBridgeMm',
        label: 'Brücken nähen bis',
        min: 0,
        max: 200,
        sliderMax: 40,
        step: 1,
        digits: 0,
        unit: 'mm',
        bubble: (v) => (v > 0 ? `${v} mm` : 'immer'),
        help: ' ',
        helpText: () =>
          A.get('machine.maxBridgeMm') > 0
            ? 'Sichtbare Verbindungen (zwischen getrennten Teilen oder innerhalb einer Fläche) bis zu dieser Länge werden genäht. Längere werden zur Schneide-Pause: vernähen, anhalten, Faden später abschneiden.'
            : '0 = keine Grenze: jede Brücke wird genäht, die Maschine hält nie zum Schneiden an.',
      }),
      f.slider({ key: 'machine.travelStepMm', label: 'Verbindungsstich', min: 0.5, max: 3.5, step: 0.1, digits: 1, unit: 'mm', help: 'Stichlänge der Wege unter späteren Stichen. Kurz bleibt besser versteckt.' }),
      f.slider({ key: 'machine.minStitchMm', label: 'Mindeststich', min: 0.1, max: 1, step: 0.05, digits: 2, unit: 'mm', help: 'Kürzere Stiche werden zusammengelegt — sie würden den Faden verknoten.' }),
      f.slider({ key: 'overlapMm', label: 'Überlappung der Farben', min: 0, max: 2, step: 0.05, digits: 2, unit: 'mm', help: 'So weit reicht eine Farbe unter die Nachbarfarbe — gegen Lücken, wenn der Stoff sich verzieht.' }),
      f.slider({
        label: 'Zugausgleich',
        min: 0,
        max: 1,
        step: 0.05,
        digits: 2,
        unit: 'mm',
        read: () => A.get('style.pullCompMm', true),
        key: 'pullComp',
        help: 'Der Faden zieht den Stoff zusammen; Reihen werden dafür an beiden Enden etwas verlängert. Gilt für alle Ebenen.',
      }),
    ];
  }
}

function loadCollapsed() {
  try {
    return JSON.parse(localStorage.getItem('stick.sections') || '{}');
  } catch {
    return {};
  }
}

function saveCollapsed(v) {
  try {
    localStorage.setItem('stick.sections', JSON.stringify(v));
  } catch {
    /* nur Komfort */
  }
}

