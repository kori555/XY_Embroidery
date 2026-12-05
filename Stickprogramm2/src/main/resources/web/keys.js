// Kleines Fenster „Tastenkürzel“ (Taste ? oder der ?-Knopf oben): alles, was sich ohne Maus
// bedienen lässt, auf einen Blick. Auf dem Mac mit ⌘, sonst mit Strg.

import { h, icon } from './controls.js';
import { MOD } from './format.js';

const GROUPS = [
  [
    'Datei',
    [
      [[`${MOD}O`], 'Bild oder DST-Datei öffnen'],
      [[`${MOD}V`], 'Bild aus der Zwischenablage einfügen (z. B. Bildschirmfoto)'],
      [[`${MOD}E`], 'Exportieren'],
    ],
  ],
  [
    'Stickablauf',
    [
      [['Leertaste'], 'Abspielen / Anhalten'],
      [['←', '→'], 'Einen Stich zurück / vor'],
      [['⇧←', '⇧→'], '100 Stiche zurück / vor'],
      [['Pos1', 'Ende'], 'Zum Anfang / zum Ende'],
      [['Bild ↑', 'Bild ↓'], 'Vorige / nächste Pause (Farbwechsel, Schneide-Pause)'],
    ],
  ],
  [
    'Vorschau',
    [
      [['1', '2', '3'], 'Stickerei · Bild · Farbflächen'],
      [['V'], 'Verbindungen zeigen / ausblenden'],
      [[`${MOD}+`, `${MOD}−`], 'Vergrößern / verkleinern (auch Mausrad oder Zwei-Finger-Zoom)'],
      [[`${MOD}0`], 'Einpassen (auch Doppelklick)'],
      [['Ziehen'], 'Ausschnitt verschieben'],
    ],
  ],
  [
    'Stellen ansehen',
    [
      [['Bild ↑', 'Bild ↓'], 'Vorige / nächste Stelle (nach Klick auf „… sichtbar“, „Sprünge“ oder eine Pausenzahl)'],
      [['Esc'], 'Stellen-Ansicht schließen, Pipette abbrechen'],
    ],
  ],
  [
    'Einstellungen',
    [
      [['↑', '↓'], 'In Zahlenfeldern: um einen Schritt ändern (mit ⇧ zehn)'],
      [['Alt ↑', 'Alt ↓'], 'Ausgewählte Ebene in der Reihenfolge verschieben'],
      [['?'], 'Diese Übersicht'],
    ],
  ],
];

/** Kürzelübersicht im übergebenen <dialog> zeigen. */
export function showKeys(dlg) {
  if (dlg.open) return;
  const rows = GROUPS.map(([title, items]) =>
    h(
      'section',
      { class: 'keys-group' },
      h('h3', { class: 'keys-title' }, title),
      h(
        'dl',
        { class: 'keys-list' },
        items.flatMap(([keys, what]) => [h('dt', {}, keys.flatMap((k, i) => (i ? [' ', h('kbd', {}, k)] : [h('kbd', {}, k)]))), h('dd', {}, what)]),
      ),
    ),
  );
  dlg.replaceChildren(
    h(
      'div',
      { class: 'dlg' },
      h('div', { class: 'dlg-head' }, h('h2', { class: 'dlg-title', id: 'keysTitle' }, 'Tastenkürzel'), h('button', { type: 'button', class: 'btn btn-ghost btn-icon', 'aria-label': 'Schließen', onclick: () => dlg.close() }, icon('x'))),
      h('div', { class: 'dlg-body keys-body' }, rows),
    ),
  );
  dlg.onclick = (e) => {
    if (e.target === dlg) dlg.close();
  };
  dlg.showModal();
  dlg.querySelector('.btn-icon').focus();
}
