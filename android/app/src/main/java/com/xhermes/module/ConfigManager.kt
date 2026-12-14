package com.xhermes.module

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DynamicLibRuntimeEntry(
    val id: String,
    val name: String,
    val fileName: String,
    val abi: String,
    val loadStage: String,
    val sourcePath: String,
    val hermesExportHint: String,
    var stagedPath: String? = null,
    var loaded: Boolean = false,
    var error: String? = null,
)

object ConfigManager {
    var preScript = ""
    var postScript = ""
    var preScriptEnabled = false
    var postScriptEnabled = false
    var blockOriginalBundle = false
    var injectWebView = false
    var enableWebViewDebugging = false
    var webViewUrl = ""
    var hollowProcess = false
    var preScriptPath: String? = null
    var postScriptPath: String? = null
    var preludeScriptPath: String? = null

    var dynamicLibrariesEnabled = false
    var bundleOptionsJson: JSONObject = JSONObject()
    var fridaGadgetMeta: JSONObject? = null
    val dynamicLibraries = mutableListOf<DynamicLibRuntimeEntry>()
    private val loadedLibraryIds = mutableSetOf<String>()

    fun getProcessAbi(): String {
        val is64 = try {
            Process.is64Bit()
        } catch (_: Throwable) {
            true
        }
        val abis = Build.SUPPORTED_ABIS ?: emptyArray()
        if (is64) {
            abis.firstOrNull { it.contains("64") }?.let { return it }
        } else {
            abis.firstOrNull { !it.contains("64") }?.let { return it }
        }
        return abis.firstOrNull() ?: if (is64) "arm64-v8a" else "armeabi-v7a"
    }

