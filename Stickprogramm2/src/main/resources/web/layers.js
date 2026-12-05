// Ebenenliste: eine Zeile je Garnfarbe in Stickreihenfolge — ziehen zum Umordnen, Farbkreis für die
// Garnfarbe, Name, Stichart, Fläche/Stiche und Auge (sticken oder auslassen).

import { h, icon } from './controls.js';
import * as fmt from './format.js';

/** Deutscher Farbname aus #RRGGBB — damit die Ebene „Rot“ heißt statt „#C8102E“. */
export function colorName(hex) {
  const n = parseInt(String(hex).replace('#', ''), 16) || 0;
  const r = ((n >> 16) & 255) / 255, g = ((n >> 8) & 255) / 255, b = (n & 255) / 255;
  const max = Math.max(r, g, b), min = Math.min(r, g, b);
  const l = (max + min) / 2;
  const d = max - min;
  const s = d === 0 ? 0 : d / (1 - Math.abs(2 * l - 1));
  let hue = 0;
  if (d) {
    if (max === r) hue = ((g - b) / d) % 6;
    else if (max === g) hue = (b - r) / d + 2;
    else hue = (r - g) / d + 4;
    hue = (hue * 60 + 360) % 360;
  }
  if (l < 0.12) return 'Schwarz';
  if (l > 0.93 && s < 0.5) return 'Weiß';
  if (s < 0.14) return l < 0.35 ? 'Dunkelgrau' : l > 0.72 ? 'Hellgrau' : 'Grau';
  const dark = l < 0.3, light = l > 0.72;
  let name;
  if (hue < 12 || hue >= 345) name = 'Rot';
  else if (hue < 40) name = l < 0.45 ? 'Braun' : 'Orange';
  else if (hue < 52) name = l < 0.4 ? 'Oliv' : s < 0.5 && l > 0.6 ? 'Beige' : 'Ocker';
  else if (hue < 68) name = l < 0.35 ? 'Oliv' : 'Gelb';
  else if (hue < 160) name = 'Grün';
  else if (hue < 195) name = 'Türkis';
  else if (hue < 250) name = 'Blau';
  else if (hue < 290) name = 'Violett';
  else name = light ? 'Rosa' : 'Magenta';
  if (name === 'Rot' && light) return 'Rosa';
  if (dark && !['Braun', 'Oliv'].includes(name)) return `Dunkel${name.toLowerCase()}`;
  if (light && !['Rosa', 'Beige', 'Gelb'].includes(name)) return `Hell${name.toLowerCase()}`;
  return name;
}

/** Farbnamen, die sich mit „Dunkel…/Hell…“ steigern lassen. */
const GRADABLE = new Set(['Rot', 'Orange', 'Gelb', 'Grün', 'Türkis', 'Blau', 'Violett', 'Magenta', 'Rosa', 'Braun', 'Ocker', 'Oliv', 'Grau']);

function lightness(hex) {
  const n = parseInt(String(hex).replace('#', ''), 16) || 0;
  const r = (n >> 16) & 255, g = (n >> 8) & 255, b = n & 255;
  return (Math.max(r, g, b) + Math.min(r, g, b)) / 510;
}

/**
 * Eindeutige Namen für mehrere Garnfarben: Heißen zwei „Rot“, wird die dunklere „Dunkelrot“
 * und die hellere „Hellrot“ (bei dreien bleibt die mittlere „Rot“); sonst durchnummeriert,
 * dunkelste zuerst. Reihenfolge der Rückgabe = Reihenfolge der Eingabe.
 */
export function uniqueNames(hexes) {
  const names = hexes.map((x) => colorName(x));
  const groups = new Map();
  names.forEach((nm, i) => {
    if (!groups.has(nm)) groups.set(nm, []);
    groups.get(nm).push(i);
  });
  const out = names.slice();
  for (const [nm, idx] of groups) {
    if (idx.length < 2) continue;
    const byLight = [...idx].sort((a, b) => lightness(hexes[a]) - lightness(hexes[b]) || a - b);
    let labels;
    if (GRADABLE.has(nm) && idx.length <= 3) {
      const low = nm.toLowerCase();
      labels = idx.length === 2 ? [`Dunkel${low}`, `Hell${low}`] : [`Dunkel${low}`, nm, `Hell${low}`];
      // Gibt es „Dunkelrot“ schon als eigenen Namen, lieber nummerieren als doppelt benennen.
      if (labels.some((l) => l !== nm && names.includes(l))) labels = null;
    }
    if (!labels) labels = byLight.map((_, k) => `${nm} ${k + 1}`);
    byLight.forEach((i, k) => {
      out[i] = labels[k];
    });
  }
  return out;
}

