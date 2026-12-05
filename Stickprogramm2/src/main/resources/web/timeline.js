// Stickablauf: Wiedergabe, Geschwindigkeit und eine Zeitleiste, die selbst wie eine Naht aussieht.
//
// Die Leiste zeigt die Farbblöcke als Laufstich in der Garnfarbe (bereits gestickt kräftig, der Rest
// blass), Farbwechsel und Schneide-Pausen als Marken darüber und die Position als Nadel.
// Zeit = Einstiche × 60 / Stiche pro Minute — genau so rechnet auch die Maschine.

import * as fmt from './format.js';

/** So nah (px) muss ein Klick an einer Pausenmarke liegen, um genau auf sie zu springen. */
const SNAP_PX = 7;

export class Timeline {
  constructor(root, { onSeek, onPlayState, onPause }) {
    this.root = root;
    this.track = root.querySelector('.seam');
    this.canvas = this.track.querySelector('canvas');
    this.ctx = this.canvas.getContext('2d');
    this.label = root.querySelector('.tl-label');
    this.playBtn = root.querySelector('[data-act="play"]');
    this.tip = root.querySelector('.tl-tip');
    this.onSeek = onSeek;
    this.onPlayState = onPlayState;
    this.onPause = onPause || (() => {});
    this.design = null;
    this.spm = 600;
    this.speed = 10;
    this.pos = 0; // Einstiche (Kommazahl)
    this.playing = false;
    this.last = 0;
    this.raf = 0;
    this.hover = null;
    this.fabric = '';
    this.fabricTile = null;
    this.theme = {};
    this.readTheme();
    new ResizeObserver(() => this.draw()).observe(this.track);
    new ResizeObserver(() => {
      // clientWidth zählt den Innenabstand mit; Platz für Text ist nur der Rest.
      const cs = getComputedStyle(this.label);
      this.labelWidth = this.label.clientWidth - parseFloat(cs.paddingLeft || '0') - parseFloat(cs.paddingRight || '0');
      this.update();
    }).observe(this.label);
    this.bind();
    this.update();
  }

  readTheme() {
    const cs = getComputedStyle(document.documentElement);
    this.theme = {
      ink: cs.getPropertyValue('--ink').trim(),
      muted: cs.getPropertyValue('--muted').trim(),
      line: cs.getPropertyValue('--line-strong').trim(),
      pause: cs.getPropertyValue('--c-pause').trim(),
      surface: cs.getPropertyValue('--surface').trim(),
      field: cs.getPropertyValue('--surface-2').trim(),
      dark: document.documentElement.dataset.resolvedTheme === 'dark',
    };
    this.draw();
  }

  setDesign(design, spm) {
    this.stop();
    this.design = design;
    this.hover = null;
    this.tip.hidden = true;
    this.spm = spm;
    this.pos = design ? design.n : 0;
    this.root.classList.toggle('is-empty', !design || design.n === 0);
    this.track.setAttribute('aria-valuemax', String(design ? design.n : 0));
    this.update();
  }

  setSpm(spm) {
    this.spm = spm;
    this.update();
  }

  get total() {
    return this.design ? this.design.n : 0;
  }

  // ------------------------------------------------------------ Wiedergabe

  toggle() {
    if (this.playing) this.stop();
    else this.play();
  }

  play() {
    if (!this.total) return;
    if (this.pos >= this.total) this.pos = 0;
    this.playing = true;
    this.last = performance.now();
    this.playBtn.setAttribute('aria-pressed', 'true');
    this.playBtn.setAttribute('aria-label', 'Anhalten (Leertaste)');
    this.onPlayState(true);
    const tick = (now) => {
      if (!this.playing) return;
      const dt = Math.min(0.1, (now - this.last) / 1000);
      this.last = now;
      const rate = (this.spm / 60) * this.speed;
      this.pos = Math.min(this.total, this.pos + rate * dt);
      this.emit();
      if (this.pos >= this.total) {
        this.stop();
        return;
      }
      this.raf = requestAnimationFrame(tick);
    };
    this.raf = requestAnimationFrame(tick);
  }

