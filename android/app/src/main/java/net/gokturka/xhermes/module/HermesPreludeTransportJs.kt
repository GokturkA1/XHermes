package net.gokturka.xhermes.module

/**
 * Embedded JS sections for the core transport (`findLib`, `resolveModule`, `ffiPost`),
 * native->JS event queue (`onEvent`/`offEvent`/`emitEvent`), and Live Hermes REPL poller.
 */
internal object HermesPreludeTransportJs {
    const val CORE_TRANSPORT_JS: String = """
  if (typeof root.console === 'undefined') {
    var _preLog = function(level) {
      return function() {
        try {
          if (typeof root.nativeLoggingHook === 'function') {
            var parts = [];
            for (var i = 0; i < arguments.length; i++) {
              var a = arguments[i];
              parts.push(typeof a === 'string' ? a : (function(v) {
                try { return JSON.stringify(v); } catch (_) { return String(v); }
              })(a));
            }
            root.nativeLoggingHook(parts.join(' '), level);
          }
        } catch (_) {}
      };
    };
    root.console = {
      log: _preLog(1),
      info: _preLog(1),
      debug: _preLog(0),
      warn: _preLog(2),
      error: _preLog(3),
      trace: _preLog(1),
      assert: function(cond) {
        if (!cond) {
          var rest = Array.prototype.slice.call(arguments, 1);
          _preLog(3).apply(null, rest.length ? rest : ['Assertion failed']);
        }
      },
      __xhermesStub: true
    };
  }

  function findLib(nameOrId) {
    if (!nameOrId) return null;
    for (var i = 0; i < libs.length; i++) {
      var fn = libs[i].fileName || '';
      if (libs[i].id === nameOrId || libs[i].name === nameOrId || fn === nameOrId || fn.slice(fn.lastIndexOf('/') + 1) === nameOrId) {
        return libs[i];
      }
    }
    return null;
  }

  function resolveModule(moduleName) {
    if (!moduleName) return null;
    if (root && root[moduleName]) return root[moduleName];
    if (root && typeof root.__turboModuleProxy === 'function') {
      try {
        var tm = root.__turboModuleProxy(moduleName);
        if (tm) return tm;
      } catch (_) {}
    }
    return null;
  }

  function ffiPost(endpoint, payload) {
    if (!FFI_READY || !FFI_PORT) {
      return Promise.reject(new Error('[XHermes] Native FFI bridge is not initialized'));
    }
    if (typeof root.fetch !== 'function') {
      return Promise.reject(new Error('[XHermes] fetch() is not available in this JS context yet'));
    }
    try {
      return root.fetch('http://127.0.0.1:' + FFI_PORT + endpoint, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-XHermes-Key': FFI_KEY
        },
        body: JSON.stringify(payload)
      }).then(function(res) {
        return res.json();
      }).then(function(data) {
        if (!data || !data.ok) {
          throw new Error((data && data.error) ? data.error : 'FFI call failed');
        }
        return data.value;
      });
    } catch (err) {
      return Promise.reject(err);
    }
  }
"""