/**
 * Die Ebenen-Abweichung für die Analyse-Ebene mit Farbe `rgb`: exakt gleiche Farbe zuerst (so
 * ordnet auch der Server, stick.plan.LayerMatch), sonst die, die der Server der Ebene zugeordnet
 * hat (`layer.override` = deren Schlüsselfarbe) — sie folgt ihrer Ebene, wenn sich die
 * Analysefarbe um ein paar Stufen verschiebt. Ohne Zuordnung: null.
 */
export function matchOverride(overrides, layers, rgb) {
  const key = String(rgb).toUpperCase();
  const byKey = (k) => (overrides || []).find((o) => String(o.rgb).toUpperCase() === k) || null;
  const exact = byKey(key);
  if (exact) return exact;
  const l = (layers || []).find((x) => String(x.rgb).toUpperCase() === key);
  return l && l.override ? byKey(String(l.override).toUpperCase()) : null;
}

export class LayerList {
  constructor(A) {
    this.A = A;
    this.el = h('div', { class: 'layers', role: 'list', 'aria-label': 'Ebenen in Stickreihenfolge' });
    this.sig = '';
    // Solange eine Taste in der Liste gedrückt ist, nicht neu aufbauen: sonst verschwindet der Knopf
    // unter dem Zeiger vor dem Loslassen und der Klick geht verloren (etwa wenn das Namensfeld beim
    // Wegklicken speichert). Nach dem Klick wird nachgeholt.
    this.holding = false;
    this.el.addEventListener('pointerdown', () => (this.holding = true), true);
    const release = () => {
      if (!this.holding) return;
      setTimeout(() => {
        this.holding = false;
        this.render();
      }, 0);
    };
    addEventListener('pointerup', release, true);
    addEventListener('pointercancel', release, true);
    addEventListener('blur', release);
  }

  render() {
    const rows = this.A.layerRows();
    const sig = JSON.stringify(rows.map((r) => [r.rgb, r.threadHex, r.name, r.autoName, r.enabled, r.fillLabel, r.fillTitle, r.ownStyle, r.needles, r.areaMm2, r.islands]));
    const focusInside = this.el.contains(document.activeElement) && document.activeElement.classList.contains('layer-name');
    if (sig !== this.sig && !focusInside && !this.dragging && !this.holding) {
      this.sig = sig;
      this.el.replaceChildren(...(rows.length ? rows.map((r, i) => this.row(r, i)) : [h('p', { class: 'layers-empty' }, this.A.image ? 'Noch keine Farben erkannt …' : 'Nach dem Öffnen eines Bildes stehen hier die erkannten Garnfarben.')]));
    }
    for (const el of this.el.querySelectorAll('.layer')) {
      const on = el.dataset.rgb === this.A.selectedRgb;
      el.classList.toggle('is-selected', on);
      el.setAttribute('aria-current', on ? 'true' : 'false');
    }
  }

