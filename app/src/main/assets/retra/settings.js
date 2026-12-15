// Retra Settings: one long, searchable page built from SETTINGS below.
//
// Every value lives in Android preferences. getSettingsState() reads them all,
// setSetting / setRangeSetting (and a few dedicated bridge calls) write them.
// In a desktop browser (no AndroidBridge) values fall back to localStorage so
// the page can be previewed.
(function () {
  'use strict';

  const icon = name => window.retraIcon(name);
  const toast = (message, kind) => { if (typeof showToast === 'function') showToast(message, kind); };
  const hasBridge = name => Boolean(window.AndroidBridge && typeof window.AndroidBridge[name] === 'function');
  function bridge(name, ...args) {
    if (!hasBridge(name)) return undefined;
    try { return window.AndroidBridge[name](...args); } catch (_) { return undefined; }
  }

  // ---------------------------------------------------------------- values

  const DEFAULTS = {
    enableCheats: true, romPatching: true, autoSaveLoad: true, confirmCloseReset: true,
    immersiveFullscreen: true, linearFiltering: true,
    enableSound: true, volume: 100, muteFastForward: false, cartridgeSaveType: 'Automatic', useBios: false,
    bootBios: false, fastForwardButtonMode: 'Press to toggle', fastForwardSpeed: '4x', colorStyle: 'classic',
    glslShader: 'none', screenOrientation: 'Auto rotate', buttonsOpacity: 70, automaticArtwork: true,
    artworkWifiOnly: false, cloudSync: false, cloudWifiOnly: false, biosFileLabel: 'No BIOS selected',
    screenMode: 'fit', padPreset: 'classic', padLook: 'glass', padSize: 'medium', padFadeIdle: false,
    padEightWay: true, padShowSpeed: true, padShowQuickSave: false, padShowQuickLoad: false,
    padShowScreenshot: false, dsCore: 'auto', dsLayoutPortrait: '0', dsLayoutLandscape: '3', dsSwapScreens: false,
    dsScreenGap: '0', dsJit: true, dsFastMemory: true, dsThreaded3d: true, dsAudioInterpolation: '0',
    dsSpeedSound: '0', dsPerfOverlay: false, dsRenderer: '0'
  };
  const RANGE_KEYS = new Set(['buttonsOpacity', 'volume']);
  let state = {};

  function readState() {
    const raw = bridge('getSettingsState');
    if (typeof raw === 'string' && raw) {
      try { state = JSON.parse(raw) || {}; } catch (_) { state = {}; }
    } else {
      state = {};
      Object.keys(DEFAULTS).forEach(key => {
        const stored = localStorage.getItem(`retraSetting.${key}`);
        if (stored === null) return;
        state[key] = typeof DEFAULTS[key] === 'boolean' ? stored === 'true'
          : typeof DEFAULTS[key] === 'number' ? Number(stored) : stored;
      });
    }
    if (state.emulationSpeed && !state.fastForwardSpeed) state.fastForwardSpeed = state.emulationSpeed;
  }

  const value = key => (key in state && state[key] !== null && state[key] !== undefined) ? state[key] : DEFAULTS[key];

  /** Saves one setting. Dedicated bridge calls first, then the generic one. */
  function write(key, next, { commit = true } = {}) {
    state[key] = next;
    const text = String(next);
    if (!window.AndroidBridge) { localStorage.setItem(`retraSetting.${key}`, text); return; }
    switch (key) {
      case 'fastForwardSpeed': bridge('setFastForwardSpeed', text); return;
      case 'screenOrientation': bridge('setScreenOrientation', text); return;
      case 'glslShader': bridge('setGlslShader', text); return;
      case 'cloudSync':
        if (hasBridge('setCloudSyncEnabled')) bridge('setCloudSyncEnabled', Boolean(next));
        else bridge('setSetting', key, text);
        return;
      default:
        if (RANGE_KEYS.has(key) && hasBridge('setRangeSetting')) bridge('setRangeSetting', key, Number(next), commit);
        else bridge('setSetting', key, text);
    }
  }

  // ------------------------------------------------------------- appearance

  const APPEARANCE_KEY = 'retraAppearanceSettings';
  const darkQuery = window.matchMedia('(prefers-color-scheme: dark)');
  let themeMode = document.documentElement.dataset.themeMode || 'system';

  function resolvedTheme() {
    return themeMode === 'dark' || (themeMode === 'system' && darkQuery.matches) ? 'dark' : 'light';
  }

  function applyTheme() {
    const theme = resolvedTheme();
    document.documentElement.dataset.theme = theme;
    document.documentElement.dataset.themeMode = themeMode;
    // Status/navigation bar icons and the window colour behind the WebView.
    bridge('setUiTheme', theme === 'dark');
    document.querySelectorAll('[data-theme-choice]').forEach(card => {
      const active = card.dataset.themeChoice === themeMode;
      card.classList.toggle('active', active);
      card.setAttribute('aria-pressed', active ? 'true' : 'false');
    });
  }

  function setThemeMode(mode) {
    themeMode = mode;
    const json = JSON.stringify({ mode: mode[0].toUpperCase() + mode.slice(1) });
    localStorage.setItem(APPEARANCE_KEY, json);
    bridge('setUiPreference', 'appearance', json);
    applyTheme();
  }

  function restoreThemeFromNative() {
    try {
      const stored = JSON.parse(bridge('getUiPreference', 'appearance') || '{}');
      const mode = String(stored.mode || '').toLowerCase();
      if (mode === 'light' || mode === 'dark' || mode === 'system') {
        themeMode = mode;
        localStorage.setItem(APPEARANCE_KEY, JSON.stringify(stored));
      }
    } catch (_) {}
    applyTheme();
  }

  darkQuery.addEventListener?.('change', () => { if (themeMode === 'system') applyTheme(); });

  // ------------------------------------------------------------ the settings

  const opt = (v, label, hint) => ({ value: v, label, hint });
  const onOff = (key, label, iconName, desc, extra = {}) => ({ type: 'toggle', key, label, icon: iconName, desc, ...extra });
  const SPEEDS = ['0.25x', '0.5x', '1x', '1.5x', '2x', '3x', '4x', '8x', '16x'];
  const speedLabel = v => String(v).replace('x', '×');
  const DS_SCREENS = [opt('0', 'Stacked'), opt('1', 'Side by side'), opt('2', 'One screen'), opt('3', 'Large + small')];
  const inGame = () => document.body.classList.contains('in-game-settings');
  const dsReady = () => state.dsAvailable !== false;

  const SETTINGS = [
    {
      id: 'appearance', title: 'Appearance', rows: [
        { type: 'theme', label: 'Theme', keywords: 'light dark system mode colour color' },
        {
          type: 'choice', key: '__language', label: 'Language', icon: 'languages',
          options: [opt('en', 'English'), opt('vi', 'Tiếng Việt'), opt('id', 'Bahasa Indonesia')],
          get: () => window.retraI18n?.getLanguage?.() || 'en',
          set: v => window.retraI18n?.applyLanguage?.(v, { persist: true, notify: true })
        }
      ]
    },
    {
      id: 'controls', title: 'On-screen controls', rows: [
        {
          type: 'action', label: 'Edit layout', icon: 'move', chevron: true,
          desc: 'Drag and resize the buttons right on the game screen',
          run: () => {
            if (inGame() && hasBridge('openLayoutEditor')) bridge('openLayoutEditor');
            else toast('Start a game, open the menu and choose Edit layout');
          }
        },
        {
          type: 'choice', key: 'padPreset', label: 'Layout', icon: 'layout-grid',
          options: [
            opt('classic', 'Classic', 'D-pad and buttons in the lower corners'),
            opt('sides', 'Beside the game', 'In the margins beside the picture when there is room'),
            opt('compact', 'Compact', 'Smaller and pulled into the corners'),
            opt('thumbs', 'Thumb rest', 'Raised to where your thumbs rest'),
            opt('mirrored', 'Left-handed', 'A and B on the left, the D-pad on the right')
          ]
        },
        {
          type: 'choice', key: 'padLook', label: 'Button style', icon: 'circle-dot',
          options: [
            opt('glass', 'Glass', 'See-through with a light edge'),
            opt('solid', 'Solid', 'Filled buttons, nothing of the game behind them'),
            opt('outline', 'Outline', 'Just the outlines; a press fills them')
          ]
        },
        {
          type: 'choice', key: 'padSize', label: 'Button size', icon: 'scaling',
          options: [opt('small', 'Small'), opt('medium', 'Medium'), opt('large', 'Large')]
        },
        { type: 'range', key: 'buttonsOpacity', label: 'Opacity', icon: 'blend', min: 25, max: 100, step: 5, unit: '%' },
        onOff('padFadeIdle', 'Fade when idle', 'eye-off', 'Buttons fade after a few seconds without a touch'),
        onOff('padEightWay', 'Diagonals on the D-pad', 'gamepad-2', 'Press two directions at once'),
        { type: 'heading', label: 'Extra buttons' },
        onOff('padShowSpeed', 'Speed Mode button', 'fast-forward'),
        {
          type: 'choice', key: 'fastForwardButtonMode', label: 'Speed button', icon: 'hand',
          visible: () => value('padShowSpeed'),
          options: [opt('Press to toggle', 'Tap on, tap off'), opt('Hold down to activate', 'Hold to speed up')]
        },
        onOff('padShowQuickSave', 'Quick save button', 'save'),
        onOff('padShowQuickLoad', 'Quick load button', 'folder-input'),
        onOff('padShowScreenshot', 'Screenshot button', 'camera'),
        {
          type: 'action', label: 'Reset layout', icon: 'rotate-ccw', danger: true,
          desc: 'Put every button back where the layout puts it',
          run: () => confirmThen('Reset the layout?', 'Buttons you moved or resized go back to their places.', () => {
            write('padResetLayout', 'all');
            toast('Layout reset');
          })
        }
      ]
    },
    {
      id: 'gameplay', title: 'Gameplay', rows: [
        {
          type: 'choice', key: 'fastForwardSpeed', label: 'Speed Mode', icon: 'gauge',
          options: SPEEDS.map(v => opt(v, speedLabel(v), parseFloat(v) < 1 ? 'Slow motion' : v === '1x' ? 'Normal speed' : '')),
          format: speedLabel
        },
        onOff('autoSaveLoad', 'Auto save and resume', 'save-all', 'Pick up where you left off when you open a game'),
        onOff('confirmCloseReset', 'Ask before closing or resetting', 'shield-check'),
        onOff('enableCheats', 'Cheats', 'wand-sparkles', 'Use the cheat codes you add to a game'),
        {
          type: 'choice', key: 'screenOrientation', label: 'Rotation', icon: 'rotate-cw',
          options: ['Auto rotate', 'Landscape', 'Reverse landscape', 'Portrait', 'System default'].map(v => opt(v, v))
        }
      ]
    },
    {
      id: 'display', title: 'Display', rows: [
        {
          type: 'choice', key: 'screenMode', label: 'Screen size', icon: 'proportions',
          options: [
            opt('fit', 'Fit', 'As large as it goes, in its own shape'),
            opt('compact', 'Compact', 'Smaller, more room for the buttons'),
            opt('stretch', 'Fill the screen', 'Stretched to every edge')
          ]
        },
        onOff('immersiveFullscreen', 'Full screen', 'maximize', 'Hide the status and navigation bars while playing'),
        onOff('linearFiltering', 'Smooth pixels', 'sparkle', 'Soften the picture instead of sharp pixels'),
        { type: 'shader', key: 'glslShader', label: 'Shader', icon: 'monitor' },
        {
          type: 'choice', key: 'colorStyle', label: 'Game Boy Color colours', icon: 'palette',
          options: [
            opt('classic', 'Classic', 'Colour-corrected like the handheld'),
            opt('vivid', 'Vivid', 'Brighter, punchier colours'),
            opt('warm', 'Warm', 'A soft, warm tint'),
            opt('muted', 'Muted', 'Gentle, low-saturation colours')
          ]
        }
      ]
    },
    {
      id: 'sound', title: 'Sound', rows: [
        onOff('enableSound', 'Game sound', 'volume-2'),
        { type: 'range', key: 'volume', label: 'Volume', icon: 'audio-lines', min: 0, max: 100, step: 5, unit: '%', visible: () => value('enableSound') },
        onOff('muteFastForward', 'Mute in Speed Mode', 'volume-x')
      ]
    },
    {
      id: 'ds', title: 'Nintendo DS', badge: 'DSperate', rows: [
        {
          type: 'choice', key: 'dsCore', label: 'Emulator', icon: 'microchip', visible: dsReady,
          options: [
            opt('auto', 'Automatic', 'DSperate, or melonDS on phones DSperate cannot run on'),
            opt('dsperate', 'DSperate', 'The most accurate game speed. Applies on the next game start'),
            opt('melonds', 'melonDS', 'HD 3D graphics with OpenGL. Applies on the next game start')
          ]
        },
        {
          type: 'choice', key: 'dsRenderer', label: 'Renderer for this game', icon: 'layers',
          visible: () => inGame() && state.dsRunningCore === 0,
          desc: () => state.dsRenderScale >= 2 ? `Running in HD ${state.dsRenderScale}× with OpenGL` : 'Running at native resolution with software rendering',
          options: [
            opt('0', 'Automatic HD', 'Matches this phone\'s screen and memory (2× to 4×)'),
            opt('4', 'HD 4× OpenGL', 'Sharpest; for fast phones'),
            opt('3', 'HD 3× OpenGL', 'Sharper 3D graphics'),
            opt('2', 'HD 2× OpenGL', 'Sharp 3D graphics, lighter'),
            opt('1', 'Native 1× software', 'Original DS resolution')
          ]
        },
        { type: 'choice', key: 'dsLayoutPortrait', label: 'Screens upright', icon: 'smartphone', options: DS_SCREENS },
        { type: 'choice', key: 'dsLayoutLandscape', label: 'Screens sideways', icon: 'tablet-smartphone', options: DS_SCREENS },
        onOff('dsSwapScreens', 'Swap screens', 'arrow-up-down'),
        { type: 'choice', key: 'dsScreenGap', label: 'Gap between screens', icon: 'columns-2', options: [opt('0', 'None'), opt('16', 'Small'), opt('48', 'Large')] },
        onOff('dsJit', 'JIT recompiler', 'zap', 'Much faster. Turn off only if a game misbehaves', { visible: dsReady }),
        onOff('dsFastMemory', 'Fast memory', 'activity', 'Faster on most phones; turns itself off where it cannot work', { visible: dsReady }),
        onOff('dsThreaded3d', 'Threaded 3D', 'layers', 'Draw 3D on a second core', { visible: dsReady }),
        {
          type: 'choice', key: 'dsSpeedSound', label: 'Sound in Speed Mode', icon: 'music',
          options: [opt('0', 'Faster and higher', 'Like a fast-forwarded tape'), opt('1', 'Keep pitch', 'Music and voices keep their pitch')]
        },
        {
          type: 'choice', key: 'dsAudioInterpolation', label: 'Audio interpolation', icon: 'audio-lines',
          options: [opt('0', 'None'), opt('1', 'Linear'), opt('2', 'Cosine'), opt('3', 'Cubic'), opt('4', 'Gaussian')]
        },
        onOff('dsPerfOverlay', 'Performance overlay', 'chart-column', 'Show speed, frame times and sound buffer while playing')
      ]
    },
    {
      id: 'gba', title: 'Game Boy and GBA', badge: 'mGBA', rows: [
        {
          type: 'choice', key: 'cartridgeSaveType', label: 'Cartridge save type', icon: 'hard-drive',
          options: [
            opt('Automatic', 'Automatic', 'Recommended: mGBA detects it'),
            opt('EEPROM', 'EEPROM'), opt('SRAM', 'SRAM'), opt('Flash 64K', 'Flash 64K'), opt('Flash 128K', 'Flash 128K'),
            opt('None', 'None')
          ]
        },
        onOff('romPatching', 'Apply ROM patches', 'file-down', 'IPS, UPS and BPS files with the same name as the ROM'),
        onOff('useBios', 'Use a BIOS file', 'microchip', 'Retra runs games without one'),
        {
          type: 'action', label: 'BIOS file', icon: 'folder-open', chevron: true, visible: () => value('useBios'),
          valueText: () => value('biosFileLabel'),
          run: () => { if (hasBridge('selectBiosFile')) bridge('selectBiosFile'); else toast('BIOS files can be picked in the Android app'); }
        },
        onOff('bootBios', 'Show the BIOS intro', 'play', null, { visible: () => value('useBios') }),
        {
          type: 'action', label: 'Reset these settings', icon: 'rotate-ccw',
          run: () => confirmThen('Reset Game Boy and GBA settings?', 'Save type and BIOS go back to their defaults.', () => {
            bridge('resetAdvancedSettings');
            setTimeout(refresh, 120);
            toast('Settings reset');
          })
        }
      ]
    },
    {
      id: 'library', title: 'Library', rows: [
        { type: 'nav', label: 'Categories', icon: 'tags', page: 'categoriesPage' },
        { type: 'nav', label: 'Statistics', icon: 'chart-column', page: 'statisticsPage' },
        onOff('automaticArtwork', 'Find cover art', 'image', 'Look up covers for your games automatically'),
        onOff('artworkWifiOnly', 'Cover art on Wi-Fi only', 'wifi', null, { visible: () => value('automaticArtwork') }),
        {
          type: 'action', label: 'Look for missing covers', icon: 'image-plus',
          run: () => {
            try { automaticArtworkRequested.clear(); scheduleAutomaticCoverLookups(true); } catch (_) {}
            toast('Searching for missing artwork in the background');
          }
        },
        {
          type: 'toggle', key: '__incognito', label: 'Pause history', icon: 'incognito',
          desc: 'Games you play are not added to History',
          get: () => localStorage.getItem('retraIncognitoHistoryV1') === 'true',
          set: on => {
            localStorage.setItem('retraIncognitoHistoryV1', on ? 'true' : 'false');
            toast(on ? 'Playing history paused' : 'Playing history resumed');
          }
        }
      ]
    },
    {
      id: 'data', title: 'Backup and storage', rows: [
        { type: 'storage', label: 'Storage', keywords: 'space free phone' },
        {
          type: 'toggle', key: 'cloudSync', label: 'Google Drive sync', icon: 'cloud',
          desc: () => cloudSummary()
        },
        onOff('cloudWifiOnly', 'Sync on Wi-Fi only', 'wifi', null, { visible: () => value('cloudSync') }),
        {
          type: 'action', label: 'Sync account', icon: 'key-round', chevron: true, visible: () => value('cloudSync'),
          valueText: () => state.cloudAccount || 'Choose',
          run: () => bridge('openCloudSyncSettings')
        },
        {
          type: 'action', label: 'Back up to Google Drive now', icon: 'cloud-upload',
          run: () => { if (hasBridge('backupToGoogleDrive')) bridge('backupToGoogleDrive'); else toast('Google Drive backup is available in the Android app'); }
        },
        {
          type: 'action', label: 'Restore from Google Drive', icon: 'cloud-download',
          run: () => { if (hasBridge('restoreFromGoogleDrive')) bridge('restoreFromGoogleDrive'); else toast('Google Drive recovery is available in the Android app'); }
        },
        { type: 'nav', label: 'Create a backup file', icon: 'download', page: 'createBackupPage', desc: 'Saves, states, cheats, library and settings' },
        { type: 'action', label: 'Restore a backup file', icon: 'upload', run: () => bridge('restoreBackup') },
        {
          type: 'action', label: 'Import saves from a folder', icon: 'folder-input',
          desc: '.sav and .srm files from another emulator',
          run: () => confirmThen('Import saves?', 'Choose a folder. Saves whose names match a game in your Library are copied in; your current saves are backed up first.', () => {
            if (hasBridge('importSavesFromFolder')) bridge('importSavesFromFolder');
            else toast('Folder import is available in the Android app');
          }, 'Choose folder')
        },
        { type: 'action', label: 'Open the Retra folder', icon: 'folder-open', external: true, run: () => bridge('openAppFolder') }
      ]
    },
    {
      id: 'about', title: 'About', rows: [
        { type: 'action', label: 'Check for updates', icon: 'refresh-cw', valueText: () => updateStatus, run: () => requestUpdateCheck(true) },
        { type: 'nav', label: 'Help', icon: 'circle-help', page: 'helpPage' },
        { type: 'action', label: 'Troubleshooting guide', icon: 'arrow-up-right', external: true, run: () => openExternal(HELP_URL) },
        { type: 'nav', label: 'Support Retra', icon: 'heart', page: 'supportPage' },
        { type: 'nav', label: 'Licences and credits', icon: 'file-text', page: 'aboutPage' },
        { type: 'nav', label: 'Privacy policy', icon: 'shield', page: 'privacyPolicyPage' },
        { type: 'info', label: 'Version', icon: 'info', valueText: () => versionText() }
      ]
    }
  ];

  const HELP_URL = 'https://github.com/Layfate/Retra/blob/main/TROUBLESHOOTING.md';

  function cloudSummary() {
    if (!value('cloudSync')) return 'Keep saves and settings in your Google Drive';
    if (state.cloudTransferActive) return state.cloudTransferLabel || 'Syncing…';
    if (state.cloudLastSyncError) return String(state.cloudLastSyncError);
    const at = Number(state.cloudLastBackupAt) || 0;
    if (!at) return state.cloudAccount ? `On • ${state.cloudAccount}` : 'On';
    try {
      return `Last synced ${new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(at))}`;
    } catch (_) { return 'On'; }
  }

  // ------------------------------------------------------------- rendering

  const body = document.getElementById('settingsBody');
  const searchInput = document.getElementById('settingsSearch');
  const emptyNote = document.getElementById('settingsEmpty');
  const rowElements = [];

  function el(tag, cls, html) {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (html !== undefined) node.innerHTML = html;
    return node;
  }

  function textOf(v) { return typeof v === 'function' ? v() : v; }

  function rowShell(row, tag = 'div') {
    const node = el(tag, 'set-row');
    if (tag === 'button') node.type = 'button';
    if (row.icon) node.appendChild(el('span', 'set-icon', icon(row.icon)));
    const copy = el('span', 'set-copy');
    const label = el('span', 'set-label'); label.textContent = row.label;
    copy.appendChild(label);
    const desc = el('span', 'set-desc');
    copy.appendChild(desc);
    node.appendChild(copy);
    node._desc = desc;
    return node;
  }

  function choiceLabel(row, current) {
    const match = row.options.find(o => String(o.value) === String(current));
    return match ? match.label : (row.format ? row.format(current) : String(current ?? ''));
  }

  function renderRow(row) {
    let node;
    switch (row.type) {
      case 'heading':
        node = el('div', 'set-subheading'); node.textContent = row.label;
        break;
      case 'theme': {
        node = el('div', 'set-row set-theme');
        const cards = el('div', 'theme-cards');
        [['light', 'Light'], ['dark', 'Dark'], ['system', 'System']].forEach(([mode, name]) => {
          const card = el('button', `theme-card theme-card-${mode}`);
          card.type = 'button';
          card.dataset.themeChoice = mode;
          card.innerHTML = `<span class="theme-art" aria-hidden="true"><span class="theme-art-side"></span><span class="theme-art-line"></span><span class="theme-art-line short"></span><span class="theme-art-pill"></span></span><span class="theme-name">${name}</span>`;
          card.addEventListener('click', () => setThemeMode(mode));
          cards.appendChild(card);
        });
        node.appendChild(cards);
        break;
      }
      case 'toggle': {
        node = rowShell(row, 'label');
        node.classList.add('set-toggle');
        const sw = el('span', 'switch');
        const input = el('input'); input.type = 'checkbox';
        if (row.key && !row.key.startsWith('__')) input.id = `setting-${row.key}`;
        sw.append(input, el('span', 'slider'));
        node.appendChild(sw);
        input.addEventListener('change', () => {
          if (row.set) row.set(input.checked); else write(row.key, input.checked);
          if (row.key === 'automaticArtwork' || row.key === 'artworkWifiOnly') {
            try { automaticArtworkRequested.clear(); if (value('automaticArtwork')) scheduleAutomaticCoverLookups(false); } catch (_) {}
          }
          if (row.key === 'useBios' && !input.checked && value('bootBios')) write('bootBios', false);
          update();
        });
        node._input = input;
        break;
      }
      case 'choice':
      case 'shader': {
        node = rowShell(row, 'button');
        node.classList.add('set-choice');
        const val = el('span', 'set-value');
        node.append(val, el('span', 'set-trail', icon('chevrons-up-down')));
        node._value = val;
        node.addEventListener('click', () => (row.type === 'shader' ? openShaderSheet(row) : openChoiceSheet(row)));
        break;
      }
      case 'range': {
        node = rowShell(row);
        node.classList.add('set-range');
        const out = el('span', 'set-value');
        const input = el('input'); input.type = 'range';
        input.min = row.min; input.max = row.max; input.step = row.step || 1;
        input.setAttribute('aria-label', row.label);
        const wrap = el('div', 'range-wrap'); wrap.appendChild(input);
        node.querySelector('.set-copy').appendChild(wrap);
        node.appendChild(out);
        let lastSent = 0;
        const paint = () => {
          const pct = (Number(input.value) - row.min) / (row.max - row.min) * 100;
          input.style.setProperty('--fill', `${pct}%`);
          out.textContent = `${input.value}${row.unit || ''}`;
        };
        input.addEventListener('input', () => {
          paint();
          state[row.key] = Number(input.value);
          const now = performance.now();
          if (now - lastSent > 60) { lastSent = now; write(row.key, Number(input.value), { commit: false }); }
        });
        input.addEventListener('change', () => { paint(); write(row.key, Number(input.value), { commit: true }); });
        node._input = input; node._paint = paint;
        break;
      }
      case 'nav':
        node = rowShell(row, 'button');
        node.appendChild(el('span', 'set-trail', icon('chevron-right')));
        node.addEventListener('click', () => openSubPage(row.page));
        break;
      case 'action':
      case 'info': {
        node = rowShell(row, row.type === 'info' ? 'div' : 'button');
        if (row.danger) node.classList.add('danger');
        const val = el('span', 'set-value');
        node.appendChild(val);
        node._value = val;
        if (row.external) node.appendChild(el('span', 'set-trail', icon('arrow-up-right')));
        else if (row.chevron) node.appendChild(el('span', 'set-trail', icon('chevron-right')));
        if (row.run) node.addEventListener('click', () => row.run());
        break;
      }
      case 'storage': {
        node = el('div', 'set-row set-storage');
        node.innerHTML = `<span class="set-icon">${icon('hard-drive')}</span><span class="set-copy"><span class="set-label">Storage</span><span class="storage-meter"><span class="storage-fill"></span></span><span class="set-desc storage-text"></span></span>`;
        break;
      }
      default:
        node = el('div');
    }
    node.dataset.search = [row.label, textOf(row.desc) || '', row.keywords || '', (row.options || []).map(o => o.label).join(' ')].join(' ').toLowerCase();
    return node;
  }

  function build() {
    body.textContent = '';
    rowElements.length = 0;
    SETTINGS.forEach(group => {
      const section = el('section', 'set-group');
      section.dataset.group = group.id;
      const head = el('h2', 'set-group-title');
      head.textContent = group.title;
      if (group.badge) head.appendChild(el('span', 'set-badge', group.badge));
      const card = el('div', 'set-card');
      section.append(head, card);
      group.rows.forEach(row => {
        const node = renderRow(row);
        node.dataset.groupTitle = group.title.toLowerCase();
        card.appendChild(node);
        rowElements.push({ row, node, group, section });
      });
      body.appendChild(section);
    });
    const foot = el('p', 'settings-foot');
    foot.dataset.versionFoot = '';
    body.appendChild(foot);
  }

  /** Puts every row in step with the current values. Cheap: no DOM rebuild. */
  function update() {
    rowElements.forEach(({ row, node }) => {
      const visible = row.visible ? Boolean(row.visible()) : true;
      node.classList.toggle('set-hidden', !visible);
      if (node._desc) {
        const d = textOf(row.desc);
        node._desc.textContent = d || '';
        node._desc.hidden = !d;
      }
      if (row.type === 'toggle' && node._input) node._input.checked = Boolean(row.get ? row.get() : value(row.key));
      if (row.type === 'choice' && node._value) node._value.textContent = choiceLabel(row, row.get ? row.get() : value(row.key));
      if (row.type === 'shader' && node._value) node._value.textContent = shaderLabel();
      if ((row.type === 'action' || row.type === 'info') && node._value) node._value.textContent = row.valueText ? (row.valueText() || '') : '';
      if (row.type === 'range' && node._input && document.activeElement !== node._input) {
        node._input.value = value(row.key);
        node._paint();
      }
    });
    applySearch();
    const foot = body.querySelector('[data-version-foot]');
    if (foot) foot.textContent = `Retra ${versionText()} • mGBA and melonDS`;
    applyTheme();
    refreshStorage();
  }

  function applySearch() {
    const query = (searchInput?.value || '').trim().toLowerCase();
    let shown = 0;
    const groups = new Map();
    rowElements.forEach(({ node, section }) => {
      const hiddenByRule = node.classList.contains('set-hidden');
      const match = !query || node.dataset.search.includes(query) || node.dataset.groupTitle.includes(query);
      node.classList.toggle('set-filtered', !match);
      const visible = !hiddenByRule && match && !node.classList.contains('set-subheading');
      if (visible) shown++;
      groups.set(section, (groups.get(section) || 0) + (visible ? 1 : 0));
    });
    groups.forEach((count, section) => { section.hidden = count === 0; });
    // Round the first and last visible row of each run (subheadings split runs).
    body.querySelectorAll('.set-card').forEach(card => {
      let run = [];
      const close = () => {
        if (run.length) { run[0].classList.add('is-first'); run[run.length - 1].classList.add('is-last'); }
        run = [];
      };
      [...card.children].forEach(node => {
        node.classList.remove('is-first', 'is-last');
        if (node.classList.contains('set-subheading')) { if (!query) close(); return; }
        if (!node.classList.contains('set-hidden') && !node.classList.contains('set-filtered')) run.push(node);
      });
      close();
    });
    body.classList.toggle('searching', Boolean(query));
    if (emptyNote) emptyNote.hidden = shown > 0;
  }

  searchInput?.addEventListener('input', applySearch);

  // ------------------------------------------------------------ choice sheet

  const sheet = document.getElementById('choiceSheet');
  const sheetTitle = document.getElementById('choiceSheetTitle');
  const sheetOptions = document.getElementById('choiceSheetOptions');
  const sheetFooter = document.getElementById('choiceSheetFooter');
  const sheetSearchWrap = document.getElementById('choiceSheetSearchWrap');
  const sheetSearch = document.getElementById('choiceSheetSearch');
  let sheetRender = null;

  function openSheet(title, render, { search = false, footer = null } = {}) {
    sheetTitle.textContent = title;
    sheetRender = render;
    sheetSearchWrap.hidden = !search;
    sheetSearch.value = '';
    sheetFooter.textContent = '';
    if (footer) sheetFooter.appendChild(footer);
    sheetFooter.hidden = !footer;
    render('');
    sheetOptions.scrollTop = 0;
    sheet.classList.add('open');
    sheet.setAttribute('aria-hidden', 'false');
    document.body.classList.add('sheet-open');
  }

  function closeSheet() {
    if (!sheet.classList.contains('open')) return false;
    sheet.classList.remove('open');
    sheet.setAttribute('aria-hidden', 'true');
    document.body.classList.remove('sheet-open');
    sheetRender = null;
    return true;
  }

  sheetSearch?.addEventListener('input', () => sheetRender?.(sheetSearch.value.trim().toLowerCase()));
  document.getElementById('choiceSheetDone')?.addEventListener('click', closeSheet);
  sheet?.addEventListener('click', event => { if (event.target === sheet) closeSheet(); });

  function optionButton(label, hint, active, onPick, extra) {
    const b = el('button', `choice-option${active ? ' active' : ''}`);
    b.type = 'button';
    const copy = el('span', 'choice-copy');
    const l = el('span', 'choice-label'); l.textContent = label;
    copy.appendChild(l);
    if (hint) { const h = el('span', 'choice-hint'); h.textContent = hint; copy.appendChild(h); }
    b.appendChild(copy);
    if (extra) b.appendChild(extra);
    b.appendChild(el('span', 'choice-check', icon('check')));
    b.addEventListener('click', onPick);
    return b;
  }

  function openChoiceSheet(row) {
    const current = String(row.get ? row.get() : value(row.key));
    openSheet(row.label, () => {
      sheetOptions.textContent = '';
      row.options.forEach(o => {
        sheetOptions.appendChild(optionButton(o.label, o.hint, String(o.value) === current, () => {
          if (row.set) row.set(o.value); else write(row.key, o.value);
          closeSheet();
          update();
        }));
      });
    });
  }

  // Shaders: a long, grouped, searchable list with install buttons under it.
  function shaderOptions() {
    return Array.isArray(state.glslShaderOptions) ? state.glslShaderOptions.filter(o => o && o.id && o.label) : [];
  }
  function shaderLabel() {
    const id = String(value('glslShader'));
    const match = shaderOptions().find(o => o.id === id);
    return !match || id === 'none' ? 'Off' : match.label;
  }

  function openShaderSheet(row) {
    const footer = el('div', 'sheet-buttons');
    const file = el('button', 'sheet-btn', `${icon('file-up')}<span>Install file</span>`);
    const folder = el('button', 'sheet-btn', `${icon('folder-input')}<span>Install folder</span>`);
    file.type = folder.type = 'button';
    file.addEventListener('click', () => { closeSheet(); if (hasBridge('installGlslShader')) bridge('installGlslShader'); else toast('Shader import is available in the Android app'); });
    folder.addEventListener('click', () => { closeSheet(); if (hasBridge('installShaderFolder')) bridge('installShaderFolder'); else toast('Shader import is available in the Android app'); });
    footer.append(file, folder);
    const all = shaderOptions();
    openSheet(row.label, query => {
      sheetOptions.textContent = '';
      const current = String(value('glslShader'));
      const matches = o => !query || `${o.label} ${o.description || ''} ${o.group || ''}`.toLowerCase().includes(query);
      const pick = o => () => { write('glslShader', o.id); closeSheet(); update(); };
      const impact = o => {
        const tag = el('span', 'choice-tag');
        tag.textContent = o.impact === 'None' || o.id === 'none' ? 'No cost' : `${o.impact || 'Custom'} GPU`;
        return tag;
      };
      const ungrouped = all.filter(o => !o.group && matches(o));
      ungrouped.forEach(o => sheetOptions.appendChild(optionButton(o.id === 'none' ? 'Off' : o.label, o.description || (o.builtIn ? 'Built into Retra' : 'Installed'), o.id === current, pick(o), impact(o))));
      const packs = new Map();
      all.filter(o => o.group).forEach(o => {
        if (!packs.has(o.packId)) packs.set(o.packId, { name: o.group, options: [] });
        packs.get(o.packId).options.push(o);
      });
      let shown = 0;
      packs.forEach((pack, packId) => {
        const list = pack.options.filter(o => matches(o) || o.id === current);
        if (!list.length) return;
        const head = el('div', 'choice-group');
        const name = el('span'); name.textContent = `${pack.name} • ${pack.options.length}`;
        const remove = el('button', 'text-btn'); remove.type = 'button'; remove.textContent = 'Remove';
        remove.addEventListener('click', () => confirmThen(`Remove ${pack.name}?`, `Its ${pack.options.length} shaders will be deleted from Retra.`, () => {
          closeSheet(); bridge('removeShaderPack', packId);
        }));
        head.append(name, remove);
        sheetOptions.appendChild(head);
        list.forEach(o => {
          if (shown++ < 80 || o.id === current) sheetOptions.appendChild(optionButton(o.label, o.description, o.id === current, pick(o), impact(o)));
        });
      });
      if (!sheetOptions.children.length) {
        const note = el('p', 'choice-empty'); note.textContent = 'No shaders match your search.';
        sheetOptions.appendChild(note);
      }
    }, { search: all.length > 12, footer });
  }

  function confirmThen(title, message, action, okLabel) {
    if (typeof openConfirmModal === 'function') {
      openConfirmModal(title, message, action);
      const ok = document.getElementById('confirmOkBtn');
      if (ok && okLabel) ok.textContent = okLabel;
    } else action();
  }

  // ---------------------------------------------------------------- storage

  function refreshStorage() {
    const row = body.querySelector('.set-storage');
    if (!row) return;
    const text = row.querySelector('.storage-text');
    const fill = row.querySelector('.storage-fill');
    const raw = bridge('getStorageSummary');
    if (!raw) { text.textContent = "Retra keeps everything on your phone's storage"; fill.style.width = '0%'; return; }
    try {
      const s = JSON.parse(raw);
      const free = Math.max(0, Number(s.availableGb) || 0);
      const total = Math.max(0, Number(s.totalGb) || 0);
      text.textContent = total ? `${Math.round(free)} GB free of ${Math.round(total)} GB` : `${Math.round(free)} GB free`;
      fill.style.width = total ? `${Math.round(Math.min(1, Math.max(0, (total - free) / total)) * 100)}%` : '0%';
    } catch (_) {}
  }

  // ------------------------------------------------------- create backup page

  const backupInputs = [...document.querySelectorAll('[data-backup-key]')];
  const confirmBackup = document.getElementById('confirmCreateBackupBtn');
  const refreshBackupButton = () => { if (confirmBackup) confirmBackup.disabled = !backupInputs.some(i => i.checked); };
  backupInputs.forEach(i => i.addEventListener('change', refreshBackupButton));
  refreshBackupButton();
  confirmBackup?.addEventListener('click', () => {
    const selected = {};
    backupInputs.forEach(i => { selected[i.dataset.backupKey] = i.checked; });
    if (!Object.values(selected).some(Boolean)) { toast('Choose at least one item to back up'); return; }
    // Write History and completion state first so the backup has the newest.
    try { if (typeof savePlayHistory === 'function') savePlayHistory(); } catch (_) {}
    try { if (typeof syncRomCompletionStateToNative === 'function') syncRomCompletionStateToNative(); } catch (_) {}
    bridge('createBackup', JSON.stringify(selected));
  });

  // ----------------------------------------------------------------- updates

  let updateStatus = '';
  let pendingUpdateUrl = '';
  let automaticCheckFailed = false;
  const updateModal = document.getElementById('appUpdateModal');

  function versionText() {
    try {
      const info = JSON.parse(String(bridge('getAppVersionInfo') || '{}'));
      if (info.versionName) return `v${info.versionName}${info.versionCode ? ` (${info.versionCode})` : ''}`;
    } catch (_) {}
    return 'v1.4.0';
  }

  function hydrateVersionLabels() {
    const v = versionText();
    document.querySelectorAll('[data-retra-version-label]').forEach(n => { n.textContent = `Retra ${v.split(' ')[0]}`; });
    document.querySelectorAll('[data-retra-version-detail]').forEach(n => { n.textContent = `Stable ${v.split(' ')[0].slice(1)}`; });
  }

  function setUpdateStatus(text) {
    updateStatus = text;
    document.querySelectorAll('[data-update-status]').forEach(n => { n.textContent = text; });
    update();
  }

  function openExternal(url) {
    let opened = false;
    try {
      if (/^https:\/\/(www\.)?github\.com\//i.test(url) && hasBridge('openUpdateUrl')) opened = Boolean(bridge('openUpdateUrl', url));
    } catch (_) {}
    // WebUiController hands other HTTPS links to the system browser.
    if (!opened) { try { window.location.href = url; opened = true; } catch (_) {} }
    return opened;
  }

  function inline(parent, text) {
    const pattern = /\*\*([^*]+)\*\*|`([^`]+)`|\[([^\]]+)\]\((https:\/\/[^)\s]+)\)|(https:\/\/[^\s)]+)/g;
    let last = 0;
    for (const m of text.matchAll(pattern)) {
      if (m.index > last) parent.append(text.slice(last, m.index));
      if (m[1]) { const b = document.createElement('strong'); b.textContent = m[1]; parent.append(b); }
      else if (m[2]) { const c = document.createElement('code'); c.textContent = m[2]; parent.append(c); }
      else { const a = document.createElement('a'); a.href = m[4] || m[5]; a.dataset.updateLink = ''; a.textContent = m[3] || a.href; parent.append(a); }
      last = m.index + m[0].length;
    }
    if (last < text.length) parent.append(text.slice(last));
  }

  /** A GitHub release body (Markdown) as headings, paragraphs and lists. */
  function renderNotes(container, markdown) {
    container.replaceChildren();
    let list = null; let skipping = false;
    String(markdown || '').replace(/\r\n?/g, '\n').split('\n').forEach(raw => {
      const line = raw.trimEnd();
      const heading = line.match(/^(#{1,4})\s+(.+)$/);
      if (heading) {
        list = null;
        skipping = heading[1].length === 1 || /^(install|installation|downloads?)$/i.test(heading[2].trim());
        if (!skipping) { const h = document.createElement('h2'); h.className = 'app-update-section'; inline(h, heading[2].trim()); container.append(h); }
        return;
      }
      if (skipping || /^version:/i.test(line.trim())) return;
      const bullet = line.match(/^\s*[-*+]\s+(.+)$/);
      if (bullet) {
        if (!list) { list = document.createElement('ul'); container.append(list); }
        const li = document.createElement('li'); inline(li, bullet[1]); list.append(li);
        return;
      }
      if (!line.trim()) { list = null; return; }
      list = null;
      const p = document.createElement('p'); inline(p, line.trim()); container.append(p);
    });
    if (!container.children.length) { const p = document.createElement('p'); p.textContent = 'See the GitHub release page for what changed.'; container.append(p); }
  }

  function closeUpdateModal() {
    if (!updateModal?.classList.contains('open')) return false;
    updateModal.classList.remove('open');
    updateModal.setAttribute('aria-hidden', 'true');
    return true;
  }

  function requestUpdateCheck(manual) {
    if (!hasBridge('checkForUpdates')) { if (manual) toast('Update checking is available in the Android app'); return; }
    if (manual) setUpdateStatus('Checking…');
    try { window.AndroidBridge.checkForUpdates(Boolean(manual)); }
    catch (_) { if (manual) { setUpdateStatus('Could not check'); toast('Could not check for updates', 'error'); } }
  }

  window.retraOnUpdateCheck = function (payloadJson, manual) {
    let result = {};
    try { result = JSON.parse(String(payloadJson || '{}')); } catch (_) {}
    const status = String(result.status || 'error');
    if (!manual) automaticCheckFailed = status === 'error';
    if (status === 'checking') { setUpdateStatus('Checking…'); return; }
    if (status === 'update_available') {
      const latest = String(result.latestVersionName || '').trim();
      setUpdateStatus(latest ? `v${latest} available` : 'Update available');
      pendingUpdateUrl = String(result.downloadUrl || result.releaseUrl || '').trim();
      const current = String(result.currentVersionName || '').trim();
      document.getElementById('appUpdateTitle').textContent = 'New version available!';
      document.getElementById('appUpdateVersion').textContent = latest ? `v${latest}${current ? ` • you have v${current}` : ''}` : '';
      renderNotes(document.getElementById('appUpdateNotes'), result.notes);
      document.getElementById('appUpdateScroll').scrollTop = 0;
      updateModal?.classList.add('open');
      updateModal?.setAttribute('aria-hidden', 'false');
      return;
    }
    if (status === 'up_to_date') { setUpdateStatus('Up to date'); if (manual) toast('No new updates available', 'info', 2600); return; }
    if (manual) { setUpdateStatus('Could not check'); toast(String(result.message || 'Could not check for updates'), 'error', 2800); }
  };

  updateModal?.addEventListener('click', event => {
    const link = event.target.closest?.('a[data-update-link]');
    if (!link) return;
    event.preventDefault();
    openExternal(link.href);
  });
  document.getElementById('appUpdateLaterBtn')?.addEventListener('click', closeUpdateModal);
  document.getElementById('appUpdateInstallBtn')?.addEventListener('click', () => {
    if (!pendingUpdateUrl) { toast('Update download is unavailable', 'error'); return; }
    if (openExternal(pendingUpdateUrl)) closeUpdateModal();
  });
  document.querySelectorAll('[data-check-updates]').forEach(b => b.addEventListener('click', () => requestUpdateCheck(true)));
  const retryAutomatic = () => {
    if (!automaticCheckFailed || navigator.onLine === false) return;
    automaticCheckFailed = false;
    requestUpdateCheck(false);
  };
  window.addEventListener('online', () => setTimeout(retryAutomatic, 1200));
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible') retryAutomatic(); });

  // --------------------------------------------------- page links and backs

  document.querySelectorAll('[data-back-to]').forEach(button => {
    button.addEventListener('click', () => {
      const target = button.dataset.backTo;
      if (mainTabPageIds.has(target)) setMainPage(target); else openSubPage(target);
    });
  });
  document.querySelectorAll('[data-open-page]').forEach(button => {
    button.addEventListener('click', event => {
      event.preventDefault();
      if (button.dataset.openPage === 'privacyPolicyPage' && button.dataset.privacyReturn) {
        const back = document.getElementById('privacyPolicyBackBtn');
        if (back) back.dataset.backTo = button.dataset.privacyReturn;
      }
      openSubPage(button.dataset.openPage);
    });
  });
  document.querySelectorAll('[data-action="Open help center"]').forEach(b => b.addEventListener('click', () => openExternal(HELP_URL)));

  // Settings is reached from the round button; Done goes back to the tab it came from.
  let returnTab = 'libraryPage';
  document.getElementById('settingsDoneBtn')?.addEventListener('click', () => done());
  function done() {
    if (inGame() && hasBridge('closeInGameSettings')) { bridge('closeInGameSettings'); return; }
    setMainPage(returnTab && returnTab !== 'settingsPage' ? returnTab : 'libraryPage');
  }

  function refresh() { readState(); update(); }

  // ----------------------------------------------------------------- native

  window.retraNativeSettingsChanged = function (payload) {
    try { state = typeof payload === 'string' ? JSON.parse(payload) : (payload || {}); } catch (_) { return; }
    update();
  };
  window.retraBackupRestored = function () {
    refresh();
    restoreThemeFromNative();
    try {
      hydrateLibraryFromNativeRoom();
      renderLibraryFromStorage({ force: true });
      if (typeof renderHistory === 'function') renderHistory();
      if (typeof updateStatistics === 'function') updateStatistics();
      if (currentRomCard) { refreshRomRecentSaves(currentRomCard); updateRomLaunchAction(currentRomCard); }
    } catch (_) {}
  };
  window.addEventListener('retra-language-changed', () => update());

  window.RetraSettings = {
    refresh,
    done,
    closeOverlay: () => closeSheet() || closeUpdateModal(),
    opened(previous) {
      if (previous && previous !== 'settingsPage' && mainTabPageIds.has(previous)) returnTab = previous;
      refresh();
    }
  };

  build();
  restoreThemeFromNative();
  refresh();
  hydrateVersionLabels();
  // Native code runs the automatic check once per fresh process; wait for the UI to settle.
  setTimeout(() => requestUpdateCheck(false), 1400);
})();
