/*!
 * sync.js — 커플 달력 v1 · Firebase Firestore 실시간 동기화 어댑터
 * ------------------------------------------------------------------
 * 로컬 모드(기본)에서는 아무 일도 하지 않고, 설정 화면에서
 * Firebase config + 커플 방 코드를 넣으면 그때부터 즉시
 * onSnapshot 실시간 양방향 동기화가 동작합니다.
 *
 * Firestore 구조:
 *   coupleCalendars/{roomCode}/items/{itemId}
 *     kind: 'event' | 'dday'
 *     ... 일정/D-Day 필드
 *     clientUpdatedAt: number
 *     updatedAt: serverTimestamp()
 *
 * 브라우저 전역: window.CoupleSync
 *   connect({ config, roomCode, onStatus, onSnapshot }) -> 어댑터
 *     어댑터.upsert(item)   항목 저장(생성/수정)
 *     어댑터.remove(id)     항목 삭제
 *     어댑터.stop()         연결 해제
 *   parseConfigText(text)   firebaseConfig JSON/JS 텍스트 → 객체
 *   validateRoom(code)      방 코드 검증/정규화
 *   generateRoomCode()      새 방 코드 생성
 * ------------------------------------------------------------------
 * 외부 빌드 도구 없이 동작하도록 Firebase SDK는 필요할 때만
 * 동적으로 불러옵니다(ESM CDN, gstatic).
 */
