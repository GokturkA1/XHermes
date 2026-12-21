package net.gokturka.xhermes;

import android.os.ParcelFileDescriptor;

oneway interface IShizukuRemoteCallback {
    void onConnectionStateChanged(String state, String errorMessage);
    void onRpcRequest(String reqId, String method, String paramsJson);
    void onRpcRequestFd(String reqId, String method, in ParcelFileDescriptor paramsFd);
}
