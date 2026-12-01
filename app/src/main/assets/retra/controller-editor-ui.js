// Retra Screen Editor controller UI helpers.
// Loaded before screen-editor.js; functions resolve the editor's global lexical
// state when invoked after screen-editor.js has initialized its bindings.

const DEFAULT_CONTROLLER_SCALE_LANDSCAPE_PRIMARY = 1.05;
const landscapePrimaryBaseControls = new Set(['shoulderLeft', 'shoulderRight', 'dpad', 'ab', 'xy']);

function defaultBaseControllerScale(controlId, orientation = currentEditorOrientation()){
  if (orientation === 'landscape' && landscapePrimaryBaseControls.has(controlId)) {
    return DEFAULT_CONTROLLER_SCALE_LANDSCAPE_PRIMARY;
  }
  return defaultControllerScale(orientation);
}

// A control type can exist only once in each orientation-specific layout.
// The built-in A/B cluster also owns the A and B gameplay actions, so the
// individual A/B add-items are hidden while that cluster is present. The DS
// X/Y cluster works the same way for X and Y.
const previewClusterMembers = { ab: ['buttonA', 'buttonB'], xy: ['buttonX', 'buttonY'] };
function previewControlTypesConflict(firstType, secondType){
  if (!firstType || !secondType) return false;
  if (firstType === secondType) return true;
  return Object.entries(previewClusterMembers).some(([cluster, members]) =>
    (firstType === cluster && members.includes(secondType)) ||
    (secondType === cluster && members.includes(firstType))
  );
}

function isPreviewControlTypePlaced(type, exceptControlId = null){
  return Object.entries(previewLayoutState.controls).some(([controlId, state]) => {
    if (!state || controlId === exceptControlId || state.hidden === true) return false;
    return previewControlTypesConflict(type, state.type || controlId);
  });
}

function normalizePreviewExtraControls(){
  if (!previewLayoutState || !previewLayoutState.controls) return false;
  const seenTypes = [];
  let changed = false;
  Object.entries(previewLayoutState.controls).forEach(([controlId, state]) => {
    if (!state || state.base || state.hidden) return;
    const type = state.type || controlId;
    const conflictsExisting = seenTypes.some(existingType => previewControlTypesConflict(type, existingType));
    if (conflictsExisting) {
      previewControlElements.get(controlId)?.remove();
      previewControlElements.delete(controlId);
      delete previewLayoutState.controls[controlId];
      changed = true;
      return;
    }
    seenTypes.push(type);
  });
  return changed;
}

function setAddControlItemAvailability(item, alreadyAdded){
  item.hidden = alreadyAdded;
  item.disabled = alreadyAdded;
  item.classList.toggle('is-already-added', alreadyAdded);
  item.setAttribute('aria-hidden', alreadyAdded ? 'true' : 'false');
  item.style.display = alreadyAdded ? 'none' : '';
  item.style.pointerEvents = alreadyAdded ? 'none' : '';
}

function refreshAddControlAvailability(){
  if (!addControlList) return;

  const removedDuplicates = normalizePreviewExtraControls();
  if (removedDuplicates) {
    persistPreviewLayoutState?.();
  }

  addControlItems.forEach(item => {
    const type = item.dataset.controlType;
    // X and Y exist only on the DS layout.
    const unavailable = Boolean(type && (!isPreviewControlForSystem(type) || isPreviewControlTypePlaced(type)));
    setAddControlItemAvailability(item, unavailable);
  });
  // A section title disappears with the last control it lists.
  addControlList.querySelectorAll('.add-control-section').forEach(section => {
    const anyVisible = [...section.querySelectorAll('.add-control-item')].some(item => item.style.display !== 'none' && !item.hidden);
    section.hidden = !anyVisible;
  });

  let emptyState = addControlList.querySelector('.add-control-empty-state');
  const hasAvailableExtra = addControlItems.some(item => item.style.display !== 'none' && !item.hidden);
  const hasRestoreItems = Boolean(addControlList.querySelector('.restore-default-control-item'));

  if (!hasAvailableExtra && !hasRestoreItems) {
    if (!emptyState) {
      emptyState = document.createElement('div');
      emptyState.className = 'add-control-empty-state';
      emptyState.textContent = 'All available controls are already on this screen.';
      addControlList.appendChild(emptyState);
    }
  } else {
    emptyState?.remove();
  }
}

