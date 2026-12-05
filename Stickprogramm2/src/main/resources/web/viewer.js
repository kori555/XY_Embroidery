// Vorschau-Leinwand: Stickerei, Arbeitsbild oder Farbflächen, mit Verschieben, Zoomen und Ablauf.
//
// Warum Zwischenbilder: 150 000 Stiche mit Schattierung zu zeichnen kostet einige zehn Millisekunden —
// zu viel für jedes Bild beim Verschieben. Die Stiche werden deshalb einmal je Zoomstufe in ein
// Zwischenbild gerendert (ganzes Muster, oder bei starkem Zoom der sichtbare Bereich mit Rand);
// Verschieben kopiert nur noch dieses Bild. Beim Zoomen wird das alte Bild kurz skaliert gezeigt und
// nach einer Pause scharf neu gerendert. Der Ablauf (Simulation) zeichnet auf ein zweites Zwischenbild
// nur die neu hinzugekommenen Stiche; Nadel und letzte Stiche kommen in jedem Bild frisch darüber.

import { SEG, luminance } from './stitchdata.js';
import { PIECE, HIDDEN, BARE } from './visibility.js';

const THREAD_MM = 0.4;
const MAX_CACHE_PX = 8e6;
const MAX_CACHE_SIDE = 4096;
const CHUNK = 1500;
/** Höchstens so viele sichtbare Stiche werden einzeln geschichtet gezeichnet. */
const FINE_LIMIT = 15000;
const RERENDER_DELAY = 140;
const MIN_SCALE = 0.05;
const MAX_SCALE = 120;
const RULER = 20;
/** 100 % Zoom = Originalgröße bei 96 dpi (1 mm = 3,78 Bildpunkte). */
const PX_PER_MM_100 = 96 / 25.4;

const FABRICS = {
  light: { label: 'Hell', rgb: [241, 237, 229], weave: 'plain' },
  dark: { label: 'Dunkel', rgb: [38, 38, 41], weave: 'plain' },
  denim: { label: 'Jeans', rgb: [58, 84, 118], weave: 'twill' },
};

function clamp(v, a, b) {
  return v < a ? a : v > b ? b : v;
}

function rgbStr(r, g, b, a = 1) {
  return a >= 1 ? `rgb(${r | 0},${g | 0},${b | 0})` : `rgba(${r | 0},${g | 0},${b | 0},${a})`;
}

/** Garnfarbe → Schatten-, Körper- und Glanzfarbe. */
function threadShades(c) {
  const k = 0.52;
  const t = 0.5;
  return {
    body: rgbStr(c.r, c.g, c.b),
    shadow: rgbStr(c.r * k, c.g * k, c.b * k, 0.6),
    light: rgbStr(c.r + (255 - c.r) * t, c.g + (255 - c.g) * t, c.b + (255 - c.b) * t, 0.75),
    dark: luminance(c) > 0.6,
  };
}

export class Viewer {
  constructor(host) {
    this.host = host;
    this.canvas = host.querySelector('canvas');
    this.ctx = this.canvas.getContext('2d');
    this.dpr = window.devicePixelRatio || 1;
    this.cssW = 1;
    this.cssH = 1;
    this.scale = 4;
    this.tx = 40;
    this.ty = 40;
    this.fitted = false;

    this.design = null;
    this.shades = [];
    this.images = { working: null, labels: null, canvasMm: null };
    this.mode = 'stitch';
    this.opts = { connectors: false, needles: false, hoop: true, fabric: 'light', fabricCustom: '#b8a38a' };
    this.hoop = null;
    this.hoopOverflow = 0;
    this.sim = null;
    this.picking = false;
    this.focusLayer = null;
    /** Sichtbarkeit der Verbindungen (visibility.js) — färbt die Verbindungen nach „verdeckt/sichtbar“. */
    this.vis = null;
    /** Hervorgehobene Stellen {type, items, current} — sichtbare Verbindungen, Sprünge oder Pausen. */
    this.focus = null;
    /** Hat der Nutzer selbst verschoben oder gezoomt? Dann bleibt die Ansicht bei neuen Plänen stehen. */
    this.userMoved = false;
    this.anim = 0;

    this.cache = null;
    this.sewn = null;
    this.fabricTile = null;
    this.rerenderTimer = 0;
    this.frame = 0;
    this.theme = {};
    this.cursor = null;
    this.onCursor = () => {};
    this.onPick = () => {};
    this.onZoom = () => {};

    this.readTheme();
    new ResizeObserver(() => this.resize()).observe(host);
    this.bindInput();
    this.resize();
  }

  // ------------------------------------------------------------ Daten

  setDesign(design, { fit = false } = {}) {
    this.design = design;
    this.shades = design ? design.blockColors.map(threadShades) : [];
    this.sim = null;
    this.vis = null;
    this.invalidate();
    if (fit || !this.fitted) this.fit();
  }

  /** Nur die Garnfarben haben sich geändert (sofortige Vorschau beim Farbwählen). */
  recolor() {
    if (!this.design) return;
    this.shades = this.design.blockColors.map(threadShades);
    this.invalidate();
  }

  /** Ergebnis von visibility.classify für das aktuelle Muster (oder null). */
  setVis(vis) {
    this.vis = vis;
    if (this.opts.connectors) this.invalidate();
    else this.request();
  }

  /** Stellen hervorheben: {type: 'visible'|'jumps'|'pauses', items, current} oder null. */
  setFocus(focus) {
    this.focus = focus;
    this.request();
  }

