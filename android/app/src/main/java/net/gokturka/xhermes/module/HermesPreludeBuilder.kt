package net.gokturka.xhermes.module

import android.content.Context
import net.gokturka.xhermes.util.AtomicFileUtil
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
        AtomicFileUtil.writeText(targetFile, content, prefix = "xh_js_")
        return targetFile.absolutePath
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
            val versionQuoted = JSONObject.quote(net.gokturka.xhermes.BuildConfig.VERSION_NAME)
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
${HermesPreludeTransportJs.CORE_TRANSPORT_JS}
  var ABI_NAME = $abiQuoted;
${HermesPreludeFfiJs.FFI_CORE_JS}
${HermesPreludeTransportJs.EVENTS_AND_REPL_JS}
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
    getSymbols: getSymbols,
    getSymbolsSync: getSymbolsSync,
    getPtr: getPtr,
    getPtrSync: getPtrSync,
    getBaseAddress: getBaseAddress,
    getBaseAddressSync: getBaseAddressSync,
    isLoaded: isLoaded,
    isLoadedSync: isLoadedSync,
    isJNI: isJNI,
    isJNISync: isJNISync,
    isFrida: isFrida,
    isFridaSync: isFridaSync,
    wrapPtr: wrapPtr,
    unwrapPtr: unwrapPtr,
    isNullPtr: isNullPtr,
    alloc: alloc,
    allocSync: allocSync,
    free: free,
    freeSync: freeSync,
    convertPtr: convertPtr,
    convertPtrSync: convertPtrSync,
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