function removeConflictingExtraPreviewControls(type, exceptControlId = null){
  Object.entries(previewLayoutState.controls).forEach(([controlId, state]) => {
    if (!state || state.base || state.hidden || controlId === exceptControlId) return;
    if (!previewControlTypesConflict(type, state.type)) return;
    previewControlElements.get(controlId)?.remove();
    previewControlElements.delete(controlId);
    delete previewLayoutState.controls[controlId];
  });
}

function makeExtraControlMarkup(type){
  switch (type) {
    case 'buttonA':
      return '<span class="extra-control-face circle-text">A</span>';
    case 'buttonB':
      return '<span class="extra-control-face circle-text">B</span>';
    case 'buttonX':
      return '<span class="extra-control-face circle-text">X</span>';
    case 'buttonY':
      return '<span class="extra-control-face circle-text">Y</span>';
    case 'comboAB':
      return '<span class="extra-control-face circle-text">AB</span>';
    case 'comboLR':
      return '<span class="extra-control-face circle-text">LR</span>';
    case 'comboLA':
      return '<span class="extra-control-face circle-text">LA</span>';
    case 'comboLB':
      return '<span class="extra-control-face circle-text">LB</span>';
    case 'comboRA':
      return '<span class="extra-control-face circle-text">RA</span>';
    case 'comboRB':
      return '<span class="extra-control-face circle-text">RB</span>';
    case 'turboAB':
      return '<span class="extra-control-face turbo-face"><span>B</span><span>A</span></span>';
    case 'quickLoad':
      return '<span class="extra-control-face square-icon myboy-menu-button utility-menu-button"><svg class="control-svg myboy-reference-icon quick-load-reference-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M5.25 12A7.5 7.5 0 1 1 7.93 17.75"></path><path d="M2.75 9.5 5.25 12l2.5-2.5"></path><path d="M12.75 8v4l2.75 1.75"></path></svg></span>';
    case 'quickSave':
      return '<span class="extra-control-face square-icon myboy-menu-button utility-menu-button"><svg class="control-svg myboy-reference-icon quick-save-reference-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M6.5 4.5h9.1l3.9 3.9v9.1q0 2-2 2h-11q-2 0-2-2v-11q0-2 2-2z"></path><path d="M8.5 4.5v4h6v-4"></path><path d="M8 19.5v-5h8v5"></path></svg></span>';
    case 'fastForward':
      return '<span class="extra-control-face square-icon myboy-menu-button utility-menu-button"><svg class="control-svg control-svg-fast myboy-reference-icon fast-forward-reference-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="m6.5 6.5 5.5 5.5-5.5 5.5"></path><path d="m12 6.5 5.5 5.5-5.5 5.5"></path></svg></span>';
    case 'screenshot':
      return '<span class="extra-control-face square-icon"><svg class="control-svg" viewBox="0 0 24 24" aria-hidden="true"><path d="M4.5 8.5a2 2 0 0 1 2-2h2l1.5-2h4l1.5 2h2a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-11a2 2 0 0 1-2-2z"></path><circle cx="12" cy="13" r="3.25"></circle></svg></span>';
    default:
      return `<span class="extra-control-face circle-text">${(previewControlCatalog[type]?.label || '?').slice(0, 2)}</span>`;
  }
}


