'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const adapterPath = path.resolve(__dirname, '../../main/assets/board/src/tanboard-bridge-adapter.js');
const adapterCode = fs.readFileSync(adapterPath, 'utf8');

function createHarness(options = {}) {
  const acks = [];
  const resetEvents = [];
  const storageMap = new Map(Object.entries(options.localStorage || {}));
  const listeners = new Map();
  const warnings = [];
  const clearedCanvases = [];

  const localStorage = {
    getItem(k) {
      if (options.localStorageGetThrows) throw new Error('ls get failed');
      return storageMap.has(k) ? storageMap.get(k) : null;
    },
    setItem(k, v) {
      storageMap.set(k, String(v));
    },
    removeItem(k) {
      if (options.localStorageRemoveThrows) throw new Error('ls remove failed');
      storageMap.delete(k);
    },
    _dump() {
      return Object.fromEntries(storageMap.entries());
    }
  };

  function makeEvent(type, detail) {
    return { type, detail: detail || {} };
  }

  class FakeCustomEvent {
    constructor(type, init) {
      this.type = type;
      this.detail = init && init.detail;
    }
  }

  const document = {
    readyState: 'loading',
    documentElement: {
      style: { setProperty() {}, removeProperty() {} },
      setAttribute() {},
      getAttribute() { return ''; },
      classList: { add() {}, remove() {}, toggle() {} }
    },
    body: {
      appendChild() {},
      removeChild() {},
      classList: { add() {}, remove() {}, toggle() {} }
    },
    head: { appendChild() {} },
    getElementById() { return null; },
    querySelector() { return null; },
    querySelectorAll(sel) {
      if (typeof sel === 'string' && sel.includes('canvas')) {
        return [{
          width: 800,
          height: 600,
          getContext() {
            return {
              clearRect(x, y, w, h) {
                clearedCanvases.push({ x, y, w, h });
              }
            };
          }
        }];
      }
      return [];
    },
    createElement() {
      return {
        id: '',
        style: { setProperty() {} },
        setAttribute() {},
        appendChild() {},
        addEventListener() {},
        classList: { add() {}, remove() {}, toggle() {} }
      };
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    dispatchEvent(evt) {
      if (evt.type === 'tanboard:board-reset') {
        resetEvents.push(evt.detail);
      }
      const list = listeners.get(evt.type) || [];
      for (const fn of list) fn(evt);
    }
  };

  const host = {
    getSessionContext() {
      return JSON.stringify({ boardId: options.boardId || 'board-a', language: 'ar', role: 'TEACHER', readOnly: false });
    },
    onBoardLoadAck(requestId, boardId, ok, errorCode) {
      acks.push({ requestId, boardId, ok, errorCode });
    },
    onSaveRequest() {}
  };

  const windowObj = {
    TanBoardHost: host,
    navigator: { onLine: true },
    location: { href: 'https://appassets.androidplatform.net/assets/board/index.html' },
    pages: options.pages ? options.pages.slice() : [],
    currentPageIndex: options.currentPageIndex || 0,
    stateManager: options.stateManager || null,
    canvasManager: options.canvasManager || { render() {} },
    addEventListener() {},
    removeEventListener() {},
    dispatchEvent() {}
  };

  const context = {
    window: windowObj,
    document,
    localStorage,
    CustomEvent: FakeCustomEvent,
    navigator: windowObj.navigator,
    console: {
      log() {},
      warn(...args) { warnings.push(args.join(' ')); },
      error(...args) { warnings.push(args.join(' ')); }
    },
    setTimeout(fn) { return { cleared: false, fn }; },
    clearTimeout() {},
    setInterval(fn) { return { cleared: false, fn }; },
    clearInterval() {},
    MutationObserver: function () { this.observe = function () {}; },
    WeakMap
  };

  windowObj.window = windowObj;
  windowObj.document = document;
  windowObj.localStorage = localStorage;

  vm.createContext(context);
  vm.runInContext(adapterCode, context, { filename: 'tanboard-bridge-adapter.js' });

  return {
    window: windowObj,
    document,
    localStorage,
    acks,
    resetEvents,
    warnings,
    clearedCanvases,
    emit(type, detail) {
      document.dispatchEvent(makeEvent(type, detail));
    }
  };
}

// Helper for Board A populated state
function populatedStateManager(overrides = {}) {
  return Object.assign({
    objects: [{ id: 'obj-a1', type: 'stroke' }],
    pdfSlides: [{ id: 'slide-a1', pageIndex: 0 }],
    currentSlideIndex: 2,
    undoStack: [{ id: 'u1' }],
    redoStack: [{ id: 'r1' }],
    history: [{ id: 'h1' }],
    selectedObject: { id: 'obj-a1' },
    sm: { objects: [{ id: 'shape-a1' }] },
    loadProjectState(raw) {
      const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
      this.objects = Array.isArray(parsed.objects) ? parsed.objects.slice() : [];
      this.pdfSlides = Array.isArray(parsed.pdfSlides) ? parsed.pdfSlides.slice() : [];
      this.currentSlideIndex = typeof parsed.currentSlideIndex === 'number' ? parsed.currentSlideIndex : 0;
      return true;
    },
    clear() {
      this.objects = [];
      this.pdfSlides = [];
      this.currentSlideIndex = 0;
    },
    reset() {
      this.clear();
    },
    notify() {}
  }, overrides);
}

// TEST 1: clear() and reset() both throwing MUST return ok:false and NEVER emit ok:true ACK
{
  const h = createHarness({
    boardId: 'board-a',
    localStorage: { tanboard_pages: '[{"id":"a"}]' },
    stateManager: populatedStateManager({
      clear() { throw new Error('clear boom'); },
      reset() { throw new Error('reset boom'); }
    })
  });

  const resetRes = h.window.TanBoardBridge.resetBoard({ requestId: 'r-fail-1' });
  assert.strictEqual(resetRes.ok, false);
  assert.strictEqual(resetRes.error, 'STATE_MANAGER_CLEAR_FAILED');
  assert.ok(resetRes.errors.includes('STATE_MANAGER_CLEAR_FAILED'));
  assert.ok(resetRes.errors.includes('STATE_MANAGER_RESET_FAILED'));
  assert.ok(h.warnings.length >= 2, 'clear/reset failures must be logged');

  // Empty snapshot restore path must send ok:false ACK
  h.acks.length = 0;
  const restored = h.window.TanBoardBridge.restoreSnapshot('{}', 'req-empty-fail', 'board-b');
  assert.strictEqual(restored, false);
  assert.strictEqual(h.acks.length, 1);
  assert.strictEqual(h.acks[0].ok, false);
  assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_CLEAR_FAILED');

  // tanboard:reset-board event must send ok:false ACK
  h.acks.length = 0;
  h.emit('tanboard:reset-board', { requestId: 'evt-reset-fail', boardId: 'board-b' });
  assert.strictEqual(h.acks.length, 1);
  assert.strictEqual(h.acks[0].ok, false);
  assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_CLEAR_FAILED');

  // tanboard:load-board reset:true event must send ok:false ACK
  h.acks.length = 0;
  h.emit('tanboard:load-board', { requestId: 'evt-load-reset-fail', boardId: 'board-b', reset: true });
  assert.strictEqual(h.acks.length, 1);
  assert.strictEqual(h.acks[0].ok, false);
  assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_CLEAR_FAILED');
}

// TEST 2: localStorage.removeItem throwing MUST return ok:false and NEVER emit ok:true ACK
{
  const h = createHarness({
    boardId: 'board-a',
    localStorage: { tanboard_pages: '[{"id":"a"}]' },
    localStorageRemoveThrows: true,
    stateManager: populatedStateManager()
  });

  const restored = h.window.TanBoardBridge.restoreSnapshot('{}', 'req-ls-fail', 'board-b');
  assert.strictEqual(restored, false);
  assert.strictEqual(h.acks.length, 1);
  assert.strictEqual(h.acks[0].ok, false);
  assert.strictEqual(h.acks[0].errorCode, 'LOCAL_STORAGE_CLEAR_FAILED');
}

// TEST 3: Non-empty objects surviving clear (verification failure) MUST block success ACK
{
  const stubbornObjects = [{ id: 'stuck-a' }];
  const sm = {
    get objects() { return stubbornObjects; },
    set objects(_) { /* silently refuses to clear */ },
    pdfSlides: [],
    currentSlideIndex: 0
  };
  const h = createHarness({
    boardId: 'board-a',
    stateManager: sm
  });

  const res = h.window.TanBoardBridge.resetBoard({ requestId: 'req-stuck' });
  assert.strictEqual(res.ok, false);
  assert.strictEqual(res.verifiedEmpty, false);
  assert.ok(res.remaining.includes('STATE_MANAGER_OBJECTS_NOT_EMPTY'));

  const ok = h.window.TanBoardBridge.restoreSnapshot('{}', 'req-stuck-empty', 'board-b');
  assert.strictEqual(ok, false);
  assert.strictEqual(h.acks[0].ok, false);
  assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_OBJECTS_NOT_EMPTY');
}

// TEST 4: A -> invalid/corrupt schema payloads -> MUST NOT wipe A, MUST send ok:false; then explicit {} resets A cleanly
{
  const h = createHarness({
    boardId: 'board-a',
    localStorage: { tanboard_pages: '[{"id":"a"}]', boardState: '{"a":1}' },
    pages: [{ id: 'page-a' }],
    currentPageIndex: 1,
    stateManager: populatedStateManager()
  });

  const invalidCases = [
    ['{"unexpected":true}', 'UNKNOWN_FIELD'],
    ['{"pages":null}', 'NULL_FIELD'],
    ['{"objects":null}', 'NULL_FIELD'],
    ['{"storageKey":"tanboard_pages"}', 'INVALID_STORAGE_WRAPPER'],
    ['{"raw":"[]"}', 'INVALID_STORAGE_WRAPPER'],
    ['{"storageKey":"   ","raw":"[]"}', 'INVALID_STORAGE_WRAPPER'],
    ['{"pages":"bad"}', 'INVALID_FIELD_TYPE'],
    ['{"currentPageIndex":-1}', 'INVALID_FIELD_TYPE'],
    ['{"currentPageIndex":1.5}', 'INVALID_FIELD_TYPE'],
    ['{"version":"1.0.0"}', 'MISSING_STRUCTURAL_KEY'],
    ['{"background":123}', 'INVALID_FIELD_TYPE'],
    ['{broken', 'INVALID_JSON'],
    ['null', 'NULL_SNAPSHOT']
  ];

  for (let i = 0; i < invalidCases.length; i++) {
    const [payload, expectedError] = invalidCases[i];
    h.acks.length = 0;
    const result = h.window.TanBoardBridge.restoreSnapshot(payload, 'bad-' + i, 'board-b');
    assert.strictEqual(result, false, `Expected failure for ${payload}`);
    assert.strictEqual(h.acks.length, 1);
    assert.strictEqual(h.acks[0].ok, false);
    assert.strictEqual(h.acks[0].errorCode, expectedError, `Wrong error for ${payload}`);

    // Board A MUST remain completely intact!
    assert.strictEqual(h.window.stateManager.objects.length, 1, `Board A objects wiped by ${payload}`);
    assert.strictEqual(h.window.stateManager.pdfSlides.length, 1, `Board A slides wiped by ${payload}`);
    assert.strictEqual(h.window.pages.length, 1, `Board A pages wiped by ${payload}`);
    assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]', `Board A localStorage wiped by ${payload}`);
  }

  // Explicit {} replacement cleans Board A completely and sends ok:true
  h.acks.length = 0;
  const resetOk = h.window.TanBoardBridge.restoreSnapshot('{}', 'replace-empty', 'board-b');
  assert.strictEqual(resetOk, true);
  assert.strictEqual(h.acks.length, 1);
  assert.strictEqual(h.acks[0].ok, true);
  assert.strictEqual(h.window.stateManager.objects.length, 0);
  assert.strictEqual(h.window.stateManager.pdfSlides.length, 0);
  assert.strictEqual(h.window.stateManager.currentSlideIndex, 0);
  assert.strictEqual(h.window.stateManager.sm.objects.length, 0);
  assert.strictEqual(h.window.pages.length, 0);
  assert.strictEqual(h.window.currentPageIndex, 0);
  assert.strictEqual(h.localStorage.getItem('tanboard_pages'), null);
  assert.strictEqual(h.localStorage.getItem('sapah_board_pages'), null);
  assert.strictEqual(h.localStorage.getItem('boardState'), null);
}

