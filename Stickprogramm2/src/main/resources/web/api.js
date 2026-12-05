// Verbindung zum lokalen Server.
// Jede schreibende Anfrage trägt „X-Stick: 1“ — der Server weist sonst ab (Schutz gegen fremde Webseiten).

export class ApiError extends Error {
  constructor(message, status, body) {
    super(message);
    this.status = status;
    this.body = body || {};
  }
  /** Maschinenlesbare Kennung des Servers („noImage“, „fileExists“ …) oder ''. */
  get code() {
    return typeof this.body.code === 'string' ? this.body.code : '';
  }
  /** Der Server hat die Anfrage zugunsten einer neueren abgebrochen. */
  get cancelled() {
    return this.code === 'cancelled' || (this.status === 409 && this.body.cancelled === true);
  }
  /** Der Server hält das angefragte Bild nicht mehr (nur die zuletzt geöffneten aller Fenster). */
  get imageGone() {
    return this.code === 'imageGone';
  }
  /** Der Server kennt das Bild nicht (mehr) — etwa nach einem Neustart. */
  get noImage() {
    return this.code === 'noImage' || (!this.code && this.status === 400 && /kein Bild/i.test(this.message));
  }
  /** Endpunkt unbekannt (ältere Serverversion). */
  get notFound() {
    return this.code === 'notFound' || this.code === 'methodNotAllowed' || this.status === 404 || this.status === 405;
  }
  /** Keine Verbindung zum Server (Programm beendet oder abgestürzt). */
  get offline() {
    return this.status === 0;
  }
}

const listeners = new Set();
/** Meldet Wechsel zwischen erreichbar/unerreichbar (für das Banner). */
export function onConnection(fn) {
  listeners.add(fn);
}
let online = true;
function setOnline(v) {
  if (v === online) return;
  online = v;
  for (const fn of listeners) fn(v);
}

async function request(method, path, { json, body, headers = {}, signal, raw = false } = {}) {
  const h = { ...headers };
  if (method !== 'GET') h['X-Stick'] = '1';
  let payload = body;
  if (json !== undefined) {
    h['Content-Type'] = 'application/json';
    payload = JSON.stringify(json);
  }
  let res;
  try {
    res = await fetch(path, { method, headers: h, body: payload, signal, cache: 'no-store' });
  } catch (e) {
    if (e.name === 'AbortError') throw e;
    setOnline(false);
    throw new ApiError('Keine Verbindung zum Stickprogramm. Läuft es noch?', 0);
  }
  setOnline(true);
  if (raw && res.ok) return res;
  const type = res.headers.get('Content-Type') || '';
  let data = null;
  if (type.includes('json')) {
    try {
      data = await res.json();
    } catch {
      data = null;
    }
  }
  if (!res.ok) {
    const msg = (data && data.error) || httpText(res.status);
    throw new ApiError(msg, res.status, data);
  }
  return data;
}

function httpText(status) {
  if (status === 403) return 'Das Programm hat die Anfrage abgewiesen.';
  if (status === 404) return 'Nicht gefunden.';
  if (status === 413) return 'Die Datei ist zu groß.';
  if (status === 503) return 'Diese Funktion ist noch nicht verfügbar.';
  return `Unerwartete Antwort des Programms (${status}).`;
}

export const api = {
  get: (path, opts) => request('GET', path, opts),
  post: (path, json, opts = {}) => request('POST', path, { ...opts, json }),
  del: (path, opts) => request('DELETE', path, opts),
  /** Rohdaten hochladen (Bild, Stickdatei, altes Profil). */
  upload: (path, blob, name, opts = {}) =>
    request('POST', path, {
      ...opts,
      body: blob,
      headers: { 'X-Filename': encodeURIComponent(name), 'Content-Type': blob.type || 'application/octet-stream' },
    }),
  /** POST mit JSON, Antwort als Response (für Downloads). */
  postRaw: (path, json, opts = {}) => request('POST', path, { ...opts, json, raw: true }),
};

/**
 * Lebenszeichen, damit der Server weiß, dass das Fenster offen ist: alle 30 s. Verdeckte Fenster
 * drosselt der Browser auf etwa einmal je Minute (der Server wartet 90 s); beim Zurückkommen
 * sofort eines, auch nach dem Wiederherstellen aus dem Verlauf (dort ging vorher „bye“ hinaus).
 */
export function startHeartbeat() {
  const beat = () => request('POST', '/api/heartbeat').catch(() => {});
  beat();
  setInterval(beat, 30000);
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible') beat();
  });
  addEventListener('pageshow', (e) => {
    if (e.persisted) beat();
  });
  addEventListener('pagehide', () => {
    // keepalive: die Anfrage überlebt das Schließen des Fensters; sendBeacon kann keine Kopfzeilen setzen.
    try {
      fetch('/api/bye', { method: 'POST', headers: { 'X-Stick': '1' }, keepalive: true });
    } catch {
      /* Fenster schließt ohnehin */
    }
  });
}
