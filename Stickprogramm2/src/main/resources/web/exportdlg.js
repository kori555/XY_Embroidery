// Export-Dialog: Format, Dateiname, Ordner; „Speichern“ schreibt der Server (mit Prüfung für DST),
// „Herunterladen“ geht über den Browser. Überschreiben nur nach Rückfrage. Der Dateiname bekommt
// die Endung des Formats wie auf dem Server (Api.exportName) — das Backend liest nach der Endung.

import { api } from './api.js';
import { h, icon } from './controls.js';
import * as fmt from './format.js';

const RECENT_KEY = 'stick.recentFolders';
const LAST_KEY = 'stick.lastExport';

function load(key, fallback) {
  try {
    return JSON.parse(localStorage.getItem(key)) ?? fallback;
  } catch {
    return fallback;
  }
}
function store(key, v) {
  try {
    localStorage.setItem(key, JSON.stringify(v));
  } catch {
    /* nur Komfort */
  }
}

const IS_WIN = /Win/.test(navigator.platform);
const REVEAL = IS_WIN ? 'Im Explorer zeigen' : 'Im Finder zeigen';
/** Gerätenamen unter Windows — wie auf dem Server kein Ersatzname daraus. */
const RESERVED = /^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\..*)?$/i;

/**
 * Dateiname wie Api.exportName auf dem Server: leer = Bildname; eine andere bekannte Endung
 * (`exts`) wird ersetzt, sonst die des Formats angehängt („Rose“ → „Rose.dst“, „muster.png“ →
 * „muster.dst“). Unerlaubte Zeichen prüft validName bzw. der Server.
 */
export function exportFileName(requested, imageName, format, exts) {
  let n = String(requested ?? '').trim();
  if (!n) {
    const img = String(imageName ?? '');
    const dot = img.lastIndexOf('.');
    n = (dot > 0 ? img.slice(0, dot) : img).trim();
    if (!n || n.startsWith('.') || RESERVED.test(n)) n = 'stickmuster';
  }
  const dot = n.lastIndexOf('.');
  const ext = dot >= 0 ? n.slice(dot + 1).toLowerCase() : '';
  if (ext !== format) {
    if (exts.includes(ext)) n = n.slice(0, dot);
    n = `${n}.${format}`;
  }
  return n;
}

/** Dateiname aus „Content-Disposition“: filename* (RFC 5987) vor filename; '' ohne Angabe. */
export function dispositionName(header) {
  if (!header) return '';
  const star = /filename\*\s*=\s*[^']*'[^']*'([^;]+)/i.exec(header);
  if (star) {
    try {
      return decodeURIComponent(star[1].trim());
    } catch {
      /* kaputt kodiert: filename= versuchen */
    }
  }
  const plain = /filename\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;]+))/i.exec(header);
  if (!plain) return '';
  return plain[1] !== undefined ? plain[1].replace(/\\(.)/g, '$1') : plain[2].trim();
}

/** Einmal wiederholen, wenn der Server die Anfrage zugunsten einer anderen abgebrochen hat. */
async function retryCancelled(fn) {
  try {
    return await fn();
  } catch (e) {
    if (!e.cancelled) throw e;
    return fn();
  }
}

export class ExportDialog {
  constructor(dlg, A) {
    this.dlg = dlg;
    this.A = A;
    /** Zählt die Öffnungen: Ein Ergebnis gehört nur in die Sitzung, in der es angestoßen wurde. */
    this.session = 0;
    dlg.addEventListener('close', () => this.A.onDialogClosed?.());
    // Während gespeichert wird, bleibt der Dialog offen: „Abbrechen“ hält den Export auf dem
    // Server nicht an — die Datei würde trotzdem geschrieben, das Ergebnis käme ins Leere.
    dlg.addEventListener('cancel', (e) => {
      if (this.busy) e.preventDefault();
    });
    dlg.addEventListener('click', (e) => {
      if (e.target === dlg && !this.busy) dlg.close();
    });
  }