// TEST 5: Real StateManager.saveProjectState() payload with nullable fields passes strict validation
{
  const h = createHarness({
    boardId: 'board-a',
    stateManager: populatedStateManager()
  });

  const realSnapshot = JSON.stringify({
    version: '1.0.0',
    viewport: { zoom: 1, panX: 0, panY: 0 },
    background: { type: 'white', customBgColor: '#ffffff', layoutLines: 'none', gridSize: 40 },
    backgroundPdfData: null,
    objects: [{ id: 'obj-new', type: 'pen' }],
    pdfSlides: [],
    currentSlideIndex: 0,
    todoList: null,
    honorBoard: null,
    encouragementGames: null
  });

  const loaded = h.window.TanBoardBridge.restoreSnapshot(realSnapshot, 'req-real-1', 'board-real');
  assert.strictEqual(loaded, true);
  assert.strictEqual(h.acks.length, 1);
  assert.strictEqual(h.acks[0].ok, true);
  assert.strictEqual(h.window.stateManager.objects.length, 1);
  assert.strictEqual(h.window.stateManager.objects[0].id, 'obj-new');
  assert.strictEqual(h.window.stateManager.sm.objects.length, 0, 'Previous board shapes must not leak');
}

// TEST 6: A -> empty B transition leaves zero content leakage and emits ok:true
{
  const h = createHarness({
    boardId: 'board-a',
    localStorage: {
      tanboard_pages: '[{"id":"a"}]',
      sapah_board_pages: '[{"id":"a-legacy"}]',
      boardState: '{"dirty":true}'
    },
    pages: [{ id: 'page-a' }],
    currentPageIndex: 3,
    stateManager: populatedStateManager()
  });

  const ok = h.window.TanBoardBridge.restoreSnapshot('{}', 'req-empty-b', 'board-b');
  assert.strictEqual(ok, true);
  assert.strictEqual(h.acks.length, 1);
  assert.strictEqual(h.acks[0].ok, true);
  assert.strictEqual(h.acks[0].boardId, 'board-b');
  assert.strictEqual(h.window.stateManager.objects.length, 0);
  assert.strictEqual(h.window.stateManager.pdfSlides.length, 0);
  assert.strictEqual(h.window.stateManager.currentSlideIndex, 0);
  assert.strictEqual(h.window.stateManager.undoStack.length, 0);
  assert.strictEqual(h.window.stateManager.redoStack.length, 0);
  assert.strictEqual(h.window.stateManager.history.length, 0);
  assert.strictEqual(h.window.stateManager.selectedObject, null);
  assert.strictEqual(h.window.stateManager.sm.objects.length, 0);
  assert.strictEqual(h.window.pages.length, 0);
  assert.strictEqual(h.window.currentPageIndex, 0);
  assert.strictEqual(h.localStorage.getItem('tanboard_pages'), null);
  assert.strictEqual(h.localStorage.getItem('sapah_board_pages'), null);
  assert.strictEqual(h.localStorage.getItem('boardState'), null);
  assert.ok(h.clearedCanvases.length >= 1, 'Canvas 2D context should be cleared');
}

console.log('TANBOARD_JS_REGRESSION_TESTS_OK: 6/6 scenarios passed');
