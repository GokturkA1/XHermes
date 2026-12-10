package com.xhermes

/**
 * Self-scope activation probe hooked by ModuleEntry (Vector / libxposed API 101)
 * and LSPatchEntry (Xposed API 82 / LSPatch) when com.xhermes is included in its own scope.
 */
object ModuleStatus {
    @JvmStatic
    fun isSelfHooked(): Boolean = false

    @JvmStatic
    fun getFrameworkInfo(): String = ""
}