    fun loadConfig(context: Context, packageName: String, moduleAppInfo: android.content.pm.ApplicationInfo?): Boolean {
        try {
            var configsJson: String? = null

            XLog.i("Querying ContentProvider IPC...")
            var moduleCtx: Context? = null
            if (moduleAppInfo != null) {
                try {
                    val method = context.javaClass.getMethod(
                        "createApplicationContext",
                        android.content.pm.ApplicationInfo::class.java,
                        Int::class.javaPrimitiveType
                    )
                    moduleCtx = method.invoke(context, moduleAppInfo, Context.CONTEXT_IGNORE_SECURITY) as Context
                    XLog.i("Successfully created module context from ApplicationInfo directly.")
                } catch (e: Throwable) {
                    XLog.w("createApplicationContext reflection failed: " + e.message)
                }
            }

            if (moduleCtx == null) {
                try {
                    moduleCtx = context.createPackageContext("com.xhermes", Context.CONTEXT_IGNORE_SECURITY)
                } catch (_: Throwable) {}
            }

            val resolver = moduleCtx?.contentResolver ?: context.contentResolver
            try {
                val uri = Uri.parse("content://com.xhermes.provider/settings")
                val cursor = resolver.query(uri, null, null, null, null)
                if (cursor != null) {
                    cursor.use {
                        if (it.moveToFirst()) {
                            val idx = it.getColumnIndex("configs_json")
                            if (idx != -1) {
                                configsJson = it.getString(idx)
                                XLog.i("Retrieved configs via SettingsProvider.")
                            }
                        }
                    }
                } else {
                    XLog.w("SettingsProvider query returned null cursor.")
                }
            } catch (e: Throwable) {
                XLog.e("SettingsProvider query failed: " + e.message, e)
            }

            if (configsJson == null) {
                XLog.i("Unable to retrieve any configuration json via ContentProvider IPC.")
                return false
            }

            val jsonArray = JSONArray(configsJson)
            var matchedConfig: JSONObject? = null
            for (i in 0 until jsonArray.length()) {
                val config = jsonArray.getJSONObject(i)
                val target = config.optString("targetPackage", "").trim()
                val enabled = config.optBoolean("enabled", false)
                if (target.equals(packageName, ignoreCase = true)) {
                    if (enabled) {
                        matchedConfig = config
                    }
                    break
                }
            }

            if (matchedConfig == null) {
                XLog.i("No active config found for $packageName")
                return false
            }

            preScript = matchedConfig.optString("preScript", "")
            postScript = matchedConfig.optString("postScript", "")
            preScriptEnabled = matchedConfig.optBoolean("preScriptEnabled", true)
            postScriptEnabled = matchedConfig.optBoolean("postScriptEnabled", true)
            blockOriginalBundle = matchedConfig.optBoolean("blockOriginalBundle", false)
            injectWebView = matchedConfig.optBoolean("injectWebView", false)
            enableWebViewDebugging = matchedConfig.optBoolean("enableWebViewDebugging", false)
            webViewUrl = matchedConfig.optString("webViewUrl", "")
            hollowProcess = matchedConfig.optBoolean("hollowProcess", false)
            dynamicLibrariesEnabled = matchedConfig.optBoolean("dynamicLibrariesEnabled", false)
            bundleOptionsJson = matchedConfig.optJSONObject("bundleOptions") ?: JSONObject()

            // Always configure loopback server for Live Hermes REPL & Event Queue
            NativeFfiBridge.configureRepl(resolver, packageName)

            // Parse & stage dynamic libraries (.so) + built-in FFI bridge + Frida Gadget Ready Mode
            dynamicLibraries.clear()
            loadedLibraryIds.clear()
            fridaGadgetMeta = null
            if (dynamicLibrariesEnabled) {
                stageAndInitFfiBridge(context, resolver)
                val fgJson = matchedConfig.optJSONObject("fridaGadget")
                if (fgJson != null && fgJson.optBoolean("enabled", false)) {
                    stageFridaGadget(context, resolver, fgJson)
                } else {
                    try {
                        val libsDir = File(context.filesDir, "xhermes_libs")
                        File(libsDir, "libfrida-gadget.config.so").takeIf { it.exists() }?.delete()
                        File(libsDir, "frida-gadget-script.js").takeIf { it.exists() }?.delete()
                    } catch (_: Throwable) {}
                }
                val libsJson = matchedConfig.optJSONArray("dynamicLibraries")
                if (libsJson != null) {
                    stageDynamicLibraries(context, resolver, libsJson)
                }
            }

            // Write scripts into the target application's private internal storage
            val filesDir = context.filesDir
            if (filesDir != null) {
                val beforeFile = File(filesDir, "before-hermes-hook.js")
                val afterFile = File(filesDir, "hermes-hook.js")

                if (preScriptEnabled && preScript.isNotEmpty()) {
                    beforeFile.writeText(preScript)
                    preScriptPath = beforeFile.absolutePath
                    XLog.i("Pre-script written to target app storage: $preScriptPath")
                } else {
                    preScriptPath = null
                    if (beforeFile.exists()) beforeFile.delete()
                }

                if (postScriptEnabled && postScript.isNotEmpty()) {
                    afterFile.writeText(postScript)
                    postScriptPath = afterFile.absolutePath
                    XLog.i("Post-script written to target app storage: $postScriptPath")
                } else {
                    postScriptPath = null
                    if (afterFile.exists()) afterFile.delete()
                }
                return true
            }
            return false
        } catch (t: Throwable) {
            XLog.e("Failed to load config", t)
            return false
        }
    }

    private fun stageAndInitFfiBridge(
        context: Context,
        resolver: android.content.ContentResolver,
    ) {
        try {
            val processAbi = getProcessAbi()
            val targetLibsDir = File(context.filesDir, "xhermes_libs")
            if (!targetLibsDir.exists()) targetLibsDir.mkdirs()

            val destFile = File(targetLibsDir, "libxhermes_ffi.so")
            val ffiUri = Uri.parse("content://com.xhermes.provider/ffi/$processAbi")
            var copied = false
            resolver.openInputStream(ffiUri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
                copied = true
            }

            if (copied && destFile.exists()) {
                destFile.setReadable(true, true)
                destFile.setExecutable(true, true)
                NativeFfiBridge.init(destFile.absolutePath)
            } else {
                XLog.w("Could not stream libxhermes_ffi.so for ABI $processAbi")
            }
        } catch (t: Throwable) {
            XLog.e("Failed to stage/init NativeFfiBridge", t)
        }
    }