  open() {
    const A = this.A;
    const last = load(LAST_KEY, {});
    const formats = A.info.formats;
    this.format = formats.some((f) => f.ext === last.format) ? last.format : formats[0].ext;
    const base = (A.image ? A.image.name : 'stickmuster').replace(/\.[^.]+$/, '') || 'stickmuster';
    this.fileName = `${base}.${this.format}`;
    this.folder = last.folder || A.info.exportFolder || '';
    this.imageId = A.image ? A.image.imageId : null;
    this.result = null;
    this.error = null;
    this.confirm = false;
    this.busy = null;
    // Standardmäßig an: Export -> Stick-Backend ist der übliche Weg.
    this.toBackend = true;
    this.session++;
    this.render();
    this.dlg.showModal();
    this.dlg.querySelector('.format input:checked')?.focus();
  }

  setFormat(ext) {
    this.format = ext;
    // Nur eine bekannte Format-Endung ersetzen, sonst anhängen (wie der Server) — „Rose 1.5 cm“
    // bleibt so ganz, statt zu „Rose 1.pes“ zu werden.
    if (this.fileName.trim()) this.fileName = this.finalName(this.fileName.trim());
    this.result = null;
    this.confirm = false;
    this.render();
    this.dlg.querySelector(`.format input[value="${ext}"]`)?.focus();
  }

