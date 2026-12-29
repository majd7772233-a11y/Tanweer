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
  const rollbackFailedEvents = [];
  const storageMap = new Map(Object.entries(options.localStorage || {}));
  const listeners = new Map();
  const warnings = [];
  const clearedCanvases = [];
  let nextTimerId = 1;
  let removeCallCount = 0;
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
      removeCallCount++;
      if (options.localStorageRemoveThrows) throw new Error('ls remove failed');
      if (typeof options.localStorageRemoveThrowsAfter === 'number' &&
          removeCallCount > options.localStorageRemoveThrowsAfter) {
        throw new Error('ls partial remove failed');
      }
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
      } else if (evt.type === 'tanboard:rollback-failed') {
        rollbackFailedEvents.push(evt.detail);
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
    rollbackFailedEvents,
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

  // Helper for rich Board A state with extra StateManager fields, cm, and pdfDoc
  function richBoardAStateManager(overrides = {}) {
    const fakePdfDoc = { numPages: 5, id: 'pdf-doc-a' };
    return Object.assign({
      objects: [{ id: 'obj-a1', type: 'text', text: 'Alpha', x: 10, y: 20 }],
      pdfSlides: [{ id: 'slide-a1', pageIndex: 0, title: 'Cover A' }],
      currentSlideIndex: 2,
      undoStack: [{ id: 'u1' }],
      redoStack: [{ id: 'r1' }],
      history: [{ id: 'h1' }],
      selectedObject: { id: 'obj-a1' },
      backgroundPdfData: 'base64-pdf-a',
      viewport: { zoom: 1.5, panX: 40, panY: -25 },
      background: { type: 'grid', customBgColor: '#102030', layoutLines: 'grid', gridSize: 32 },
      todoList: { items: [{ id: 't1', done: false, label: 'Homework' }] },
      honorBoard: { students: ['Sara', 'Ali'] },
      encouragementGames: { score: 77, activeGame: 'stars' },
      customField: { nested: { flag: true, values: [1, 2, 3] } },
      pdfDoc: fakePdfDoc,
      sm: { objects: [{ id: 'shape-a1', x: 5 }], selectedObject: { id: 'shape-a1' } },
      cm: { zoom: 1.5, panX: 40, panY: -25, bgType: 'grid', customBgColor: '#102030', layoutLines: 'grid', gridSize: 32 },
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
        if (parsed.viewport) this.viewport = JSON.parse(JSON.stringify(parsed.viewport));
        if (parsed.background !== undefined) this.background = JSON.parse(JSON.stringify(parsed.background));
        if (parsed.todoList !== undefined) this.todoList = JSON.parse(JSON.stringify(parsed.todoList));
        if (parsed.honorBoard !== undefined) this.honorBoard = JSON.parse(JSON.stringify(parsed.honorBoard));
        if (parsed.encouragementGames !== undefined) this.encouragementGames = JSON.parse(JSON.stringify(parsed.encouragementGames));
        return true;
      },
      clear() {
        this.objects = [];
        this.pdfSlides = [];
        this.currentSlideIndex = 0;
        this.viewport = { zoom: 1, panX: 0, panY: 0 };
        this.background = { type: 'white' };
        this.todoList = null;
        this.honorBoard = null;
        this.encouragementGames = null;
        this.customField = null;
        this.pdfDoc = null;
      },
      reset() {
        this.clear();
      },
      notify() {}
    }, overrides);
  }

  function assertRichBoardARestored(sm, origPdfRef, contextLabel) {
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.objects)), [{ id: 'obj-a1', type: 'text', text: 'Alpha', x: 10, y: 20 }], `${contextLabel}: objects`);
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.pdfSlides)), [{ id: 'slide-a1', pageIndex: 0, title: 'Cover A' }], `${contextLabel}: pdfSlides`);
    assert.strictEqual(sm.currentSlideIndex, 2, `${contextLabel}: currentSlideIndex`);
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.viewport)), { zoom: 1.5, panX: 40, panY: -25 }, `${contextLabel}: viewport`);
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.background)), { type: 'grid', customBgColor: '#102030', layoutLines: 'grid', gridSize: 32 }, `${contextLabel}: background`);
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.todoList)), { items: [{ id: 't1', done: false, label: 'Homework' }] }, `${contextLabel}: todoList`);
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.honorBoard)), { students: ['Sara', 'Ali'] }, `${contextLabel}: honorBoard`);
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.encouragementGames)), { score: 77, activeGame: 'stars' }, `${contextLabel}: encouragementGames`);
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.customField)), { nested: { flag: true, values: [1, 2, 3] } }, `${contextLabel}: customField`);
    assert.strictEqual(sm.backgroundPdfData, 'base64-pdf-a', `${contextLabel}: backgroundPdfData`);
    assert.strictEqual(sm.pdfDoc, origPdfRef, `${contextLabel}: pdfDoc ref`);
    assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.sm.objects)), [{ id: 'shape-a1', x: 5 }], `${contextLabel}: sm.objects`);
    assert.strictEqual(sm.cm.zoom, 1.5, `${contextLabel}: cm.zoom`);
    assert.strictEqual(sm.cm.bgType, 'grid', `${contextLabel}: cm.bgType`);
  }

  // TEST 11 (P1.1): Reset failure rolls back FULL Board A content across ALL 3 entry paths
  {
    // 11A: clear() wipes data then throws on empty `{}` snapshot
    {
      const sm = richBoardAStateManager({
        clear() {
          this.objects = [];
          this.pdfSlides = [];
          this.todoList = null;
          throw new Error('partial clear boom');
        },
        reset() {
          throw new Error('reset boom too');
        }
      });
      const origPdf = sm.pdfDoc;
      const h = createHarness({
        boardId: 'board-a',
        pages: [{ id: 'page-a', text: 'Keep A' }],
        localStorage: { tanboard_pages: '[{"id":"a"}]', boardState: '{"objects":[{"id":"a"}]}' },
        stateManager: sm
      });
      const ok = h.window.TanBoardBridge.restoreSnapshot('{}', 'r11a', 'board-b');
      assert.strictEqual(ok, false);
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_CLEAR_FAILED');
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assertRichBoardARestored(sm, origPdf, '11A');
      assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]');
      assert.deepStrictEqual(JSON.parse(JSON.stringify(h.window.pages)), [{ id: 'page-a', text: 'Keep A' }]);
    }

    // 11B: reset() fails after partial clear on tanboard:reset-board event
    {
      const sm = richBoardAStateManager({
        clear: undefined,
        reset() {
          this.objects = [];
          this.honorBoard = null;
          this.customField = null;
          throw new Error('partial reset boom');
        }
      });
      const origPdf = sm.pdfDoc;
      const h = createHarness({
        boardId: 'board-a',
        localStorage: { tanboard_pages: '[{"id":"a"}]' },
        stateManager: sm
      });
      h.emit('tanboard:reset-board', { requestId: 'r11b', boardId: 'board-b' });
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_RESET_FAILED');
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assertRichBoardARestored(sm, origPdf, '11B');
      assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]');
    }

    // 11C: localStorage.removeItem() throws after deleting earlier keys on tanboard:load-board(reset:true)
    {
      const sm = richBoardAStateManager();
      const origPdf = sm.pdfDoc;
      const h = createHarness({
        boardId: 'board-a',
        localStorage: {
          tanboard_pages: '[{"id":"a"}]',
          sapah_board_pages: '[{"id":"a-leg"}]',
          boardState: '{"objects":[{"id":"a"}]}'
        },
        localStorageRemoveThrowsAfter: 1,
        stateManager: sm
      });
      h.emit('tanboard:load-board', { requestId: 'r11c', boardId: 'board-b', reset: true });
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'LOCAL_STORAGE_CLEAR_FAILED');
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assertRichBoardARestored(sm, origPdf, '11C');
      assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]');
      assert.strictEqual(h.localStorage.getItem('sapah_board_pages'), '[{"id":"a-leg"}]');
      assert.strictEqual(h.localStorage.getItem('boardState'), '{"objects":[{"id":"a"}]}');
    }

    // 11D: Verification fails after partial wipe -> all wiped properties are restored
    {
      let stuckObjs = [{ id: 'stuck-a', type: 'stroke' }];
      const sm = richBoardAStateManager({
        clear() {
          this.pdfSlides = [];
          this.todoList = null;
          this.customField = null;
        }
      });
      Object.defineProperty(sm, 'objects', {
        get() { return stuckObjs; },
        set(_) { /* stubborn setter ignores clear */ },
        enumerable: true,
        configurable: true
      });
      const origPdf = sm.pdfDoc;
      const h = createHarness({
        boardId: 'board-a',
        localStorage: { tanboard_pages: '[{"id":"a"}]' },
        stateManager: sm
      });
      const ok = h.window.TanBoardBridge.restoreSnapshot('{}', 'r11d', 'board-b');
      assert.strictEqual(ok, false);
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_OBJECTS_NOT_EMPTY');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.pdfSlides)), [{ id: 'slide-a1', pageIndex: 0, title: 'Cover A' }]);
      assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.todoList)), { items: [{ id: 't1', done: false, label: 'Homework' }] });
      assert.strictEqual(sm.pdfDoc, origPdf);
      assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]');
    }

    // 11E: Rollback itself fails -> emits explicit ROLLBACK_FAILED ACK & tanboard:rollback-failed event, keeps saveBlocked=true
    {
      let wipedOnce = false;
      let lockedVal = [{ id: 'slide-a1', pageIndex: 0 }];
      const sm = richBoardAStateManager({
        clear() {
          wipedOnce = true;
          throw new Error('clear wiped then failed');
        },
        reset() {
          throw new Error('reset failed');
        }
      });
      Object.defineProperty(sm, 'pdfSlides', {
        get() { return wipedOnce ? [] : lockedVal; },
        set(_) { /* silently refuses restore after wipe */ },
        enumerable: true,
        configurable: true
      });
      const h = createHarness({
        boardId: 'board-a',
        stateManager: sm
      });
      const ok = h.window.TanBoardBridge.restoreSnapshot('{}', 'r11e', 'board-b');
      assert.strictEqual(ok, false);
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].ok, false);
      assert.ok(h.acks[0].errorCode.startsWith('ROLLBACK_FAILED:'), `Expected ROLLBACK_FAILED prefix, got ${h.acks[0].errorCode}`);
      assert.strictEqual(h.rollbackFailedEvents.length, 1);
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
    }
  }

  // TEST 12 (P1.2): Concurrent async Restore/Reset race & validation-first + single ACK guarantee
  {
    const boardBPayload = JSON.stringify({ objects: [{ id: 'obj-b1', type: 'pen', text: 'B' }], pdfSlides: [] });
    const boardCPayload = JSON.stringify({ objects: [{ id: 'obj-c1', type: 'pen', text: 'C' }], pdfSlides: [] });

    // 12A: A -> B pending -> C invalid -> reject B -> A fully preserved, C gets fail ACK without breaking B
    {
      let rejectB;
      const sm = richBoardAStateManager({
        loadProjectState() {
          return new Promise((_, reject) => { rejectB = reject; });
        }
      });
      const origPdf = sm.pdfDoc;
      const h = createHarness({
        boardId: 'board-a',
        localStorage: { tanboard_pages: '[{"id":"a"}]' },
        stateManager: sm
      });
      h.window.TanBoardBridge.restoreSnapshot(boardBPayload, 'req-b-12a', 'board-b');
      assert.strictEqual(h.acks.length, 0);

      // Invalid C arrives while B is pending
      const cRes = h.window.TanBoardBridge.restoreSnapshot('{broken-c', 'req-c-bad-12a', 'board-c');
      assert.strictEqual(cRes, false);
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].requestId, 'req-c-bad-12a');
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'INVALID_JSON');

      // Now B fails -> MUST still roll back original Board A cleanly!
      rejectB(new Error('B failed'));
      await flushMicrotasks();
      assert.strictEqual(h.acks.length, 2);
      assert.strictEqual(h.acks[1].requestId, 'req-b-12a');
      assert.strictEqual(h.acks[1].ok, false);
      assert.strictEqual(h.acks[1].errorCode, 'LOAD_PROJECT_STATE_FAILED');
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assertRichBoardARestored(sm, origPdf, '12A');
      assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]');
    }

    // 12B: A -> B pending -> C valid -> resolve B late -> B superseded, C runs after B settles & wins cleanly
    {
      let resolveB;
      const cancelCalls = [];
      let callCount = 0;
      const sm = richBoardAStateManager({
        cancelLoad(reqId) { cancelCalls.push(reqId); },
        loadProjectState(raw) {
          callCount++;
          const parsed = JSON.parse(raw);
          if (callCount === 1) {
            return new Promise((resolve) => {
              resolveB = () => {
                // Simulate B mutating state right before resolving!
                this.objects = [{ id: 'stale-b', type: 'pen', text: 'B-mutated' }];
                this.pdfSlides = [];
                resolve(true);
              };
            });
          }
          this.objects = parsed.objects.slice();
          this.pdfSlides = parsed.pdfSlides.slice();
          return true;
        }
      });
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      h.window.TanBoardBridge.restoreSnapshot(boardBPayload, 'req-b-12b', 'board-b');
      h.window.TanBoardBridge.restoreSnapshot(boardCPayload, 'req-c-12b', 'board-c');

      assert.deepStrictEqual(cancelCalls, ['req-b-12b']);
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].requestId, 'req-b-12b');
      assert.strictEqual(h.acks[0].ok, false);
      assert.strictEqual(h.acks[0].errorCode, 'LOAD_SUPERSEDED');

      resolveB();
      await flushMicrotasks();
      assert.strictEqual(h.acks.length, 2);
      assert.strictEqual(h.acks[1].requestId, 'req-c-12b');
      assert.strictEqual(h.acks[1].ok, true);
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-c');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, false);
      assert.deepStrictEqual(JSON.parse(JSON.stringify(sm.objects)), [{ id: 'obj-c1', type: 'pen', text: 'C' }]);
    }

    // 12C: A -> B pending -> tanboard:reset-board (succeeds after B settles)
    {
      let resolveB;
      const sm = richBoardAStateManager({
        loadProjectState() {
          return new Promise((resolve) => {
            resolveB = () => {
              this.objects = [{ id: 'b-late' }];
              resolve(true);
            };
          });
        }
      });
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      h.window.TanBoardBridge.restoreSnapshot(boardBPayload, 'req-b-12c', 'board-b');
      h.emit('tanboard:reset-board', { requestId: 'req-reset-12c', boardId: 'board-empty' });
      assert.strictEqual(h.acks.length, 1);
      assert.strictEqual(h.acks[0].errorCode, 'LOAD_SUPERSEDED');

      resolveB();
      await flushMicrotasks();
      assert.strictEqual(h.acks.length, 2);
      assert.strictEqual(h.acks[1].requestId, 'req-reset-12c');
      assert.strictEqual(h.acks[1].ok, true);
      assert.strictEqual(sm.objects.length, 0);
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-empty');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, false);
    }

    // 12D: A -> B pending -> tanboard:load-board(reset:true) where reset fails -> rolls back ORIGINAL Board A!
    {
      let resolveB;
      let clearCalls = 0;
      const sm = richBoardAStateManager({
        clear() {
          clearCalls++;
          this.objects = [];
          this.pdfSlides = [];
          this.todoList = null;
          if (clearCalls >= 2) {
            throw new Error('queued reset failed');
          }
        },
        reset() {
          throw new Error('reset fallback failed');
        },
        loadProjectState() {
          return new Promise((resolve) => {
            resolveB = () => resolve(true);
          });
        }
      });
      const origPdf = sm.pdfDoc;
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      h.window.TanBoardBridge.restoreSnapshot(boardBPayload, 'req-b-12d', 'board-b');
      h.emit('tanboard:load-board', { requestId: 'req-reset-12d', boardId: 'board-empty', reset: true });
      resolveB();
      await flushMicrotasks();
      assert.strictEqual(h.acks.length, 2);
      assert.strictEqual(h.acks[0].requestId, 'req-b-12d');
      assert.strictEqual(h.acks[0].errorCode, 'LOAD_SUPERSEDED');
      assert.strictEqual(h.acks[1].requestId, 'req-reset-12d');
      assert.strictEqual(h.acks[1].ok, false);
      assert.strictEqual(h.acks[1].errorCode, 'STATE_MANAGER_CLEAR_FAILED');
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a');
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true);
      assertRichBoardARestored(sm, origPdf, '12D');
    }

    // 12E: A -> B pending -> C valid fails -> original Board A restored & single ACK per request
    {
      let resolveB;
      let call = 0;
      const sm = richBoardAStateManager({
        loadProjectState() {
          call++;
          if (call === 1) {
            return new Promise((resolve) => { resolveB = () => resolve(true); });
          }
          return false;
        }
      });
      const origPdf = sm.pdfDoc;
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      h.window.TanBoardBridge.restoreSnapshot(boardBPayload, 'req-b-12e', 'board-b');
      h.window.TanBoardBridge.restoreSnapshot(boardCPayload, 'req-c-12e', 'board-c');
      resolveB();
      await flushMicrotasks();
      assert.strictEqual(h.acks.length, 2);
      assert.strictEqual(h.acks[0].requestId, 'req-b-12e');
      assert.strictEqual(h.acks[0].errorCode, 'LOAD_SUPERSEDED');
      assert.strictEqual(h.acks[1].requestId, 'req-c-12e');
      assert.strictEqual(h.acks[1].ok, false);
      assert.strictEqual(h.acks[1].errorCode, 'LOAD_PROJECT_STATE_RETURNED_FALSE');
      assertRichBoardARestored(sm, origPdf, '12E');
    }
  }

  // TEST 13 (P1.3): Independent full rollback restores ALL extra StateManager properties on every loader failure
  {
    const newPayload = JSON.stringify({ objects: [{ id: 'obj-new', type: 'pen', text: 'New' }], pdfSlides: [] });
    const modes = [
      ['load_throws', (sm) => { sm.loadProjectState = function () { this.todoList = { bad: true }; throw new Error('boom'); }; }, 'LOAD_PROJECT_STATE_ERROR'],
      ['load_promise_false', (sm) => { sm.loadProjectState = function () { this.honorBoard = { bad: true }; return Promise.resolve(false); }; }, 'LOAD_PROJECT_STATE_RETURNED_FALSE'],
      ['load_promise_reject', (sm) => { sm.loadProjectState = function () { this.encouragementGames = { bad: true }; return Promise.reject(new Error('reject')); }; }, 'LOAD_PROJECT_STATE_FAILED'],
      ['deserialize_throws', (sm) => { delete sm.loadProjectState; sm.deserialize = function () { this.customField = { bad: true }; throw new Error('deser'); }; }, 'DESERIALIZE_ERROR'],
      ['deserialize_promise_reject', (sm) => { delete sm.loadProjectState; sm.deserialize = function () { return Promise.reject(new Error('deser reject')); }; }, 'DESERIALIZE_FAILED'],
      ['verify_fails_after_partial', (sm) => { sm.loadProjectState = function () { this.objects = [{ id: 'obj-new', type: 'pen', text: 'CORRUPTED' }]; return true; }; }, 'PARTIAL_RESTORE_OBJECTS_MISMATCH']
    ];
    for (const [label, mutate, expectedErr] of modes) {
      const sm = richBoardAStateManager();
      const origPdf = sm.pdfDoc;
      mutate(sm);
      const h = createHarness({
        boardId: 'board-a',
        pages: [{ id: 'p-a', label: 'Page A' }],
        localStorage: { tanboard_pages: '[{"id":"a"}]' },
        stateManager: sm
      });
      h.window.TanBoardBridge.restoreSnapshot(newPayload, 'req-13-' + label, 'board-b');
      await flushMicrotasks();
      assert.strictEqual(h.acks.length, 1, label);
      assert.strictEqual(h.acks[0].ok, false, label);
      assert.strictEqual(h.acks[0].errorCode, expectedErr, label);
      assert.strictEqual(h.window.TanBoardBridge.getState().boardId, 'board-a', label);
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true, label);
      assertRichBoardARestored(sm, origPdf, '13:' + label);
      assert.deepStrictEqual(JSON.parse(JSON.stringify(h.window.pages)), [{ id: 'p-a', label: 'Page A' }], label);
      assert.strictEqual(h.localStorage.getItem('tanboard_pages'), '[{"id":"a"}]', label);
    }
  }

  // TEST 14 (P2.4): verifyRestoredState() deep content equality, unique IDs, and transient key handling
  {
    const cases = [
      [
        'text_mismatch',
        { objects: [{ id: 'o1', type: 'text', text: 'Expected', x: 10, y: 20 }], pdfSlides: [] },
        (sm) => { sm.objects = [{ id: 'o1', type: 'text', text: 'Tampered', x: 10, y: 20 }]; sm.pdfSlides = []; },
        'PARTIAL_RESTORE_OBJECTS_MISMATCH'
      ],
      [
        'transform_xy_mismatch',
        { objects: [{ id: 'o1', type: 'rect', x: 10, y: 20, transform: { rot: 45 } }], pdfSlides: [] },
        (sm) => { sm.objects = [{ id: 'o1', type: 'rect', x: 99, y: 20, transform: { rot: 90 } }]; sm.pdfSlides = []; },
        'PARTIAL_RESTORE_OBJECTS_MISMATCH'
      ],
      [
        'slide_content_mismatch',
        { objects: [], pdfSlides: [{ id: 's1', title: 'Lesson 1', pageNumber: 1 }] },
        (sm) => { sm.objects = []; sm.pdfSlides = [{ id: 's1', title: 'Lesson 99', pageNumber: 1 }]; },
        'PARTIAL_RESTORE_SLIDES_MISMATCH'
      ],
      [
        'duplicate_object_ids',
        { objects: [{ id: 'o1', type: 'pen' }, { id: 'o2', type: 'pen' }], pdfSlides: [] },
        (sm) => { sm.objects = [{ id: 'o1', type: 'pen' }, { id: 'o1', type: 'pen' }]; sm.pdfSlides = []; },
        'DUPLICATE_OBJECT_ID'
      ],
      [
        'duplicate_slide_ids',
        { objects: [], pdfSlides: [{ id: 's1', page: 1 }, { id: 's2', page: 2 }] },
        (sm) => { sm.objects = []; sm.pdfSlides = [{ id: 's1', page: 1 }, { id: 's1', page: 2 }]; },
        'DUPLICATE_SLIDE_ID'
      ],
      [
        'invalid_object_element',
        { objects: [{ id: 'o1', type: 'pen' }], pdfSlides: [] },
        (sm) => { sm.objects = ['not-an-object']; sm.pdfSlides = []; },
        'INVALID_RESTORED_ELEMENT'
      ],
      [
        'page_content_mismatch',
        { pages: [{ id: 'p1', strokes: [{ x: 1, y: 2 }] }] },
        (sm, win) => { win.pages = [{ id: 'p1', strokes: [{ x: 9, y: 9 }] }]; },
        'PARTIAL_RESTORE_PAGES_MISMATCH'
      ],
      [
        'viewport_mismatch',
        { objects: [{ id: 'o1' }], viewport: { zoom: 2, panX: 10, panY: 5 } },
        (sm) => { sm.objects = [{ id: 'o1' }]; sm.viewport = { zoom: 1, panX: 0, panY: 0 }; },
        'PARTIAL_RESTORE_VIEWPORT_MISMATCH'
      ],
      [
        'background_mismatch',
        { objects: [{ id: 'o1' }], background: { type: 'ruled', gridSize: 30 } },
        (sm) => { sm.objects = [{ id: 'o1' }]; sm.background = { type: 'white', gridSize: 40 }; },
        'PARTIAL_RESTORE_BACKGROUND_MISMATCH'
      ]
    ];

    for (const [label, payloadObj, applyTampered, expectedErr] of cases) {
      const h = createHarness({ boardId: 'board-a', stateManager: richBoardAStateManager() });
      if (label === 'page_content_mismatch') {
        h.window.stateManager = populatedStateManager({
          loadProjectState() {
            applyTampered(this, h.window);
            return true;
          }
        });
      } else {
        h.window.stateManager.loadProjectState = function () {
          applyTampered(this, h.window);
          return true;
        };
      }
      const ok = h.window.TanBoardBridge.restoreSnapshot(JSON.stringify(payloadObj), 'req-14-' + label, 'board-b');
      assert.strictEqual(ok, false, `Expected failure for ${label}`);
      assert.strictEqual(h.acks[0].ok, false, label);
      assert.strictEqual(h.acks[0].errorCode, expectedErr, `Wrong error for ${label}`);
    }

    // Transient keys (`isRendered`, `editing`, `_cache`) and key order differences MUST succeed
    {
      const h = createHarness({ boardId: 'board-a', stateManager: populatedStateManager() });
      h.window.stateManager.loadProjectState = function () {
        this.objects = [{ y: 20, id: 'o1', x: 10, text: 'Hello', isRendered: true, editing: false, _internalCache: 'x' }];
        this.pdfSlides = [];
        return true;
      };
      const ok = h.window.TanBoardBridge.restoreSnapshot(
        JSON.stringify({ objects: [{ id: 'o1', text: 'Hello', x: 10, y: 20 }], pdfSlides: [] }),
        'req-14-transient-ok',
        'board-b'
      );
      assert.strictEqual(ok, true);
      assert.strictEqual(h.acks[0].ok, true);
    }
  }

  // TEST 15 (P2.5): verifyBoardStateEmpty() catches stubborn/non-null pdfDoc, _pdfDoc, and pdfDocument
  {
    const stuckDoc = { numPages: 3 };
    for (const propName of ['pdfDoc', '_pdfDoc', 'pdfDocument']) {
      const sm = {
        objects: [],
        pdfSlides: [],
        currentSlideIndex: 0
      };
      Object.defineProperty(sm, propName, {
        get() { return stuckDoc; },
        set(_) { /* refuses to clear */ },
        enumerable: true,
        configurable: true
      });
      const h = createHarness({ boardId: 'board-a', stateManager: sm });
      const res = h.window.TanBoardBridge.resetBoard({ requestId: 'req-pdf-' + propName });
      assert.strictEqual(res.ok, false, propName);
      assert.strictEqual(res.verifiedEmpty, false, propName);
      assert.ok(res.remaining.includes('STATE_MANAGER_PDF_DOC_NOT_NULL'), `Missing pdfDoc error for ${propName}`);
      assert.strictEqual(h.window.TanBoardBridge.getState().saveBlocked, true, propName);

      // Empty snapshot restore path also emits ok:false ACK with STATE_MANAGER_PDF_DOC_NOT_NULL
      const restored = h.window.TanBoardBridge.restoreSnapshot('{}', 'req-pdf-empty-' + propName, 'board-b');
      assert.strictEqual(restored, false, propName);
      assert.strictEqual(h.acks[0].ok, false, propName);
      assert.strictEqual(h.acks[0].errorCode, 'STATE_MANAGER_PDF_DOC_NOT_NULL', propName);
    }
  }

  console.log('TANBOARD_JS_REGRESSION_TESTS_OK: 15/15 scenario groups passed');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