    private fun stageFridaGadget(
        context: Context,
        resolver: android.content.ContentResolver,
        fgObj: JSONObject,
    ) {
        val processAbi = getProcessAbi()
        val abi = fgObj.optString("abi", "any").trim().lowercase()
        if (abi != "any" && abi.isNotEmpty() && !abi.equals(processAbi, ignoreCase = true)) {
            XLog.w("Skipping Frida Gadget (ABI mismatch: lib=$abi, process=$processAbi)")
            return
        }

        val targetLibsDir = File(context.filesDir, "xhermes_libs")
        if (!targetLibsDir.exists()) targetLibsDir.mkdirs()

        val rawRelPath = fgObj.optString("fileName", "libfrida-gadget.so").replace('\\', '/').trimStart('/')
        val sourcePath = fgObj.optString("sourcePath", "").trim()
        val mode = fgObj.optString("mode", "listen").trim().lowercase()
        val address = fgObj.optString("address", "127.0.0.1").trim().ifEmpty { "127.0.0.1" }
        val port = fgObj.optInt("port", 27042).let { if (it in 1..65535) it else 27042 }
        val scriptCode = fgObj.optString("scriptCode", "")
        val loadStage = fgObj.optString("loadStage", "early").trim().lowercase()

        val gadgetFile = File(targetLibsDir, "libfrida-gadget.so")
        val configFile = File(targetLibsDir, "libfrida-gadget.config.so")
        val scriptFile = File(targetLibsDir, "frida-gadget-script.js")

        val entry = DynamicLibRuntimeEntry(
            id = "__frida_gadget__",
            name = "Frida Gadget ($mode)",
            fileName = "libfrida-gadget.so",
            abi = abi,
            loadStage = loadStage,
            sourcePath = sourcePath,
            hermesExportHint = "",
        )

        try {
            var copied = false
            if (rawRelPath.isNotEmpty() && !rawRelPath.contains("..")) {
                try {
                    val libUri = Uri.parse("content://com.xhermes.provider/libs/$rawRelPath")
                    resolver.openInputStream(libUri)?.use { input ->
                        gadgetFile.outputStream().use { output -> input.copyTo(output) }
                        copied = true
                    }
                } catch (e: Throwable) {
                    XLog.w("Provider stream failed for Frida Gadget '$rawRelPath': ${e.message}")
                }
            }
            if (!copied && sourcePath.isNotEmpty()) {
                val srcFile = File(sourcePath)
                if (srcFile.exists() && srcFile.isFile) {
                    srcFile.copyTo(gadgetFile, overwrite = true)
                    copied = true
                }
            }

            if (copied && gadgetFile.exists()) {
                gadgetFile.setReadable(true, true)
                gadgetFile.setExecutable(true, true)

                val interaction = JSONObject()
                when (mode) {
                    "script" -> {
                        scriptFile.writeText(scriptCode.ifBlank { "console.log('[XHermes] Frida Gadget script active');" })
                        scriptFile.setReadable(true, true)
                        interaction.put("type", "script")
                        interaction.put("path", scriptFile.absolutePath)
                    }
                    "wait" -> {
                        interaction.put("type", "listen")
                        interaction.put("address", address)
                        interaction.put("port", port)
                        interaction.put("on_port_conflict", "fail")
                        interaction.put("on_load", "wait")
                    }
                    else -> {
                        interaction.put("type", "listen")
                        interaction.put("address", address)
                        interaction.put("port", port)
                        interaction.put("on_port_conflict", "fail")
                        interaction.put("on_load", "resume")
                    }
                }
                val gadgetConfigJson = JSONObject().put("interaction", interaction)
                configFile.writeText(gadgetConfigJson.toString(2))
                configFile.setReadable(true, true)

                entry.stagedPath = gadgetFile.absolutePath
                fridaGadgetMeta = JSONObject().apply {
                    put("enabled", true)
                    put("mode", mode)
                    put("address", address)
                    put("port", port)
                    put("loadStage", loadStage)
                    put("configPath", configFile.absolutePath)
                }
                XLog.i("Staged Frida Gadget ($mode) -> ${gadgetFile.absolutePath} with config ${configFile.absolutePath}")
            } else {
                entry.error = "Frida Gadget binary could not be staged"
                XLog.w("Failed to stage Frida Gadget binary")
            }
        } catch (t: Throwable) {
            entry.error = t.message ?: "Frida Gadget stage error"
            XLog.e("Error staging Frida Gadget", t)
        }

        dynamicLibraries.add(entry)
    }