  stop() {
    if (!this.playing) return;
    this.playing = false;
    cancelAnimationFrame(this.raf);
    this.playBtn.setAttribute('aria-pressed', 'false');
    this.playBtn.setAttribute('aria-label', 'Abspielen (Leertaste)');
    this.onPlayState(false);
  }

  seek(p) {
    this.pos = Math.max(0, Math.min(this.total, p));
    this.emit();
  }

  step(n) {
    this.stop();
    this.seek(Math.round(this.pos) + n);
  }

  /**
   * Zur nächsten (dir = 1) oder vorigen (−1) Pause springen — genau auf den Einstich, an dem es
   * nach der Pause weitergeht. @returns die Pause oder null
   */
  jumpPause(dir) {
    const d = this.design;
    if (!d || !d.pauses.length) return null;
    const k = Math.round(this.pos);
    const p = dir > 0 ? d.pauses.find((q) => q.at > k) : [...d.pauses].reverse().find((q) => q.at < k);
    if (p) this.gotoPause(p);
    return p || null;
  }

  gotoPause(p) {
    this.stop();
    this.seek(p.at);
    this.onPause(p);
  }

  setSpeed(v) {
    this.speed = v;
    for (const b of this.root.querySelectorAll('[data-speed]')) b.setAttribute('aria-checked', String(Number(b.dataset.speed) === v));
  }

  emit() {
    this.onSeek(this.pos >= this.total ? null : this.pos);
    this.update();
  }

  // ------------------------------------------------------------ Anzeige

  update() {
    this.draw();
    const d = this.design;
    const t = this.track;
    if (!d || !d.n) {
      this.label.textContent = d ? 'Nichts zu sticken' : 'Noch keine Stiche';
      t.setAttribute('aria-valuenow', '0');
      t.setAttribute('aria-valuetext', 'Keine Stiche');
      return;
    }
    const k = Math.min(d.n, Math.round(this.pos));
    const sec = (k * 60) / this.spm;
    const total = (d.n * 60) / this.spm;
    const blockIdx = d.block[Math.max(0, Math.min(d.n - 1, k - 1))];
    const blockNo = d.blocks.findIndex((b) => b.index === blockIdx) + 1;
    const parts = [
      `Stich ${fmt.int(k)} von ${fmt.int(d.n)}`,
      `${fmt.clock(sec)} von ${fmt.clock(total)} min`,
      `Farbe ${Math.max(1, blockNo)}/${d.blocks.length}`,
    ];
    const next = d.pauses.find((p) => p.at >= k);
    if (next && next.at === k && !this.playing) {
      parts.push(next.type === 'color' ? 'Hier: Farbwechsel' : 'Hier: Schneide-Pause');
    } else if (next && next.at - k <= Math.max(30, (this.spm / 60) * this.speed * 1.5) && k < d.n) {
      parts.push(next.type === 'color' ? 'Farbwechsel folgt' : 'Schneide-Pause folgt');
    }
    // Bei schmalem Fenster schrittweise kürzen, statt mitten im Satz abzuschneiden. Gemessen wird
    // mit measureText statt am DOM — das läuft bei der Wiedergabe in jedem Bild.
    const short = [`Stich ${fmt.int(k)}/${fmt.int(d.n)}`, `${fmt.clock(sec)}/${fmt.clock(total)}`, ...parts.slice(2)];
    const variants = [parts, short, short.slice(0, 3), short.slice(0, 2), [`${fmt.int(k)}/${fmt.int(d.n)}`, fmt.clock(sec)], [`${fmt.int(k)}/${fmt.int(d.n)}`]];
    const room = this.labelWidth || this.label.clientWidth - 10;
    let text = variants[variants.length - 1].join(' · ');
    for (const v of variants) {
      const t = v.join(' · ');
      if (this.textWidth(t) <= room) {
        text = t;
        break;
      }
    }
    this.label.textContent = text;
    t.setAttribute('aria-valuenow', String(k));
    t.setAttribute('aria-valuetext', parts.slice(0, 2).join(', '));
  }

