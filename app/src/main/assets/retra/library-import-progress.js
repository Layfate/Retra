// Library cards for ROMs that are still being imported. Android calls
// retraNativeImportStarted when it starts copying and checking a picked file
// and retraNativeImportFinished when it is done (ImportProgress.kt); the real
// game card arrives through retraNativeFileImported. Large DS ROMs take a few
// seconds, so the Library shows them loading instead of nothing.
(function () {
  const SHOW_AFTER_MS = 250;   // small GBA files finish before the card would flash
  const LINGER_MS = 600;       // overlap the real card arriving, so nothing blinks
  const pending = new Map();   // token -> { card, timer }

  function makeCard(fileName, system) {
    const card = document.createElement('article');
    card.className = 'cover-card no-cover import-pending-card';
    card.setAttribute('role', 'status');
    card.setAttribute('aria-label', `Importing ${fileName}`);
    const placeholder = document.createElement('div');
    placeholder.className = 'cover-art-placeholder';
    placeholder.setAttribute('aria-hidden', 'true');
    const spinner = document.createElement('span');
    spinner.className = 'import-pending-spinner';
    spinner.setAttribute('aria-hidden', 'true');
    const info = document.createElement('div');
    info.className = 'cover-info';
    const title = document.createElement('strong');
    title.textContent = String(fileName).replace(/\.[^.]+$/, '') || 'ROM';
    const status = document.createElement('span');
    status.textContent = 'Importing…';
    info.append(title, status);
    card.append(placeholder, spinner);
    if (system) {
      const badge = document.createElement('span');
      badge.className = 'top-badge';
      badge.textContent = system;
      card.appendChild(badge);
    }
    card.appendChild(info);
    return card;
  }

  function show(entry) {
    const grid = document.getElementById('libraryGrid');
    if (!grid || !entry.card || entry.card.isConnected) return;
    grid.prepend(entry.card);
    document.getElementById('emptyState')?.classList.remove('show');
  }

  // A Library re-render replaces the grid's children; put pending cards back.
  window.retraRestoreImportCards = function () {
    [...pending.values()].reverse().forEach(entry => { if (entry.visible) show(entry); });
  };

  window.retraNativeImportStarted = function (metaJson) {
    try {
      const meta = JSON.parse(metaJson);
      if (!meta || !meta.token) return;
      const entry = { card: makeCard(meta.fileName || 'ROM', meta.system || ''), visible: false, timer: 0 };
      entry.timer = window.setTimeout(() => {
        entry.visible = true;
        show(entry);
      }, SHOW_AFTER_MS);
      pending.set(String(meta.token), entry);
    } catch (_) {}
  };

  window.retraNativeImportFinished = function (token) {
    const entry = pending.get(String(token));
    if (!entry) return;
    window.clearTimeout(entry.timer);
    const remove = () => {
      pending.delete(String(token));
      entry.card.remove();
      if (typeof filterCards === 'function') filterCards();
    };
    if (entry.visible) window.setTimeout(remove, LINGER_MS);
    else remove();
  };
})();
