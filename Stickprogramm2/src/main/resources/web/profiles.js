// Menü „Profile“: Vorlagen, eigene Profile, aktuelle Einstellungen speichern, altes Profil importieren.
// Ein Profil beschreibt, WIE gestickt wird (Maschine, Farbregeln, Stil) — nie Bild, Größe oder Ebenen.

import { api } from './api.js';
import { h, icon } from './controls.js';

/** Was ein Profil nicht mitbringt: alles, was zum einzelnen Bild gehört. */
export const IMAGE_KEYS = ['widthMm', 'heightMm', 'keepAspect', 'fit', 'backgroundRgb', 'layers', 'formatVersion'];

/**
 * Profilwerte in `settings` übernehmen: nur bekannte Schlüssel, nie die Ebenen, ohne `full` auch
 * nichts Bildbezogenes. Der Zugausgleich hängt am Stoff und gilt für alle Ebenen — auch für
 * die mit eigenem Stil (wie beim Schieber „Zugausgleich“).
 */
export function mergeProfile(settings, s, { full }) {
  for (const [k, v] of Object.entries(s || {})) {
    if (k === 'layers' || k === 'formatVersion') continue;
    if (!full && IMAGE_KEYS.includes(k)) continue;
    if (!(k in settings) || v === undefined) continue;
    settings[k] = JSON.parse(JSON.stringify(v));
  }
  const pull = settings.style?.pullCompMm;
  if (pull !== undefined) for (const o of settings.layers || []) if (o.style) o.style.pullCompMm = pull;
  return settings;
}

export class ProfilesMenu {
  constructor(button, menu, A) {
    this.btn = button;
    this.menu = menu;
    this.A = A;
    this.list = [];
    button.addEventListener('click', () => (menu.hidden ? this.open() : this.close()));
    document.addEventListener('pointerdown', (e) => {
      if (!menu.hidden && !menu.contains(e.target) && !button.contains(e.target)) this.close();
    });
    menu.addEventListener('keydown', (e) => {
      if (e.key === 'Escape') {
        this.close();
        button.focus();
      } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        const items = [...menu.querySelectorAll('.menu-item, .menu-del, input, .btn')];
        const i = items.indexOf(document.activeElement);
        const j = (i + (e.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length;
        items[j]?.focus();
        e.preventDefault();
      }
    });
    const input = document.getElementById('profileInput');
    input.addEventListener('change', async () => {
      const file = input.files[0];
      input.value = '';
      if (file) await this.importFile(file);
    });
  }

  async open() {
    this.menu.hidden = false;
    this.btn.setAttribute('aria-expanded', 'true');
    this.menu.replaceChildren();
    this.error = null;
    this.render(true);
    try {
      this.list = await api.get('/api/profiles');
    } catch (e) {
      this.list = [];
      this.error = e.message;
    }
    this.render(false);
    this.menu.querySelector('.menu-item')?.focus();
  }

  close() {
    this.menu.hidden = true;
    this.btn.setAttribute('aria-expanded', 'false');
  }

  render(loading) {
    const builtins = this.list.filter((p) => p.builtin);
    const own = this.list.filter((p) => !p.builtin);
    const item = (p) => {
      const b = h('button', { type: 'button', class: 'menu-item', role: 'menuitem' }, icon(p.builtin ? 'profiles' : 'save'), h('span', { class: 'menu-text' }, p.name));
      b.addEventListener('click', () => this.load(p.name));
      if (p.builtin) return b;
      const del = h('button', { type: 'button', class: 'menu-del', 'aria-label': `Profil „${p.name}“ löschen`, title: 'Löschen' }, icon('trash'));
      del.addEventListener('click', () => this.remove(p.name));
      return h('div', { class: 'menu-row' }, b, del);
    };
    const nameInput = h('input', { type: 'text', class: 'num-input', placeholder: 'Name des Profils', 'aria-label': 'Profilname', maxlength: '80' });
    // Was schon getippt wurde, überlebt das Nachladen der Liste.
    nameInput.value = this.menu.querySelector('.menu-save input')?.value || '';
    const saveBtn = h('button', { type: 'button', class: 'btn btn-small btn-primary' }, 'Speichern');
    const doSave = () => this.save(nameInput.value.trim());
    saveBtn.addEventListener('click', doSave);
    nameInput.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') doSave();
    });
    const importBtn = h('button', { type: 'button', class: 'menu-item', role: 'menuitem' }, icon('import'), h('span', { class: 'menu-text' }, 'Altes Profil importieren (.stickprofil) …'));
    importBtn.addEventListener('click', () => document.getElementById('profileInput').click());

