// Nintendo DS settings (Settings > Advanced > Nintendo DS). Values live in
// Android preferences; this page reads them from getSettingsState() and writes
// them back with AndroidBridge.setSetting, like the rest of Settings.
// DS games always render in 2x HD (DsPrefs.HD_SCALE), so there is no
// resolution choice here.
(function () {
  const choices = {
    dsCore: {
      title: 'DS core',
      options: [
        ['auto', 'Automatic', 'melonDS, or DSperate on phones melonDS cannot run on'],
        ['melonds', 'melonDS', 'Main core: full features and accurate emulation'],
        ['dsperate', 'DSperate', 'Lightweight core for weaker devices. Applies on next game start']
      ],
      fallback: 'auto'
    },
    dsLayoutPortrait: {
      title: 'Portrait screens',
      options: [['0', 'Stacked'], ['1', 'Side by side'], ['2', 'One screen'], ['3', 'Large + small']],
      fallback: '0'
    },
    dsLayoutLandscape: {
      title: 'Landscape screens',
      options: [['0', 'Stacked'], ['1', 'Side by side'], ['2', 'One screen'], ['3', 'Large + small']],
      fallback: '3'
    },
    dsScreenGap: {
      title: 'Gap between screens',
      options: [['0', 'None'], ['16', 'Small'], ['48', 'Large']],
      fallback: '0'
    },
    dsAudioInterpolation: {
      title: 'Audio interpolation',
      options: [['0', 'None'], ['1', 'Linear'], ['2', 'Cosine'], ['3', 'Cubic'], ['4', 'Gaussian']],
      fallback: '0'
    },
    dsSpeedSound: {
      title: 'Speed Mode sound',
      options: [
        ['0', 'Faster & higher', 'Sound plays faster and higher, like a fast-forwarded tape'],
        ['1', 'Keep pitch', 'Music and voices keep their pitch in Speed Mode and slow motion']
      ],
      fallback: '0'
    }
  };
  const toggles = {
    dsSwapScreens: ['dsSwapToggle', false],
    dsThreaded3d: ['dsThreaded3dToggle', true],
    dsJit: ['dsJitToggle', true],
    dsFastMemory: ['dsFastMemToggle', true],
    dsPerfOverlay: ['dsPerfOverlayToggle', false]
  };
  const values = {};
  const modal = document.getElementById('dsChoiceModal');
  const modalTitle = document.getElementById('dsChoiceTitle');
  const modalOptions = document.getElementById('dsChoiceOptions');

  function hintFor(key, value, hint) {
    return hint || '';
  }

  function labelFor(key) {
    const choice = choices[key];
    const value = values[key] ?? choice.fallback;
    const match = choice.options.find(([v]) => v === String(value));
    return match ? match[1] : choice.options[0][1];
  }

  function render() {
    Object.keys(choices).forEach(key => {
      document.querySelectorAll(`[data-ds-label="${key}"]`).forEach(el => { el.textContent = labelFor(key); });
    });
    Object.entries(toggles).forEach(([key, [id, fallback]]) => {
      const el = document.getElementById(id);
      if (el) el.checked = key in values ? !!values[key] : fallback;
    });
  }

  function save(key, value) {
    values[key] = value;
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.setSetting === 'function') {
        window.AndroidBridge.setSetting(key, String(value));
        return;
      }
    } catch (_) {}
    localStorage.setItem(`retraSetting.${key}`, String(value));
  }

  function openChoice(key) {
    const choice = choices[key];
    if (!choice || !modal || !modalOptions) return;
    modalTitle.textContent = choice.title;
    modalOptions.textContent = '';
    const current = String(values[key] ?? choice.fallback);
    choice.options.forEach(([value, label, hint]) => {
      const button = document.createElement('button');
      button.type = 'button';
      button.className = 'selection-option' + (value === current ? ' active' : '');
      const radio = document.createElement('span');
      radio.className = 'selection-radio';
      const text = document.createElement('span');
      text.className = 'selection-option-copy';
      const title = document.createElement('span');
      title.textContent = label;
      text.appendChild(title);
      const detail = hintFor(key, value, hint);
      if (detail) {
        const small = document.createElement('small');
        small.className = 'selection-option-hint';
        small.textContent = detail;
        text.appendChild(small);
      }
      button.append(radio, text);
      button.addEventListener('click', () => {
        save(key, value);
        render();
        modal.classList.remove('open');
        if (typeof showToast === 'function') showToast(`${choice.title}: ${label}`);
      });
      modalOptions.appendChild(button);
    });
    modal.classList.add('open');
  }

  function apply(state) {
    if (!state || typeof state !== 'object') return;
    [...Object.keys(choices), ...Object.keys(toggles), 'dsAvailable'].forEach(key => {
      if (key in state) values[key] = state[key];
    });
    render();
  }

  document.querySelectorAll('[data-ds-choice]').forEach(button => {
    button.addEventListener('click', () => openChoice(button.dataset.dsChoice));
  });
  document.getElementById('closeDsChoiceModal')?.addEventListener('click', () => modal?.classList.remove('open'));
  modal?.addEventListener('click', event => { if (event.target === modal) modal.classList.remove('open'); });
  Object.entries(toggles).forEach(([key, [id]]) => {
    document.getElementById(id)?.addEventListener('change', event => save(key, event.target.checked));
  });

  // DS frame geometry for the Screen Editor preview. Mirrors composeFor() in
  // cpp/nds/retra_nds.cpp: sizes are DS pixels, `touch` marks the touch screen.
  window.retraDsComposition = function (orientation) {
    const key = orientation === 'portrait' ? 'dsLayoutPortrait' : 'dsLayoutLandscape';
    const layout = Number(values[key] ?? choices[key].fallback);
    const swap = !!(values.dsSwapScreens ?? false);
    const gap = Math.max(0, Math.min(96, Number(values.dsScreenGap ?? 0) || 0));
    const W = 256, H = 192;
    let width, height, first, second;
    if (layout === 1) {
      width = W * 2 + gap; height = H;
      first = { x: 0, y: 0, w: W, h: H }; second = { x: W + gap, y: 0, w: W, h: H };
    } else if (layout === 2) {
      return { width: W, height: H, screens: [{ x: 0, y: 0, w: W, h: H, touch: swap }] };
    } else if (layout === 3) {
      width = W * 3; height = H * 2;
      first = { x: 0, y: 0, w: W * 2, h: H * 2 }; second = { x: W * 2, y: H / 2, w: W, h: H };
    } else {
      width = W; height = H * 2 + gap;
      first = { x: 0, y: 0, w: W, h: H }; second = { x: 0, y: H + gap, w: W, h: H };
    }
    const top = swap ? second : first;
    const bottom = swap ? first : second;
    return { width, height, screens: [{ ...top, touch: false }, { ...bottom, touch: true }] };
  };
  window.retraDsCoreAvailable = () => values.dsAvailable === true;

  const previous = window.retraNativeSettingsChanged;
  window.retraNativeSettingsChanged = function (payload) {
    if (typeof previous === 'function') previous(payload);
    try { apply(typeof payload === 'string' ? JSON.parse(payload) : payload); } catch (_) {}
  };
  try {
    if (window.AndroidBridge && typeof window.AndroidBridge.getSettingsState === 'function') {
      apply(JSON.parse(window.AndroidBridge.getSettingsState() || '{}'));
    }
  } catch (_) {}
  render();
})();