  textWidth(t) {
    if (!this.measure) {
      this.measure = document.createElement('canvas').getContext('2d');
      const cs = getComputedStyle(this.label);
      this.measure.font = `${cs.fontWeight} ${cs.fontSize} ${cs.fontFamily}`;
    }
    // Die Anzeige nutzt Ziffern gleicher Breite; gemessen wird deshalb mit lauter Nullen.
    return this.measure.measureText(t.replace(/[0-9]/g, '0')).width + 8;
  }

  xOf(p, w) {
    return this.pad + (p / Math.max(1, this.total)) * (w - 2 * this.pad);
  }

  draw() {
    const cv = this.canvas;
    const r = this.track.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    const W = Math.max(1, Math.round(r.width)), H = Math.max(1, Math.round(r.height));
    if (cv.width !== Math.round(W * dpr) || cv.height !== Math.round(H * dpr)) {
      cv.width = Math.round(W * dpr);
      cv.height = Math.round(H * dpr);
    }
    const g = this.ctx;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, W, H);
    this.pad = 10;
    const d = this.design;
    const th = this.theme;
    // Ein Streifen Stoff (dieselbe Webstruktur wie in der Vorschau); darauf die Naht in den Garnfarben.
    const top = 16, sh = H - top - 3, mid = top + sh / 2;
    g.beginPath();
    g.roundRect(this.pad - 6, top, W - 2 * this.pad + 12, sh, 6);
    if (!d || !d.n) g.fillStyle = th.field;
    else if (this.fabricTile) {
      const pat = g.createPattern(this.fabricTile, 'repeat');
      pat.setTransform(new DOMMatrix([1 / dpr, 0, 0, 1 / dpr, 0, 0]));
      g.fillStyle = pat;
    } else g.fillStyle = '#f1ede5';
    g.fill();
    g.strokeStyle = th.dark ? 'rgba(255,255,255,0.1)' : 'rgba(40,30,20,0.2)';
    g.lineWidth = 1;
    g.stroke();

    if (!d || !d.n) {
      g.strokeStyle = th.line;
      g.setLineDash([7, 3]);
      g.lineWidth = 2.5;
      g.beginPath();
      g.moveTo(this.pad, mid);
      g.lineTo(W - this.pad, mid);
      g.stroke();
      g.setLineDash([]);
      return;
    }

    const px = this.xOf(this.pos, W);
    const dash = 10, gap = 3;
    g.lineCap = 'round';
    for (const bl of d.blocks) {
      const x0 = this.xOf(bl.start, W) + 1.5;
      const x1 = this.xOf(bl.end, W) - 1.5;
      if (x1 <= x0) continue;
      const c = d.blockColors[bl.index];
      const dashes = (from, to) => {
        const p = new Path2D();
        for (let x = x0; x < to; x += dash + gap) {
          const a = Math.max(x, from), b = Math.min(x + dash, to);
          if (b > a) {
            p.moveTo(a, mid);
            p.lineTo(b, mid);
          }
        }
        return p;
      };
      // Gestickt: Laufstich mit Schatten und Glanz wie in der Vorschau.
      const sewn = dashes(x0, Math.min(px, x1));
      g.setTransform(dpr, 0, 0, dpr, 0.8 * dpr, 1.2 * dpr);
      g.strokeStyle = `rgba(${c.r * 0.45 | 0},${c.g * 0.45 | 0},${c.b * 0.45 | 0},0.55)`;
      g.lineWidth = 5.4;
      g.stroke(sewn);
      g.setTransform(dpr, 0, 0, dpr, 0, 0);
      g.strokeStyle = c.hex;
      g.lineWidth = 5;
      g.stroke(sewn);
      g.setTransform(dpr, 0, 0, dpr, -0.5 * dpr, -1 * dpr);
      g.strokeStyle = `rgba(${(c.r + 255) / 2 | 0},${(c.g + 255) / 2 | 0},${(c.b + 255) / 2 | 0},0.75)`;
      g.lineWidth = 1.4;
      g.stroke(sewn);
      g.setTransform(dpr, 0, 0, dpr, 0, 0);
      // Noch nicht gestickt: nur angedeutet.
      g.globalAlpha = 0.3;
      g.strokeStyle = c.hex;
      g.lineWidth = 3.5;
      g.stroke(dashes(Math.max(px, x0), x1));
      g.globalAlpha = 1;
    }