  row(r, i) {
    const A = this.A;
    const colorInput = h('input', { type: 'color', value: r.threadHex.toLowerCase(), 'aria-label': `Garnfarbe für ${r.displayName}`, title: 'Garnfarbe wählen' });
    colorInput.addEventListener('input', () => A.setLayerProp(r.rgb, 'threadRgb', colorInput.value.toUpperCase(), true));
    colorInput.addEventListener('change', () => A.setLayerProp(r.rgb, 'threadRgb', colorInput.value.toUpperCase()));
    const swatch = h('label', { class: 'swatch', style: { '--c': r.threadHex } }, colorInput);

    const name = h('input', { class: 'layer-name', value: r.name, placeholder: r.autoName, 'aria-label': 'Name der Ebene', spellcheck: 'false', maxlength: '80' });
    name.addEventListener('change', () => A.setLayerProp(r.rgb, 'name', name.value.trim()));
    name.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === 'Escape') name.blur();
    });

    const meta = [`${fmt.num(r.areaMm2, r.areaMm2 < 10 ? 1 : 0)} mm²`];
    if (!r.enabled) meta.push('wird ausgelassen');
    else if (r.needles) meta.push(`${fmt.int(r.needles)} Stiche`);
    else if (r.islands > 1) meta.push(`${fmt.int(r.islands)} Teile`);
    const chipTitle = [r.fillTitle, r.ownStyle ? 'Eigene Stichart für diese Ebene — klicken zum Bearbeiten' : 'Wie Standard — klicken, um nur diese Ebene zu ändern'].filter(Boolean).join('\n');
    const chip = h('button', { type: 'button', class: `chip ${r.ownStyle ? 'is-own' : ''}`, title: chipTitle }, r.fillLabel);
    chip.addEventListener('click', (e) => {
      e.stopPropagation();
      A.selectLayer(r.rgb, true);
    });
    const eye = h('button', { type: 'button', class: 'eye', 'aria-pressed': String(r.enabled), 'aria-label': r.enabled ? `${r.displayName} auslassen` : `${r.displayName} sticken`, title: r.enabled ? 'Wird gestickt — klicken zum Auslassen' : 'Wird ausgelassen — klicken zum Sticken' }, icon(r.enabled ? 'eye' : 'eye-off'));
    eye.addEventListener('click', (e) => {
      e.stopPropagation();
      A.setLayerProp(r.rgb, 'enabled', !r.enabled);
    });
    // Die Nummer ist die Position in der Stickreihenfolge; beim Überfahren wird daraus der Griff.
    const grip = h('button', { type: 'button', class: 'grip', 'aria-label': `${r.displayName}: Position ${i + 1} — verschieben mit Alt + Pfeil hoch/runter`, title: 'Ziehen, um die Reihenfolge zu ändern' }, h('span', { class: 'grip-no' }, String(i + 1)), icon('grip'));

    const el = h(
      'div',
      { class: `layer ${r.enabled ? '' : 'is-off'}`, role: 'listitem', 'data-rgb': r.rgb, title: r.islands > 1 ? `${r.islands} getrennte Teile` : '' },
      grip,
      swatch,
      h('div', { class: 'layer-text' }, name, h('div', { class: 'layer-meta' }, meta.join(' · '))),
      chip,
      eye,
    );
    el.addEventListener('click', (e) => {
      if (e.target.closest('input, button')) return;
      A.selectLayer(A.selectedRgb === r.rgb ? null : r.rgb);
    });
    el.addEventListener('keydown', (e) => {
      if (e.altKey && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
        e.preventDefault();
        this.move(r.rgb, e.key === 'ArrowUp' ? -1 : 1);
      }
    });
    this.bindDrag(el, grip);
    return el;
  }

  move(rgb, d) {
    const order = [...this.el.querySelectorAll('.layer')].map((x) => x.dataset.rgb);
    const i = order.indexOf(rgb);
    const j = i + d;
    if (i < 0 || j < 0 || j >= order.length) return;
    order.splice(j, 0, order.splice(i, 1)[0]);
    this.A.reorderLayers(order);
    requestAnimationFrame(() => this.el.querySelector(`.layer[data-rgb="${rgb}"] .grip`)?.focus());
  }

  /** Umordnen per Zeiger: die Zeile wandert im DOM mit; übernommen wird beim Loslassen. */
  bindDrag(el, grip) {
    grip.addEventListener('pointerdown', (e) => {
      if (e.button !== 0) return;
      e.preventDefault();
      grip.setPointerCapture(e.pointerId);
      this.dragging = true;
      el.classList.add('is-dragging');
      const before = [...this.el.querySelectorAll('.layer')].map((x) => x.dataset.rgb).join();
      const move = (ev) => {
        const rows = [...this.el.querySelectorAll('.layer')].filter((x) => x !== el);
        let target = null;
        for (const r of rows) {
          const b = r.getBoundingClientRect();
          if (ev.clientY < b.top + b.height / 2) {
            target = r;
            break;
          }
        }
        if (target) {
          if (target !== el.nextSibling) this.el.insertBefore(el, target);
        } else if (el !== this.el.lastChild) this.el.append(el);
      };
      const up = () => {
        grip.removeEventListener('pointermove', move);
        grip.removeEventListener('pointerup', up);
        grip.removeEventListener('pointercancel', up);
        el.classList.remove('is-dragging');
        this.dragging = false;
        const order = [...this.el.querySelectorAll('.layer')].map((x) => x.dataset.rgb);
        if (order.join() !== before) this.A.reorderLayers(order);
      };
      grip.addEventListener('pointermove', move);
      grip.addEventListener('pointerup', up);
      grip.addEventListener('pointercancel', up);
    });
  }
}