  /**
   * Einen Bereich (mm) in die Ansicht holen — mit Rand und mindestens `minMm` breit, damit man die
   * Umgebung erkennt. Kurz animiert, außer bei reduzierter Bewegung.
   */
  zoomTo(b, minMm = 12) {
    const w = this.cssW - RULER, h = this.cssH - RULER;
    if (!b || w < 10 || h < 10) return;
    const cx = (b.x0 + b.x1) / 2, cy = (b.y0 + b.y1) / 2;
    const bw = Math.max(minMm, (b.x1 - b.x0) * 1.6), bh = Math.max(minMm, (b.y1 - b.y0) * 1.6);
    // Oben liegt die Werkzeugleiste, unten die Stellen-Leiste: dort nichts Wichtiges hinlegen.
    const top = 70, bottom = 70;
    const s = clamp(Math.min(w / bw, (h - top - bottom) / bh), MIN_SCALE, MAX_SCALE);
    const target = { scale: s, tx: RULER + w / 2 - cx * s, ty: RULER + top + (h - top - bottom) / 2 - cy * s };
    this.userMoved = true;
    cancelAnimationFrame(this.anim);
    const reduce = matchMedia('(prefers-reduced-motion: reduce)').matches;
    const from = { scale: this.scale, tx: this.tx, ty: this.ty };
    if (reduce) {
      Object.assign(this, target);
      this.viewChanged(true);
      return;
    }
    // Im Zoom logarithmisch überblenden, Mittelpunkt linear — so „fliegt“ die Ansicht ruhig hin.
    const t0 = performance.now(), dur = 260;
    const ax = RULER + w / 2, ay0 = RULER + h / 2, ay1 = RULER + top + (h - top - bottom) / 2;
    const [fx, fy] = this.toWorld(ax, ay0);
    const tick = (now) => {
      const t = Math.min(1, (now - t0) / dur);
      const e = t < 0.5 ? 2 * t * t : 1 - (-2 * t + 2) ** 2 / 2;
      const sc = from.scale * (target.scale / from.scale) ** e;
      const mx = fx + (cx - fx) * e, my = fy + (cy - fy) * e;
      this.scale = sc;
      this.tx = ax - mx * sc;
      this.ty = ay0 + (ay1 - ay0) * e - my * sc;
      this.onZoom(this.zoomPercent);
      if (t < 1) {
        this.request();
        this.anim = requestAnimationFrame(tick);
      } else {
        Object.assign(this, target);
        this.viewChanged(true);
      }
    };
    this.anim = requestAnimationFrame(tick);
  }

  setImages(images, { fit = false } = {}) {
    this.images = images;
    if (fit || (!this.fitted && !this.design)) this.fit();
    this.request();
  }

  setMode(mode) {
    this.mode = mode;
    this.request();
  }

  setOptions(o) {
    const needsRender = ['connectors', 'needles'].some((k) => k in o && o[k] !== this.opts[k]);
    const fabricChanged = ('fabric' in o && o.fabric !== this.opts.fabric) || ('fabricCustom' in o && o.fabricCustom !== this.opts.fabricCustom);
    Object.assign(this.opts, o);
    if (fabricChanged) {
      this.fabricTile = null;
      this.invalidate();
    }
    if (needsRender) this.invalidate();
    this.request();
  }

  /** Rahmen {w, h, r, name} in mm, mittig auf das Muster gesetzt; overflow in mm (> 0 = ragt über). */
  setHoop(hoop, overflow) {
    this.hoop = hoop;
    this.hoopOverflow = overflow || 0;
    this.request();
  }

  /** Ablaufposition in Einstichen (Kommazahl für flüssige Nadelbewegung); null = alles gestickt. */
  setSim(p) {
    if (p === null || !this.design || p >= this.design.n) {
      if (this.sim !== null) {
        this.sim = null;
        this.request();
      }
      return;
    }
    this.sim = p;
    this.request();
  }

  /** Farbebene (Index der Analyse), die hervorgehoben wird; null = alle gleich. */
  setFocusLayer(layer) {
    if (layer === this.focusLayer) return;
    this.focusLayer = layer;
    this.invalidate();
  }

  setPicking(on) {
    this.picking = on;
    this.host.classList.toggle('is-picking', on);
  }

  readTheme() {
    const cs = getComputedStyle(document.documentElement);
    const v = (n) => cs.getPropertyValue(n).trim();
    this.theme = {
      stage: v('--stage'),
      grid: v('--stage-grid'),
      gridStrong: v('--stage-grid-strong'),
      rulerBg: v('--ruler-bg'),
      rulerInk: v('--ruler-ink'),
      rulerLine: v('--ruler-line'),
      accent: v('--accent'),
      danger: v('--danger'),
      bridge: v('--c-bridge'),
      ontop: v('--c-ontop'),
      pause: v('--c-pause'),
      jump: v('--c-jump'),
      mono: v('--font-mono'),
    };
    this.invalidate();
  }

  // ------------------------------------------------------- Ansicht

  contentBounds() {
    const d = this.design;
    if (this.mode === 'stitch' && d && d.bbox) return d.bbox;
    const c = this.images.canvasMm || (d && d.canvas);
    if (c && c.widthMm > 0) return { x0: 0, y0: 0, x1: c.widthMm, y1: c.heightMm, w: c.widthMm, h: c.heightMm };
    if (d && d.bbox) return d.bbox;
    return null;
  }

  fit() {
    const b = this.contentBounds();
    const w = this.cssW - RULER, h = this.cssH - RULER;
    if (!b || w < 10 || h < 10) return;
    cancelAnimationFrame(this.anim);
    this.fitted = true;
    this.userMoved = false;
    const pad = 36;
    const s = clamp(Math.min((w - 2 * pad) / Math.max(b.w, 1), (h - 2 * pad - 60) / Math.max(b.h, 1)), MIN_SCALE, MAX_SCALE);
    this.scale = s;
    this.tx = RULER + w / 2 - (b.x0 + b.w / 2) * s;
    this.ty = RULER + (h - 60) / 2 - (b.y0 + b.h / 2) * s + 8;
    this.viewChanged(true);
  }

  zoomAt(factor, cx, cy) {
    cancelAnimationFrame(this.anim);
    this.userMoved = true;
    const s = clamp(this.scale * factor, MIN_SCALE, MAX_SCALE);
    const f = s / this.scale;
    this.tx = cx - (cx - this.tx) * f;
    this.ty = cy - (cy - this.ty) * f;
    this.scale = s;
    this.viewChanged(false);
  }

  zoomCenter(factor) {
    this.zoomAt(factor, RULER + (this.cssW - RULER) / 2, RULER + (this.cssH - RULER) / 2);
  }

  /** Zoom in Prozent bezogen auf Originalgröße. */
  get zoomPercent() {
    return (this.scale / PX_PER_MM_100) * 100;
  }

