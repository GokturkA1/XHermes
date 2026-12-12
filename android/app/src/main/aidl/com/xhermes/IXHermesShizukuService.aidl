package com.xhermes;

import com.xhermes.IShizukuLogCallback;

interface IXHermesShizukuService {
    void destroy() = 16777114;
    int getUid();
    boolean forceStopPackage(String packageName);
    boolean launchPackage(String packageName);
    boolean startLogcat(IShizukuLogCallback callback);
    void stopLogcat();
}
