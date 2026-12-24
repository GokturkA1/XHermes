package net.gokturka.xhermes.bridge

import android.content.Context
import org.json.JSONObject

/**
 * F-Droid build stub for [FridaGadgetDownloader].
 * Automatic binary downloads from GitHub Releases are excluded from F-Droid builds;
 * users can still load their own local Custom Frida (.so) binary via SAF.
 */
object FridaGadgetDownloader {
    fun download(context: Context, version: String, abi: String, customUrl: String?): JSONObject {
        throw UnsupportedOperationException(
            "Automatic Frida Gadget download is disabled in F-Droid builds. Use Custom Frida (.so) mode instead."
        )
    }
}