  viewChanged(immediate) {
    this.onZoom(this.zoomPercent);
    clearTimeout(this.rerenderTimer);
    if (immediate) this.invalidate();
    else this.rerenderTimer = setTimeout(() => this.invalidate(), RERENDER_DELAY);
    this.request();
  }

  toWorld(cx, cy) {
    return [(cx - this.tx) / this.scale, (cy - this.ty) / this.scale];
  }

  // ------------------------------------------------------- Eingabe

  bindInput() {
    const c = this.canvas;
    let drag = null;
    c.addEventListener('pointerdown', (e) => {
      if (e.button !== 0 && e.button !== 1) return;
      const r = c.getBoundingClientRect();
      if (this.picking && e.button === 0) {
        const [x, y] = this.toWorld(e.clientX - r.left, e.clientY - r.top);
        this.onPick(x, y);
        return;
      }
      cancelAnimationFrame(this.anim);
      drag = { x: e.clientX, y: e.clientY, tx: this.tx, ty: this.ty, id: e.pointerId };
      c.setPointerCapture(e.pointerId);
      this.host.classList.add('is-panning');
    });
    c.addEventListener('pointermove', (e) => {
      const r = c.getBoundingClientRect();
      const cx = e.clientX - r.left, cy = e.clientY - r.top;
      if (drag && drag.id === e.pointerId) {
        this.tx = drag.tx + (e.clientX - drag.x);
        this.ty = drag.ty + (e.clientY - drag.y);
        if (Math.abs(e.clientX - drag.x) + Math.abs(e.clientY - drag.y) > 3) this.userMoved = true;
        this.request();
      }
      this.cursor = [cx, cy];
      this.onCursor(...this.toWorld(cx, cy));
      this.request();
    });
    const end = (e) => {
      if (drag && drag.id === e.pointerId) {
        drag = null;
        this.host.classList.remove('is-panning');
      }
    };
    c.addEventListener('pointerup', end);
    c.addEventListener('pointercancel', end);
    c.addEventListener('pointerleave', () => {
      this.cursor = null;
      this.onCursor(null, null);
      this.request();
    });
    c.addEventListener('dblclick', () => this.fit());
    c.addEventListener(
      'wheel',
      (e) => {
        e.preventDefault();
        const r = c.getBoundingClientRect();
        const cx = e.clientX - r.left, cy = e.clientY - r.top;
        const lineMode = e.deltaMode === 1;
        // Mausrad (ganze Rasten, nur senkrecht) zoomt; Trackpad-Wischen verschiebt; Pinch kommt als Strg+Rad.
        const wheelNotch = lineMode || (e.wheelDeltaY && Math.abs(e.wheelDeltaY) % 120 === 0 && e.deltaX === 0);
        if (e.ctrlKey || e.metaKey || wheelNotch) {
          const dy = lineMode ? e.deltaY * 33 : e.deltaY;
          const k = e.ctrlKey && !wheelNotch ? 0.01 : 0.0022;
          this.zoomAt(Math.exp(-dy * k), cx, cy);
        } else {
          cancelAnimationFrame(this.anim);
          this.userMoved = true;
          this.tx -= e.deltaX;
          this.ty -= e.deltaY;
          this.request();
        }
      },
      { passive: false },
    );
  }

  resize() {
    const r = this.host.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    const w = Math.max(1, Math.round(r.width)), h = Math.max(1, Math.round(r.height));
    if (w === this.cssW && h === this.cssH && dpr === this.dpr) return;
    this.cssW = w;
    this.cssH = h;
    this.dpr = dpr;
    this.canvas.width = Math.round(w * dpr);
    this.canvas.height = Math.round(h * dpr);
    this.canvas.style.width = w + 'px';
    this.canvas.style.height = h + 'px';
    this.fabricTile = null;
    if (!this.fitted) this.fit();
    this.invalidate();
    this.renderNow();
  }

  invalidate() {
    this.cache = null;
    this.sewn = null;
    this.request();
  }

  request() {
    if (!this.frame) this.frame = requestAnimationFrame(() => this.renderNow());
  }

  // ------------------------------------------------------- Zeichnen

  renderNow() {
    this.frame = 0;
    const ctx = this.ctx;
    const dpr = this.dpr;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.imageSmoothingEnabled = true;
    if (this.mode === 'stitch') {
      this.drawFabric(ctx);
      this.drawStitchLayer(ctx);
    } else {
      this.drawStage(ctx);
      this.drawImageLayer(ctx);
    }
    if (this.opts.hoop) this.drawHoop(ctx);
    if (this.mode === 'stitch' && this.sim !== null) this.drawSimOverlay(ctx);
    if (this.mode === 'stitch' && this.focus) this.drawFocus(ctx);
    this.drawRulers(ctx);
  }

