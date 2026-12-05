// Eigene Bedienelemente (Segmente, Schieber mit Wertblase, Schalter, Zahlenfelder, Winkelrad),
// jeweils an einen Einstellungspfad gebunden. Eine Form kennt alle Bindungen und aktualisiert sie
// gesammelt — so bleibt jede Anzeige synchron, egal ob der Wert vom Nutzer, einem Profil oder der
// Analyse kommt.

import * as fmt from './format.js';

let uid = 0;
const nextId = (p) => `${p}-${++uid}`;

export function h(tag, attrs = {}, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === undefined || v === null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k === 'text') el.textContent = v;
    else if (k === 'html') el.innerHTML = v;
    else if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2), v);
    else if (k === 'style' && typeof v === 'object') {
      for (const [sk, sv] of Object.entries(v)) el.style.setProperty(sk.startsWith('--') ? sk : sk.replace(/[A-Z]/g, (m) => `-${m.toLowerCase()}`), sv);
    }
    else el.setAttribute(k, v === true ? '' : v);
  }
  for (const c of children.flat()) {
    if (c === null || c === undefined || c === false) continue;
    el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return el;
}

/**
 * Braucht das fokussierte Element Bild ↑/↓ selbst (Schieber: großer Schritt)? Dann darf die
 * Seite sie nicht für Pausen und Stellen abfangen. Die Zeitleiste (.seam) gibt sie weiter.
 */
export function ownsPageKeys(t) {
  return !!t?.closest?.('input[type=range], [role=slider]:not(.seam)');
}

/** SVG-Symbol aus dem Sprite in index.html. */
export function icon(name, cls = 'icon') {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('class', cls);
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(ns, 'use');
  use.setAttribute('href', `#i-${name}`);
  svg.append(use);
  return svg;
}

function clamp(v, a, b) {
  return Math.min(b, Math.max(a, v));
}

function roundTo(v, step) {
  if (!step) return v;
  const k = Math.round(v / step) * step;
  return Number(k.toFixed(6));
}

export class Form {
  /**
   * @param {(key:string)=>any} get Wert lesen
   * @param {(key:string, value:any)=>void} set Wert setzen (löst Neuberechnung aus)
   */
  constructor(get, set) {
    this.get = get;
    this.set = set;
    this.bindings = [];
  }

  refresh() {
    for (const b of this.bindings) b();
  }

  /** Gemeinsamer Rahmen: Beschriftung, Hilfetext, Sichtbarkeit, Sperre. */
  wrap(o, el, labelFor, extra = null) {
    const help = o.help ? h('p', { class: 'help', id: nextId('help') }, o.help) : null;
    const head = o.label
      ? h('div', { class: 'field-head' }, h('label', { class: 'field-label', for: labelFor, id: labelFor ? `${labelFor}-l` : null }, o.label), extra)
      : null;
    const field = h('div', { class: `field ${o.class || ''}` }, head, el, help);
    if (help) {
      const target = field.querySelector('input, [role=radiogroup], [role=slider]');
      target?.setAttribute('aria-describedby', help.id);
    }
    this.bindings.push(() => {
      field.hidden = o.when ? !o.when() : false;
      const dis = o.disabled ? o.disabled() : false;
      field.classList.toggle('is-disabled', dis);
      for (const x of field.querySelectorAll('input, button, select')) x.disabled = dis;
      if (o.helpText && help) help.textContent = o.helpText();
    });
    return field;
  }

