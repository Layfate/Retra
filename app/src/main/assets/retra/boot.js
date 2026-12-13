// Runs in <head>, before the first paint: picks light or dark so the page
// never flashes the wrong colours. settings.js owns the choice afterwards.
(function () {
  let mode = 'system';
  try {
    const stored = JSON.parse(localStorage.getItem('retraAppearanceSettings') || '{}');
    if (stored && typeof stored.mode === 'string') mode = stored.mode.toLowerCase();
  } catch (_) {}
  if (mode !== 'light' && mode !== 'dark') mode = 'system';
  const dark = mode === 'dark' || (mode === 'system' && window.matchMedia('(prefers-color-scheme: dark)').matches);
  document.documentElement.dataset.theme = dark ? 'dark' : 'light';
  document.documentElement.dataset.themeMode = mode;
})();