  /**
   * Hervorgehobene Stellen: ein Schleier in Stofffarbe lässt die Stickerei zurücktreten, darüber
   * jede Stelle kräftig mit hellem Saum, die aktuelle zusätzlich mit einem Ring.
   * Einträge: {bbox, lines: [[ax, ay, bx, by, farbe]], marker?: 'color'|'trim'}.
   */
  drawFocus(ctx) {
    const f = this.focus;
    const d = this.design;
    if (!d || !f || !f.items || !f.items.length) return;
    const s = this.scale;
    const X = (x) => this.tx + x * s, Y = (y) => this.ty + y * s;
    const [r, g, b] = fabricRgb(this.opts.fabric, this.opts.fabricCustom);
    const light = (r * 0.3 + g * 0.59 + b * 0.11) / 255 > 0.45;
    ctx.save();
    ctx.fillStyle = `rgba(${r},${g},${b},0.62)`;
    ctx.fillRect(0, 0, this.cssW, this.cssH);
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    const col = { bare: this.theme.bridge, ontop: this.theme.ontop, jump: this.theme.jump, pause: this.theme.pause };
    const w = Math.max(2.5, THREAD_MM * s);
    const cur = f.items[f.current] || null;
    const halo = light ? 'rgba(255,255,255,0.95)' : 'rgba(0,0,0,0.75)';
    const stroke = (it, width) => {
      for (const L of it.lines) {
        ctx.beginPath();
        ctx.moveTo(X(L[0]), Y(L[1]));
        ctx.lineTo(X(L[2]), Y(L[3]));
        ctx.setLineDash(L[4] === 'pause' ? [6, 4] : []);
        ctx.lineWidth = width;
        ctx.stroke();
      }
    };
    for (const it of f.items) {
      if (it === cur) continue;
      ctx.strokeStyle = halo;
      stroke(it, w + 3);
      for (const L of it.lines) {
        ctx.strokeStyle = col[L[4]] || this.theme.accent;
        ctx.globalAlpha = 0.75;
        stroke({ lines: [L] }, w);
      }
      ctx.globalAlpha = 1;
      if (it.marker) this.drawMarker(ctx, X(it.at[0]), Y(it.at[1]), it.marker, 0.75);
    }
    if (cur) {
      ctx.strokeStyle = halo;
      stroke(cur, w + 5);
      for (const L of cur.lines) {
        ctx.strokeStyle = col[L[4]] || this.theme.accent;
        stroke({ lines: [L] }, w + 1);
      }
      if (cur.marker) this.drawMarker(ctx, X(cur.at[0]), Y(cur.at[1]), cur.marker, 1);
      const bb = cur.bbox;
      const cx = X((bb.x0 + bb.x1) / 2), cy = Y((bb.y0 + bb.y1) / 2);
      const rad = Math.max(16, (Math.hypot(bb.x1 - bb.x0, bb.y1 - bb.y0) * s) / 2 + 12);
      ctx.setLineDash([]);
      ctx.beginPath();
      ctx.arc(cx, cy, rad, 0, Math.PI * 2);
      ctx.lineWidth = 5;
      ctx.strokeStyle = halo;
      ctx.stroke();
      ctx.lineWidth = 2;
      ctx.strokeStyle = this.theme.accent;
      ctx.stroke();
    }
    ctx.restore();
  }

  /** Pausenmarke: Garnrolle (Farbwechsel) oder Schere (Schneide-Pause) auf einem Plättchen. */
  drawMarker(ctx, x, y, kind, alpha) {
    ctx.save();
    ctx.globalAlpha = alpha;
    ctx.setLineDash([]);
    ctx.beginPath();
    ctx.arc(x, y, 9, 0, Math.PI * 2);
    ctx.fillStyle = 'rgba(255,255,255,0.95)';
    ctx.fill();
    ctx.lineWidth = 1.5;
    ctx.strokeStyle = kind === 'trim' ? this.theme.pause : this.theme.accent;
    ctx.stroke();
    ctx.translate(x, y);
    ctx.lineWidth = 1.4;
    ctx.lineCap = 'round';
    if (kind === 'trim') {
      ctx.beginPath();
      ctx.arc(-2.4, 2.8, 1.8, 0, Math.PI * 2);
      ctx.moveTo(4.2, 2.8);
      ctx.arc(2.4, 2.8, 1.8, 0, Math.PI * 2);
      ctx.moveTo(-1.2, 1.3);
      ctx.lineTo(3.2, -4.6);
      ctx.moveTo(1.2, 1.3);
      ctx.lineTo(-3.2, -4.6);
      ctx.stroke();
    } else {
      ctx.fillStyle = this.theme.accent;
      ctx.fillRect(-3, -3, 6, 6);
      ctx.fillRect(-4.5, -4.8, 9, 1.4);
      ctx.fillRect(-4.5, 3.4, 9, 1.4);
    }
    ctx.restore();
  }

  drawFabric(ctx) {
    if (!this.fabricTile) this.fabricTile = makeFabric(this.opts.fabric, this.opts.fabricCustom, this.dpr);
    const pat = ctx.createPattern(this.fabricTile, 'repeat');
    // Muster in Gerätepixeln erzeugt; mit dem Inhalt mitwandern, damit der Stoff beim Verschieben nicht „steht“.
    const m = new DOMMatrix([1 / this.dpr, 0, 0, 1 / this.dpr, this.tx, this.ty]);
    pat.setTransform(m);
    ctx.fillStyle = pat;
    ctx.fillRect(0, 0, this.cssW, this.cssH);
  }

  drawStage(ctx) {
    const t = this.theme;
    ctx.fillStyle = t.stage;
    ctx.fillRect(0, 0, this.cssW, this.cssH);
    // Millimeterraster wie auf einer Schneidematte: 10-mm-Linien, bei genug Platz auch 1 mm.
    const s = this.scale;
    const [wx0, wy0] = this.toWorld(0, 0);
    const [wx1, wy1] = this.toWorld(this.cssW, this.cssH);
    const lines = (step, color) => {
      if (step * s < 7) return;
      ctx.beginPath();
      for (let x = Math.ceil(wx0 / step) * step; x <= wx1; x += step) {
        const X = Math.round(this.tx + x * s) + 0.5;
        ctx.moveTo(X, 0);
        ctx.lineTo(X, this.cssH);
      }
      for (let y = Math.ceil(wy0 / step) * step; y <= wy1; y += step) {
        const Y = Math.round(this.ty + y * s) + 0.5;
        ctx.moveTo(0, Y);
        ctx.lineTo(this.cssW, Y);
      }
      ctx.strokeStyle = color;
      ctx.lineWidth = 1;
      ctx.stroke();
    };
    lines(1, t.grid);
    lines(10, t.gridStrong);
  }

  drawImageLayer(ctx) {
    const img = this.mode === 'image' ? this.images.working : this.images.labels;
    const c = this.images.canvasMm;
    if (!img || !c) return;
    const x = this.tx, y = this.ty, w = c.widthMm * this.scale, h = c.heightMm * this.scale;
    // Farbflächen ab Pixelgröße scharf zeigen: jede Kante ist dann ehrlich ein Arbeitspixel.
    ctx.imageSmoothingEnabled = this.mode === 'image' || w < img.naturalWidth;
    ctx.save();
    ctx.shadowColor = 'rgba(0,0,0,0.12)';
    ctx.shadowBlur = 12;
    ctx.shadowOffsetY = 2;
    ctx.drawImage(img, x, y, w, h);
    ctx.restore();
    ctx.imageSmoothingEnabled = true;
  }