  /** Zahlenfeld mit Einheit; ↑/↓ ändern um einen Schritt (mit Umschalt ×10). */
  numberInput(o, id = nextId('num')) {
    const digits = o.digits ?? 1;
    const input = h('input', {
      id,
      class: 'num-input',
      type: 'text',
      inputmode: 'decimal',
      autocomplete: 'off',
      spellcheck: 'false',
      'aria-label': o.aria || o.label,
    });
    const box = h('span', { class: `num ${o.wide ? 'num--wide' : ''}` }, input, o.unit ? h('span', { class: 'num-unit' }, o.unit) : null);
    const show = () => {
      if (document.activeElement === input) return;
      const v = o.read ? o.read() : this.get(o.key);
      input.value = v === null || v === undefined || Number.isNaN(v) ? '' : fmt.num(v, digits);
    };
    const commit = (v) => {
      if (!Number.isFinite(v)) {
        box.classList.add('is-invalid');
        return;
      }
      box.classList.remove('is-invalid');
      v = roundTo(clamp(v, o.min ?? -Infinity, o.max ?? Infinity), o.round ?? 0);
      if (o.write) o.write(v);
      else this.set(o.key, v);
      input.value = fmt.num(v, digits);
    };
    input.addEventListener('change', () => commit(fmt.parse(input.value)));
    input.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        commit(fmt.parse(input.value));
        input.select();
      } else if (e.key === 'ArrowUp' || e.key === 'ArrowDown') {
        e.preventDefault();
        const cur = fmt.parse(input.value);
        const step = (o.step || 1) * (e.shiftKey ? 10 : 1);
        commit((Number.isFinite(cur) ? cur : 0) + (e.key === 'ArrowUp' ? step : -step));
        input.select();
      } else if (e.key === 'Escape') {
        input.blur();
        show();
      }
    });
    input.addEventListener('focus', () => requestAnimationFrame(() => input.select()));
    input.addEventListener('blur', show);
    this.bindings.push(show);
    return box;
  }

  /** Zahlenfeld; mit `inline` steht es wie bei den Schiebern rechts neben der Beschriftung. */
  number(o) {
    const id = nextId('num');
    const box = this.numberInput(o, id);
    return o.inline ? this.wrap(o, null, id, box) : this.wrap(o, box, id);
  }

  /** Schieber mit Wertblase und Zahlenfeld; `auto` ergänzt einen „Automatisch“-Schalter. */
  slider(o) {
    const id = nextId('rng');
    const range = h('input', { id, type: 'range', class: 'range', min: o.sliderMin ?? o.min, max: o.sliderMax ?? o.max, step: o.step || 1 });
    const bubble = h('output', { class: 'bubble', for: id });
    const track = h('div', { class: 'range-wrap' }, range, bubble);
    const num = this.numberInput({ ...o, aria: o.label }, nextId('num'));
    let extra = num;
    if (o.auto) {
      const autoBtn = h('button', { type: 'button', class: 'chip-toggle', 'aria-pressed': 'false' }, 'Automatisch');
      autoBtn.addEventListener('click', () => o.auto.set(!o.auto.get()));
      this.bindings.push(() => {
        const on = o.auto.get();
        autoBtn.setAttribute('aria-pressed', String(on));
        track.classList.toggle('is-auto', on);
      });
      extra = h('span', { class: 'head-tools' }, autoBtn, num);
    }
    const paint = () => {
      const min = Number(range.min), max = Number(range.max);
      const v = Number(range.value);
      const p = ((clamp(v, min, max) - min) / (max - min)) * 100;
      track.style.setProperty('--p', `${p}%`);
      track.style.setProperty('--f', String(p / 100));
      bubble.textContent = o.bubble ? o.bubble(v) : fmt.num(v, o.digits ?? 1);
    };
    range.addEventListener('input', () => {
      const v = roundTo(Number(range.value), o.step);
      paint();
      this.set(o.key, v);
    });
    const down = () => track.classList.add('is-active');
    const up = () => track.classList.remove('is-active');
    range.addEventListener('pointerdown', down);
    range.addEventListener('pointerup', up);
    range.addEventListener('blur', up);
    this.bindings.push(() => {
      const v = o.read ? o.read() : this.get(o.key);
      if (document.activeElement !== range || !track.classList.contains('is-active')) range.value = String(v ?? 0);
      paint();
    });
    return this.wrap(o, track, id, extra);
  }

  toggle(o) {
    const id = nextId('tg');
    const input = h('input', { id, type: 'checkbox', role: 'switch' });
    const sw = h('span', { class: 'switch' }, input, h('span', { class: 'knob', 'aria-hidden': 'true' }));
    const row = h('label', { class: 'switch-row', for: id }, sw, h('span', { class: 'switch-label' }, o.label));
    input.addEventListener('change', () => {
      const v = o.values ? o.values[input.checked ? 1 : 0] : input.checked;
      this.set(o.key, v);
    });
    this.bindings.push(() => {
      const v = this.get(o.key);
      input.checked = o.values ? v === o.values[1] : !!v;
    });
    return this.wrap({ ...o, label: null }, h('div', { class: 'switch-line' }, row, o.aside ? o.aside() : null), null);
  }

  /** Segmentschalter (Radiogruppe mit Pfeiltasten). */
  segmented(o) {
    const id = nextId('seg');
    const group = h('div', { class: `seg ${o.small ? 'seg--small' : ''}`, role: 'radiogroup', 'aria-labelledby': `${id}-l` });
    const buttons = o.options.map((opt) =>
      h('button', { type: 'button', role: 'radio', class: 'seg-btn', title: opt.title || null, 'data-value': String(opt.value) }, opt.icon ? icon(opt.icon) : null, opt.label),
    );
    group.append(...buttons);
    const pick = (i, focus) => {
      const opt = o.options[i];
      this.set(o.key, opt.value);
      if (focus) buttons[i].focus();
    };
    buttons.forEach((b, i) => {
      b.addEventListener('click', () => pick(i));
      b.addEventListener('keydown', (e) => {
        const d = e.key === 'ArrowRight' || e.key === 'ArrowDown' ? 1 : e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? -1 : 0;
        if (!d) return;
        e.preventDefault();
        pick((i + d + buttons.length) % buttons.length, true);
      });
    });
    this.bindings.push(() => {
      const v = this.get(o.key);
      buttons.forEach((b, i) => {
        const on = o.options[i].value === v;
        b.setAttribute('aria-checked', String(on));
        b.tabIndex = on ? 0 : -1;
      });
      if (!buttons.some((b) => b.tabIndex === 0)) buttons[0].tabIndex = 0;
    });
    const f = this.wrap(o, group, null);
    const lbl = f.querySelector('.field-label');
    if (lbl) {
      lbl.id = `${id}-l`;
      lbl.removeAttribute('for');
    }
    return f;
  }

  /** Ganze Zahl mit − und +. */
  stepper(o) {
    const id = nextId('stp');
    const input = h('input', { id, class: 'num-input', type: 'text', inputmode: 'numeric', 'aria-label': o.label });
    const minus = h('button', { type: 'button', class: 'step-btn', 'aria-label': `${o.label} verringern` }, icon('minus'));
    const plus = h('button', { type: 'button', class: 'step-btn', 'aria-label': `${o.label} erhöhen` }, icon('plus'));
    const box = h('div', { class: 'stepper' }, minus, input, plus);
    const setV = (v) => this.set(o.key, clamp(Math.round(v), o.min, o.max));
    minus.addEventListener('click', () => setV(this.get(o.key) - 1));
    plus.addEventListener('click', () => setV(this.get(o.key) + 1));
    input.addEventListener('change', () => {
      const v = fmt.parse(input.value);
      if (Number.isFinite(v)) setV(v);
      else input.value = String(this.get(o.key));
    });
    input.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowUp' || e.key === 'ArrowDown') {
        e.preventDefault();
        setV(this.get(o.key) + (e.key === 'ArrowUp' ? 1 : -1));
      }
    });
    this.bindings.push(() => {
      const v = this.get(o.key);
      if (document.activeElement !== input) input.value = String(v);
      minus.disabled = v <= o.min;
      plus.disabled = v >= o.max;
    });
    const f = this.wrap(o, box, id);
    return f;
  }

  select(o) {
    const id = nextId('sel');
    const sel = h('select', { id, class: 'select' });
    const fill = () => {
      const opts = typeof o.options === 'function' ? o.options() : o.options;
      if (sel.dataset.sig !== JSON.stringify(opts)) {
        sel.replaceChildren(...opts.map((x) => h('option', { value: String(x.value) }, x.label)));
        sel.dataset.sig = JSON.stringify(opts);
      }
    };
    sel.addEventListener('change', () => this.set(o.key, sel.value));
    this.bindings.push(() => {
      fill();
      sel.value = String(this.get(o.key));
    });
    return this.wrap(o, h('div', { class: 'select-wrap' }, sel, icon('chevron', 'icon select-chevron')), id, o.extra ? o.extra() : null);
  }

  /** Reihenwinkel: kleines Rad zum Drehen plus Zahlenfeld. Reihen sind symmetrisch — 0° = 180°. */
  angle(o) {
    const id = nextId('ang');
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '-20 -20 40 40');
    svg.setAttribute('class', 'dial-svg');
    svg.innerHTML =
      '<circle r="17.5" class="dial-face"/>' +
      '<g class="dial-ticks">' +
      Array.from({ length: 12 }, (_, i) => {
        const a = (i * Math.PI) / 6;
        const r0 = i % 3 === 0 ? 13.5 : 15.5;
        return `<line x1="${(Math.cos(a) * r0).toFixed(2)}" y1="${(Math.sin(a) * r0).toFixed(2)}" x2="${(Math.cos(a) * 17.5).toFixed(2)}" y2="${(Math.sin(a) * 17.5).toFixed(2)}"/>`;
      }).join('') +
      '</g><g class="dial-rows"></g><line class="dial-hand" x1="-15" y1="0" x2="15" y2="0"/><circle r="2.2" class="dial-hub"/>';
    const dial = h('div', { class: 'dial', role: 'slider', tabindex: '0', 'aria-label': o.label, 'aria-valuemin': '0', 'aria-valuemax': '179' }, svg);
    const rows = svg.querySelector('.dial-rows');
    const hand = svg.querySelector('.dial-hand');
    const norm = (a) => ((Math.round(a) % 180) + 180) % 180;
    const setA = (a) => this.set(o.key, norm(a));
    const fromPointer = (e) => {
      const r = dial.getBoundingClientRect();
      const dx = e.clientX - (r.left + r.width / 2);
      const dy = e.clientY - (r.top + r.height / 2);
      let a = (-Math.atan2(dy, dx) * 180) / Math.PI;
      if (!e.shiftKey) a = Math.round(a / 5) * 5;
      setA(a);
    };
    dial.addEventListener('pointerdown', (e) => {
      dial.setPointerCapture(e.pointerId);
      dial.classList.add('is-active');
      fromPointer(e);
    });
    dial.addEventListener('pointermove', (e) => {
      if (dial.hasPointerCapture(e.pointerId)) fromPointer(e);
    });
    dial.addEventListener('pointerup', () => dial.classList.remove('is-active'));
    dial.addEventListener('keydown', (e) => {
      const step = e.shiftKey ? 15 : 1;
      const v = this.get(o.key);
      if (e.key === 'ArrowRight' || e.key === 'ArrowUp') setA(v + step);
      else if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') setA(v - step);
      else if (e.key === 'PageUp') setA(v + 15);
      else if (e.key === 'PageDown') setA(v - 15);
      else return;
      e.preventDefault();
    });
    const num = this.numberInput({ ...o, unit: '°', digits: 0, min: -360, max: 360, round: 1 }, id);
    const presets = h(
      'div',
      { class: 'angle-presets' },
      [0, 45, 90, 135].map((a) =>
        h('button', { type: 'button', class: 'mini-btn', 'data-angle': String(a), onclick: () => setA(a), title: `${a}°` }, `${a}°`),
      ),
    );
    this.bindings.push(() => {
      const v = norm(this.get(o.key));
      const rad = (-v * Math.PI) / 180;
      hand.setAttribute('transform', `rotate(${(-v).toFixed(1)})`);
      // Angedeutete Reihen parallel zum Zeiger.
      rows.innerHTML = [-8, -4, 4, 8]
        .map((k) => {
          const nx = -Math.sin(rad) * k, ny = Math.cos(rad) * k;
          const L = Math.sqrt(Math.max(0, 15 * 15 - k * k));
          const dx = Math.cos(rad) * L, dy = Math.sin(rad) * L;
          return `<line x1="${(nx - dx).toFixed(2)}" y1="${(ny - dy).toFixed(2)}" x2="${(nx + dx).toFixed(2)}" y2="${(ny + dy).toFixed(2)}"/>`;
        })
        .join('');
      dial.setAttribute('aria-valuenow', String(v));
      dial.setAttribute('aria-valuetext', `${v} Grad`);
      for (const b of presets.children) b.setAttribute('aria-pressed', String(Number(b.dataset.angle) === v));
    });
    return this.wrap(o, h('div', { class: 'angle-row' }, dial, num, presets), id);
  }

  /** Beliebiges Element mit Sichtbarkeitsregel und Aktualisierung. */
  custom(o, el, update) {
    const f = h('div', { class: `field ${o.class || ''}` }, el);
    this.bindings.push(() => {
      f.hidden = o.when ? !o.when() : false;
      if (update) update();
    });
    return f;
  }
}
