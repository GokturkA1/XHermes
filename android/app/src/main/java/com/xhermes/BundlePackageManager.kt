package com.xhermes

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class BundleValidationException(message: String) : Exception(message)

/**
 * Validates and extracts XHermes bundle archives (.zip / .xhermes).
 * Enforces ZIP magic header, Zip-Slip protection, manifest_version == 1,
 * valid package name (never 'android'), referenced file existence, and ELF magic on .so files.
 */
object BundlePackageManager {
    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
    private val OPT_KEY_REGEX = Regex("^[a-zA-Z0-9_.-]{1,64}$")
    private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    private val VALID_ABIS = setOf("any", "arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    private val VALID_STAGES = setOf("early", "before_bundle", "after_bundle")
    private val VALID_OPT_TYPES = setOf("boolean", "string", "number", "select")

    fun installFromBytes(context: Context, zipBytes: ByteArray): JSONObject {
        if (zipBytes.size < 4 ||
            zipBytes[0] != 0x50.toByte() ||
            zipBytes[1] != 0x4B.toByte() ||
            (zipBytes[2] != 0x03.toByte() && zipBytes[2] != 0x05.toByte())
        ) {
            throw BundleValidationException("Geçersiz paket türü: Dosya geçerli bir ZIP (.zip / .xhermes) arşivi değil.")
        }

        val entries = linkedMapOf<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entry = zis.nextEntry
                var totalSize = 0L
                while (entry != null) {
                    val normalized = normalizeEntryPath(entry.name)
                    if (normalized == null) {
                        throw BundleValidationException("Güvensiz arşiv yolu tespit edildi: ${entry.name}")
                    }
                    if (!entry.isDirectory && normalized.isNotEmpty()) {
                        val data = zis.readBytes()
                        totalSize += data.size
                        if (totalSize > 96L * 1024L * 1024L) {
                            throw BundleValidationException("Paket boyutu çok büyük (maksimum 96 MB).")
                        }
                        entries[normalized] = data
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: BundleValidationException) {
            throw e
        } catch (t: Throwable) {
            throw BundleValidationException("ZIP arşivi bozuk veya okunamadı: ${t.message}")
        }

        val manifestBytes = entries["manifest.json"]
            ?: throw BundleValidationException("Hatalı paket: Arşiv kökünde 'manifest.json' bulunamadı.")

        val manifest = try {
            JSONObject(String(manifestBytes, Charsets.UTF_8))
        } catch (t: Throwable) {
            throw BundleValidationException("Hatalı manifest.json: Geçerli JSON formatında değil (${t.message}).")
        }

        val manifestVersion = manifest.optInt("manifest_version", -1)
        if (manifestVersion != 1) {
            throw BundleValidationException("Desteklenmeyen manifest_version: $manifestVersion (yalnızca 1 desteklenir).")
        }

        val id = manifest.optString("id", "").trim()
        if (!ID_REGEX.matches(id)) {
            throw BundleValidationException("Hatalı manifest 'id' alanı: '$id' (küçük harf, rakam, '.', '_' veya '-' kullanın).")
        }

        val name = manifest.optString("name", "").trim()
        if (name.isEmpty()) {
            throw BundleValidationException("Hatalı manifest: 'name' alanı boş olamaz.")
        }

        val version = manifest.optString("version", "").trim()
        if (version.isEmpty()) {
            throw BundleValidationException("Hatalı manifest: 'version' alanı boş olamaz.")
        }

        val targetPackage = manifest.optString("targetPackage", "").trim()
        if (targetPackage.equals("android", ignoreCase = true)) {
            throw BundleValidationException("Güvenlik engeli: 'android' sistem paketi hedeflenemez.")
        }
        if (!PKG_REGEX.matches(targetPackage)) {
            throw BundleValidationException("Hatalı manifest 'targetPackage' alanı: '$targetPackage' geçerli bir Android paket adı değil.")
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
            if (!preRel.isNullOrEmpty()) {
                val preBytes = entries[preRel]
                    ?: throw BundleValidationException("Hatalı manifest: scripts.pre dosyası arşivde bulunamadı ('$preRel').")
                preScriptCode = String(preBytes, Charsets.UTF_8)
                preScriptFile = preRel
            }
            val postRel = normalizeEntryPath(scriptsObj.optString("post", "").trim())
            if (!postRel.isNullOrEmpty()) {
                val postBytes = entries[postRel]
                    ?: throw BundleValidationException("Hatalı manifest: scripts.post dosyası arşivde bulunamadı ('$postRel').")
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
                    ?: throw BundleValidationException("Hatalı manifest: options[$i] bir JSON nesnesi olmalıdır.")
                val key = opt.optString("key", "").trim()
                if (!OPT_KEY_REGEX.matches(key)) {
                    throw BundleValidationException("Hatalı manifest: options[$i].key ('$key') geçersiz.")
                }
                if (!seenKeys.add(key)) {
                    throw BundleValidationException("Hatalı manifest: options[$i].key ('$key') tekrar ediyor.")
                }
                val label = opt.optString("label", "").trim()
                if (label.isEmpty()) {
                    throw BundleValidationException("Hatalı manifest: options[$i].label boş olamaz.")
                }
                val type = opt.optString("type", "").trim().lowercase()
                if (!VALID_OPT_TYPES.contains(type)) {
                    throw BundleValidationException("Hatalı manifest: options[$i].type ('$type') geçersiz. Geçerli değerler: $VALID_OPT_TYPES")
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
                        val defVal = if (opt.has("default") && !opt.isNull("default")) opt.optDouble("default", 0.0) else 0.0
                        normalizedOpt.put("default", defVal)
                        defaultOptionValues.put(key, defVal)
                    }
                    "select" -> {
                        val choicesArr = opt.optJSONArray("choices")
                        if (choicesArr == null || choicesArr.length() == 0) {
                            throw BundleValidationException("Hatalı manifest: options[$i] (select) için boş olmayan 'choices' dizisi zorunludur.")
                        }
                        val cleanChoices = JSONArray()
                        var firstChoice = ""
                        for (c in 0 until choicesArr.length()) {
                            val ch = choicesArr.optString(c, "").trim()
                            if (ch.isNotEmpty()) {
                                if (firstChoice.isEmpty()) firstChoice = ch
                                cleanChoices.put(ch)
                            }
                        }
                        if (cleanChoices.length() == 0) {
                            throw BundleValidationException("Hatalı manifest: options[$i].choices geçerli seçenek içermiyor.")
                        }
                        val defVal = opt.optString("default", "").trim().ifEmpty { firstChoice }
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

        // Dynamic Libraries (.so) — isolated per-bundle directory preserving original SONAMEs
        val libsDir = File(context.filesDir, "xhermes_libs")
        if (!libsDir.exists()) libsDir.mkdirs()

        val safeBundleId = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val bundleLibsDir = File(File(libsDir, "bundles"), safeBundleId)
        // Clean previous isolated directory and any legacy prefixed files on upgrade
        if (bundleLibsDir.exists()) {
            bundleLibsDir.deleteRecursively()
        }
        val legacyPrefix = "bundle_${safeBundleId}_"
        libsDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.name.startsWith(legacyPrefix)) {
                existing.delete()
            }
        }

        val libsJson = manifest.optJSONArray("libraries") ?: JSONArray()
        val installedLibs = JSONArray()
        if (libsJson.length() > 0 && !bundleLibsDir.exists()) {
            bundleLibsDir.mkdirs()
        }
        for (i in 0 until libsJson.length()) {
            val item = libsJson.optJSONObject(i)
                ?: throw BundleValidationException("Hatalı manifest: libraries[$i] bir JSON nesnesi olmalıdır.")
            val relFile = normalizeEntryPath(item.optString("file", "").trim())
            if (relFile.isNullOrEmpty()) {
                throw BundleValidationException("Hatalı manifest: libraries[$i].file alanı zorunludur.")
            }
            val soBytes = entries[relFile]
                ?: throw BundleValidationException("Hatalı manifest: libraries[$i].file ('$relFile') arşivde bulunamadı.")
            if (soBytes.size < 4 ||
                soBytes[0] != 0x7F.toByte() ||
                soBytes[1] != 'E'.code.toByte() ||
                soBytes[2] != 'L'.code.toByte() ||
                soBytes[3] != 'F'.code.toByte()
            ) {
                throw BundleValidationException("Geçersiz kütüphane dosyası: '$relFile' geçerli bir ELF (.so) dosyası değil.")
            }

            val abi = item.optString("abi", "any").trim().lowercase()
            if (!VALID_ABIS.contains(abi)) {
                throw BundleValidationException("Hatalı manifest: libraries[$i].abi ('$abi') geçersiz. Geçerli değerler: $VALID_ABIS")
            }

            val loadStage = item.optString("loadStage", "before_bundle").trim().lowercase()
            if (!VALID_STAGES.contains(loadStage)) {
                throw BundleValidationException("Hatalı manifest: libraries[$i].loadStage ('$loadStage') geçersiz. Geçerli değerler: $VALID_STAGES")
            }

            val origBaseName = File(relFile).name
            val displayName = item.optString("name", "").trim().ifEmpty { origBaseName }
            val storedRelPath = "bundles/$safeBundleId/$origBaseName"
            val outFile = File(bundleLibsDir, origBaseName)
            outFile.writeBytes(soBytes)

            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(soBytes)
                .joinToString("") { "%02x".format(it) }

            installedLibs.put(
                JSONObject().apply {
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
            )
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

    fun deleteBundleFiles(context: Context, bundleId: String) {
        val libsDir = File(context.filesDir, "xhermes_libs")
        if (!libsDir.exists()) return
        val safeBundleId = bundleId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val bundleLibsDir = File(File(libsDir, "bundles"), safeBundleId)
        if (bundleLibsDir.exists()) {
            bundleLibsDir.deleteRecursively()
        }
        val prefix = "bundle_${safeBundleId}_"
        libsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith(prefix)) f.delete()
        }
    }

    private fun normalizeEntryPath(raw: String): String? {
        if (raw.isEmpty()) return ""
        val cleaned = raw.replace('\\', '/').removePrefix("./")
        if (cleaned.startsWith("/") || cleaned.contains("..")) return null
        return cleaned
    }
}