  // --- Zwischenbilder

  /** Welcher Weltbereich (mm) kommt ins Zwischenbild? Ganzes Muster, wenn es klein genug ist. */
  cacheRect() {
    const d = this.design;
    const b = d.bbox;
    const s = this.scale * this.dpr;
    const m = 2;
    const whole = { x0: b.x0 - m, y0: b.y0 - m, x1: b.x1 + m, y1: b.y1 + m };
    const wpx = (whole.x1 - whole.x0) * s, hpx = (whole.y1 - whole.y0) * s;
    if (wpx * hpx <= MAX_CACHE_PX && wpx <= MAX_CACHE_SIDE && hpx <= MAX_CACHE_SIDE) return whole;
    const [vx0, vy0] = this.toWorld(0, 0);
    const [vx1, vy1] = this.toWorld(this.cssW, this.cssH);
    const vw = vx1 - vx0, vh = vy1 - vy0;
    const maxW = Math.min(MAX_CACHE_SIDE / s, Math.sqrt(MAX_CACHE_PX * (vw / vh)) / s);
    const maxH = Math.min(MAX_CACHE_SIDE / s, MAX_CACHE_PX / (maxW * s * s));
    const mx = Math.max(0, (maxW - vw) / 2), my = Math.max(0, (maxH - vh) / 2);
    return {
      x0: Math.max(whole.x0, vx0 - mx),
      y0: Math.max(whole.y0, vy0 - my),
      x1: Math.min(whole.x1, vx1 + mx),
      y1: Math.min(whole.y1, vy1 + my),
    };
  }

  cacheCovers(cache) {
    const [vx0, vy0] = this.toWorld(RULER, RULER);
    const [vx1, vy1] = this.toWorld(this.cssW, this.cssH);
    const d = this.design.bbox;
    // Nur der Teil der Ansicht zählt, in dem überhaupt Stiche liegen können.
    const x0 = Math.max(vx0, d.x0), y0 = Math.max(vy0, d.y0), x1 = Math.min(vx1, d.x1), y1 = Math.min(vy1, d.y1);
    if (x0 > x1 || y0 > y1) return true;
    return x0 >= cache.x0 - 1e-6 && y0 >= cache.y0 - 1e-6 && x1 <= cache.x1 + 1e-6 && y1 <= cache.y1 + 1e-6;
  }

  newCache() {
    const r = this.cacheRect();
    const s = this.scale * this.dpr;
    const w = Math.max(1, Math.ceil((r.x1 - r.x0) * s));
    const h = Math.max(1, Math.ceil((r.y1 - r.y0) * s));
    const cv = document.createElement('canvas');
    cv.width = w;
    cv.height = h;
    return { canvas: cv, ctx: cv.getContext('2d'), x0: r.x0, y0: r.y0, x1: r.x0 + w / s, y1: r.y0 + h / s, s, upTo: 0 };
  }

  drawStitchLayer(ctx) {
    const d = this.design;
    if (!d || d.n === 0) return;
    const scaleNow = this.scale * this.dpr;
    const stale = this.cache && Math.abs(this.cache.s - scaleNow) > 1e-9;
    if (!this.cache || (!stale && !this.cacheCovers(this.cache))) {
      this.cache = this.newCache();
      this.sewn = null;
      this.renderRange(this.cache, 0, d.n, false);
    }
    if (this.sim !== null) {
      const upTo = Math.floor(this.sim);
      if (!this.sewn || this.sewn.s !== this.cache.s || this.sewn.x0 !== this.cache.x0 || this.sewn.y0 !== this.cache.y0) {
        this.sewn = this.newCacheLike(this.cache);
      }
      if (upTo < this.sewn.upTo) {
        this.sewn.ctx.clearRect(0, 0, this.sewn.canvas.width, this.sewn.canvas.height);
        this.sewn.upTo = 0;
      }
      if (upTo > this.sewn.upTo) {
        this.renderRange(this.sewn, this.sewn.upTo, upTo, true);
        this.sewn.upTo = upTo;
      }
      this.blit(ctx, this.cache, 0.16);
      this.blit(ctx, this.sewn, 1);
    } else {
      this.blit(ctx, this.cache, 1);
    }
  }

  newCacheLike(c) {
    const cv = document.createElement('canvas');
    cv.width = c.canvas.width;
    cv.height = c.canvas.height;
    return { canvas: cv, ctx: cv.getContext('2d'), x0: c.x0, y0: c.y0, x1: c.x1, y1: c.y1, s: c.s, upTo: 0 };
  }

  blit(ctx, c, alpha) {
    const k = this.scale / (c.s / this.dpr);
    const x = this.tx + c.x0 * this.scale;
    const y = this.ty + c.y0 * this.scale;
    ctx.globalAlpha = alpha;
    ctx.imageSmoothingEnabled = true;
    ctx.drawImage(c.canvas, x, y, (c.canvas.width / this.dpr) * k, (c.canvas.height / this.dpr) * k);
    ctx.globalAlpha = 1;
  }