    // Pausenmarken über dem Streifen: Farbwechsel als Garnrolle in der neuen Farbe, Schnitt als
    // rote Schere. Liegen sie zu dicht für Symbole, bleiben feine Striche — sonst wird es unlesbar.
    // Farbwechsel sind selten und wichtig — sie behalten ihr Symbol, solange es irgend passt.
    const span = W - 2 * this.pad;
    const colors = d.pauses.filter((p) => p.type === 'color').length;
    const denseTrims = (d.pauses.length - colors) * 16 > span;
    const denseColors = colors * 16 > span;
    // Zuerst die Schnitte, darüber die Garnrollen.
    const ordered = [...d.pauses].sort((a, b) => (a.type === 'color') - (b.type === 'color'));
    for (const p of ordered) {
      const x = Math.round(this.xOf(p.at, W)) + 0.5;
      if (p.type === 'color' ? denseColors : denseTrims) {
        g.strokeStyle = p.type === 'color' ? th.ink : th.pause;
        g.globalAlpha = 0.7;
        g.lineWidth = 1;
        g.beginPath();
        g.moveTo(x, 4);
        g.lineTo(x, 12);
        g.stroke();
        g.globalAlpha = 1;
      } else if (p.type === 'color') drawSpool(g, x, 7, d.blockColors[p.block].hex, th);
      else drawScissors(g, x, 7, th.pause);
    }

    // Nadel: dünner Schaft mit Öhr, sticht durch den Streifen.
    const nx = Math.round(px) + 0.5;
    g.strokeStyle = th.ink;
    g.fillStyle = th.ink;
    g.lineWidth = 1.5;
    g.beginPath();
    g.moveTo(nx, 2);
    g.lineTo(nx, H - 5);
    g.stroke();
    g.beginPath();
    g.moveTo(nx - 2.2, H - 5);
    g.lineTo(nx, H);
    g.lineTo(nx + 2.2, H - 5);
    g.fill();
    g.beginPath();
    g.ellipse(nx, 6, 2, 3.6, 0, 0, Math.PI * 2);
    g.fillStyle = th.surface;
    g.fill();
    g.stroke();