    const parts = [
      h('div', { class: 'menu-label' }, 'Vorlagen'),
      loading ? h('div', { class: 'menu-empty' }, 'Wird geladen …') : builtins.map(item),
      h('div', { class: 'menu-label' }, 'Eigene Profile'),
      loading ? null : own.length ? own.map(item) : h('div', { class: 'menu-empty' }, this.error || 'Noch keine eigenen Profile gespeichert.'),
      h('div', { class: 'menu-sep' }),
      h('div', { class: 'menu-label' }, 'Aktuelle Einstellungen speichern'),
      h('div', { class: 'menu-save' }, h('span', { class: 'num num--wide' }, nameInput), saveBtn),
      h('div', { class: 'menu-sep' }),
      importBtn,
    ];
    this.menu.replaceChildren(...parts.flat().filter(Boolean));
  }

  async load(name) {
    this.close();
    try {
      // Der Server legt das Profil über die zuletzt gesendeten Einstellungen — die müssen die aktuellen sein.
      await this.A.flushSettings();
      const s = await api.get(`/api/profiles/${encodeURIComponent(name)}`);
      this.A.applyProfile(s, { full: false });
      this.A.toast(`Profil „${name}“ geladen.`, 'check');
    } catch (e) {
      this.A.toast(`Profil „${name}“ ließ sich nicht laden: ${e.message}`, 'warn');
    }
  }

  async save(name) {
    if (!name) {
      this.menu.querySelector('.menu-save input')?.focus();
      return;
    }
    const exists = this.list.some((p) => !p.builtin && p.name.toLowerCase() === name.toLowerCase());
    if (exists && !(await this.A.confirm({ title: 'Profil ersetzen?', text: `Ein Profil „${name}“ gibt es schon. Soll es durch die aktuellen Einstellungen ersetzt werden?`, ok: 'Ersetzen' }))) return;
    try {
      await api.post(`/api/profiles/${encodeURIComponent(name)}`, { settings: this.A.settings });
      this.close();
      this.A.toast(`Profil „${name}“ gespeichert.`, 'check');
    } catch (e) {
      this.A.toast(e.message, 'warn');
    }
  }

  async remove(name) {
    this.close();
    if (!(await this.A.confirm({ title: 'Profil löschen?', text: `„${name}“ wird endgültig gelöscht.`, ok: 'Löschen', danger: true }))) return;
    try {
      await api.del(`/api/profiles/${encodeURIComponent(name)}`);
      this.A.toast(`Profil „${name}“ gelöscht.`, 'check');
    } catch (e) {
      this.A.toast(e.message, 'warn');
    }
  }

  async importFile(file) {
    try {
      await this.A.flushSettings();
      // Neuer Pfad; ältere Server kennen nur /api/profiles/import (dort bleibt er als Alias).
      let r;
      try {
        r = await api.upload('/api/profile-import', file, file.name);
      } catch (e) {
        if (!e.notFound) throw e;
        r = await api.upload('/api/profiles/import', file, file.name);
      }
      this.A.applyProfile(r.settings, { full: true });
      const w = r.warnings || [];
      this.A.toast(`„${file.name}“ importiert.`, 'check', w);
    } catch (e) {
      this.A.toast(`Import fehlgeschlagen: ${e.message}`, 'warn');
    }
  }
}