    private fun stageDynamicLibraries(
        context: Context,
        resolver: android.content.ContentResolver,
        libsJson: JSONArray,
    ) {
        val processAbi = getProcessAbi()
        val targetLibsDir = File(context.filesDir, "xhermes_libs")
        if (!targetLibsDir.exists()) targetLibsDir.mkdirs()

        for (i in 0 until libsJson.length()) {
            val obj = libsJson.optJSONObject(i) ?: continue
            if (!obj.optBoolean("enabled", true)) continue

            val id = obj.optString("id", "lib-$i")
            val name = obj.optString("name", "unnamed.so")
            val rawRelPath = obj.optString("fileName", name).replace('\\', '/').trimStart('/')
            val safeRelPath = if (rawRelPath.isEmpty() || rawRelPath.contains("..")) File(name).name else rawRelPath
            val abi = obj.optString("abi", "any").trim().lowercase()
            val loadStage = obj.optString("loadStage", "before_bundle").trim().lowercase()
            val sourcePath = obj.optString("sourcePath", "").trim()
            val hermesExportHint = obj.optString("hermesExportHint", "").trim()

            if (abi != "any" && abi.isNotEmpty() && !abi.equals(processAbi, ignoreCase = true)) {
                XLog.i("Skipping dynamic library '$name' (ABI mismatch: lib=$abi, process=$processAbi)")
                continue
            }

            val entry = DynamicLibRuntimeEntry(
                id = id,
                name = name,
                fileName = safeRelPath,
                abi = abi,
                loadStage = loadStage,
                sourcePath = sourcePath,
                hermesExportHint = hermesExportHint,
            )

            try {
                val destFile = File(targetLibsDir, safeRelPath)
                destFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                var copied = false

                // 1. Stream binary from XHermes SettingsProvider over Binder IPC
                if (safeRelPath.isNotEmpty()) {
                    try {
                        val libUri = Uri.parse("content://com.xhermes.provider/libs/$safeRelPath")
                        resolver.openInputStream(libUri)?.use { input ->
                            destFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                            copied = true
                        }
                    } catch (e: Throwable) {
                        XLog.w("Provider stream failed for '$safeRelPath': ${e.message}")
                    }
                }

                // 2. Fallback to direct sourcePath if provided
                if (!copied && sourcePath.isNotEmpty()) {
                    val srcFile = File(sourcePath)
                    if (srcFile.exists() && srcFile.isFile) {
                        srcFile.copyTo(destFile, overwrite = true)
                        copied = true
                    }
                }

                if (copied && destFile.exists()) {
                    destFile.setReadable(true, true)
                    destFile.setExecutable(true, true)
                    entry.stagedPath = destFile.absolutePath
                    XLog.i("Staged dynamic library '$name' -> ${destFile.absolutePath}")
                } else {
                    entry.error = "Library binary could not be staged"
                    XLog.w("Failed to stage dynamic library '$name'")
                }
            } catch (t: Throwable) {
                entry.error = t.message ?: "Stage error"
                XLog.e("Error staging dynamic library '$name'", t)
            }

            dynamicLibraries.add(entry)
        }
    }

