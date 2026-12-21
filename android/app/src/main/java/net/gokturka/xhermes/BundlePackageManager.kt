package net.gokturka.xhermes

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

class BundleValidationException(message: String) : Exception(message)

/**
 * Validates and extracts XHermes bundle archives (.zip / .xhermes).
 * Enforces ZIP magic header, streaming ZIP-bomb caps, Zip-Slip protection, manifest_version == 1,
 * valid package name (never 'android'), referenced file existence, ELF magic on .so files,
 * multi-ABI isolation, and validate-before-swap upgrades.
 */
object BundlePackageManager {
    private const val MAX_ARCHIVE_UNCOMPRESSED_BYTES = 96L * 1024L * 1024L
    private const val MAX_ENTRY_BYTES = 64L * 1024L * 1024L
    private const val MAX_ENTRIES = 512

    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
    private val OPT_KEY_REGEX = Regex("^[a-zA-Z0-9_.-]{1,64}$")
    private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    private val VALID_ABIS = setOf("any", "arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    private val VALID_STAGES = setOf("early", "before_bundle", "after_bundle")
    private val VALID_OPT_TYPES = setOf("boolean", "string", "number", "select")

    @Synchronized
    fun installFromBytes(context: Context, zipBytes: ByteArray): JSONObject {
        if (zipBytes.size < 4 ||
            zipBytes[0] != 0x50.toByte() ||
            zipBytes[1] != 0x4B.toByte() ||
            !((zipBytes[2] == 0x03.toByte() && zipBytes[3] == 0x04.toByte()) ||
              (zipBytes[2] == 0x05.toByte() && zipBytes[3] == 0x06.toByte()))
        ) {
            throw BundleValidationException("Invalid bundle file: not a valid ZIP (.zip / .xhermes) archive.")
        }

        val entries = linkedMapOf<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entry = zis.nextEntry
                var totalSize = 0L
                var entryCount = 0
                val readBuf = ByteArray(16384)
                while (entry != null) {
                    entryCount++
                    if (entryCount > MAX_ENTRIES) {
                        throw BundleValidationException("Archive contains too many entries (max $MAX_ENTRIES).")
                    }
                    val normalized = normalizeEntryPath(entry.name)
                        ?: throw BundleValidationException("Unsafe archive path detected: ${entry.name}")
                    if (!entry.isDirectory && normalized.isNotEmpty()) {
                        val out = ByteArrayOutputStream()
                        var entrySize = 0L
                        while (true) {
                            val n = zis.read(readBuf)
                            if (n <= 0) break
                            entrySize += n
                            totalSize += n
                            if (entrySize > MAX_ENTRY_BYTES || totalSize > MAX_ARCHIVE_UNCOMPRESSED_BYTES) {
                                throw BundleValidationException("Bundle uncompressed size exceeds limit (max 96 MB).")
                            }
                            out.write(readBuf, 0, n)
                        }
                        entries[normalized] = out.toByteArray()
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: BundleValidationException) {
            throw e
        } catch (t: Throwable) {
            throw BundleValidationException("ZIP archive is corrupted or unreadable: ${t.message}")
        }

        val manifestBytes = entries["manifest.json"]
            ?: throw BundleValidationException("Invalid bundle: 'manifest.json' not found at archive root.")

        val manifest = try {
            JSONObject(String(manifestBytes, Charsets.UTF_8))
        } catch (t: Throwable) {
            throw BundleValidationException("Invalid manifest.json: malformed JSON (${t.message}).")
        }

        val manifestVersion = manifest.optInt("manifest_version", -1)
        if (manifestVersion != 1) {
            throw BundleValidationException("Unsupported manifest_version: $manifestVersion (only 1 is supported).")
        }

        val id = manifest.optString("id", "").trim()
        if (!ID_REGEX.matches(id) || id == "." || id == ".." || id.contains("..")) {
            throw BundleValidationException("Invalid manifest 'id': '$id' (use lowercase letters, digits, '.', '_' or '-').")
        }

        val name = manifest.optString("name", "").trim()
        if (name.isEmpty()) {
            throw BundleValidationException("Invalid manifest: 'name' cannot be empty.")
        }

        val version = manifest.optString("version", "").trim()
        if (version.isEmpty()) {
            throw BundleValidationException("Invalid manifest: 'version' cannot be empty.")
        }

        val targetPackage = manifest.optString("targetPackage", "").trim()
        if (targetPackage.equals("android", ignoreCase = true)) {
            throw BundleValidationException("Security block: system package 'android' cannot be targeted.")
        }
        if (!PKG_REGEX.matches(targetPackage)) {
            throw BundleValidationException("Invalid manifest 'targetPackage': '$targetPackage' is not a valid Android package name.")
        }

        val author = manifest.optString("author", "").trim()
        val description = manifest.optString("description", "").trim()

        // Settings
        val settingsObj = manifest.optJSONObject("settings") ?: JSONObject()
        val parsedSettings = JSONObject().apply {
            put("blockOriginalBundle", settingsObj.optBoolean("blockOriginalBundle", false))
            put("injectWebView", settingsObj.optBoolean("injectWebView", false))
            put("enableWebViewDebugging", settingsObj.optBoolean("enableWebViewDebugging", false))
            put("webViewUrl", settingsObj.optString("webViewUrl", "").trim())
            put("hollowProcess", settingsObj.optBoolean("hollowProcess", false))
        }

        // Scripts
        val scriptsObj = manifest.optJSONObject("scripts")
        var preScriptCode = ""
        var postScriptCode = ""
        var preScriptFile = ""
        var postScriptFile = ""

        if (scriptsObj != null) {
            val preRel = normalizeEntryPath(scriptsObj.optString("pre", "").trim())
            if (preRel == null) {
                throw BundleValidationException("Invalid manifest: unsafe scripts.pre path.")
            }
            if (preRel.isNotEmpty()) {
                val preBytes = entries[preRel]
                    ?: throw BundleValidationException("Invalid manifest: scripts.pre file not found in archive ('$preRel').")
                preScriptCode = String(preBytes, Charsets.UTF_8)
                preScriptFile = preRel
            }
            val postRel = normalizeEntryPath(scriptsObj.optString("post", "").trim())
            if (postRel == null) {
                throw BundleValidationException("Invalid manifest: unsafe scripts.post path.")
            }
            if (postRel.isNotEmpty()) {
                val postBytes = entries[postRel]
                    ?: throw BundleValidationException("Invalid manifest: scripts.post file not found in archive ('$postRel').")
                postScriptCode = String(postBytes, Charsets.UTF_8)
                postScriptFile = postRel
            }
        }

        // User-configurable Options Schema (manifest.options)
        val optionsSchema = JSONArray()
        val defaultOptionValues = JSONObject()
        val rawOptions = manifest.optJSONArray("options")
        if (rawOptions != null) {
            val seenKeys = mutableSetOf<String>()
            for (i in 0 until rawOptions.length()) {
                val opt = rawOptions.optJSONObject(i)
                    ?: throw BundleValidationException("Invalid manifest: options[$i] must be a JSON object.")
                val key = opt.optString("key", "").trim()
                if (!OPT_KEY_REGEX.matches(key)) {
                    throw BundleValidationException("Invalid manifest: options[$i].key ('$key') is invalid.")
                }
                if (!seenKeys.add(key)) {
                    throw BundleValidationException("Invalid manifest: duplicate options[$i].key ('$key').")
                }
                val label = opt.optString("label", "").trim()
                if (label.isEmpty()) {
                    throw BundleValidationException("Invalid manifest: options[$i].label cannot be empty.")
                }
                val type = opt.optString("type", "").trim().lowercase(Locale.ROOT)
                if (!VALID_OPT_TYPES.contains(type)) {
                    throw BundleValidationException("Invalid manifest: options[$i].type ('$type') is invalid. Valid: $VALID_OPT_TYPES")
                }
                val desc = opt.optString("description", "").trim()
                val normalizedOpt = JSONObject().apply {
                    put("key", key)
                    put("label", label)
                    put("type", type)
                    if (desc.isNotEmpty()) put("description", desc)
                }

                when (type) {
                    "boolean" -> {
                        val defVal = opt.optBoolean("default", false)
                        normalizedOpt.put("default", defVal)
                        defaultOptionValues.put(key, defVal)
                    }
                    "number" -> {
                        val rawDef = if (opt.has("default") && !opt.isNull("default")) opt.optDouble("default", 0.0) else 0.0
                        val defVal = if (rawDef.isNaN() || rawDef.isInfinite()) 0.0 else rawDef
                        normalizedOpt.put("default", defVal)
                        defaultOptionValues.put(key, defVal)
                    }
                    "select" -> {
                        val choicesArr = opt.optJSONArray("choices")
                        if (choicesArr == null || choicesArr.length() == 0) {
                            throw BundleValidationException("Invalid manifest: options[$i] (select) requires non-empty 'choices'.")
                        }
                        val cleanChoices = JSONArray()
                        val validChoiceSet = linkedSetOf<String>()
                        for (c in 0 until choicesArr.length()) {
                            val ch = choicesArr.optString(c, "").trim()
                            if (ch.isNotEmpty() && validChoiceSet.add(ch)) {
                                cleanChoices.put(ch)
                            }
                        }
                        if (validChoiceSet.isEmpty()) {
                            throw BundleValidationException("Invalid manifest: options[$i].choices has no valid options.")
                        }
                        val rawDefault = opt.optString("default", "").trim()
                        val defVal = if (validChoiceSet.contains(rawDefault)) rawDefault else validChoiceSet.first()
                        normalizedOpt.put("choices", cleanChoices)
                        normalizedOpt.put("default", defVal)
                        defaultOptionValues.put(key, defVal)
                    }
                    else -> {
                        val defVal = opt.optString("default", "")
                        normalizedOpt.put("default", defVal)
                        defaultOptionValues.put(key, defVal)
                    }
                }
                optionsSchema.put(normalizedOpt)
            }
        }

        // Validate ALL libraries BEFORE mutating or deleting any existing files on disk
        val libsJson = manifest.optJSONArray("libraries") ?: JSONArray()
        val safeBundleId = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val stagedEntries = mutableListOf<Triple<String, ByteArray, JSONObject>>()
        val seenLibKeys = mutableSetOf<String>()

        for (i in 0 until libsJson.length()) {
            val item = libsJson.optJSONObject(i)
                ?: throw BundleValidationException("Invalid manifest: libraries[$i] must be a JSON object.")
            val relFile = normalizeEntryPath(item.optString("file", "").trim())
            if (relFile.isNullOrEmpty()) {
                throw BundleValidationException("Invalid manifest: libraries[$i].file is required.")
            }
            val soBytes = entries[relFile]
                ?: throw BundleValidationException("Invalid manifest: libraries[$i].file ('$relFile') not found in archive.")
            if (soBytes.size < 4 ||
                soBytes[0] != 0x7F.toByte() ||
                soBytes[1] != 'E'.code.toByte() ||
                soBytes[2] != 'L'.code.toByte() ||
                soBytes[3] != 'F'.code.toByte()
            ) {
                throw BundleValidationException("Invalid library file: '$relFile' is not a valid ELF (.so) binary.")
            }

            val abi = item.optString("abi", "any").trim().lowercase(Locale.ROOT)
            if (!VALID_ABIS.contains(abi)) {
                throw BundleValidationException("Invalid manifest: libraries[$i].abi ('$abi') is invalid. Valid: $VALID_ABIS")
            }

            val loadStage = item.optString("loadStage", "before_bundle").trim().lowercase(Locale.ROOT)
            if (!VALID_STAGES.contains(loadStage)) {
                throw BundleValidationException("Invalid manifest: libraries[$i].loadStage ('$loadStage') is invalid. Valid: $VALID_STAGES")
            }

            val origBaseName = File(relFile).name
            if (origBaseName.isEmpty() || origBaseName == "." || origBaseName == "..") {
                throw BundleValidationException("Invalid library filename: '$relFile'.")
            }
            // Isolate per ABI so multi-ABI bundles never overwrite each other's .so files
            val subRelPath = "$abi/$origBaseName"
            if (!seenLibKeys.add(subRelPath)) {
                throw BundleValidationException("Duplicate library '$origBaseName' for ABI '$abi' in manifest.")
            }
            val displayName = item.optString("name", "").trim().ifEmpty { origBaseName }
            val storedRelPath = "bundles/$safeBundleId/$subRelPath"

            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(soBytes)
                .joinToString("") { "%02x".format(it) }

            val libMeta = JSONObject().apply {
                put("id", "blib_${id}_$i")
                put("name", displayName)
                put("fileName", storedRelPath)
                put("abi", abi)
                put("loadStage", loadStage)
                put("enabled", true)
                put("sizeBytes", soBytes.size)
                put("sha256", sha256)
                put("hermesExportHint", item.optString("hermesExportHint", "").trim())
            }
            stagedEntries.add(Triple(subRelPath, soBytes, libMeta))
        }

        // Write validated libraries into a temporary staging dir, then swap into place atomically
        val libsDir = File(context.filesDir, "xhermes_libs")
        val bundlesRoot = File(libsDir, "bundles")
        if (!bundlesRoot.exists()) bundlesRoot.mkdirs()

        val bundleLibsDir = File(bundlesRoot, safeBundleId)
        val stagingDir = File(bundlesRoot, ".staging_${safeBundleId}_${System.nanoTime()}")
        val installedLibs = JSONArray()

        try {
            if (stagedEntries.isNotEmpty()) {
                stagingDir.mkdirs()
                for ((subRelPath, soBytes, libMeta) in stagedEntries) {
                    val outFile = File(stagingDir, subRelPath)
                    outFile.parentFile?.mkdirs()
                    outFile.writeBytes(soBytes)
                    installedLibs.put(libMeta)
                }
            }

            // Validation & staging succeeded: now swap into bundleLibsDir
            val backupDir = File(bundlesRoot, ".old_${safeBundleId}_${System.nanoTime()}")
            val hadExisting = bundleLibsDir.exists()
            if (hadExisting) {
                if (!bundleLibsDir.renameTo(backupDir)) {
                    bundleLibsDir.deleteRecursively()
                }
            }
            if (stagedEntries.isNotEmpty()) {
                if (!stagingDir.renameTo(bundleLibsDir)) {
                    stagingDir.copyRecursively(bundleLibsDir, overwrite = true)
                    stagingDir.deleteRecursively()
                }
            }
            if (backupDir.exists()) {
                backupDir.deleteRecursively()
            }

            val legacyPrefix = "bundle_${safeBundleId}_"
            libsDir.listFiles()?.forEach { existing ->
                if (existing.isFile && existing.name.startsWith(legacyPrefix)) {
                    existing.delete()
                }
            }
        } catch (t: Throwable) {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            throw BundleValidationException("Failed to install bundle libraries: ${t.message}")
        }

        return JSONObject().apply {
            put("id", id)
            put("manifestVersion", manifestVersion)
            put("name", name)
            put("version", version)
            put("author", author)
            put("description", description)
            put("targetPackage", targetPackage)
            put("enabled", true)
            put("installedAt", System.currentTimeMillis())
            put("settings", parsedSettings)
            put("preScript", preScriptCode)
            put("postScript", postScriptCode)
            put("preScriptFile", preScriptFile)
            put("postScriptFile", postScriptFile)
            put("libraries", installedLibs)
            put("optionsSchema", optionsSchema)
            put("optionValues", defaultOptionValues)
        }
    }

    @Synchronized
    fun deleteBundleFiles(context: Context, bundleId: String) {
        val trimmed = bundleId.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == ".." || trimmed.contains("..") || !ID_REGEX.matches(trimmed)) {
            return
        }
        val libsDir = File(context.filesDir, "xhermes_libs")
        if (!libsDir.exists()) return
        val bundlesRoot = File(libsDir, "bundles").canonicalFile
        val safeBundleId = trimmed.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        if (safeBundleId.isEmpty() || safeBundleId == "." || safeBundleId == "..") return

        val bundleLibsDir = File(bundlesRoot, safeBundleId).canonicalFile
        if (bundleLibsDir.path.startsWith(bundlesRoot.path + File.separator) && bundleLibsDir.exists()) {
            bundleLibsDir.deleteRecursively()
        }
        val prefix = "bundle_${safeBundleId}_"
        libsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith(prefix)) f.delete()
        }
    }

    private fun normalizeEntryPath(raw: String): String? {
        if (raw.isEmpty()) return ""
        var cleaned = raw.replace('\\', '/')
        while (cleaned.startsWith("./")) {
            cleaned = cleaned.removePrefix("./")
        }
        if (cleaned.startsWith("/")) return null
        val segments = cleaned.split("/")
        if (segments.any { it == ".." || it == "." }) return null
        return cleaned
    }
}
