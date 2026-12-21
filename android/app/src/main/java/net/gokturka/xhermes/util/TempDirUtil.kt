package net.gokturka.xhermes.util

import java.io.File

/**
 * Resolves a writable temporary directory for privileged daemon / Binder FD transfers.
 */
object TempDirUtil {
    fun resolveWritableTempDir(): File {
        val candidates = listOfNotNull(
            File("/data/local/tmp"),
            System.getProperty("java.io.tmpdir")?.let { File(it) },
        )
        for (dir in candidates) {
            if (dir.exists() && dir.isDirectory && dir.canWrite()) {
                return dir
            }
        }
        return File("/data/local/tmp")
    }
}
