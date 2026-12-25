import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState, NativeEventEmitter, NativeModules, PermissionsAndroid, Platform } from 'react-native';
import type { DialogTone } from '../components/ConfirmDialog';
import type { XhmpDeviceClient } from '../remote/xhmpClient';
import type {
  AppVersionInfo,
  DynamicLibrary,
  InstalledApp,
  InstalledBundle,
  PackageConfig,
  PersistStateFn,
  RemoteConnectionState,
  RemoteSettings,
  SavedScript,
  ShizukuStatus,
} from '../types/xhermes';

const { XHermesModule } = NativeModules;

export type DaemonMode = 'auto' | 'privileged' | 'foreground';
export type DaemonBackend = 'privileged' | 'foreground' | 'stopped';

interface UseDaemonBridgeParams {
  configs: PackageConfig[];
  scripts: SavedScript[];
  remoteSettings: RemoteSettings;
  dynamicLibraries: DynamicLibrary[];
  bundles: InstalledBundle[];
  hookedPackages: string[];
  installedApps: InstalledApp[];
  appVersion: AppVersionInfo;
  deviceAbi: string;
  isActive: boolean;
  configsRef: React.MutableRefObject<PackageConfig[]>;
  scriptsRef: React.MutableRefObject<SavedScript[]>;
  remoteSettingsRef: React.MutableRefObject<RemoteSettings>;
  dynamicLibrariesRef: React.MutableRefObject<DynamicLibrary[]>;
  bundlesRef: React.MutableRefObject<InstalledBundle[]>;
  hookedPackagesRef: React.MutableRefObject<string[]>;
  installedAppsRef: React.MutableRefObject<InstalledApp[]>;
  appVersionRef: React.MutableRefObject<AppVersionInfo>;
  deviceAbiRef: React.MutableRefObject<string>;
  isActiveRef: React.MutableRefObject<boolean>;
  xhmpClientRef: React.MutableRefObject<XhmpDeviceClient | null>;
  daemonPrefRef: React.MutableRefObject<boolean>;
  daemonModeRef: React.MutableRefObject<DaemonMode>;
  setRemoteState: React.Dispatch<React.SetStateAction<RemoteConnectionState>>;
  setRemoteError: React.Dispatch<React.SetStateAction<string | null>>;
  appendLiveLog: (entry: any) => void;
  hydrateRecentLogs: () => Promise<void> | void;
  syncLogStreamState: () => Promise<void>;
  checkModuleActive: () => Promise<void>;
  fetchHookedPackages: () => Promise<void>;
  persistCurrentState: PersistStateFn;
  showToast: (msg: string) => void;
  showNotice: (title: string, message: string, tone?: DialogTone, highlightTag?: string) => void;
  t: (key: string, params?: Record<string, string | number>) => string;
}