  /**
   * Einstiche [from, to) ins Zwischenbild zeichnen. Drei Detailstufen nach Fadenbreite in
   * Gerätepixeln: dünn (nur Körper), gebündelt (Schatten, Körper, Glanz je Päckchen) und bei
   * starkem Zoom Stich für Stich — nur dort liegen spätere Stiche sichtbar über früheren, und nur
   * dort ist es bezahlbar, weil wenige Stiche im Bild sind.
   */
  renderRange(c, from, to, incremental) {
    const d = this.design;
    const g = c.ctx;
    const s = c.s;
    const ox = -c.x0 * s, oy = -c.y0 * s;
    const W = c.canvas.width, H = c.canvas.height;
    const w = THREAD_MM * s;
    const cull = 4 * s + w;
    const out = (X, Y) => X < -cull || Y < -cull || X > W + cull || Y > H + cull;
    const drawn = (i) => {
      const sg = d.seg[i];
      return sg >= SEG.THREAD && sg <= SEG.BRIDGE && !(out(d.x[i] * s + ox, d.y[i] * s + oy) && out(d.x[i - 1] * s + ox, d.y[i - 1] * s + oy));
    };
    let level = w < 1.8 ? 0 : 1;
    if (w >= 5) {
      let visible = 0;
      for (let i = Math.max(1, from); i < to && visible <= FINE_LIMIT; i++) if (drawn(i)) visible++;
      if (visible <= FINE_LIMIT) level = 2;
    }
    g.lineCap = 'round';
    g.lineJoin = 'round';
    const base = this.opts.connectors ? 0.45 : 1;

    for (const bl of d.blocks) {
      const a = Math.max(from, bl.start, 1), b = Math.min(to, bl.end);
      if (a >= b) continue;
      const sh = this.shades[bl.index];
      // Ausgewählte Ebene hervorheben: die übrigen Farben treten zurück.
      const t = d.threads[bl.index];
      g.globalAlpha = base * (this.focusLayer !== null && (!t || t.layer !== this.focusLayer) ? 0.22 : 1);
      if (level === 2) this.stitchByStitch(g, d, a, b, s, ox, oy, w, sh, drawn);
      else this.batched(g, d, a, b, s, ox, oy, w, sh, drawn, level === 1);
    }
    g.globalAlpha = 1;
    if (this.opts.connectors) this.renderConnectors(g, from, to, s, ox, oy);
    if (this.opts.needles && this.scale >= 6) this.renderNeedles(g, from, to, s, ox, oy, W, H);
    if (!incremental) c.upTo = to;
  }

  /** Päckchenweise: ein Pfad je Päckchen, bei genug Breite mit Schatten und Glanz. */
  batched(g, d, a, b, s, ox, oy, w, sh, drawn, shaded) {
    for (let c0 = a; c0 < b; c0 += CHUNK) {
      const c1 = Math.min(b, c0 + CHUNK);
      const path = new Path2D();
      let pen = false;
      for (let i = c0; i < c1; i++) {
        if (!drawn(i)) {
          pen = false;
          continue;
        }
        if (!pen) path.moveTo(d.x[i - 1] * s + ox, d.y[i - 1] * s + oy);
        path.lineTo(d.x[i] * s + ox, d.y[i] * s + oy);
        pen = true;
      }
      if (!shaded) {
        g.strokeStyle = sh.body;
        g.lineWidth = Math.max(w, 0.9 * this.dpr);
        g.stroke(path);
        continue;
      }
      g.setTransform(1, 0, 0, 1, w * 0.1, w * 0.16);
      g.strokeStyle = sh.shadow;
      g.lineWidth = w * 1.1;
      g.stroke(path);
      g.setTransform(1, 0, 0, 1, 0, 0);
      g.strokeStyle = sh.body;
      g.lineWidth = w;
      g.stroke(path);
      g.setTransform(1, 0, 0, 1, -w * 0.08, -w * 0.12);
      g.strokeStyle = sh.light;
      g.lineWidth = w * 0.3;
      g.stroke(path);
      g.setTransform(1, 0, 0, 1, 0, 0);
    }
  }

  /** Jeder Stich einzeln: Schatten, Körper, Glanz mit Lücke am Einstich — wie gestickt übereinander. */
  stitchByStitch(g, d, a, b, s, ox, oy, w, sh, drawn) {
    const sx = w * 0.08, sy = w * 0.13, hx = -w * 0.07, hy = -w * 0.1;
    for (let i = a; i < b; i++) {
      if (!drawn(i)) continue;
      const x0 = d.x[i - 1] * s + ox, y0 = d.y[i - 1] * s + oy;
      const x1 = d.x[i] * s + ox, y1 = d.y[i] * s + oy;
      g.beginPath();
      g.moveTo(x0 + sx, y0 + sy);
      g.lineTo(x1 + sx, y1 + sy);
      g.strokeStyle = sh.shadow;
      g.lineWidth = w * 1.08;
      g.stroke();
      g.beginPath();
      g.moveTo(x0, y0);
      g.lineTo(x1, y1);
      g.strokeStyle = sh.body;
      g.lineWidth = w;
      g.stroke();
      g.beginPath();
      g.moveTo(x0 + (x1 - x0) * 0.2 + hx, y0 + (y1 - y0) * 0.2 + hy);
      g.lineTo(x0 + (x1 - x0) * 0.8 + hx, y0 + (y1 - y0) * 0.8 + hy);
      g.strokeStyle = sh.light;
      g.lineWidth = w * 0.26;
      g.stroke();
    }
  }

  /**
   * Verbindungen einzeichnen. Mit Sichtbarkeit: verdeckt gestrichelt und zart, sichtbar kräftig
   * (auf dem Stoff orange, auf fertiger Stickerei violett). Ohne (fremde Dateien): nach Art.
   * Fahrten nach Pausen immer rot gestrichelt — dieser Faden wird abgeschnitten.
   */
  renderConnectors(g, from, to, s, ox, oy) {
    const d = this.design;
    const dpr = this.dpr;
    const dark = this.opts.fabric !== 'light' && !(this.opts.fabric === 'custom' && isLight(this.opts.fabricCustom));
    const hidden = new Path2D(), bare = new Path2D(), onTop = new Path2D(), pause = new Path2D();
    const v = this.vis;
    const lo = Math.max(1, from);
    let prev = -1;
    for (let i = lo; i < to; i++) {
      const sg = d.seg[i];
      if (sg !== SEG.TRAVEL && sg !== SEG.BRIDGE && sg !== SEG.PAUSE) continue;
      if (v && sg !== SEG.PAUSE) continue;
      const p = sg === SEG.PAUSE ? pause : sg === SEG.BRIDGE ? bare : hidden;
      if (prev !== i - 1 || d.seg[i - 1] !== sg) p.moveTo(d.x[i - 1] * s + ox, d.y[i - 1] * s + oy);
      p.lineTo(d.x[i] * s + ox, d.y[i] * s + oy);
      prev = i;
    }
    if (v) {
      const P = v.pieces;
      for (let k = 0; k < P.length; k += PIECE) {
        const e = P[k + 6];
        if (e < lo || e >= to || P[k + 5] === 8) continue;
        const c = P[k + 4];
        const p = c === HIDDEN ? hidden : c === BARE ? bare : onTop;
        p.moveTo(P[k] * s + ox, P[k + 1] * s + oy);
        p.lineTo(P[k + 2] * s + ox, P[k + 3] * s + oy);
      }
    }
    g.save();
    g.lineCap = 'round';
    g.lineJoin = 'round';
    g.setLineDash([3 * dpr, 3 * dpr]);
    g.strokeStyle = dark ? 'rgba(255,255,255,0.7)' : 'rgba(20,28,36,0.62)';
    g.lineWidth = 1.2 * dpr;
    g.stroke(hidden);
    g.setLineDash([]);
    g.lineWidth = 2.4 * dpr;
    g.strokeStyle = this.theme.bridge;
    g.stroke(bare);
    g.strokeStyle = this.theme.ontop;
    g.stroke(onTop);
    g.setLineDash([6 * dpr, 4 * dpr]);
    g.strokeStyle = this.theme.pause;
    g.lineWidth = 1.6 * dpr;
    g.stroke(pause);
    g.restore();
  }

