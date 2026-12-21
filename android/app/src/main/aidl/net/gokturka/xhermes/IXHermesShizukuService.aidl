package net.gokturka.xhermes;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import net.gokturka.xhermes.IShizukuLogCallback;
import net.gokturka.xhermes.IShizukuRemoteCallback;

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
    void attachUiClient(IBinder uiToken) = 11;
    void updateRemoteSnapshot(String snapshotJson) = 12;
    void applyBackgroundExemptions(String packageName) = 13;
    void updateRemoteSnapshotFd(in ParcelFileDescriptor pfd) = 14;
    void registerRemoteCallback(IShizukuRemoteCallback callback) = 15;
    void sendRpcResponse(String reqId, String resultJson, int errorCode, String errorMessage) = 16;
    void sendRemoteNotification(String method, String paramsJson) = 17;
    void setDaemonRemoteEnabled(boolean enabled) = 18;
    String getRemoteConnectionState() = 19;
    void sendRpcResponseFd(String reqId, in ParcelFileDescriptor resultFd, int errorCode, String errorMessage) = 20;
}