export function useDaemonBridge({
  configs,
  scripts,
  remoteSettings,
  dynamicLibraries,
  bundles,
  hookedPackages,
  installedApps,
  appVersion,
  deviceAbi,
  isActive,
  configsRef,
  scriptsRef,
  remoteSettingsRef,
  dynamicLibrariesRef,
  bundlesRef,
  hookedPackagesRef,
  installedAppsRef,
  appVersionRef,
  deviceAbiRef,
  isActiveRef,
  xhmpClientRef,
  daemonPrefRef,
  daemonModeRef,
  setRemoteState,
  setRemoteError,
  appendLiveLog,
  hydrateRecentLogs,
  syncLogStreamState,
  checkModuleActive,
  fetchHookedPackages,
  persistCurrentState,
  showToast,
  showNotice,
  t,
}: UseDaemonBridgeParams) {
  const [daemonRunning, setDaemonRunning] = useState<boolean>(false);
  const [daemonInitialized, setDaemonInitialized] = useState<boolean>(false);
  const [daemonMode, setDaemonMode] = useState<DaemonMode>('auto');
  const [daemonBackend, setDaemonBackend] = useState<DaemonBackend>('stopped');
  const daemonBackendRef = useRef<DaemonBackend>('stopped');
  const setDaemonBackendSync = useCallback((next: DaemonBackend) => {
    daemonBackendRef.current = next;
    setDaemonBackend(next);
  }, []);

  const [shizukuStatus, setShizukuStatus] = useState<ShizukuStatus>({
    available: false,
    granted: false,
    shouldShowRationale: false,
    version: -1,
    uid: -1,
    isSui: false,
    serviceBound: false,
    mode: 'unavailable',
  });
  const shizukuStatusRef = useRef(shizukuStatus);
  shizukuStatusRef.current = shizukuStatus;
  const shizukuReady = shizukuStatus.available && shizukuStatus.granted;

  const refreshShizukuStatus = useCallback(async () => {
    try {
      if (XHermesModule?.getShizukuStatus) {
        const raw = await XHermesModule.getShizukuStatus();
        const parsed = JSON.parse(raw);
        setShizukuStatus(parsed);
      }
    } catch {}
  }, []);

  const handleRequestShizukuPermission = useCallback(async () => {
    try {
      if (!XHermesModule?.requestShizukuPermission) {
        showNotice(t('common.error'), t('notice.shizukuUnsupported'), 'danger');
        return;
      }
      await XHermesModule.requestShizukuPermission();
      await refreshShizukuStatus();
    } catch (e: any) {
      showNotice('Shizuku / Sui', e?.message || t('notice.shizukuPermFailed'), 'warning');
    }
  }, [refreshShizukuStatus, showNotice, t]);

  const refreshDaemonStatus = useCallback(async () => {
    try {
      if (XHermesModule?.getDaemonStatus) {
        const raw = await XHermesModule.getDaemonStatus();
        const parsed = JSON.parse(raw);
        setDaemonRunning(Boolean(parsed.running));
        setDaemonBackendSync(parsed.activeBackend || (parsed.running ? 'foreground' : 'stopped'));
      } else if (XHermesModule?.isDaemonRunning) {
        const running = await XHermesModule.isDaemonRunning();
        setDaemonRunning(Boolean(running));
        setDaemonBackendSync(running ? 'foreground' : 'stopped');
      }
    } catch {}
  }, [setDaemonBackendSync]);

  const handleToggleDaemon = useCallback(
    async (enable: boolean, silent = false, modeOverride?: DaemonMode): Promise<boolean> => {
      const mode = modeOverride || daemonModeRef.current;
      const prevPref = daemonPrefRef.current;
      try {
        if (enable) {
          const needsNotifPerm =
            mode === 'foreground' || (mode === 'auto' && !shizukuStatusRef.current.granted);
          if (!silent && needsNotifPerm && Platform.OS === 'android' && Platform.Version >= 33) {
            try {
              await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
            } catch {}
          }
          if (XHermesModule?.startDaemonServiceWithMode) {
            const raw = await XHermesModule.startDaemonServiceWithMode(mode);
            const parsed = JSON.parse(raw);
            daemonPrefRef.current = true;
            setDaemonRunning(Boolean(parsed.running));
            setDaemonBackendSync(parsed.activeBackend || 'foreground');
          } else if (XHermesModule?.startDaemonService) {
            await XHermesModule.startDaemonService();
            daemonPrefRef.current = true;
            setDaemonRunning(true);
            setDaemonBackendSync('foreground');
          } else {
            throw new Error(t('notice.daemonError'));
          }
          if (!silent) showToast(t('toast.daemonStarted'));
        } else {
          if (XHermesModule?.stopDaemonService) {
            await XHermesModule.stopDaemonService();
          }
          daemonPrefRef.current = false;
          setDaemonRunning(false);
          setDaemonBackendSync('stopped');
          if (!silent) showToast(t('toast.daemonStopped'));
        }
        if (!silent) {
          await persistCurrentState({ fromRemote: true });
        }
        return true;
      } catch (e: any) {
        daemonPrefRef.current = prevPref;
        if (!silent) {
          showNotice(t('common.error'), e?.message || t('notice.daemonError'), 'danger');
        }
        return false;
      }
    },
    [daemonModeRef, daemonPrefRef, persistCurrentState, setDaemonBackendSync, showNotice, showToast, t],
  );

  const handleChangeDaemonMode = useCallback(
    async (nextMode: DaemonMode) => {
      const prevMode = daemonModeRef.current;
      setDaemonMode(nextMode);
      daemonModeRef.current = nextMode;
      if (daemonPrefRef.current) {
        const ok = await handleToggleDaemon(true, false, nextMode);
        if (!ok) {
          setDaemonMode(prevMode);
          daemonModeRef.current = prevMode;
        }
      } else {
        await persistCurrentState({ fromRemote: true });
      }
    },
    [daemonModeRef, daemonPrefRef, handleToggleDaemon, persistCurrentState],
  );

  const buildDaemonSnapshot = useCallback(
    () => ({
      enabled: remoteSettingsRef.current.enabled,
      serverUrl: remoteSettingsRef.current.serverUrl,
      token: remoteSettingsRef.current.token,
      deviceId: remoteSettingsRef.current.deviceId,
      deviceName: remoteSettingsRef.current.deviceName,
      appVersion: appVersionRef.current.versionName,
      deviceAbi: deviceAbiRef.current,
      moduleActive: isActiveRef.current,
      scripts: scriptsRef.current,
      configs: configsRef.current,
      libs: dynamicLibrariesRef.current,
      bundles: bundlesRef.current,
      hookedPackages: hookedPackagesRef.current,
      installedApps: installedAppsRef.current,
    }),
    [
      appVersionRef,
      bundlesRef,
      configsRef,
      deviceAbiRef,
      dynamicLibrariesRef,
      hookedPackagesRef,
      installedAppsRef,
      isActiveRef,
      remoteSettingsRef,
      scriptsRef,
    ],
  );

  // Subscribe to native events + consolidated single AppState foreground listener
  useEffect(() => {
    if (!XHermesModule) return;
    // Register native event listeners FIRST before querying initial state to avoid 0ms startup race condition
    const emitter = new NativeEventEmitter(XHermesModule);
    const logSub = emitter.addListener('XHermesLogEntry', (entry: any) => {
      if (!entry) return;
      appendLiveLog(entry);
      // In privileged AIDL daemon mode, XHermesShizukuService already forwards logs.entry directly over WebSocket.
      if (daemonBackendRef.current !== 'privileged') {
        xhmpClientRef.current?.notify('logs.entry', entry);
      }
    });
    const shizukuSub = emitter.addListener('XHermesShizukuStateChanged', (raw: string) => {
      try {
        const parsed = JSON.parse(raw);
        setShizukuStatus(parsed);
        // Auto-upgrade to Privileged AIDL Daemon when permission becomes ready in 'auto' mode
        if (parsed.granted && daemonPrefRef.current && daemonModeRef.current === 'auto') {
          XHermesModule?.startDaemonServiceWithMode?.('auto')
            .then((stRaw: string) => {
              try {
                const st = JSON.parse(stRaw);
                setDaemonRunning(Boolean(st.running));
                setDaemonBackendSync(st.activeBackend || 'privileged');
              } catch {}
            })
            .catch(() => {});
        }
      } catch {}
    });
    const daemonRemoteStateSub = emitter.addListener('XHermesDaemonRemoteState', (ev: any) => {
      if (!ev) return;
      if (daemonBackendRef.current === 'privileged') {
        const st = ev.state as RemoteConnectionState;
        if (st === 'connected' || st === 'connecting' || st === 'disconnected' || st === 'error') {
          setRemoteState(st);
          setRemoteError(ev.error || null);
        }
      }
    });
    const daemonRpcSub = emitter.addListener('XHermesDaemonRpcRequest', async (ev: any) => {
      if (!ev?.reqId || !ev?.method) return;
      try {
        const params = ev.paramsJson ? JSON.parse(ev.paramsJson) : {};
        const client = xhmpClientRef.current;
        if (!client) {
          await XHermesModule?.sendDaemonRpcResponse?.(ev.reqId, null, -32001, 'XHMP client not ready');
          return;
        }
        const res = await client.dispatchRpc(ev.method, params);
        await XHermesModule?.sendDaemonRpcResponse?.(ev.reqId, JSON.stringify(res ?? {}), 0, null);
      } catch (err: any) {
        const code = typeof err?.code === 'number' ? err.code : -32603;
        try {
          await XHermesModule?.sendDaemonRpcResponse?.(ev.reqId, null, code, err?.message || 'RPC execution failed');
        } catch {}
      }
    });

    refreshShizukuStatus();
    refreshDaemonStatus();
    hydrateRecentLogs();
    void syncLogStreamState();

    // Consolidated foreground resume listener (Never re-run loadSettings() on resume)
    const appStateSub = AppState.addEventListener('change', nextState => {
      if (nextState === 'active') {
        checkModuleActive();
        fetchHookedPackages();
        refreshShizukuStatus();
        refreshDaemonStatus();
        hydrateRecentLogs();
        void syncLogStreamState();
      }
    });

    return () => {
      logSub.remove();
      shizukuSub.remove();
      daemonRemoteStateSub.remove();
      daemonRpcSub.remove();
      appStateSub.remove();
    };
  }, [
    appendLiveLog,
    checkModuleActive,
    daemonModeRef,
    daemonPrefRef,
    fetchHookedPackages,
    hydrateRecentLogs,
    refreshDaemonStatus,
    refreshShizukuStatus,
    setDaemonBackendSync,
    setRemoteError,
    setRemoteState,
    syncLogStreamState,
    xhmpClientRef,
  ]);

  // Debounced snapshot sync to AIDL daemon
  useEffect(() => {
    if (!XHermesModule?.syncRemoteSnapshotToDaemon || !daemonInitialized) return;
    const timer = setTimeout(() => {
      try {
        XHermesModule.syncRemoteSnapshotToDaemon(JSON.stringify(buildDaemonSnapshot())).catch(() => {});
      } catch {}
    }, 200);
    return () => clearTimeout(timer);
  }, [
    daemonInitialized,
    buildDaemonSnapshot,
    remoteSettings,
    appVersion.versionName,
    deviceAbi,
    isActive,
    scripts,
    configs,
    dynamicLibraries,
    bundles,
    hookedPackages,
    installedApps,
  ]);

  // Single-WebSocket ownership controller (Privileged AIDL Daemon vs Foreground JS XhmpDeviceClient)
  useEffect(() => {
    if (!daemonInitialized) return;

    const daemonOwnsRemote = daemonRunning && daemonBackend === 'privileged';
    const hasValidRemote = Boolean(
      remoteSettings.enabled && remoteSettings.serverUrl.trim() && remoteSettings.token.trim(),
    );

    if (daemonOwnsRemote) {
      let cancelled = false;
      // Single-owner mode: AIDL daemon owns the WebSocket (silent disconnect avoids clobbering daemon 'connected' pill!)
      xhmpClientRef.current?.disconnect(true);
      xhmpClientRef.current?.setDaemonNotifySink((method, params) => {
        XHermesModule?.sendDaemonNotification?.(method, JSON.stringify(params || {})).catch(() => {});
      });
      // Push snapshot FIRST, then enable daemon WebSocket in FIFO order so snapshot is never null!
      (async () => {
        try {
          if (hasValidRemote) {
            await XHermesModule?.syncRemoteSnapshotToDaemon?.(JSON.stringify(buildDaemonSnapshot()));
          }
          if (cancelled) return;
          await XHermesModule?.setDaemonRemoteEnabled?.(hasValidRemote);
          if (cancelled) return;
          if (hasValidRemote) {
            const raw: string = await XHermesModule?.getDaemonRemoteState?.();
            if (cancelled) return;
            if (raw) {
              const parsed = JSON.parse(raw);
              if (parsed?.state) setRemoteState(parsed.state);
              setRemoteError(parsed?.error || null);
            }
          } else {
            setRemoteState('disconnected');
            setRemoteError(null);
          }
        } catch {}
      })();
      return () => {
        cancelled = true;
      };
    }

    // Foreground / non-AIDL mode: JS XhmpDeviceClient owns the WebSocket
    xhmpClientRef.current?.setDaemonNotifySink(null);
    XHermesModule?.setDaemonRemoteEnabled?.(false).catch(() => {});

    if (!hasValidRemote) {
      xhmpClientRef.current?.disconnect();
      return;
    }
    const timer = setTimeout(() => {
      xhmpClientRef.current?.connect(remoteSettingsRef.current);
    }, 350);
    return () => clearTimeout(timer);
  }, [
    daemonInitialized,
    daemonRunning,
    daemonBackend,
    buildDaemonSnapshot,
    remoteSettings.enabled,
    remoteSettings.serverUrl,
    remoteSettings.token,
    remoteSettings.deviceName,
    remoteSettingsRef,
    setRemoteError,
    setRemoteState,
    xhmpClientRef,
  ]);

  return {
    daemonRunning,
    daemonInitialized,
    setDaemonInitialized,
    daemonMode,
    setDaemonMode,
    daemonBackend,
    daemonBackendRef,
    shizukuStatus,
    shizukuStatusRef,
    shizukuReady,
    refreshShizukuStatus,
    handleRequestShizukuPermission,
    refreshDaemonStatus,
    handleToggleDaemon,
    handleChangeDaemonMode,
    buildDaemonSnapshot,
  };
}