  renderNeedles(g, from, to, s, ox, oy, W, H) {
    const d = this.design;
    const r = Math.max(1.2 * this.dpr, 0.045 * s);
    const p = new Path2D();
    for (let i = from; i < to; i++) {
      const X = d.x[i] * s + ox, Y = d.y[i] * s + oy;
      if (X < -r || Y < -r || X > W + r || Y > H + r) continue;
      p.moveTo(X + r, Y);
      p.arc(X, Y, r, 0, Math.PI * 2);
    }
    // Rot statt dunkel/hell je Stoff: dunkle Punkte gingen auf schwarzem Faden unter.
    g.fillStyle = 'rgba(235,40,40,0.9)';
    g.fill(p);
  }

  // --- Überlagerungen

  drawSimOverlay(ctx) {
    const d = this.design;
    const p = this.sim;
    const k = Math.floor(p);
    const s = this.scale;
    const X = (i) => this.tx + d.x[i] * s;
    const Y = (i) => this.ty + d.y[i] * s;
    // Die letzten Stiche hervorheben, damit man sieht, wo die Nadel gerade arbeitet.
    // Hervorgehoben durch einen Lichthof, der Faden behält seine Farbe.
    const from = Math.max(1, k - 24);
    if (k >= 1) {
      const path = new Path2D();
      let pen = false;
      for (let i = from; i < k; i++) {
        if (d.seg[i] === SEG.START || d.seg[i] === SEG.PAUSE) {
          pen = false;
          continue;
        }
        if (!pen) path.moveTo(X(i - 1), Y(i - 1));
        path.lineTo(X(i), Y(i));
        pen = true;
      }
      const w = Math.max(THREAD_MM * s, 1.5);
      ctx.save();
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      ctx.globalAlpha = 0.45;
      ctx.strokeStyle = this.theme.accent;
      ctx.lineWidth = w + 6;
      ctx.stroke(path);
      ctx.globalAlpha = 1;
      ctx.strokeStyle = 'rgba(255,255,255,0.9)';
      ctx.lineWidth = w + 2;
      ctx.stroke(path);
      ctx.strokeStyle = this.shades[d.block[Math.max(0, k - 1)]].body;
      ctx.lineWidth = w;
      ctx.stroke(path);
      ctx.restore();
    }
    // Nadel zwischen zwei Einstichen gleiten lassen (bei langsamer Wiedergabe sonst ruckartig).
    let nx, ny;
    if (k <= 0) {
      nx = X(0);
      ny = Y(0);
    } else {
      const f = p - k;
      const i = Math.min(k, d.n - 1);
      const pause = d.seg[i] === SEG.PAUSE;
      nx = pause ? X(k - 1) : X(k - 1) + (X(i) - X(k - 1)) * f;
      ny = pause ? Y(k - 1) : Y(k - 1) + (Y(i) - Y(k - 1)) * f;
    }
    ctx.save();
    ctx.beginPath();
    ctx.arc(nx, ny, 9, 0, Math.PI * 2);
    ctx.lineWidth = 4;
    ctx.strokeStyle = 'rgba(255,255,255,0.9)';
    ctx.stroke();
    ctx.lineWidth = 2;
    ctx.strokeStyle = this.theme.accent;
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(nx, ny, 2.2, 0, Math.PI * 2);
    ctx.fillStyle = this.theme.accent;
    ctx.fill();
    ctx.restore();
  }

  drawHoop(ctx) {
    const h = this.hoop;
    if (!h) return;
    const d = this.design;
    const b = (d && d.bbox) || this.contentBounds();
    if (!b) return;
    const cx = this.tx + (b.x0 + b.w / 2) * this.scale;
    const cy = this.ty + (b.y0 + b.h / 2) * this.scale;
    const w = h.w * this.scale, hh = h.h * this.scale;
    const r = Math.min(h.r || 0, h.w / 2, h.h / 2) * this.scale;
    const bad = this.hoopOverflow > 0.05;
    const light = this.mode !== 'stitch' || this.opts.fabric === 'light' || (this.opts.fabric === 'custom' && isLight(this.opts.fabricCustom));
    const ink = bad ? this.theme.danger : light ? 'rgba(40,36,30,0.55)' : 'rgba(255,255,255,0.6)';
    ctx.save();
    ctx.beginPath();
    ctx.roundRect(cx - w / 2, cy - hh / 2, w, hh, r);
    ctx.lineWidth = 7;
    ctx.strokeStyle = bad ? 'rgba(200,40,30,0.12)' : light ? 'rgba(40,36,30,0.07)' : 'rgba(255,255,255,0.08)';
    ctx.stroke();
    ctx.lineWidth = 1.25;
    ctx.setLineDash([8, 5]);
    ctx.strokeStyle = ink;
    ctx.stroke();
    ctx.setLineDash([]);
    // Beschriftung nur, wo sie ganz sichtbar ist (nicht unter Lineal oder Werkzeugleiste).
    const lx = cx - w / 2 + Math.max(r * 0.6, 6);
    const ly = cy - hh / 2 - 7;
    if (w > 120 && lx > RULER + 4 && ly > RULER + 64) {
      ctx.font = `500 11px ${getComputedStyle(document.body).fontFamily}`;
      ctx.fillStyle = ink;
      ctx.textBaseline = 'bottom';
      const label = `${h.name} · ${fmtMm(h.w)} × ${fmtMm(h.h)} mm${bad ? ` — ragt ${fmtMm(this.hoopOverflow)} mm über` : ''}`;
      ctx.fillText(label, lx, ly);
    }
    ctx.restore();
  }

