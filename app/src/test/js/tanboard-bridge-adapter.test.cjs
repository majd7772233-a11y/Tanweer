'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const adapterPath = path.resolve(__dirname, '../../main/assets/board/src/tanboard-bridge-adapter.js');
const adapterCode = fs.readFileSync(adapterPath, 'utf8');

function flushMicrotasks() {
  return new Promise((resolve) => setImmediate(resolve));
}

function createHarness(options = {}) {
  const acks = [];
  const resetEvents = [];
  const loadedEvents = [];
  const storageMap = new Map(Object.entries(options.localStorage || {}));
  const listeners = new Map();
  const warnings = [];
  const clearedCanvases = [];
  let nextTimerId = 1;
  const activeTimers = new Map();
  const capturedTimers = [];

  const localStorage = {
    getItem(k) {
      if (options.localStorageGetThrows) throw new Error('ls get failed');
      return storageMap.has(k) ? storageMap.get(k) : null;
    },
    setItem(k, v) {
      if (options.localStorageSilentDrop) return;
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
      } else if (evt.type === 'tanboard:snapshot-loaded') {
        loadedEvents.push(evt.detail);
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
    onSaveRequest() {},
    saveBoardStateAsync() { return true; },
    saveBoardState() { return true; }
  };

  const windowObj = {
    TanBoardHost: host,
    navigator: { onLine: true },
    location: { href: 'https://appassets.androidplatform.net/assets/board/index.html' },
    pages: options.pages !== undefined ? options.pages : [],
    currentPageIndex: options.currentPageIndex || 0,
    stateManager: options.stateManager || null,
    canvasManager: options.canvasManager || { render() {} },
    addEventListener() {},
    removeEventListener() {},
    dispatchEvent() {}
  };

  function scheduleTimer(fn, delay, isInterval) {
    const id = nextTimerId++;
    const entry = { id, fn, delay: Number(delay) || 0, isInterval, cancelled: false };
    activeTimers.set(id, entry);
    capturedTimers.push(entry);
    return id;
  }

  function cancelTimer(id) {
    const entry = activeTimers.get(id);
    if (entry) {
      entry.cancelled = true;
      activeTimers.delete(id);
    }
  }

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
    setTimeout(fn, delay) { return scheduleTimer(fn, delay, false); },
    clearTimeout(id) { cancelTimer(id); },
    setInterval(fn, delay) { return scheduleTimer(fn, delay, true); },
    clearInterval(id) { cancelTimer(id); },
    MutationObserver: function () { this.observe = function () {}; },
    WeakMap
  };

  windowObj.window = windowObj;
  windowObj.document = document;
  windowObj.localStorage = localStorage;

  vm.createContext(context);
  vm.runInContext(adapterCode, context, { filename: 'tanboard-bridge-adapter.js' });

  // Bootstrap host config so state.boardId reflects options.boardId immediately.
  if (document.readyState === 'loading') {
    document.dispatchEvent(makeEvent('DOMContentLoaded', {}));
  }

  return {
    window: windowObj,
    document,
    localStorage,
    acks,
    resetEvents,
    loadedEvents,
    warnings,
    clearedCanvases,
    activeTimers,
    capturedTimers,
    fireTimer(id) {
      const entry = activeTimers.get(id);
      if (!entry || entry.cancelled) return false;
      if (!entry.isInterval) {
        activeTimers.delete(id);
      }
      entry.fn();
      return true;
    },
    fireAllActiveTimers() {
      const ids = Array.from(activeTimers.keys());
      for (const id of ids) {
        const entry = activeTimers.get(id);
        if (entry && !entry.cancelled) {
          if (!entry.isInterval) activeTimers.delete(id);
          entry.fn();
        }
      }
    },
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
    backgroundPdfData: 'base64-pdf-a',
    sm: { objects: [{ id: 'shape-a1' }], selectedObject: { id: 'shape-a1' } },
    saveProjectState() {
      return JSON.stringify({
        objects: this.objects,
        pdfSlides: this.pdfSlides,
        currentSlideIndex: this.currentSlideIndex
      });
    },
    loadProjectState(raw) {
      const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
      if (Array.isArray(parsed)) {
        this.objects = parsed.slice();
        this.pdfSlides = [];
        this.currentSlideIndex = 0;
        return true;
      }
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

(async function runAllTests() {
  // TEST 1: clear() and reset() both throwing MUST return ok:false, lock saving, and NEVER emit ok:true ACK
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
    assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
    assert.ok(h.warnings.length >= 2, 'clear/reset failures must be logged');

    const saveLocked = await h.window.TanBoardBridge.saveBoard();
    assert.strictEqual(saveLocked.ok, false);
    assert.strictEqual(saveLocked.error, 'BOARD_SAVE_LOCKED');

    // Empty snapshot restore path must send ok:false ACK and preserve boardId
    h.acks.length = 0;
    const restored = h.window.TanBoardBridge.restoreSnapshot('{}', 'req-empty-fail', 'board-b');
    assert.strictEqual(restored, false);
    assert.strictEqual(h.acks.length, 1);
    assert.strictEqual(h.acks[0].ok, false);
    assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_CLEAR_FAILED');
    assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');

    // tanboard:reset-board event must send ok:false ACK
    h.acks.length = 0;
    h.emit('tanboard:reset-board', { requestId: 'evt-reset-fail', boardId: 'board-b' });
    assert.strictEqual(h.acks.length, 1);
    assert.strictEqual(h.acks[0].ok, false);
    assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_CLEAR_FAILED');
    assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');

    // tanboard:load-board reset:true event must send ok:false ACK
    h.acks.length = 0;
    h.emit('tanboard:load-board', { requestId: 'evt-load-reset-fail', boardId: 'board-b', reset: true });
    assert.strictEqual(h.acks.length, 1);
    assert.strictEqual(h.acks[0].ok, false);
    assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_CLEAR_FAILED');
    assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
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
    assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
  }

  // TEST 3: Non-empty objects or non-empty/broken undoStack/redoStack/non-array containers fail verification
  {
    const stubbornObjects = [{ id: 'stuck-a' }];
    const sm = {
      get objects() { return stubbornObjects; },
      set objects(_) {},
      pdfSlides: [],
      currentSlideIndex: 0
    };
    const h = createHarness({ boardId: 'board-a', stateManager: sm });

    const res = h.window.TanBoardBridge.resetBoard({ requestId: 'req-stuck' });
    assert.strictEqual(res.ok, false);
    assert.strictEqual(res.verifiedEmpty, false);
    assert.ok(res.remaining.includes('STATE_MANAGER_OBJECTS_NOT_EMPTY'));

    const ok = h.window.TanBoardBridge.restoreSnapshot('{}', 'req-stuck-empty', 'board-b');
    assert.strictEqual(ok, false);
    assert.strictEqual(h.acks[0].ok, false);
    assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_OBJECTS_NOT_EMPTY');
  }

  // TEST 3B: Stuck undoStack, non-array sm.sm.objects, and non-array window.pages fail verification
  {
    const stubbornUndo = [{ id: 'u-stuck' }];
    const hUndo = createHarness({
      boardId: 'board-a',
      stateManager: {
        objects: [],
        pdfSlides: [],
        currentSlideIndex: 0,
        get undoStack() { return stubbornUndo; },
        set undoStack(_) {}
      }
    });
    const resUndo = hUndo.window.TanBoardBridge.resetBoard({ requestId: 'req-undo-stuck' });
    assert.strictEqual(resUndo.ok, false);
    assert.ok(resUndo.remaining.includes('STATE_MANAGER_UNDO_NOT_EMPTY'));
    assert.strictEqual(hUndo.window.TanBoardBridge.getState().saveBlocked, true);

    const hBadShapes = createHarness({
      boardId: 'board-a',
      stateManager: {
        objects: [],
        pdfSlides: [],
        currentSlideIndex: 0,
        sm: { objects: { corrupt: true } }
      }
    });
    const resShapes = hBadShapes.window.TanBoardBridge.resetBoard({ requestId: 'req-bad-shapes' });
    assert.strictEqual(resShapes.ok, false);
    assert.ok(resShapes.errors.includes('SHAPES_MANAGER_OBJECTS_INVALID_TYPE'));
    assert.ok(resShapes.remaining.includes('SHAPES_MANAGER_OBJECTS_INVALID_TYPE'));

    const hBadPages = createHarness({
      boardId: 'board-a',
      pages: 'corrupted-not-array',
      stateManager: populatedStateManager()
    });
    const resPages = hBadPages.window.TanBoardBridge.resetBoard({ requestId: 'req-bad-pages' });
    assert.strictEqual(resPages.ok, false);
    assert.ok(resPages.errors.includes('WINDOW_PAGES_INVALID_TYPE'));
    assert.ok(resPages.remaining.includes('WINDOW_PAGES_INVALID_TYPE'));
  }

  // TEST 4: A -> invalid/corrupt schema & integer/wrapper payloads -> MUST NOT wipe A, MUST send ok:false, lock saves
  {
    const h = createHarness({
      boardId: 'board-a',
      localStorage: { tanboard_pages: '[{"id":"a"}]', boardState: '{"objects":[]}' },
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
      ['{"storageKey":"unknown_key","raw":"[]"}', 'INVALID_STORAGE_WRAPPER'],
      ['{"storageKey":"tanboard_pages","raw":"{invalid-json"}', 'INVALID_STORAGE_WRAPPER'],
      ['{"storageKey":"tanboard_pages","raw":""}', 'INVALID_STORAGE_WRAPPER'],
      ['{"storageKey":"tanboard_pages","raw":"null"}', 'INVALID_STORAGE_WRAPPER'],
      ['{"storageKey":"tanboard_pages","raw":"123"}', 'INVALID_STORAGE_WRAPPER'],
      ['{"storageKey":"boardState","raw":"{\\"unexpected\\":true}"}', 'INVALID_STORAGE_WRAPPER'],
      ['{"storageKey":"boardState","raw":"{\\"storageKey\\":\\"tanboard_pages\\",\\"raw\\":\\"[]\\"}"}', 'INVALID_STORAGE_WRAPPER'],
      ['{"pages":"bad"}', 'INVALID_FIELD_TYPE'],
      ['{"currentPageIndex":-1}', 'INVALID_FIELD_TYPE'],
      ['{"currentPageIndex":-1.0}', 'INVALID_FIELD_TYPE'],
      ['{"currentPageIndex":1.5}', 'INVALID_FIELD_TYPE'],
      ['{"currentPageIndex":2147483648}', 'INVALID_FIELD_TYPE'],
      ['{"currentSlideIndex":9007199254740992}', 'INVALID_FIELD_TYPE'],
      ['{"pages":[],"updatedAt":9007199254740992}', 'INVALID_FIELD_TYPE'],
      ['{"pages":[],"updatedAt":1.5}', 'INVALID_FIELD_TYPE'],
      ['{"pages":[],"version":1e30}', 'INVALID_FIELD_TYPE'],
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
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');

      // Board A MUST remain completely intact!
      assert.strictEqual(h.window.stateManager.objects.length, 1, `Board A objects wiped by ${payload}`);
      assert.strictEqual(h.window.stateManager.pdfSlides.length, 1, `Board A slides wiped by ${payload}`);
      assert.strictEqual(h.window.pages.length, 1, `Board A pages wiped by ${payload}`);
      assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]', `Board A localStorage wiped by ${payload}`);
    }

    // Explicit {} replacement cleans Board A completely, switches boardId, unlocks saves, and sends ok:true
    h.acks.length = 0;
    const resetOk = h.window.TanBoardBridge.restoreSnapshot('{}', 'replace-empty', 'board-b');
    assert.strictEqual(resetOk, true);
    assert.strictEqual(h.acks.length, 1);
    assert.strictEqual(h.acks[0].ok, true);
    assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-b');
    assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, false);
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

  // TEST 5: Real StateManager.saveProjectState() + whole-float integers (0.0, 1.0) pass strict validation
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
      pdfSlides: [{ id: 's1' }],
      currentSlideIndex: 0.0,
      updatedAt: 1700000000000,
      todoList: null,
      honorBoard: null,
      encouragementGames: null
    });

    const loaded = h.window.TanBoardBridge.restoreSnapshot(realSnapshot, 'req-real-1', 'board-real');
    assert.strictEqual(loaded, true);
    assert.strictEqual(h.acks.length, 1);
    assert.strictEqual(h.acks[0].ok, true);
    assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, false);
    assert.strictEqual(h.window.stateManager.objects.length, 1);
    assert.strictEqual(h.window.stateManager.objects[0].id, 'obj-new');
    assert.strictEqual(h.window.stateManager.sm.objects.length, 0, 'Previous board shapes must not leak');

    // Also test 1.0 via raw JSON text so IEEE float literal is verified directly
    h.acks.length = 0;
    const loadedFloatInt = h.window.TanBoardBridge.restoreSnapshot(
      '{"objects":[{"id":"obj-f"}],"pdfSlides":[{"id":"s1"},{"id":"s2"}],"currentSlideIndex":1.0}',
      'req-real-2',
      'board-real-2'
    );
    assert.strictEqual(loadedFloatInt, true);
    assert.strictEqual(h.acks[0].ok, true);
    assert.strictEqual(h.window.stateManager.currentSlideIndex, 1);
  }

  // TEST 6: A -> empty B transition leaves zero content leakage and emits ok:true
  {
    const h = createHarness({
      boardId: 'board-a',
      localStorage: {
        tanboard_pages: '[{"id":"a"}]',
        sapah_board_pages: '[{"id":"a-legacy"}]',
        boardState: '{"objects":[]}'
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
    assert.strictEqual(h.window.stateManager.backgroundPdfData, null);
    assert.strictEqual(h.window.stateManager.sm.objects.length, 0);
    assert.strictEqual(h.window.pages.length, 0);
    assert.strictEqual(h.window.currentPageIndex, 0);
    assert.strictEqual(h.localStorage.getItem('tanboard_pages'), null);
    assert.strictEqual(h.localStorage.getItem('sapah_board_pages'), null);
    assert.strictEqual(h.localStorage.getItem('boardState'), null);
    assert.strictEqual(h.window.TanBoardBridge.getPendingTimerCount(), 0);
    assert.ok(h.clearedCanvases.length >= 1, 'Canvas 2D context should be cleared');
  }

  // TEST 7: loadProjectState sync false, Promise.resolve(false), Promise.reject, partial load, and deserialize(false)
  // MUST emit ok:false ACK, lock saves, and rollback Board A intact!
  {
    const newBoardPayload = JSON.stringify({
      objects: [{ id: 'obj-b1', type: 'rect' }],
      pdfSlides: [],
      currentSlideIndex: 0
    });

    // 7A: Sync false
    {
      const sm = populatedStateManager({
        loadProjectState() { return false; }
      });
      const h = createHarness({ boardId: 'board-a', stateManager: sm, pages: [{ id: 'page-a' }], localStorage: { tanboard_pages: '[{"id":"a"}]' } });
      const ok = h.window.TanBoardBridge.restoreSnapshot(newBoardPayload, 'req-sync-false', 'board-b');
      assert.strictEqual(ok, false);
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'LOAD_PROJECT_STATE_RETURNED_FALSE');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
      assert.strictEqual(sm.objects[0].id, 'obj-a1');
      assert.strictEqual(sm.sm.objects[0].id, 'shape-a1');
      assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]');
      assert.strictEqual((await h.window.TanBoardBridge.saveBoard()).error, 'BOARD_SAVE_LOCKED');
    }

    // 7B: Async Promise.resolve(false)
    {
      const sm = populatedStateManager({
        loadProjectState() { return Promise.resolve(false); }
      });
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      h.window.TanBoardBridge.restoreSnapshot(newBoardPayload, 'req-promise-false', 'board-b');
      assert.strictEqual(h.acks.length, 0, 'Must not send premature ACK before promise settles');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true, 'Must stay locked while promise pending');
      await flushMicrotasks();
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'LOAD_PROJECT_STATE_RETURNED_FALSE');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
      assert.strictEqual(sm.objects[0].id, 'obj-a1');
    }

    // 7C: Async Promise.reject(...)
    {
      const sm = populatedStateManager({
        loadProjectState() { return Promise.reject(new Error('corrupt stream')); }
      });
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      h.window.TanBoardBridge.restoreSnapshot(newBoardPayload, 'req-promise-reject', 'board-b');
      await flushMicrotasks();
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'LOAD_PROJECT_STATE_FAILED');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
      assert.strictEqual(sm.objects[0].id, 'obj-a1');
    }

    // 7D: Partial load (loadProjectState returns true but doesn't actually restore expected objects)
    {
      const sm = populatedStateManager({
        loadProjectState() {
          this.objects = []; // Dropped expected object 'obj-b1'
          return true;
        }
      });
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      const ok = h.window.TanBoardBridge.restoreSnapshot(newBoardPayload, 'req-partial', 'board-b');
      assert.strictEqual(ok, false);
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'PARTIAL_RESTORE_OBJECTS_MISMATCH');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assert.strictEqual(sm.objects[0].id, 'obj-a1');
    }

    // 7E: deserialize() returning false MUST fail, lock saving, and rollback
    {
      const sm = populatedStateManager();
      delete sm.loadProjectState;
      sm.deserialize = function () { return false; };
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      const ok = h.window.TanBoardBridge.restoreSnapshot(newBoardPayload, 'req-deser-false', 'board-b');
      assert.strictEqual(ok, false);
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'DESERIALIZE_RETURNED_FALSE');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assert.strictEqual(sm.objects[0].id, 'obj-a1');
    }
  }

  // TEST 8: Storage Wrapper unwraps raw BEFORE loadProjectState, and verifies localStorage storage on fallback
  {
    let receivedRawArg = null;
    const sm = populatedStateManager({
      loadProjectState(arg) {
        receivedRawArg = arg;
        const parsed = typeof arg === 'string' ? JSON.parse(arg) : arg;
        this.objects = Array.isArray(parsed.objects) ? parsed.objects.slice() : [];
        this.pdfSlides = Array.isArray(parsed.pdfSlides) ? parsed.pdfSlides.slice() : [];
        return true;
      }
    });
    const innerJson = JSON.stringify({ objects: [{ id: 'wrapped-obj' }], pdfSlides: [] });
    const wrapperJson = JSON.stringify({ storageKey: 'boardState', raw: innerJson });
    const h = createHarness({ boardId: 'board-a', stateManager: sm });
    const ok = h.window.TanBoardBridge.restoreSnapshot(wrapperJson, 'req-wrap-sm', 'board-wrap');
    assert.strictEqual(ok, true);
    assert.strictEqual(receivedRawArg, innerJson, 'loadProjectState MUST receive unwrapped raw string, not wrapper');
    assert.strictEqual(h.acks[0].ok, true);
    assert.strictEqual(sm.objects[0].id, 'wrapped-obj');

    // Legacy localStorage path without stateManager: silent drop must fail verification
    const hSilentLs = createHarness({
      boardId: 'board-a',
      stateManager: null,
      localStorageSilentDrop: true
    });
    const lsFail = hSilentLs.window.TanBoardBridge.restoreSnapshot(
      JSON.stringify({ storageKey: 'tanboard_pages', raw: '[{"id":"p1"}]' }),
      'req-ls-drop',
      'board-ls'
    );
    assert.strictEqual(lsFail, false);
    assert.strictEqual(hSilentLs.acks[0].ok, false);
    assert.strictEqual(hSilentLs.acks[0].errorCode, 'STORAGE_VERIFICATION_FAILED');

    // captureBoardSnapshot skips corrupt localStorage entry
    const hCap = createHarness({
      boardId: 'board-a',
      stateManager: null,
      pages: null,
      localStorage: { tanboard_pages: '{corrupt-raw', boardState: '{"objects":[{"id":"good"}]}' }
    });
    const captured = hCap.window.TanBoardBridge.captureSnapshot();
    assert.deepStrictEqual(JSON.parse(JSON.stringify(captured)), {
      storageKey: 'boardState',
      raw: '{"objects":[{"id":"good"}]}'
    });
  }

  // TEST 9: Stale retry timer from Board A cannot overwrite Board B, and reset cleans up all timers
  {
    const h = createHarness({
      boardId: 'board-a',
      stateManager: null // forces boot retry interval
    });

    // Trigger load for Board A while stateManager is null -> retry timer scheduled
    const payloadA = JSON.stringify({ objects: [{ id: 'stale-a' }], pdfSlides: [] });
    const payloadB = JSON.stringify({ objects: [{ id: 'fresh-b' }], pdfSlides: [] });
    h.window.TanBoardBridge.restoreSnapshot(payloadA, 'req-a', 'board-a');
    assert.strictEqual(h.window.TanBoardBridge.getPendingTimerCount(), 1);
    const oldTimerEntry = h.capturedTimers.find((t) => t.delay === 200);
    assert.ok(oldTimerEntry, 'Expected retry timer to be scheduled');

    // Now stateManager becomes ready and host immediately switches to Board B
    h.window.stateManager = populatedStateManager();
    const okB = h.window.TanBoardBridge.restoreSnapshot(payloadB, 'req-b', 'board-b');
    assert.strictEqual(okB, true);
    assert.strictEqual(h.window.TanBoardBridge.getPendingTimerCount(), 0);
    assert.strictEqual(oldTimerEntry.cancelled, true, 'Old retry timer must be cancelled on board switch');

    // Even if an old timer callback somehow ran manually, epoch guard MUST ignore it completely!
    h.acks.length = 0;
    oldTimerEntry.fn();
    assert.strictEqual(h.acks.length, 0);
    assert.strictEqual(h.window.stateManager.objects[0].id, 'fresh-b');
    assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-b');
  }

  // TEST 10: tanboard:load-board event with invalid snapshot MUST NOT mutate state.boardId before validation
  {
    const h = createHarness({
      boardId: 'board-a',
      stateManager: populatedStateManager()
    });
    h.emit('tanboard:load-board', {
      requestId: 'req-bad-evt',
      boardId: 'board-b',
      snapshotJson: '{corrupt-json'
    });
    assert.strictEqual(h.acks.length, 1);
    assert.strictEqual(h.acks[0].ok, false);
    assert.strictEqual(h.acks[0].errorCode, 'INVALID_JSON');
    assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
    assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
    assert.strictEqual(h.window.stateManager.objects[0].id, 'obj-a1');
  }

  console.log('TANBOARD_JS_REGRESSION_TESTS_OK: 10/10 scenario groups passed');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