    @Synchronized
    fun loadLibrariesForStage(stage: String) {
        if (!dynamicLibrariesEnabled || dynamicLibraries.isEmpty()) return

        for (lib in dynamicLibraries) {
            if (lib.loadStage != stage) continue
            if (loadedLibraryIds.contains(lib.id)) continue

            val path = lib.stagedPath
            if (path.isNullOrEmpty()) {
                if (lib.error == null) lib.error = "No staged path"
                continue
            }

            try {
                XLog.i("Loading dynamic library '${lib.name}' at stage '$stage' from $path")
                System.load(path)
                lib.loaded = true
                lib.error = null
                loadedLibraryIds.add(lib.id)
                XLog.i("Successfully loaded dynamic library '${lib.name}' (JNI_OnLoad invoked if present).")
            } catch (t: Throwable) {
                lib.loaded = false
                lib.error = t.message ?: t.javaClass.simpleName
                XLog.e("Failed to load dynamic library '${lib.name}' at stage '$stage'", t)
            }
        }
    }

    fun writeHermesPreludeFile(context: Context): String? {
        try {
            val filesDir = context.filesDir ?: return null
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

            val abi = getProcessAbi()
            val ffiPort = NativeFfiBridge.port
            val ffiKey = NativeFfiBridge.authKey
            val ffiReady = NativeFfiBridge.isNativeLoaded && ffiPort > 0

            val preludeJs = """
                // Auto-generated XHermes Runtime & Dynamic Library FFI Bridge Prelude (v2.1.0)
                (function() {
                  var root = typeof globalThis !== 'undefined' ? globalThis : (typeof global !== 'undefined' ? global : this);
                  var libs = ${libsArray.toString()};
                  var bundleOptions = ${bundleOptionsJson.toString()};
                  var fridaGadget = ${fridaGadgetMeta?.toString() ?: "null"};
                  var FFI_PORT = $ffiPort;
                  var FFI_KEY = "$ffiKey";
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
                      if (first === '{' || first === '[' || first === '"') {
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
                    var strPayload = typeof payload === 'string' ? payload : JSON.stringify(payload === undefined ? null : payload);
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
                    return root.fetch('http://127.0.0.1:' + FFI_PORT + '/ffi/emit', {
                      method: 'POST',
                      headers: { 'Content-Type': 'application/json', 'X-XHermes-Key': FFI_KEY },
                      body: JSON.stringify({ topic: String(topic || ''), payload: strPayload })
                    }).then(function(r) { return r.json(); });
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
                      var seen = [];
                      var json = JSON.stringify(val, function(k, v) {
                        if (typeof v === 'bigint') return v.toString() + 'n';
                        if (typeof v === 'function') return '[Function ' + (v.name || 'anonymous') + ']';
                        if (typeof v === 'object' && v !== null) {
                          if (seen.indexOf(v) !== -1) return '[Circular]';
                          seen.push(v);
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
                    root.fetch('http://127.0.0.1:' + FFI_PORT + '/repl/result', {
                      method: 'POST',
                      headers: { 'Content-Type': 'application/json', 'X-XHermes-Key': FFI_KEY },
                      body: JSON.stringify({ id: id, ok: ok, value: value || '', error: error || null })
                    }).catch(function() {});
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

                  if (LOOPBACK_READY && !root.__xhermesReplStarted && typeof setInterval === 'function') {
                    root.__xhermesReplStarted = true;
                    var replBusy = false;
                    setInterval(function() {
                      if (replBusy || typeof root.fetch !== 'function') return;
                      replBusy = true;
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
                    }, 600);
                  }

                  var bridge = {
                    version: "2.1.0",
                    abi: "$abi",
                    ffiReady: JSI_READY || FFI_READY,
                    jsiReady: JSI_READY,
                    ffiMode: JSI_READY ? 'jsi' : (FFI_READY ? 'loopback' : 'none'),
                    replReady: LOOPBACK_READY,
                    libs: libs,
                    bundleOptions: bundleOptions,
                    fridaGadget: fridaGadget,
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

            val preludeFile = File(filesDir, "xhermes-runtime-prelude.js")
            preludeFile.writeText(preludeJs)
            preludeScriptPath = preludeFile.absolutePath
            return preludeScriptPath
        } catch (t: Throwable) {
            XLog.e("Failed to write Hermes prelude file", t)
            return null
        }
    }
}