(function (global) {
  'use strict';

  var SDK_VERSION = '10.12.2';
  var SDK_BASE = 'https://www.gstatic.com/firebasejs/' + SDK_VERSION + '/';
  var ROOT_COLLECTION = 'coupleCalendars';
  var ITEMS_SUBCOLLECTION = 'items';
  var ACTIVITY_SUBCOLLECTION = 'activity';
  var DEVICE_ID_KEY = 'cc_device_id_v1';
  var ISO_RE = /^\d{4}-\d{2}-\d{2}$/;
  var memoryDeviceId = '';

  // 기기별 랜덤 ID (localStorage cc_device_id_v1에 영속). 알림 워커가 '내 변경'을 거르는 데 씁니다.
  function getDeviceId() {
    try {
      var v = global.localStorage ? global.localStorage.getItem(DEVICE_ID_KEY) : '';
      if (v && /^[A-Za-z0-9_-]{6,64}$/.test(v)) return v;
    } catch (e) {}
    if (memoryDeviceId) return memoryDeviceId;
    var id = 'dev_' + Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
    memoryDeviceId = id;
    try {
      if (global.localStorage) global.localStorage.setItem(DEVICE_ID_KEY, id);
    } catch (e) {}
    return id;
  }

  function newLogId() {
    return 'act_' + Date.now().toString(36) + '_' + Math.random().toString(36).slice(2, 7);
  }

  // esprima 등 구형 파서에서도 문법 검사가 되도록 동적 import는 Function으로 감쌉니다.
  var dynamicImport = new Function('u', 'return import(u);');

  function validateConfig(cfg) {
    if (!cfg || typeof cfg !== 'object') {
      throw new Error('Firebase 설정(config)이 비어 있어요.');
    }
    var need = ['apiKey', 'projectId', 'appId'];
    for (var i = 0; i < need.length; i++) {
      if (!cfg[need[i]]) {
        throw new Error('Firebase 설정에 ' + need[i] + ' 값이 없어요. firebaseConfig 전체를 붙여넣어 주세요.');
      }
    }
    return cfg;
  }

  function parseConfigText(text) {
    var s = String(text == null ? '' : text).trim();
    if (!s) throw new Error('Firebase 설정 JSON을 붙여넣어 주세요.');
    // "const firebaseConfig = {...};" 처럼 통째로 붙여넣어도 객체 부분만 뽑아냅니다.
    var m = s.match(/\{[\s\S]*\}/);
    if (m) s = m[0];
    var obj;
    try {
      obj = JSON.parse(s);
    } catch (e1) {
      try {
        obj = (new Function('return (' + s + ');'))();
      } catch (e2) {
        throw new Error('Firebase 설정을 JSON으로 읽지 못했어요. firebaseConfig를 그대로 붙여넣어 주세요.');
      }
    }
    return validateConfig(obj);
  }

  function validateRoom(code) {
    var c = String(code == null ? '' : code).trim();
    if (!/^[A-Za-z0-9_-]{4,40}$/.test(c)) {
      throw new Error('방 코드는 영문·숫자·-·_ 조합으로 4~40자여야 해요.');
    }
    return c;
  }

  function generateRoomCode() {
    var chars = 'abcdefghjkmnpqrstuvwxyz23456789';
    var out = '';
    for (var i = 0; i < 8; i++) {
      out += chars.charAt(Math.floor(Math.random() * chars.length));
    }
    return 'cc-' + out;
  }

  function connect(opts) {
    opts = opts || {};
    var config = validateConfig(opts.config);
    var roomCode = validateRoom(opts.roomCode);
    var onStatus = typeof opts.onStatus === 'function' ? opts.onStatus : function () {};
    var onSnapshot = typeof opts.onSnapshot === 'function' ? opts.onSnapshot : function () {};

    var stopped = false;
    var ready = false;
    var queue = [];
    var pendingActivity = [];
    var unsub = null;
    var app = null;
    var fns = null;
    var itemsCol = null;
    var activityCol = null;

    function emit(status, detail) {
      if (!stopped) onStatus(status, detail || '');
    }

    function execOp(op) {
      if (!fns || !itemsCol) return;
      var p;
      try {
        if (op.type === 'upsert') {
          p = fns.setDoc(fns.doc(itemsCol, op.id), op.payload, { merge: true });
        } else if (op.type === 'remove') {
          p = fns.deleteDoc(fns.doc(itemsCol, op.id));
        } else {
          return;
        }
      } catch (e) {
        emit('error', e && e.message ? e.message : String(e));
        return;
      }
      if (p && typeof p.catch === 'function') {
        p.catch(function (err) {
          if (stopped) return;
          emit('error', err && err.message ? err.message : String(err));
        });
      }
    }

    function flush() {
      if (!ready || stopped) return;
      while (queue.length) {
        var op = queue.shift();
        execOp(op);
      }
      flushActivity();
    }

    // 활동 로그 1건 기록 (coupleCalendars/{room}/activity/{logId}).
    // 실패해도 조용히 콘솔 경고만 남기고 절대 던지지 않습니다.
    function flushActivity() {
      if (!ready || stopped || !fns || !activityCol) return;
      while (pendingActivity.length) {
        var payload = pendingActivity.shift();
        try {
          var p = fns.setDoc(fns.doc(activityCol, newLogId()), payload);
          if (p && typeof p.catch === 'function') {
            p.catch(function (err) {
              try { if (global.console && console.warn) console.warn('activity log failed', err); } catch (e) {}
            });
          }
        } catch (e) {
          try { if (global.console && console.warn) console.warn('activity log failed', e); } catch (e2) {}
        }
      }
    }

    function buildActivity(entry) {
      var e = entry || {};
      var out = {
        kind: e.kind === 'dday' ? 'dday' : 'event',
        action: String(e.action || 'update'),
        title: String(e.title == null ? '' : e.title).slice(0, 60),
        author: String(e.author || 'both'),
        actorName: String(e.actorName || ''),
        actorDeviceId: getDeviceId(),
        ts: typeof e.ts === 'number' ? e.ts : Date.now()
      };
      if (e.date && ISO_RE.test(String(e.date))) out.date = String(e.date);
      if (e.endDate && ISO_RE.test(String(e.endDate))) out.endDate = String(e.endDate);
      /* v1.2.8 — 변경 요약(선택, 최대 100자). 예: "날짜 1/12→1/13 · 시간 14:00→16:00". 기존 필드는 그대로. */
      var detail = String(e.detail == null ? '' : e.detail).trim();
      if (detail) out.detail = detail.slice(0, 100);
      return out;
    }

    function enqueue(op) {
      if (stopped) return;
      // 같은 문서에 대한 아직 안 보낸 작업은 최신 것으로 합칩니다.
      for (var i = queue.length - 1; i >= 0; i--) {
        if (queue[i].id === op.id) queue.splice(i, 1);
      }
      queue.push(op);
      flush();
    }

    function buildPayload(item) {
      var payload = {};
      for (var k in item) {
        if (Object.prototype.hasOwnProperty.call(item, k) && k !== 'id') {
          payload[k] = item[k];
        }
      }
      payload.clientUpdatedAt = Date.now();
      if (fns && typeof fns.serverTimestamp === 'function') {
        payload.updatedAt = fns.serverTimestamp();
      }
      return payload;
    }

    var handle = {
      roomCode: roomCode,
      upsert: function (item) {
        if (!item || !item.id) throw new Error('동기화할 항목에 id가 필요해요.');
        enqueue({ type: 'upsert', id: String(item.id), payload: buildPayload(item) });
      },
      remove: function (id) {
        enqueue({ type: 'remove', id: String(id) });
      },
      logActivity: function (entry) {
        if (stopped) return false;
        try {
          if (pendingActivity.length >= 50) pendingActivity.shift();
          pendingActivity.push(buildActivity(entry));
          flushActivity();
          return true;
        } catch (e) {
          return false;
        }
      },
      stop: function () {
        if (stopped) return;
        stopped = true;
        queue = [];
        pendingActivity = [];
        if (unsub) {
          try { unsub(); } catch (e) {}
          unsub = null;
        }
        if (app && fns && fns.deleteApp) {
          try { fns.deleteApp(app); } catch (e) {}
        }
        app = null;
        fns = null;
        itemsCol = null;
        activityCol = null;
      }
    };

    emit('connecting', 'Firebase 연결 준비 중');

    Promise.all([
      dynamicImport(SDK_BASE + 'firebase-app.js'),
      dynamicImport(SDK_BASE + 'firebase-firestore.js')
    ]).then(function (mods) {
      if (stopped) return;
      var appMod = mods[0];
      var fsMod = mods[1];
      app = appMod.initializeApp(config, 'couplecal-' + roomCode + '-' + Math.random().toString(36).slice(2, 8));
      var db = fsMod.getFirestore(app);
      fns = {
        collection: fsMod.collection,
        doc: fsMod.doc,
        setDoc: fsMod.setDoc,
        deleteDoc: fsMod.deleteDoc,
        onSnapshot: fsMod.onSnapshot,
        serverTimestamp: fsMod.serverTimestamp,
        deleteApp: appMod.deleteApp
      };
      itemsCol = fns.collection(db, ROOT_COLLECTION, roomCode, ITEMS_SUBCOLLECTION);
      activityCol = fns.collection(db, ROOT_COLLECTION, roomCode, ACTIVITY_SUBCOLLECTION);
      unsub = fns.onSnapshot(itemsCol, function (snap) {
        if (stopped) return;
        var items = [];
        snap.forEach(function (docSnap) {
          var data = docSnap.data() || {};
          var copy = {};
          for (var k in data) {
            if (Object.prototype.hasOwnProperty.call(data, k) && k !== 'updatedAt' && k !== 'clientUpdatedAt') {
              copy[k] = data[k];
            }
          }
          copy.id = docSnap.id;
          items.push(copy);
        });
        ready = true;
        emit('connected', roomCode);
        onSnapshot(items, {
          fromCache: !!(snap.metadata && snap.metadata.fromCache),
          pending: !!(snap.metadata && snap.metadata.hasPendingWrites),
          empty: snap.empty
        });
        flush();
      }, function (err) {
        if (stopped) return;
        emit('error', err && err.message ? err.message : String(err));
      });
    }).catch(function (err) {
      if (stopped) return;
      var msg = err && err.message ? err.message : String(err);
      emit('error', 'Firebase 연결 실패: ' + msg);
    });

    return handle;
  }

  global.CoupleSync = {
    version: '1.1.0',
    sdkVersion: SDK_VERSION,
    connect: connect,
    parseConfigText: parseConfigText,
    validateConfig: validateConfig,
    validateRoom: validateRoom,
    generateRoomCode: generateRoomCode,
    getDeviceId: getDeviceId
  };
})(typeof window !== 'undefined' ? window : this);
