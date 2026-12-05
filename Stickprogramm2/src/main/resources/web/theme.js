// Farbschema vor dem ersten Zeichnen setzen, damit nichts aufblitzt (bewusst kein Modul: läuft sofort).
try {
  const t = localStorage.getItem('stick.theme');
  if (t === 'light' || t === 'dark') document.documentElement.dataset.theme = t;
} catch {
  /* ohne Speicher: dem System folgen */
}