  render() {
    const A = this.A;
    const formats = A.info.formats;
    const list = h(
      'div',
      { class: 'formats', role: 'radiogroup', 'aria-label': 'Format' },
      formats.map((f, i) => {
        const [title, ...rest] = f.label.split(' — ');
        const desc = rest.join(' — ').replace(/\s*\(empfohlen\)\s*/, '');
        const input = h('input', { type: 'radio', name: 'fmt', value: f.ext, checked: f.ext === this.format || null });
        input.addEventListener('change', () => this.setFormat(f.ext));
        return h(
          'label',
          { class: 'format' },
          input,
          h('span', { class: 'format-ext' }, f.ext.toUpperCase()),
          h('span', { class: 'format-label' }, h('b', {}, title), desc ? ` — ${desc}` : '', i === 0 ? h('span', { class: 'format-rec' }, 'empfohlen') : null),
        );
      }),
    );

    const nameInput = h('input', { type: 'text', class: 'text-input', value: this.fileName, id: 'exportName', spellcheck: 'false' });
    nameInput.addEventListener('input', () => {
      this.fileName = nameInput.value;
      this.confirm = false;
    });
    const folderInput = h('input', { type: 'text', class: 'text-input mono', value: this.folder, id: 'exportFolder', spellcheck: 'false' });
    folderInput.addEventListener('input', () => {
      this.folder = folderInput.value;
      this.confirm = false;
    });
    const recent = load(RECENT_KEY, []).filter((f) => f && f !== this.folder);
    const recentRow = recent.length
      ? h(
          'div',
          { class: 'recent' },
          recent.map((f) =>
            h('button', { type: 'button', class: 'recent-btn', title: f, onclick: () => ((this.folder = f), this.render()) }, f.replace(/^\/Users\/[^/]+/, '~')),
          ),
        )
      : null;
    for (const inp of [nameInput, folderInput]) {
      inp.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') {
          e.preventDefault();
          this.save(false);
        }
      });
    }

    const body = [
      h('div', { class: 'field' }, h('span', { class: 'field-label' }, 'Format'), list),
      h('div', { class: 'field' }, h('label', { class: 'field-label', for: 'exportName' }, 'Dateiname'), nameInput),
      h('div', { class: 'field' }, h('label', { class: 'field-label', for: 'exportFolder' }, 'Ordner'), folderInput, recentRow),
      this.backendSwitch(),
    ];
    if (this.confirm) {
      body.push(
        h(
          'div',
          { class: 'confirm-box', role: 'alert' },
          h('span', {}, `„${this.fileName}“ gibt es in diesem Ordner schon.`),
          h('div', { class: 'row' }, h('button', { type: 'button', class: 'btn btn-small btn-primary', onclick: () => this.save(true) }, 'Ersetzen'), h('button', { type: 'button', class: 'btn btn-small', onclick: () => ((this.confirm = false), this.render(), nameInput.focus()) }, 'Anderen Namen wählen')),
        ),
      );
    }
    if (this.error) body.push(h('ul', { class: 'notes is-outcome' }, h('li', { class: 'note is-error', role: 'alert' }, icon('warn'), h('span', {}, this.error))));
    if (this.result) body.push(this.resultView());

    const planState = A.exportHint();
    if (planState) body.push(h('p', { class: 'help' }, planState));

    const busy = this.busy;
    this.dlg.replaceChildren(
      h(
        'div',
        { class: 'dlg' },
        h('div', { class: 'dlg-head' }, h('h2', { class: 'dlg-title', id: 'exportTitle' }, 'Exportieren'), h('button', { type: 'button', class: 'btn btn-ghost btn-icon', 'aria-label': 'Schließen', disabled: !!busy || null, onclick: () => this.dlg.close() }, icon('x'))),
        h('div', { class: 'dlg-body' }, body),
        h(
          'div',
          { class: 'dlg-foot' },
          h('button', { type: 'button', class: 'btn', disabled: !!busy || null, onclick: () => this.download() }, icon('download'), busy === 'download' ? 'Wird vorbereitet …' : 'Herunterladen'),
          h('span', { class: 'spacer' }),
          h('button', { type: 'button', class: 'btn', disabled: !!busy || null, onclick: () => this.dlg.close() }, this.result ? 'Fertig' : 'Abbrechen'),
          h('button', { type: 'button', class: 'btn btn-primary', disabled: !!busy || null, onclick: () => this.save(false) }, icon('save'), busy === 'save' ? 'Wird gespeichert …' : 'Speichern'),
        ),
      ),
    );
    // Ergebnis, Fehler oder Rückfrage stehen unter dem Formular: ins Bild holen, sonst bleiben
    // die Prüfprobleme bei kleinem Fenster unter dem Rand.
    this.dlg.querySelector('.dlg-body > .confirm-box, .dlg-body > .is-outcome, .dlg-body > .result')?.scrollIntoView({ block: 'nearest' });
  }

  resultView() {
    const r = this.result;
    const isDst = /\.dst$/i.test(r.path);
    const probs = r.problems || [];
    const checks = isDst
      ? probs.length
        ? probs.map((p) => h('li', { class: 'note is-error' }, icon('warn'), h('span', {}, p)))
        : [h('li', { class: 'note is-ok' }, icon('check'), h('span', {}, 'Datei geprüft: keine Probleme — so kann die Maschine sie sticken.'))]
      : [];
    const bad = isDst && probs.length > 0;
    return h(
      'div',
      { class: `result ${bad ? 'is-bad' : ''}`, role: 'status' },
      h('div', { class: 'jump-title' }, icon(bad ? 'warn' : 'check'), `Gespeichert (${fmt.bytes(r.bytes)})${bad ? ` — die Prüfung meldet ${probs.length === 1 ? 'ein Problem' : `${probs.length} Probleme`}` : ''}`),
      h('div', { class: 'result-path' }, r.path),
      checks.length ? h('ul', { class: 'notes' }, checks) : null,
      r.backend
        ? h('ul', { class: 'notes' }, r.backend.ok
            ? h('li', { class: 'note is-ok' }, icon('check'), h('span', {}, `Im Stickbackend als Muster „${r.backend.name}“ gespeichert.`))
            : h('li', { class: 'note is-error' }, icon('warn'), h('span', {}, r.backend.message)))
        : null,
      h('div', { class: 'result-actions' }, h('button', { type: 'button', class: 'btn btn-small', onclick: () => this.reveal(r.path) }, icon('reveal'), REVEAL)),
    );
  }

  /** Haken „im Stickbackend als Muster speichern“ (gleiche Gestaltung wie die Schalter der Seitenleiste). */
  backendSwitch() {
    const input = h('input', { id: 'exportToBackend', type: 'checkbox', role: 'switch', checked: this.toBackend || null, disabled: !!this.busy || null });
    input.addEventListener('change', () => {
      this.toBackend = input.checked;
    });
    const sw = h('span', { class: 'switch' }, input, h('span', { class: 'knob', 'aria-hidden': 'true' }));
    return h(
      'div',
      { class: 'field' },
      h('label', { class: 'switch-row', for: 'exportToBackend', title: 'Legt den Entwurf beim Speichern zusätzlich in der Liste der gespeicherten Muster des Stick-Backends ab — kein manuelles Laden der Datei mehr nötig.' },
        sw, h('span', { class: 'switch-label' }, 'im Stickbackend als Muster speichern')),
    );
  }

  request(mode, overwrite, imageId) {
    return {
      imageId,
      settings: this.A.settings,
      format: this.format,
      fileName: this.fileName.trim(),
      folder: this.folder.trim(),
      mode,
      overwrite: !!overwrite,
      // Nur beim Speichern in den Ordner, nicht beim Herunterladen.
      toBackend: mode === 'save' && !!this.toBackend,
    };
  }

  /** Name mit der Endung des Formats, wie ihn der Server schreibt. */
  finalName(n = this.fileName) {
    return exportFileName(n, this.A.image ? this.A.image.name : '', this.format, this.A.info.formats.map((f) => f.ext));
  }

  /**
   * Gehört der Dialog noch zum Bild des Fensters? Nach einem Bildwechsel (der Dialog wird dabei
   * geschlossen; das hier fängt den Rest ab) speicherte er sonst das neue Muster unter dem alten Namen.
   */
  sameImage() {
    const now = this.A.image ? this.A.image.imageId : null;
    if (now === this.imageId) return true;
    this.error = 'Inzwischen ist ein anderes Bild geöffnet. Bitte den Dialog schließen und neu öffnen.';
    this.render();
    return false;
  }

  /** Prüft den Namen und setzt die Endung des Formats — das Feld zeigt danach, was gespeichert wird. */
  validName() {
    const n = this.fileName.trim();
    if (!n || /[\\/:*?"<>|]/.test(n)) {
      this.error = 'Bitte einen Dateinamen ohne / \\ : * ? " < > | eingeben.';
      this.render();
      return false;
    }
    this.fileName = this.finalName(n);
    return true;
  }

  /** Export für das Bild dieses Fensters; ein Abbruch durch eine andere Berechnung wird einmal wiederholt. */
  run(mode, overwrite, send) {
    const A = this.A;
    return A.exportRun(() => retryCancelled(() => A.forImage((imageId) => send(this.request(mode, overwrite, imageId)))));
  }

  /** Meldung zu einem fehlgeschlagenen Export. */
  failure(e) {
    if (e.noImage || e.imageGone) return 'Das Bild ist im Programm nicht mehr geladen (wurde es neu gestartet?). Bitte das Bild noch einmal öffnen.';
    if (e.cancelled) return 'Der Export wurde von einer anderen Berechnung unterbrochen (etwa aus einem zweiten Fenster). Bitte noch einmal versuchen.';
    return e.message;
  }

  async save(overwrite) {
    if (this.busy || !this.sameImage() || !this.validName()) return;
    if (!this.folder.trim()) {
      this.error = 'Bitte einen Ordner angeben.';
      this.render();
      return;
    }
    const session = this.session;
    this.busy = 'save';
    this.error = null;
    this.result = null;
    this.confirm = false;
    this.render();
    try {
      const result = await this.run('save', overwrite, (body) => api.post('/api/export', body));
      if (session !== this.session) return;
      this.result = result;
      const recent = [this.folder.trim(), ...load(RECENT_KEY, []).filter((f) => f !== this.folder.trim())].slice(0, 5);
      store(RECENT_KEY, recent);
      store(LAST_KEY, { format: this.format, folder: this.folder.trim() });
    } catch (e) {
      if (session !== this.session) return;
      if (e.code === 'fileExists' || (e.status === 409 && e.body && e.body.exists)) this.confirm = true;
      else this.error = this.failure(e);
    }
    this.busy = null;
    this.render();
  }

  async download() {
    if (this.busy || !this.sameImage() || !this.validName()) return;
    const session = this.session;
    this.busy = 'download';
    this.error = null;
    this.render();
    try {
      const res = await this.run('download', false, (body) => api.postRaw('/api/export', body));
      const blob = await res.blob();
      if (session !== this.session) return;
      const url = URL.createObjectURL(blob);
      // Das Attribut „download“ bestimmt den gespeicherten Namen (eine blob:-Adresse trägt keinen):
      // der vom Server berichtigte, sonst der eigene — beide mit der Endung des Formats.
      const name = this.finalName(dispositionName(res.headers.get('Content-Disposition')) || this.fileName);
      const a = h('a', { href: url, download: name });
      document.body.append(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 5000);
      store(LAST_KEY, { format: this.format, folder: this.folder.trim() });
    } catch (e) {
      if (session !== this.session) return;
      this.error = this.failure(e);
    }
    this.busy = null;
    this.render();
  }

  async reveal(path) {
    try {
      await api.post('/api/reveal', { path });
    } catch (e) {
      this.error = e.message;
      this.render();
    }
  }
}
