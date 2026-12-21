package net.gokturka.xhermes.util

import java.util.Locale

/**
 * Pure-Kotlin naming helpers shared between the module UI ([XposedRemoteStore])
 * and hooked target processes ([net.gokturka.xhermes.module.ConfigManager])
 * without pulling `io.github.libxposed.service.*` into target app classloaders.
 *
 * LibXposed `openRemoteFile(name)` forbids path separators, `.`, and `..`, so
 * relative paths are flattened deterministically into single-segment filenames.
 */
object RemoteIpcNames {
    const val REMOTE_PREFS_GROUP = "xhermes_configs"
    const val REMOTE_REPL_GROUP = "xhermes_repl"
    const val KEY_REPL_PORT = "port"
    const val KEY_REPL_TOKEN = "token"

    private val NON_SAFE_REGEX = Regex("[^a-zA-Z0-9._-]")

    fun configKeyForPackage(packageName: String): String =
        packageName.trim().lowercase(Locale.ROOT)

    fun remoteFfiFileName(abi: String): String {
        val cleanAbi = abi.trim().lowercase(Locale.ROOT).replace(NON_SAFE_REGEX, "_").ifEmpty { "arm64-v8a" }
        return "ffi_$cleanAbi.so"
    }

    fun remoteLibFileName(relPath: String): String {
        val flattened = relPath
            .replace('\\', '/')
            .trimStart('/')
            .replace("/", "__")
            .replace("..", "_")
            .replace(NON_SAFE_REGEX, "_")
            .trim('.')
            .ifEmpty { "lib.so" }
        return "lib_$flattened"
    }
}