  drawRulers(ctx) {
    const t = this.theme;
    const s = this.scale;
    const W = this.cssW, H = this.cssH;
    ctx.save();
    ctx.fillStyle = t.rulerBg;
    ctx.fillRect(0, 0, W, RULER);
    ctx.fillRect(0, 0, RULER, H);
    ctx.strokeStyle = t.rulerLine;
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(0, RULER - 0.5);
    ctx.lineTo(W, RULER - 0.5);
    ctx.moveTo(RULER - 0.5, 0);
    ctx.lineTo(RULER - 0.5, H);
    ctx.stroke();

    // Schrittweite: kleinster „runder“ Wert mit mindestens 64 px zwischen beschrifteten Strichen.
    const steps = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000];
    const major = steps.find((v) => v * s >= 64) || 1000;
    const minor = major / (String(major)[0] === '2' ? 4 : 5);
    ctx.fillStyle = t.rulerInk;
    ctx.strokeStyle = t.rulerInk;
    ctx.font = `10px ${t.mono}`;
    ctx.textBaseline = 'top';
    ctx.beginPath();
    const [wx0, wy0] = this.toWorld(RULER, RULER);
    const [wx1, wy1] = this.toWorld(W, H);
    for (let v = Math.floor(wx0 / minor) * minor; v <= wx1; v += minor) {
      const X = Math.round(this.tx + v * s) + 0.5;
      if (X < RULER) continue;
      const isMajor = Math.abs(v / major - Math.round(v / major)) < 1e-6;
      ctx.moveTo(X, RULER);
      ctx.lineTo(X, RULER - (isMajor ? 8 : 4));
      if (isMajor) ctx.fillText(fmtMm(Math.round(v)), X + 3, 3);
    }
    ctx.textBaseline = 'middle';
    for (let v = Math.floor(wy0 / minor) * minor; v <= wy1; v += minor) {
      const Y = Math.round(this.ty + v * s) + 0.5;
      if (Y < RULER) continue;
      const isMajor = Math.abs(v / major - Math.round(v / major)) < 1e-6;
      ctx.moveTo(RULER, Y);
      ctx.lineTo(RULER - (isMajor ? 8 : 4), Y);
      if (isMajor) {
        ctx.save();
        ctx.translate(9, Y + 3);
        ctx.rotate(-Math.PI / 2);
        ctx.textAlign = 'right';
        ctx.fillText(fmtMm(Math.round(v)), 0, 0);
        ctx.restore();
      }
    }
    ctx.globalAlpha = 0.55;
    ctx.stroke();
    ctx.globalAlpha = 1;
    // Mauszeiger auf beiden Linealen markieren.
    if (this.cursor) {
      const [cx, cy] = this.cursor;
      ctx.fillStyle = t.accent;
      if (cx > RULER) ctx.fillRect(Math.round(cx) - 0.5, 0, 1.5, RULER);
      if (cy > RULER) ctx.fillRect(0, Math.round(cy) - 0.5, RULER, 1.5);
    }
    ctx.fillStyle = t.rulerBg;
    ctx.fillRect(0, 0, RULER - 1, RULER - 1);
    ctx.restore();
  }
}

function fmtMm(v) {
  return (Math.round(v * 10) / 10).toLocaleString('de-DE');
}

function isLight(hex) {
  const n = parseInt(String(hex).replace('#', ''), 16) || 0;
  return luminance({ r: (n >> 16) & 255, g: (n >> 8) & 255, b: n & 255 }) > 0.35;
}

/** Grundfarbe des Stoffs als [r, g, b]. */
function fabricRgb(kind, custom) {
  if (kind === 'custom') {
    const n = parseInt(String(custom).replace('#', ''), 16) || 0;
    return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
  }
  return (FABRICS[kind] || FABRICS.light).rgb;
}

/** Stoffkachel: Grundfarbe mit feiner Leinwand- oder Köperbindung und etwas Unruhe. */
export function makeFabric(kind, custom, dpr) {
  const base = fabricRgb(kind, custom);
  const weave = kind === 'custom' ? 'plain' : (FABRICS[kind] || FABRICS.light).weave;
  const size = 96;
  const cv = document.createElement('canvas');
  cv.width = size;
  cv.height = size;
  const g = cv.getContext('2d');
  const img = g.createImageData(size, size);
  const lum = (base[0] * 0.3 + base[1] * 0.59 + base[2] * 0.11) / 255;
  const amp = lum > 0.5 ? 5 : 7;
  let seed = 12345;
  const rnd = () => {
    seed = (seed * 1103515245 + 12345) & 0x7fffffff;
    return seed / 0x7fffffff;
  };
  const cell = Math.max(2, Math.round(1.5 * Math.min(dpr, 2)));
  for (let yy = 0; yy < size; yy++) {
    for (let xx = 0; xx < size; xx++) {
      let v = (rnd() - 0.5) * amp;
      if (weave === 'twill') {
        v += (Math.floor((xx + yy) / cell) % 3 === 0 ? 1 : -0.5) * amp * 1.2;
      } else {
        const cx = Math.floor(xx / cell) % 2, cy = Math.floor(yy / cell) % 2;
        v += (cx ^ cy ? 0.6 : -0.6) * amp * 0.5;
      }
      const o = (yy * size + xx) * 4;
      img.data[o] = clamp(base[0] + v, 0, 255);
      img.data[o + 1] = clamp(base[1] + v, 0, 255);
      img.data[o + 2] = clamp(base[2] + v * (weave === 'twill' ? 1.3 : 1), 0, 255);
      img.data[o + 3] = 255;
    }
  }
  g.putImageData(img, 0, 0);
  return cv;
}