function makeAddControlItemInnerMarkup(type){
  const label = previewControlCatalog[type]?.label || 'Control';
  switch (type) {
    case 'menu':
      return `<span class="add-control-icon square"><svg class="control-svg" viewBox="0 0 24 24" aria-hidden="true"><path d="M5.75 7.5h12.5M5.75 12h12.5M5.75 16.5h12.5"></path></svg></span><span class="add-control-label">${label}</span>`;
    case 'shoulderLeft':
      return `<span class="add-control-icon native-shoulder-preview">L</span><span class="add-control-label">${label}</span>`;
    case 'shoulderRight':
      return `<span class="add-control-icon native-shoulder-preview">R</span><span class="add-control-label">${label}</span>`;
    case 'dpad':
      return `<span class="add-control-icon native-dpad-preview" aria-hidden="true"><i class="up"></i><i class="left"></i><i class="right"></i><i class="down"></i></span><span class="add-control-label">${label}</span>`;
    case 'startSelect':
      return `<span class="add-control-icon native-start-select-preview" aria-hidden="true"><i></i><i></i></span><span class="add-control-label">${label}</span>`;
    case 'ab':
      return `<span class="add-control-icon duo"><span>B</span><span>A</span></span><span class="add-control-label">${label}</span>`;
    case 'xy':
      return `<span class="add-control-icon duo"><span>Y</span><span>X</span></span><span class="add-control-label">${label}</span>`;
    case 'buttonX':
      return '<span class="add-control-icon circle">X</span><span class="add-control-label">Button X</span>';
    case 'buttonY':
      return '<span class="add-control-icon circle">Y</span><span class="add-control-label">Button Y</span>';
    case 'buttonA':
      return '<span class="add-control-icon circle">A</span><span class="add-control-label">Button A</span>';
    case 'buttonB':
      return '<span class="add-control-icon circle">B</span><span class="add-control-label">Button B</span>';
    case 'comboAB':
      return '<span class="add-control-icon circle">AB</span><span class="add-control-label">A+B</span>';
    case 'comboLR':
      return '<span class="add-control-icon circle">LR</span><span class="add-control-label">TL+TR</span>';
    case 'turboAB':
      return '<span class="add-control-icon duo"><span>B</span><span>A</span></span><span class="add-control-label">A/B turbo</span>';
    case 'comboLA':
      return '<span class="add-control-icon circle">LA</span><span class="add-control-label">TL+A</span>';
    case 'comboLB':
      return '<span class="add-control-icon circle">LB</span><span class="add-control-label">TL+B</span>';
    case 'comboRA':
      return '<span class="add-control-icon circle">RA</span><span class="add-control-label">TR+A</span>';
    case 'comboRB':
      return '<span class="add-control-icon circle">RB</span><span class="add-control-label">TR+B</span>';
    case 'quickLoad':
      return '<span class="add-control-icon square"><svg class="control-svg myboy-reference-icon quick-load-reference-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M5.25 12A7.5 7.5 0 1 1 7.93 17.75"></path><path d="M2.75 9.5 5.25 12l2.5-2.5"></path><path d="M12.75 8v4l2.75 1.75"></path></svg></span><span class="add-control-label">Quick load</span>';
    case 'quickSave':
      return '<span class="add-control-icon square"><svg class="control-svg myboy-reference-icon quick-save-reference-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M6.5 4.5h9.1l3.9 3.9v9.1q0 2-2 2h-11q-2 0-2-2v-11q0-2 2-2z"></path><path d="M8.5 4.5v4h6v-4"></path><path d="M8 19.5v-5h8v5"></path></svg></span><span class="add-control-label">Quick save</span>';
    case 'fastForward':
      return '<span class="add-control-icon square"><svg class="control-svg control-svg-fast myboy-reference-icon fast-forward-reference-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="m6.5 6.5 5.5 5.5-5.5 5.5"></path><path d="m12 6.5 5.5 5.5-5.5 5.5"></path></svg></span><span class="add-control-label">Fast forward</span>';
    case 'screenshot':
      return '<span class="add-control-icon square"><svg class="control-svg" viewBox="0 0 24 24" aria-hidden="true"><path d="M4.5 8.5a2 2 0 0 1 2-2h2l1.5-2h4l1.5 2h2a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-11a2 2 0 0 1-2-2z"></path><circle cx="12" cy="13" r="3.25"></circle></svg></span><span class="add-control-label">Screenshot</span>';
    default:
      return `<span class="add-control-icon circle">${label.slice(0, 2).toUpperCase()}</span><span class="add-control-label">${label}</span>`;
  }
}

