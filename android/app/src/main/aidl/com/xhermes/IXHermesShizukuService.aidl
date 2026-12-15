package com.xhermes;

import com.xhermes.IShizukuLogCallback;

interface IXHermesShizukuService {
    void destroy() = 16777114;
    int getUid() = 1;
    boolean forceStopPackage(String packageName) = 2;
    boolean launchPackage(String packageName) = 3;
    boolean startLogcat(IShizukuLogCallback callback) = 4;
    void stopLogcat() = 5;
    boolean ping() = 6;
    long getUptimeMs() = 7;
    boolean isLogcatRunning() = 8;
    String getRecentLogsJson(int limit) = 9;
    void clearRecentLogs() = 10;
}
