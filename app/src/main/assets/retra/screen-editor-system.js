// Screen Editor: GBA / DS system switch, layout styles (presets) and
// RetroArch overlay import. Loaded last, after screen-editor.js and
// layout-profiles.js, whose functions and state it uses.
//
// One editor covers both systems. GB/GBC/GBA share the "_default" layout and
// the Nintendo DS has its own "_ds" layout (two screens, X/Y). In a running
// game the editor edits that game's system and the switch is locked.
(function () {
  const systemSwitch = document.getElementById('editorSystemSwitch');
  const systemButtons = [...document.querySelectorAll('[data-editor-system]')];
  const stylesModal = document.getElementById('layoutStylesModal');
  const openStylesBtn = document.getElementById('openLayoutStylesBtn');
  const closeStylesBtn = document.getElementById('closeLayoutStylesBtn');
  const stylesResetBtn = document.getElementById('layoutStylesResetBtn');
  const importOverlayBtn = document.getElementById('importOverlayBtn');
  const overlayFileInput = document.getElementById('overlayFileInput');

  const toast = message => { if (typeof showToast === 'function') showToast(message); };
  const clamp = (value, min, max) => Math.min(Math.max(value, min), max);
  const onEditorPage = () => typeof currentOrientationPage !== 'undefined' && currentOrientationPage === 'screenSizePage';

  // ---------------------------------------------------------------- system

  function renderEditorSystemSwitch() {
    if (!systemSwitch) return;
    const dsAvailable = typeof window.retraDsCoreAvailable === 'function' && window.retraDsCoreAvailable();
    // Without the DS core there is nothing to switch to, unless a DS game is
    // somehow running (then the switch shows which layout is being edited).
    systemSwitch.hidden = !dsAvailable && !screenEditorIsDs();
    systemSwitch.classList.toggle('is-locked', screenEditorSystemLocked);
    systemButtons.forEach(button => {
      const active = button.dataset.editorSystem === screenEditorSystem;
      button.setAttribute('aria-checked', active ? 'true' : 'false');
      button.classList.toggle('active', active);
      button.disabled = screenEditorSystemLocked && !active;
    });
  }

  /** Throws away the editor's live controls so the next build reads the new system. */
  function discardLiveEditorState() {
    removeExtraPreviewControls();
    previewLayoutState.controls = {};
    previewLayoutState.selectedId = 'dpad';
    previewLayoutInitialized = false;
    previewLayoutInitializedOrientation = null;
    previewExtraControlCounter = 0;
    clearBasePreviewControlInlineGeometry();
  }

  function setScreenEditorSystem(system) {
    const next = system === 'ds' ? 'ds' : 'gba';
    if (next === screenEditorSystem) {
      renderEditorSystemSwitch();
      return;
    }
    const editing = onEditorPage();
    // Save the outgoing system's layout before switching (auto-save editor).
    if (editing) commitScreenEditorState();
    screenEditorSystem = next;
    loadScreenSizeStateFromStorage();
    discardLiveEditorState();
    renderEditorSystemSwitch();
    if (editing) {
      // Force a full rebuild: hydrate this system's layout from native, then
      // measure and place its controls.
      lastScreenEditorOrientation = null;
      syncScreenEditorOrientation();
    }
  }
  window.setScreenEditorSystem = setScreenEditorSystem;

  systemButtons.forEach(button => {
    button.addEventListener('click', event => {
      event.preventDefault();
      event.stopPropagation();
      if (screenEditorSystemLocked && button.dataset.editorSystem !== screenEditorSystem) {
        toast(screenEditorIsDs() ? 'Editing the running DS game' : 'Editing the running game');
        return;
      }
      const target = button.dataset.editorSystem;
      if (target === screenEditorSystem) return;
      setScreenEditorSystem(target);
      toast(target === 'ds' ? 'Editing the Nintendo DS layout' : 'Editing the GB / GBA layout');
    });
  });

  function runningGameSystem() {
    try {
      return window.AndroidBridge?.getLayoutSystem?.() === 'ds' ? 'ds' : 'gba';
    } catch (_) {
      return 'gba';
    }
  }

  // In-game Settings and the in-game layout editor edit the running system.
  function lockToRunningGame() {
    screenEditorSystemLocked = false;
    setScreenEditorSystem(runningGameSystem());
    screenEditorSystemLocked = true;
    renderEditorSystemSwitch();
  }
  function unlockAfterGame() {
    screenEditorSystemLocked = false;
    setScreenEditorSystem('gba');
    renderEditorSystemSwitch();
  }
  ['retraOpenInGameSettings', 'retraOpenInGameLayoutEditor'].forEach(name => {
    const base = window[name];
    if (typeof base !== 'function') return;
    window[name] = function (...args) {
      lockToRunningGame();
      return base.apply(this, args);
    };
  });
  const closeInGameBase = window.retraCloseInGameSettings;
  window.retraCloseInGameSettings = function (...args) {
    const result = typeof closeInGameBase === 'function' ? closeInGameBase.apply(this, args) : undefined;
    unlockAfterGame();
    return result;
  };

  // Leaving the editor from Settings returns it to the GB / GBA layout, which
  // is also the one Layout profiles manage.
  if (typeof openSubPage === 'function') {
    const openSubPageBase = openSubPage;
    openSubPage = function (pageId, ...rest) {
      const leaving = onEditorPage() && pageId !== 'screenSizePage';
      const result = openSubPageBase.call(this, pageId, ...rest);
      if (leaving && !screenEditorSystemLocked && screenEditorIsDs()) setScreenEditorSystem('gba');
      if (pageId === 'screenSizePage') renderEditorSystemSwitch();
      return result;
    };
  }

  // ---------------------------------------------------------------- helpers

  function previewSize() {
    return {
      width: Math.max(1, emulatorPreview?.clientWidth || 1),
      height: Math.max(1, emulatorPreview?.clientHeight || 1)
    };
  }

  function baseSize(element) {
    return {
      width: Math.max(1, Number(element?.dataset.baseWidth) || element?.offsetWidth || 44),
      height: Math.max(1, Number(element?.dataset.baseHeight) || element?.offsetHeight || 44)
    };
  }

  /** Places a control so its centre lands on (cx, cy), fractions of the preview. */
  function placeByCenter(state, element, cx, cy, scale) {
    const { width, height } = previewSize();
    const size = baseSize(element);
    const s = clamp(Number(scale) || 1, 0.65, 1.7);
    const w = size.width * s;
    const h = size.height * s;
    state.scale = s;
    state.x = clamp(cx * width - w / 2, 0, Math.max(0, width - w)) / width;
    state.y = clamp(cy * height - h / 2, 0, Math.max(0, height - h)) / height;
    state.hidden = false;
    element?.classList.remove('is-hidden');
  }

  function addExtraControlAt(type, cx, cy, scale) {
    if (!previewControlCatalog[type] || !isPreviewControlForSystem(type)) return;
    const controlId = `extra-${++previewExtraControlCounter}`;
    const element = createExtraControlElement(controlId, type);
    const state = { type, base: false, label: previewControlCatalog[type].label, hidden: false, x: 0.5, y: 0.5, scale: 1 };
    previewLayoutState.controls[controlId] = state;
    placeByCenter(state, element, cx, cy, scale);
  }

  function removeExtras(filter) {
    Object.entries(previewLayoutState.controls).forEach(([controlId, state]) => {
      if (!state || state.base || !filter(state.type)) return;
      previewControlElements.get(controlId)?.remove();
      previewControlElements.delete(controlId);
      delete previewLayoutState.controls[controlId];
    });
  }

  function finishLayoutChange(message) {
    previewLayoutState.selectedId = null;
    applyPreviewLayoutControls();
    persistPreviewLayoutState();
    renderRestoreDefaultControlsSection();
    refreshAddControlAvailability();
    if (message) toast(message);
  }

  // ---------------------------------------------------------------- presets

  // Control centres as fractions of the editor canvas. In portrait, `zy`
  // values are fractions of the controller zone below the game screen (the DS
  // screens are taller, so its zone starts lower); in landscape, `y` is the
  // whole height. Scale 1 = the regular control size.
  const PRESETS = {
    lemuroid: {
      portrait: {
        shoulderLeft: { x: 0.14, zy: 0.07 }, shoulderRight: { x: 0.86, zy: 0.07 }, menu: { x: 0.5, zy: 0.07 },
        dpad: { x: 0.26, zy: 0.62, s: 1.25 }, ab: { x: 0.74, zy: 0.62, s: 1.2 }, startSelect: { x: 0.5, zy: 0.94, s: 0.9 },
        ds: { ab: { x: 0.74, zy: 0.75, s: 1.15 }, xy: { x: 0.74, zy: 0.47, s: 1.15 } }
      },
      landscape: {
        shoulderLeft: { x: 0.09, y: 0.12 }, shoulderRight: { x: 0.91, y: 0.12 }, menu: { x: 0.5, y: 0.05 },
        dpad: { x: 0.13, y: 0.72, s: 1.25 }, ab: { x: 0.87, y: 0.72, s: 1.2 }, startSelect: { x: 0.13, y: 0.42, s: 0.85 },
        ds: { ab: { x: 0.87, y: 0.8, s: 1.1 }, xy: { x: 0.87, y: 0.56, s: 1.1 } }
      }
    },
    drastic: {
      portrait: {
        shoulderLeft: { x: 0.12, zy: 0.05 }, shoulderRight: { x: 0.88, zy: 0.05 }, menu: { x: 0.5, zy: 0.05 },
        dpad: { x: 0.2, zy: 0.55, s: 1.0 }, ab: { x: 0.8, zy: 0.6, s: 0.95 }, startSelect: { x: 0.8, zy: 0.93, s: 0.85 },
        ds: { ab: { x: 0.8, zy: 0.62, s: 0.95 }, xy: { x: 0.8, zy: 0.36, s: 0.95 } }
      },
      landscape: {
        shoulderLeft: { x: 0.07, y: 0.08 }, shoulderRight: { x: 0.93, y: 0.08 }, menu: { x: 0.5, y: 0.04 },
        dpad: { x: 0.1, y: 0.6, s: 0.95 }, ab: { x: 0.9, y: 0.65, s: 0.95 }, startSelect: { x: 0.9, y: 0.93, s: 0.8 },
        ds: { ab: { x: 0.9, y: 0.68, s: 0.9 }, xy: { x: 0.9, y: 0.44, s: 0.9 } }
      }
    },
    retroarch: {
      portrait: {
        shoulderLeft: { x: 0.12, zy: 0.06 }, shoulderRight: { x: 0.88, zy: 0.06 }, menu: { x: 0.5, zy: 0.06 },
        dpad: { x: 0.22, zy: 0.5, s: 1.1 }, ab: { x: 0.78, zy: 0.5, s: 1.05 }, startSelect: { x: 0.5, zy: 0.88, s: 0.95 },
        ds: { ab: { x: 0.78, zy: 0.62, s: 1.0 }, xy: { x: 0.78, zy: 0.36, s: 1.0 } }
      },
      landscape: {
        shoulderLeft: { x: 0.08, y: 0.1 }, shoulderRight: { x: 0.92, y: 0.1 }, menu: { x: 0.5, y: 0.04 },
        dpad: { x: 0.12, y: 0.55, s: 1.05 }, ab: { x: 0.88, y: 0.55, s: 1.0 }, startSelect: { x: 0.5, y: 0.95, s: 0.9 },
        ds: { ab: { x: 0.88, y: 0.64, s: 1.0 }, xy: { x: 0.88, y: 0.38, s: 1.0 } }
      }
    }
  };
  const PRESET_NAMES = { retra: 'Retra', lemuroid: 'Lemuroid style', drastic: 'DraStic style', retroarch: 'RetroArch style' };

  function controllerZoneTop() {
    // Matches the portrait screen heights in updateResponsiveScreenFrame().
    return screenEditorIsDs() ? 0.64 : 0.45;
  }

  function applyLayoutPreset(name) {
    if (!ensurePreviewLayoutInitialized()) return;
    if (name === 'retra') {
      resetPreviewLayout();
      toast(`${PRESET_NAMES.retra} layout applied`);
      return;
    }
    const orientation = previewLayoutInitializedOrientation || currentEditorOrientation();
    const preset = PRESETS[name]?.[orientation];
    if (!preset) return;
    const spec = { ...preset, ...(screenEditorIsDs() ? preset.ds : {}) };
    delete spec.ds;
    // A style replaces the button set: separate A/B/X/Y copies would duplicate the clusters.
    removeExtras(type => ['buttonA', 'buttonB', 'buttonX', 'buttonY'].includes(type));
    const zoneTop = controllerZoneTop();
    Object.entries(previewLayoutState.controls).forEach(([controlId, state]) => {
      if (!state?.base) return;
      const place = spec[controlId];
      if (!place) return;
      const cy = typeof place.zy === 'number' ? zoneTop + place.zy * (1 - zoneTop) : place.y;
      const scale = (place.s || 1) * defaultBaseControllerScale(controlId, orientation);
      placeByCenter(state, previewControlElements.get(controlId), place.x, cy, scale);
    });
    // DS: X/Y sit one diamond step up-left of A/B (X top, Y left, A right, B bottom).
    const ab = previewLayoutState.controls.ab;
    const xy = previewLayoutState.controls.xy;
    if (screenEditorIsDs() && ab && xy && !ab.hidden) {
      const { width, height } = previewSize();
      const step = (typeof DS_DIAMOND_STEP === 'number' ? DS_DIAMOND_STEP : 50) * ab.scale;
      xy.scale = ab.scale;
      xy.x = clamp(ab.x - step / width, 0, 1);
      xy.y = clamp(ab.y - step / height, 0, 1);
      xy.hidden = false;
      previewControlElements.get('xy')?.classList.remove('is-hidden');
    }
    finishLayoutChange(`${PRESET_NAMES[name]} layout applied`);
  }

  // -------------------------------------------------------- RetroArch import

  /** Parses a RetroArch overlay .cfg into overlays with normalized button descriptors. */
  function parseRetroArchOverlay(text) {
    const values = {};
    String(text).split(/\r?\n/).forEach(line => {
      const match = line.match(/^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$/);
      if (!match) return;
      let value = match[2];
      if (value.startsWith('"')) {
        const end = value.indexOf('"', 1);
        value = end > 0 ? value.slice(1, end) : value.slice(1);
      } else {
        value = value.replace(/\s+#.*$/, '');
      }
      values[match[1]] = value;
    });
    const count = clamp(parseInt(values.overlays, 10) || 0, 0, 64);
    const overlays = [];
    for (let i = 0; i < count; i++) {
      const prefix = `overlay${i}`;
      const descCount = clamp(parseInt(values[`${prefix}_descs`], 10) || 0, 0, 256);
      const rect = String(values[`${prefix}_rect`] || '').split(',').map(Number);
      const hasRect = rect.length === 4 && rect.every(Number.isFinite) && rect[2] > 0 && rect[3] > 0;
      const descs = [];
      for (let d = 0; d < descCount; d++) {
        const parts = String(values[`${prefix}_desc${d}`] || '').split(',').map(part => part.trim());
        if (parts.length < 6) continue;
        const [buttons, x, y, shape, rx, ry] = parts;
        const desc = {
          buttons: buttons.toLowerCase().split('|'),
          x: Number(x), y: Number(y), shape, rx: Math.abs(Number(rx)) || 0, ry: Math.abs(Number(ry)) || 0
        };
        if (![desc.x, desc.y].every(Number.isFinite)) continue;
        descs.push(desc);
      }
      if (!descs.length) continue;
      // Pixel overlays (normalized = false): scale by the furthest extent.
      if (values[`${prefix}_normalized`] !== 'true' && descs.some(desc => desc.x > 1.5 || desc.y > 1.5)) {
        const maxX = Math.max(...descs.map(desc => desc.x + desc.rx), 1);
        const maxY = Math.max(...descs.map(desc => desc.y + desc.ry), 1);
        descs.forEach(desc => { desc.x /= maxX; desc.y /= maxY; desc.rx /= maxX; desc.ry /= maxY; });
      }
      if (hasRect) {
        descs.forEach(desc => {
          desc.x = rect[0] + desc.x * rect[2];
          desc.y = rect[1] + desc.y * rect[3];
          desc.rx *= rect[2];
          desc.ry *= rect[3];
        });
      }
      overlays.push({ name: String(values[`${prefix}_name`] || ''), descs });
    }
    return overlays;
  }

  const DPAD_BUTTONS = new Set(['up', 'down', 'left', 'right']);
  const KNOWN_BUTTONS = new Set([...DPAD_BUTTONS, 'a', 'b', 'x', 'y', 'l', 'r', 'start', 'select', 'menu_toggle', 'analog_left']);

  function overlayScore(overlay, orientation) {
    const name = overlay.name.toLowerCase();
    const recognized = overlay.descs.filter(desc => desc.buttons.some(button => KNOWN_BUTTONS.has(button))).length;
    if (recognized < 3 || /hidden|empty|keyboard|menu$/.test(name)) return -1;
    let score = recognized;
    if (name.includes(orientation)) score += 100;
    else if (name.includes(orientation === 'portrait' ? 'landscape' : 'portrait')) score -= 50;
    return score;
  }

  function importRetroArchOverlay(text, fileName) {
    if (!ensurePreviewLayoutInitialized()) return;
    const orientation = previewLayoutInitializedOrientation || currentEditorOrientation();
    const overlays = parseRetroArchOverlay(text);
    const overlay = overlays
      .map(candidate => ({ candidate, score: overlayScore(candidate, orientation) }))
      .filter(entry => entry.score >= 0)
      .sort((a, b) => b.score - a.score)[0]?.candidate;
    if (!overlay) {
      toast('No RetroArch overlay buttons found in this file');
      return;
    }

    const { width, height } = previewSize();
    const single = {};
    const dpadDescs = [];
    overlay.descs.forEach(desc => {
      if (desc.buttons.every(button => DPAD_BUTTONS.has(button))) {
        dpadDescs.push(desc);
        return;
      }
      if (desc.buttons.length !== 1) return;
      const button = desc.buttons[0];
      if (KNOWN_BUTTONS.has(button) && !single[button]) single[button] = desc;
    });
    if (!dpadDescs.length && single.analog_left) dpadDescs.push(single.analog_left);

    const controls = previewLayoutState.controls;
    let imported = 0;
    const place = (controlId, cx, cy, scale) => {
      const state = controls[controlId];
      if (!state) return;
      placeByCenter(state, previewControlElements.get(controlId), clamp(cx, 0, 1), clamp(cy, 0, 1), scale);
      imported++;
    };

    removeExtras(type => ['buttonA', 'buttonB', 'buttonX', 'buttonY'].includes(type));

    if (dpadDescs.length) {
      const left = Math.min(...dpadDescs.map(desc => desc.x - desc.rx));
      const right = Math.max(...dpadDescs.map(desc => desc.x + desc.rx));
      const top = Math.min(...dpadDescs.map(desc => desc.y - desc.ry));
      const bottom = Math.max(...dpadDescs.map(desc => desc.y + desc.ry));
      const size = Math.max((right - left) * width, (bottom - top) * height);
      const base = baseSize(previewControlElements.get('dpad')).width;
      place('dpad', (left + right) / 2, (top + bottom) / 2, size / base);
    }

    // A pair of face buttons becomes the grouped control when it sits roughly
    // side by side; anything else (a diamond, a column) becomes two buttons.
    const placePair = (groupId, rightKey, leftKey, rightType, leftType) => {
      const right = single[rightKey];
      const leftDesc = single[leftKey];
      // Both are needed: hiding the group for a lone button would lose the other one.
      if (!controls[groupId] || !right || !leftDesc) return;
      const dx = (right.x - leftDesc.x) * width;
      const dy = (right.y - leftDesc.y) * height;
      const distance = Math.hypot(dx, dy);
      const spacing = baseSize(previewControlElements.get(groupId)).width * 0.64;
      const scale = distance / Math.max(1, spacing);
      if (dx > 0 && Math.abs(dy) < Math.abs(dx) * 0.35 && scale >= 0.65 && scale <= 1.7) {
        place(groupId, (right.x + leftDesc.x) / 2, (right.y + leftDesc.y) / 2, scale);
        return;
      }
      controls[groupId].hidden = true;
      previewControlElements.get(groupId)?.classList.add('is-hidden');
      [[right, rightType], [leftDesc, leftType]].forEach(([desc, type]) => {
        if (!desc) return;
        const buttonSize = Math.max(desc.rx * width, desc.ry * height) * 2;
        addExtraControlAt(type, desc.x, desc.y, buttonSize / 48);
        imported++;
      });
    };
    placePair('ab', 'a', 'b', 'buttonA', 'buttonB');
    if (screenEditorIsDs()) placePair('xy', 'x', 'y', 'buttonX', 'buttonY');

    if (single.l) place('shoulderLeft', single.l.x, single.l.y);
    if (single.r) place('shoulderRight', single.r.x, single.r.y);
    if (single.start || single.select) {
      const points = [single.start, single.select].filter(Boolean);
      place('startSelect',
        points.reduce((sum, desc) => sum + desc.x, 0) / points.length,
        points.reduce((sum, desc) => sum + desc.y, 0) / points.length);
    }
    if (single.menu_toggle) place('menu', single.menu_toggle.x, single.menu_toggle.y);

    if (!imported) {
      toast('No RetroArch overlay buttons found in this file');
      applyPreviewLayoutControls();
      return;
    }
    const label = overlay.name ? `"${overlay.name}"` : (fileName || 'overlay');
    finishLayoutChange(`Imported ${imported} control${imported === 1 ? '' : 's'} from ${label}`);
  }
  window.retraImportRetroArchOverlay = importRetroArchOverlay;
  window.retraParseRetroArchOverlay = parseRetroArchOverlay;

  // ------------------------------------------------------------------ sheet

  function openStyles() {
    hideControlRemoveMenu();
    stylesModal?.classList.add('open');
    stylesModal?.setAttribute('aria-hidden', 'false');
    previewScaleHandle?.classList.remove('visible');
    previewScaleValue?.classList.remove('visible');
  }
  function closeStyles() {
    stylesModal?.classList.remove('open');
    stylesModal?.setAttribute('aria-hidden', 'true');
    updateScaleHandle();
  }

  openStylesBtn?.addEventListener('click', event => {
    event.preventDefault();
    event.stopPropagation();
    openStyles();
  });
  closeStylesBtn?.addEventListener('click', closeStyles);
  stylesModal?.addEventListener('click', event => { if (event.target === stylesModal) closeStyles(); });
  stylesResetBtn?.addEventListener('click', () => {
    resetPreviewLayout();
    closeStyles();
    toast('Layout reset');
  });
  document.querySelectorAll('[data-layout-preset]').forEach(button => {
    button.addEventListener('click', () => {
      closeStyles();
      applyLayoutPreset(button.dataset.layoutPreset);
    });
  });
  importOverlayBtn?.addEventListener('click', () => {
    if (!overlayFileInput) return;
    overlayFileInput.value = '';
    overlayFileInput.click();
  });
  overlayFileInput?.addEventListener('change', () => {
    const file = overlayFileInput.files?.[0];
    if (!file) return;
    if (file.size > 512 * 1024) {
      toast('That file is too large for an overlay .cfg');
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      closeStyles();
      importRetroArchOverlay(String(reader.result || ''), file.name);
    };
    reader.onerror = () => toast('Could not read that file');
    reader.readAsText(file);
  });

  renderEditorSystemSwitch();
  const previousSettingsChanged = window.retraNativeSettingsChanged;
  window.retraNativeSettingsChanged = function (payload) {
    if (typeof previousSettingsChanged === 'function') previousSettingsChanged(payload);
    renderEditorSystemSwitch();
  };
})();