    if (this.hover !== null) {
      const hx = Math.round(this.hover) + 0.5;
      g.strokeStyle = th.muted;
      g.globalAlpha = 0.6;
      g.lineWidth = 1;
      g.beginPath();
      g.moveTo(hx, top + 2);
      g.lineTo(hx, top + sh - 2);
      g.stroke();
      g.globalAlpha = 1;
    }
  }

  /** Stoff des Streifens — dieselbe Kachel wie in der Vorschau; `key` erkennt Wechsel. */
  setFabric(key, tile) {
    this.fabric = key;
    this.fabricTile = tile;
    this.draw();
  }

  // ------------------------------------------------------------ Eingabe

  posAt(clientX) {
    const r = this.track.getBoundingClientRect();
    const x = clientX - r.left;
    const f = (x - this.pad) / Math.max(1, r.width - 2 * this.pad);
    return Math.max(0, Math.min(1, f)) * this.total;
  }

  bind() {
    const t = this.track;
    let dragging = false;
    t.addEventListener('pointerdown', (e) => {
      if (!this.total) return;
      t.focus({ focusVisible: false });
      // Klick auf eine Pausenmarke: genau zur Pause springen (und im Bild hinzeigen).
      const near = this.pauseNear(e.clientX - t.getBoundingClientRect().left);
      if (near) {
        this.gotoPause(near);
        return;
      }
      dragging = true;
      t.setPointerCapture(e.pointerId);
      this.wasPlaying = this.playing;
      this.stop();
      this.seek(Math.round(this.posAt(e.clientX)));
    });
    t.addEventListener('pointermove', (e) => {
      if (!this.total) return;
      const r = t.getBoundingClientRect();
      this.hover = e.clientX - r.left;
      if (dragging) this.seek(Math.round(this.posAt(e.clientX)));
      else this.draw();
      t.classList.toggle('is-over-marker', !dragging && !!this.pauseNear(e.clientX - r.left));
      this.showTip(e.clientX - r.left, Math.round(this.posAt(e.clientX)));
    });
    const end = () => {
      dragging = false;
    };
    t.addEventListener('pointerup', end);
    t.addEventListener('pointercancel', end);
    t.addEventListener('pointerleave', () => {
      this.hover = null;
      this.tip.hidden = true;
      this.draw();
    });
    t.addEventListener('keydown', (e) => {
      if (e.key === 'Home') {
        this.stop();
        this.seek(0);
        e.preventDefault();
      } else if (e.key === 'End') {
        this.stop();
        this.seek(this.total);
        e.preventDefault();
      }
    });
    this.playBtn.addEventListener('click', () => this.toggle());
    for (const b of this.root.querySelectorAll('[data-speed]')) {
      b.addEventListener('click', () => this.setSpeed(Number(b.dataset.speed)));
    }
    this.root.querySelector('[data-act="back"]').addEventListener('click', (e) => this.step(e.shiftKey ? -100 : -1));
    this.root.querySelector('[data-act="fwd"]').addEventListener('click', (e) => this.step(e.shiftKey ? 100 : 1));
  }

  /** Nächstgelegene Pausenmarke im Abstand von höchstens SNAP_PX (x relativ zur Leiste). */
  pauseNear(x) {
    const d = this.design;
    if (!d || !d.pauses.length) return null;
    const W = this.track.getBoundingClientRect().width;
    let best = null, bd = SNAP_PX;
    for (const p of d.pauses) {
      const dist = Math.abs(this.xOf(p.at, W) - x);
      if (dist <= bd) {
        bd = dist;
        best = p;
      }
    }
    return best;
  }

  showTip(x, k) {
    const d = this.design;
    if (!d) return;
    const W = this.track.getBoundingClientRect().width;
    const near = this.pauseNear(x);
    let text;
    if (near) {
      const name = this.colorName ? this.colorName(near.block) : d.blockColors[near.block].name;
      text = near.type === 'color'
        ? `Farbwechsel zu ${name} · Stich ${fmt.int(near.at)} — klicken zum Hinspringen`
        : `Schneide-Pause · Stich ${fmt.int(near.at)} — klicken zum Hinspringen`;
    } else {
      text = `Stich ${fmt.int(k)} · ${fmt.clock((k * 60) / this.spm)} min`;
    }
    this.tip.textContent = text;
    this.tip.hidden = false;
    const tw = this.tip.offsetWidth;
    this.tip.style.left = `${Math.max(0, Math.min(W - tw, x - tw / 2))}px`;
  }
}

function drawSpool(g, x, y, color, th) {
  g.save();
  g.translate(x, y);
  g.fillStyle = color;
  g.strokeStyle = th.dark ? 'rgba(255,255,255,0.55)' : 'rgba(40,30,20,0.55)';
  g.lineWidth = 1;
  g.beginPath();
  g.roundRect(-3.5, -3.5, 7, 7, 1.5);
  g.fill();
  g.stroke();
  g.fillStyle = th.ink;
  g.fillRect(-5, -5, 10, 1.6);
  g.fillRect(-5, 3.4, 10, 1.6);
  g.restore();
}

function drawScissors(g, x, y, color) {
  g.save();
  g.translate(x, y);
  g.strokeStyle = color;
  g.lineWidth = 1.4;
  g.lineCap = 'round';
  g.beginPath();
  g.arc(-2.6, 3, 2, 0, Math.PI * 2);
  g.moveTo(4.6, 3);
  g.arc(2.6, 3, 2, 0, Math.PI * 2);
  g.moveTo(-1.4, 1.4);
  g.lineTo(3.5, -5);
  g.moveTo(1.4, 1.4);
  g.lineTo(-3.5, -5);
  g.stroke();
  g.restore();
}
