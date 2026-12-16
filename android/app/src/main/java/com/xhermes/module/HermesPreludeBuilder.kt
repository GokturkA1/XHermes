package com.xhermes.module

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Generates the runtime `globalThis.__XHermes` JS prelude file (FFI, JSI, Events, REPL, Bundle Options)
 * and the lightweight post-bundle bootstrap snippet injected into the target Hermes JS engine.
 */
object HermesPreludeBuilder {
    private fun escapeJsonForJs(json: String): String =
        json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    private fun buildLibsJsonArray(dynamicLibraries: List<DynamicLibRuntimeEntry>): JSONArray {
        val libsArray = JSONArray()
        for (lib in dynamicLibraries) {
            libsArray.put(
                JSONObject().apply {
                    put("id", lib.id)
                    put("name", lib.name)
                    put("fileName", lib.fileName)
                    put("abi", lib.abi)
                    put("loadStage", lib.loadStage)
                    put("path", lib.stagedPath ?: "")
                    put("loaded", lib.loaded)
                    put("error", lib.error ?: JSONObject.NULL)
                    put("hermesExportHint", lib.hermesExportHint)
                }
            )
        }
        return libsArray
    }

    private fun writeFileAtomically(dir: File, targetName: String, content: String): String {
        val targetFile = File(dir, targetName)
        val tmpFile = File.createTempFile("xh_js_", ".tmp", dir)
        try {
            tmpFile.writeText(content, Charsets.UTF_8)
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            return targetFile.absolutePath
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }

    fun writePostBootstrapFile(
        context: Context,
        dynamicLibraries: List<DynamicLibRuntimeEntry>,
    ): String? {
        return try {
            val filesDir = context.filesDir ?: return null
            val libsJson = escapeJsonForJs(buildLibsJsonArray(dynamicLibraries).toString())
            val js = """
                (function() {
                  var root = typeof globalThis !== 'undefined' ? globalThis : (typeof global !== 'undefined' ? global : this);
                  var b = root && root.__XHermes;
                  if (!b) return;
                  if (typeof b._updateLibs === 'function') {
                    try { b._updateLibs($libsJson); } catch (_) {}
                  }
                  if (typeof b._startPollers === 'function') {
                    try { b._startPollers(); } catch (_) {}
                  }
                })();
            """.trimIndent()
            writeFileAtomically(filesDir, "xhermes-post-bootstrap.js", js)
        } catch (t: Throwable) {
            XLog.e("Failed to write Hermes post-bootstrap file", t)
            null
        }
    }

    fun writePreludeFile(
        context: Context,
        dynamicLibraries: List<DynamicLibRuntimeEntry>,
        bundleOptionsJson: JSONObject,
        fridaGadgetMeta: JSONObject?,
        abi: String,
    ): String? {
        try {
            val filesDir = context.filesDir ?: return null
            val libsArray = buildLibsJsonArray(dynamicLibraries)

            val ffiPort = NativeFfiBridge.port
            val ffiKeyQuoted = JSONObject.quote(NativeFfiBridge.authKey)
            val ffiReady = NativeFfiBridge.isNativeLoaded && ffiPort > 0
            val versionQuoted = JSONObject.quote(com.xhermes.BuildConfig.VERSION_NAME)
            val abiQuoted = JSONObject.quote(abi)
            val libsJsonEscaped = escapeJsonForJs(libsArray.toString())
            val bundleOptsEscaped = escapeJsonForJs(bundleOptionsJson.toString())
            val fridaMetaEscaped = escapeJsonForJs(fridaGadgetMeta?.toString() ?: "null")

            val preludeJs = """
                // Auto-generated XHermes Runtime & Dynamic Library FFI Bridge Prelude
                (function() {
                  var root = typeof globalThis !== 'undefined' ? globalThis : (typeof global !== 'undefined' ? global : this);
                  var libs = $libsJsonEscaped;
                  var bundleOptions = $bundleOptsEscaped;
                  var fridaGadget = $fridaMetaEscaped;
                  var FFI_PORT = $ffiPort;
                  var FFI_KEY = $ffiKeyQuoted;
                  var FFI_READY = $ffiReady;
                  var JSI_READY = (typeof root.__xhermesJsiCall === 'function');
                  var LOOPBACK_READY = FFI_PORT > 0;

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

                  function resolveLibPath(libNameOrId) {
                    if (!libNameOrId) return '';
                    if (typeof libNameOrId === 'string' && libNameOrId.charAt(0) === '/') return libNameOrId;
                    var l = findLib(libNameOrId);
                    return (l && l.path) ? l.path : '';
                  }

                  function hasSymbolSync(libNameOrId, symbolName) {
                    if (typeof root.__xhermesJsiHas !== 'function') {
                      throw new Error('[XHermes] Synchronous JSI bridge is not active on this runtime; use async hasSymbol()');
                    }
                    var p = resolveLibPath(libNameOrId);
                    if (!p) return false;
                    return !!root.__xhermesJsiHas(p, String(symbolName || ''));
                  }

                  function callSymbolSync(libNameOrId, symbolName, retType, argTypes, args) {
                    if (typeof root.__xhermesJsiCall !== 'function') {
                      throw new Error('[XHermes] Synchronous JSI bridge is not active on this runtime; use async callSymbol()');
                    }
                    var p = resolveLibPath(libNameOrId);
                    if (!p) throw new Error('[XHermes] Library not found: ' + libNameOrId);
                    var raw = root.__xhermesJsiCall(
                      p,
                      String(symbolName || ''),
                      String(retType || 'i32'),
                      JSON.stringify(argTypes || []),
                      JSON.stringify((args || []).map(function(v) { return (v === null || v === undefined) ? '0' : String(v); }))
                    );
                    var parsed = JSON.parse(raw);
                    if (!parsed || !parsed.ok) {
                      throw new Error((parsed && parsed.error) ? parsed.error : 'JSI FFI call failed');
                    }
                    return parsed.value;
                  }

                  function bindSync(libNameOrId, symbolName, retType, argTypes) {
                    return function() {
                      var callArgs = Array.prototype.slice.call(arguments);
                      return callSymbolSync(libNameOrId, symbolName, retType || 'i32', argTypes || [], callArgs);
                    };
                  }

                  function callSymbol(libNameOrId, symbolName, retType, argTypes, args) {
                    if (typeof root.__xhermesJsiCall === 'function') {
                      try {
                        return Promise.resolve(callSymbolSync(libNameOrId, symbolName, retType, argTypes, args));
                      } catch (e) {
                        return Promise.reject(e);
                      }
                    }
                    return ffiPost('/ffi/call', {
                      lib: libNameOrId,
                      symbol: symbolName,
                      retType: retType || 'i32',
                      argTypes: argTypes || [],
                      args: args || []
                    });
                  }

                  function hasSymbol(libNameOrId, symbolName) {
                    if (typeof root.__xhermesJsiHas === 'function') {
                      try {
                        return Promise.resolve(hasSymbolSync(libNameOrId, symbolName));
                      } catch (e) {
                        return Promise.reject(e);
                      }
                    }
                    return ffiPost('/ffi/has', {
                      lib: libNameOrId,
                      symbol: symbolName
                    });
                  }

                  function bind(libNameOrId, symbolName, retType, argTypes) {
                    return function() {
                      var callArgs = Array.prototype.slice.call(arguments);
                      return callSymbol(libNameOrId, symbolName, retType || 'i32', argTypes || [], callArgs);
                    };
                  }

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

                  var bridge = {
                    version: $versionQuoted,
                    abi: $abiQuoted,
                    ffiReady: JSI_READY || FFI_READY,
                    jsiReady: JSI_READY,
                    ffiMode: JSI_READY ? 'jsi' : (FFI_READY ? 'loopback' : 'none'),
                    replReady: LOOPBACK_READY,
                    libs: libs,
                    bundleOptions: bundleOptions,
                    fridaGadget: fridaGadget,
                    _startPollers: startPollers,
                    _updateLibs: function(nextLibs) {
                      if (!Array.isArray(nextLibs)) return;
                      libs.length = 0;
                      for (var i = 0; i < nextLibs.length; i++) {
                        libs.push(nextLibs[i]);
                      }
                    },
                    getBundleOptions: function(bundleId) {
                      if (!bundleId || !bundleOptions || !bundleOptions[bundleId]) return {};
                      return bundleOptions[bundleId];
                    },
                    getLib: findLib,
                    hasLib: function(nameOrId) {
                      var l = findLib(nameOrId);
                      return !!(l && l.loaded);
                    },
                    hasSymbol: hasSymbol,
                    hasSymbolSync: hasSymbolSync,
                    callSymbol: callSymbol,
                    callSymbolSync: callSymbolSync,
                    bind: bind,
                    bindSync: bindSync,
                    onEvent: onEvent,
                    offEvent: offEvent,
                    emitEvent: emitEvent,
                    getExport: function(nameOrId) {
                      var l = findLib(nameOrId);
                      var hint = (l && l.hermesExportHint) ? l.hermesExportHint : nameOrId;
                      return resolveModule(hint);
                    },
                    callNative: function(moduleName, methodName) {
                      var mod = resolveModule(moduleName);
                      if (!mod || typeof mod[methodName] !== 'function') {
                        throw new Error('[XHermes] Native export not found: ' + moduleName + '.' + methodName);
                      }
                      var args = Array.prototype.slice.call(arguments, 2);
                      return mod[methodName].apply(mod, args);
                    }
                  };
                  if (typeof globalThis !== 'undefined') globalThis.__XHermes = bridge;
                  if (typeof global !== 'undefined') global.__XHermes = bridge;
                })();
            """.trimIndent()

            return writeFileAtomically(filesDir, "xhermes-runtime-prelude.js", preludeJs)
        } catch (t: Throwable) {
            XLog.e("Failed to write Hermes prelude file", t)
            return null
        }
    }
}