    const val EVENTS_AND_REPL_JS: String = """
  // ── Native -> JS Event Queue (xhermes_emit_event / onEvent) ──
  var eventListeners = {};
  var eventLastId = 0;
  var eventPollTimer = null;
  var eventPolling = false;

  function countEventListeners() {
    var total = 0;
    for (var k in eventListeners) {
      if (Object.prototype.hasOwnProperty.call(eventListeners, k)) {
        total += eventListeners[k].length;
      }
    }
    return total;
  }

  function dispatchEventItem(ev) {
    var payload = ev.payload;
    if (typeof payload === 'string' && payload.length > 0) {
      var first = payload.charAt(0);
      if (first === '{' || first === '[') {
        try { payload = JSON.parse(payload); } catch (_) {}
      }
    }
    var exact = eventListeners[ev.topic] || [];
    var wild = eventListeners['*'] || [];
    var list = exact.concat(wild);
    for (var i = 0; i < list.length; i++) {
      try { list[i](payload, ev); } catch (_) {}
    }
  }

  function pollNativeEvents() {
    if (eventPolling) return;
    if (typeof root.__xhermesJsiEvents === 'function') {
      try {
        var rawEv = root.__xhermesJsiEvents(eventLastId);
        var evData = JSON.parse(rawEv);
        if (evData && evData.ok && Array.isArray(evData.events)) {
          if (typeof evData.lastId === 'number' && evData.lastId > eventLastId) {
            eventLastId = evData.lastId;
          }
          for (var i = 0; i < evData.events.length; i++) {
            dispatchEventItem(evData.events[i]);
          }
        }
      } catch (_) {}
      return;
    }
    if (!LOOPBACK_READY || typeof root.fetch !== 'function') return;
    eventPolling = true;
    try {
      root.fetch('http://127.0.0.1:' + FFI_PORT + '/ffi/events', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-XHermes-Key': FFI_KEY },
        body: JSON.stringify({ afterId: eventLastId })
      }).then(function(r) { return r.json(); }).then(function(data) {
        if (data && data.ok && Array.isArray(data.events)) {
          if (typeof data.lastId === 'number' && data.lastId > eventLastId) {
            eventLastId = data.lastId;
          }
          for (var i = 0; i < data.events.length; i++) {
            dispatchEventItem(data.events[i]);
          }
        }
      }).catch(function() {}).then(function() {
        eventPolling = false;
      });
    } catch (_) {
      eventPolling = false;
    }
  }

  function ensureEventPoller() {
    if (countEventListeners() > 0) {
      if (!eventPollTimer && typeof setInterval === 'function') {
        eventPollTimer = setInterval(pollNativeEvents, 200);
      }
    } else if (eventPollTimer && typeof clearInterval === 'function') {
      clearInterval(eventPollTimer);
      eventPollTimer = null;
    }
  }

  function onEvent(topic, fn) {
    if (!topic || typeof fn !== 'function') return function() {};
    if (!eventListeners[topic]) eventListeners[topic] = [];
    eventListeners[topic].push(fn);
    ensureEventPoller();
    return function() { offEvent(topic, fn); };
  }

  function offEvent(topic, fn) {
    if (!eventListeners[topic]) return;
    if (!fn) {
      delete eventListeners[topic];
    } else {
      eventListeners[topic] = eventListeners[topic].filter(function(f) { return f !== fn; });
      if (eventListeners[topic].length === 0) delete eventListeners[topic];
    }
    ensureEventPoller();
  }

  function emitEvent(topic, payload) {
    var strPayload;
    if (typeof payload === 'string') {
      strPayload = payload;
    } else {
      try {
        var serialized = JSON.stringify(payload === undefined ? null : payload);
        strPayload = typeof serialized === 'string' ? serialized : String(payload);
      } catch (_) {
        strPayload = String(payload);
      }
    }
    if (typeof root.__xhermesJsiEmit === 'function') {
      try {
        root.__xhermesJsiEmit(String(topic || ''), strPayload);
        return Promise.resolve({ ok: true });
      } catch (e) {
        return Promise.reject(e);
      }
    }
    if (!LOOPBACK_READY || typeof root.fetch !== 'function') {
      return Promise.reject(new Error('[XHermes] Loopback bridge unavailable'));
    }
    try {
      return root.fetch('http://127.0.0.1:' + FFI_PORT + '/ffi/emit', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-XHermes-Key': FFI_KEY },
        body: JSON.stringify({ topic: String(topic || ''), payload: strPayload })
      }).then(function(r) { return r.json(); });
    } catch (err) {
      return Promise.reject(err);
    }
  }

  // ── Live Hermes REPL Poller ──
  function safeSerializeRepl(val) {
    if (val === undefined) return 'undefined';
    if (val === null) return 'null';
    var t = typeof val;
    if (t === 'string' || t === 'number' || t === 'boolean') return String(val);
    if (t === 'bigint') return val.toString() + 'n';
    if (t === 'function') return '[Function ' + (val.name || 'anonymous') + ']';
    try {
      var ancestors = [];
      var json = JSON.stringify(val, function(k, v) {
        if (typeof v === 'bigint') return v.toString() + 'n';
        if (typeof v === 'function') return '[Function ' + (v.name || 'anonymous') + ']';
        if (typeof v === 'object' && v !== null) {
          while (ancestors.length > 0 && ancestors[ancestors.length - 1] !== this) {
            ancestors.pop();
          }
          if (ancestors.indexOf(v) !== -1) return '[Circular]';
          ancestors.push(v);
        }
        return v;
      }, 2);
      if (json && json.length > 32768) return json.slice(0, 32768) + '\n... (truncated)';
      return json || String(val);
    } catch (_) {
      return String(val);
    }
  }

  function sendReplResult(id, ok, value, error) {
    if (!LOOPBACK_READY || typeof root.fetch !== 'function') return;
    try {
      root.fetch('http://127.0.0.1:' + FFI_PORT + '/repl/result', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-XHermes-Key': FFI_KEY },
        body: JSON.stringify({ id: id, ok: ok, value: value || '', error: error || null })
      }).catch(function() {});
    } catch (_) {}
  }

  function executeReplCommand(cmd) {
    try {
      var out = (0, eval)(cmd.code);
      if (out && typeof out.then === 'function') {
        out.then(function(resolved) {
          sendReplResult(cmd.id, true, safeSerializeRepl(resolved), null);
        }, function(err) {
          var msg = (err && (err.stack || err.message)) ? (err.stack || err.message) : String(err);
          sendReplResult(cmd.id, false, '', msg);
        });
      } else {
        sendReplResult(cmd.id, true, safeSerializeRepl(out), null);
      }
    } catch (err) {
      var errMsg = (err && (err.stack || err.message)) ? (err.stack || err.message) : String(err);
      sendReplResult(cmd.id, false, '', errMsg);
    }
  }

  function startPollers() {
    ensureEventPoller();
    if (LOOPBACK_READY && !root.__xhermesReplStarted && typeof setInterval === 'function') {
      root.__xhermesReplStarted = true;
      var replBusy = false;
      setInterval(function() {
        if (replBusy || typeof root.fetch !== 'function') return;
        replBusy = true;
        try {
          root.fetch('http://127.0.0.1:' + FFI_PORT + '/repl/poll', {
            method: 'GET',
            headers: { 'X-XHermes-Key': FFI_KEY }
          }).then(function(r) { return r.json(); }).then(function(data) {
            if (data && data.ok && Array.isArray(data.commands)) {
              for (var i = 0; i < data.commands.length; i++) {
                executeReplCommand(data.commands[i]);
              }
            }
          }).catch(function() {}).then(function() {
            replBusy = false;
          });
        } catch (_) {
          replBusy = false;
        }
      }, 600);
    }
  }

  startPollers();
"""
}
