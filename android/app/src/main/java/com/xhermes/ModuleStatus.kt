package com.xhermes

/**
 * Self-scope activation probe hooked by ModuleEntry (Vector / LSPosed / NPatch — LibXposed API 101/102)
 * when com.xhermes is included in its own scope.
 */
object ModuleStatus {
    @JvmStatic
    fun isSelfHooked(): Boolean = false

    @JvmStatic
    fun getFrameworkInfo(): String = ""
}
