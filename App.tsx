import React, { useEffect, useState, useRef, useCallback, useMemo } from 'react';
import {
  ActivityIndicator,
  Animated,
  AppState,
  Linking,
  NativeEventEmitter,
  NativeModules,
  PermissionsAndroid,
  Platform,
  Share,
  StatusBar,
  Text,
  View,
} from 'react-native';
import { initialWindowMetrics, SafeAreaProvider } from 'react-native-safe-area-context';
import { AppShell } from './src/components/AppShell';
import { BundleDetailModal } from './src/components/BundleDetailModal';
import { ConfirmDialog, ConfirmDialogState, DialogTone } from './src/components/ConfirmDialog';
import { NavTabKey } from './src/components/NavIcons';
import { SymbolsModal } from './src/components/SymbolsModal';
import { compareSemver, createDefaultRemoteSettings, DEFAULT_SCRIPTS } from './src/constants/defaults';
import { useXhmpRemote } from './src/hooks/useXhmpRemote';
import { I18nProvider, LanguageMode, resolveLocale, translate } from './src/i18n';
import { XhmpDeviceClient } from './src/remote/xhmpClient';
import { AppsScreen } from './src/screens/AppsScreen';
import { HomeScreen } from './src/screens/HomeScreen';
import { LogFilterCategory, LogsScreen } from './src/screens/LogsScreen';
import { ModulesScreen } from './src/screens/ModulesScreen';
import { ScriptsScreen } from './src/screens/ScriptsScreen';
import { SettingsScreen } from './src/screens/SettingsScreen';
import {
  createStyles,
  DARK_PALETTE,
  LIGHT_PALETTE,
  NavLayoutMode,
  ThemeCtx,
  ThemeMode,
} from './src/theme/theme';
import { parsePairingPayload } from './src/utils/pairing';
import { buildNativeConfigsPayload, reconstructLegacyConfigs } from './src/utils/settingsSerializer';
import {
  AppVersionInfo,
  DynamicLibrary,
  FridaReleaseInfo,
  InstalledApp,
  InstalledBundle,
  LibraryAbi,
  LibraryLoadStage,
  LibrarySymbolsData,
  LiveLogItem,
  ModuleStatusDetail,
  PackageConfig,
  RemoteConnectionState,
  RemoteSettings,
  SavedScript,
  ShizukuStatus,
  UpdateCheckState,
} from './src/types/xhermes';
import pkgJson from './package.json';

const { XHermesModule } = NativeModules;

// ── Main App ─────────────────────────────────────────────────────────────────
export default function App() {
  const [themeMode, setThemeMode] = useState<ThemeMode>('dark');
  const [navLayout, setNavLayout] = useState<NavLayoutMode>('floating');
  const [languageMode, setLanguageMode] = useState<LanguageMode>('system');
  const [daemonRunning, setDaemonRunning] = useState<boolean>(false);
  const [daemonInitialized, setDaemonInitialized] = useState<boolean>(false);
  const [daemonMode, setDaemonMode] = useState<'auto' | 'privileged' | 'foreground'>('auto');
  const [daemonBackend, setDaemonBackend] = useState<'privileged' | 'foreground' | 'stopped'>('stopped');
  const daemonBackendRef = useRef<'privileged' | 'foreground' | 'stopped'>('stopped');
  const setDaemonBackendSync = useCallback((next: 'privileged' | 'foreground' | 'stopped') => {
    daemonBackendRef.current = next;
    setDaemonBackend(next);
  }, []);
  const daemonPrefRef = useRef<boolean>(true);
  const daemonModeRef = useRef<'auto' | 'privileged' | 'foreground'>('auto');
  const [selectedBundleDetailId, setSelectedBundleDetailId] = useState<string | null>(null);
  const returnBundleDetailIdRef = useRef<string | null>(null);
  const pendingPairingUrlRef = useRef<string | null>(null);
  const saveQueueRef = useRef<Promise<void>>(Promise.resolve());
  const symbolsReqIdRef = useRef<number>(0);
  const logSeqRef = useRef<number>(1);
  const toastAnimRef = useRef<Animated.CompositeAnimation | null>(null);
  const themeModeRef = useRef<ThemeMode>('dark');
  const navLayoutRef = useRef<NavLayoutMode>('floating');
  const languageModeRef = useRef<LanguageMode>('system');
  themeModeRef.current = themeMode;
  navLayoutRef.current = navLayout;
  languageModeRef.current = languageMode;

  const activeLocale = useMemo(() => resolveLocale(languageMode), [languageMode]);
  const t = useCallback(
    (key: string, params?: Record<string, string | number>) => translate(activeLocale, key, params),
    [activeLocale],
  );

  const C = themeMode === 'light' ? LIGHT_PALETTE : DARK_PALETTE;
  const s = useMemo(() => createStyles(C), [C]);
  const themeCtxValue = useMemo(() => ({ C, s }), [C, s]);

  const [isActive, setIsActive] = useState<boolean>(false);
  const [loading, setLoading] = useState<boolean>(true);
  const [currentTab, setCurrentTab] = useState<NavTabKey>('home');

  // Data
  const [configs, setConfigs] = useState<PackageConfig[]>([]);
  const [selectedConfigId, setSelectedConfigId] = useState<string | null>(null);
  const [scripts, setScripts] = useState<SavedScript[]>(DEFAULT_SCRIPTS);
  const [selectedScriptId, setSelectedScriptId] = useState<string | null>(null);

  // Input states
  const [newPackageInput, setNewPackageInput] = useState('');
  const [newScriptName, setNewScriptName] = useState('');
  const [newScriptCode, setNewScriptCode] = useState('');
  const [newScriptType, setNewScriptType] = useState<'pre' | 'post'>('pre');

  // Installed apps
  const [installedApps, setInstalledApps] = useState<InstalledApp[]>([]);
  const [installedAppsLoading, setInstalledAppsLoading] = useState<boolean>(true);
  const [searchQuery, setSearchQuery] = useState('');
  const [filterRNOnly, setFilterRNOnly] = useState(true);

  // Accessibility offset
  const [uiOffset, setUiOffset] = useState(0);

  // Hooked packages from framework
  const [hookedPackages, setHookedPackages] = useState<string[]>([]);

  // Remote XHMP v1 connection state
  const [remoteSettings, setRemoteSettings] = useState<RemoteSettings>(createDefaultRemoteSettings);
  const [remoteState, setRemoteState] = useState<RemoteConnectionState>('disconnected');

  // Live Logcat Stream state
  const [liveLogs, setLiveLogs] = useState<LiveLogItem[]>([]);
  const [logStreaming, setLogStreaming] = useState(false);
  const [logFilterCat, setLogFilterCat] = useState<LogFilterCategory>('all');

  // GitHub Release Update Checker state
  const [updateCheck, setUpdateCheck] = useState<UpdateCheckState>({ checking: false });
  const [updateBannerDismissed, setUpdateBannerDismissed] = useState(false);

  // Styled MD3 Confirm Dialog state
  const [confirmDialog, setConfirmDialog] = useState<ConfirmDialogState | null>(null);
  const showNotice = useCallback((title: string, message: string, tone: DialogTone = 'warning', highlightTag?: string) => {
    setConfirmDialog({
      visible: true,
      title,
      message,
      tone,
      highlightTag,
      singleAction: true,
      confirmLabel: t('common.ok'),
    });
  }, [t]);

  // Official Frida Gadget GitHub Releases state
  const [fridaReleases, setFridaReleases] = useState<FridaReleaseInfo[]>([]);
  const [fridaReleasesLoading, setFridaReleasesLoading] = useState(false);
  const [fridaDownloadingVersion, setFridaDownloadingVersion] = useState<string | null>(null);

  // Shizuku / Sui state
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
  const [remoteError, setRemoteError] = useState<string | null>(null);

  // Module status detail, APK version, ABI, and Dynamic Libraries (.so)
  const [moduleStatus, setModuleStatus] = useState<ModuleStatusDetail>({
    active: false,
    method: 'inactive',
    frameworkInfo: '',
  });
  const [appVersion, setAppVersion] = useState<AppVersionInfo>({
    versionName: pkgJson.version || '1.0.0',
    versionCode: 100,
  });
  const [deviceAbi, setDeviceAbi] = useState<string>('arm64-v8a');
  const [dynamicLibraries, setDynamicLibraries] = useState<DynamicLibrary[]>([]);
  const [bundles, setBundles] = useState<InstalledBundle[]>([]);
  const [newLibName, setNewLibName] = useState('');
  const [newLibStage, setNewLibStage] = useState<LibraryLoadStage>('before_bundle');
  const [newLibAbi, setNewLibAbi] = useState<LibraryAbi>('any');
  const [newLibExportHint, setNewLibExportHint] = useState('');

  // Symbol viewer modal state
  const [symbolsModalLib, setSymbolsModalLib] = useState<DynamicLibrary | null>(null);
  const [symbolsLoading, setSymbolsLoading] = useState(false);
  const [symbolsData, setSymbolsData] = useState<{ functions: string[]; objects: string[]; other: string[]; total: number } | null>(null);
  const [symbolsError, setSymbolsError] = useState<string | null>(null);
  const [symbolsSearch, setSymbolsSearch] = useState('');

  // Refs for fresh state inside WebSocket RPC callbacks
  const configsRef = useRef<PackageConfig[]>(configs);
  const scriptsRef = useRef<SavedScript[]>(scripts);
  const remoteSettingsRef = useRef<RemoteSettings>(remoteSettings);
  const dynamicLibrariesRef = useRef<DynamicLibrary[]>(dynamicLibraries);
  const bundlesRef = useRef<InstalledBundle[]>(bundles);
  const isActiveRef = useRef<boolean>(isActive);
  const moduleStatusRef = useRef<ModuleStatusDetail>(moduleStatus);
  const appVersionRef = useRef<AppVersionInfo>(appVersion);
  const deviceAbiRef = useRef<string>(deviceAbi);
  const installedAppsRef = useRef<InstalledApp[]>(installedApps);
  const hookedPackagesRef = useRef<string[]>(hookedPackages);
  const xhmpClientRef = useRef<XhmpDeviceClient | null>(null);
  const scriptSaveTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const remoteSaveTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const configSaveTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const bundleOptSaveTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  configsRef.current = configs;
  scriptsRef.current = scripts;
  remoteSettingsRef.current = remoteSettings;
  dynamicLibrariesRef.current = dynamicLibraries;
  bundlesRef.current = bundles;
  isActiveRef.current = isActive;
  moduleStatusRef.current = moduleStatus;
  appVersionRef.current = appVersion;
  deviceAbiRef.current = deviceAbi;
  installedAppsRef.current = installedApps;
  hookedPackagesRef.current = hookedPackages;

  // Toast
  const toastOpacity = useRef(new Animated.Value(0)).current;
  const [toastMessage, setToastMessage] = useState('');

  // Status pulse animation
  const pulseAnim = useRef(new Animated.Value(1)).current;

  useEffect(() => {
    loadSettings();
    checkModuleActive();
    fetchAppVersion();
    fetchDeviceAbi();
    fetchInstalledApps();
    fetchHookedPackages();

    // 1. AppState listener: only refresh lightweight runtime status on foreground resume
    //    (Never re-run loadSettings() on resume — prevents picker/QR data-loss race & Android 13+ permission loops)
    const subscription = AppState.addEventListener('change', (nextAppState) => {
      if (nextAppState === 'active') {
        checkModuleActive();
        fetchHookedPackages();
      }
    });

    // 2. Periodic refresh every 5 seconds ONLY while UI is active in the foreground
    const interval = setInterval(() => {
      if (AppState.currentState === 'active') {
        checkModuleActive();
        fetchHookedPackages();
      }
    }, 5000);

    return () => {
      subscription.remove();
      clearInterval(interval);
      if (scriptSaveTimerRef.current) clearTimeout(scriptSaveTimerRef.current);
      if (remoteSaveTimerRef.current) clearTimeout(remoteSaveTimerRef.current);
      if (configSaveTimerRef.current) clearTimeout(configSaveTimerRef.current);
      if (bundleOptSaveTimerRef.current) clearTimeout(bundleOptSaveTimerRef.current);
      xhmpClientRef.current?.disconnect(true);
    };
  }, []);

  // Initialize XHMP v1 Remote Device Client
  useXhmpRemote({
    clientRef: xhmpClientRef,
    configsRef,
    scriptsRef,
    remoteSettingsRef,
    dynamicLibrariesRef,
    bundlesRef,
    isActiveRef,
    moduleStatusRef,
    appVersionRef,
    deviceAbiRef,
    installedAppsRef,
    hookedPackagesRef,
    shizukuStatusRef,
    setConfigs,
    setScripts,
    setDynamicLibraries,
    setBundles,
    setLogStreaming,
    setRemoteState,
    setRemoteError,
    saveStateToNative: (...args) => saveStateToNative(...args),
    showToast: msg => showToast(msg),
    t,
  });

  // Subscribe to native XHermesLogEntry & XHermesShizukuStateChanged events
  const refreshShizukuStatus = useCallback(async () => {
    try {
      if (XHermesModule?.getShizukuStatus) {
        const raw = await XHermesModule.getShizukuStatus();
        const parsed = JSON.parse(raw);
        setShizukuStatus(parsed);
      }
    } catch {}
  }, []);

  const handleRequestShizukuPermission = async () => {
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
  };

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

  const hydrateRecentLogs = useCallback(async () => {
    try {
      if (XHermesModule?.getRecentLogs) {
        const raw = await XHermesModule.getRecentLogs(250);
        const parsed = JSON.parse(raw);
        if (Array.isArray(parsed) && parsed.length > 0) {
          setLiveLogs(
            parsed.map((item: LiveLogItem) => ({
              ...item,
              _uid: item._uid || `log-${logSeqRef.current++}`,
            })),
          );
        }
      }
    } catch {}
  }, []);

  const handleToggleDaemon = async (
    enable: boolean,
    silent = false,
    modeOverride?: 'auto' | 'privileged' | 'foreground',
  ): Promise<boolean> => {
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
        await saveStateToNative(
          configsRef.current,
          scriptsRef.current,
          remoteSettingsRef.current,
          true,
          dynamicLibrariesRef.current,
          bundlesRef.current,
        );
      }
      return true;
    } catch (e: any) {
      daemonPrefRef.current = prevPref;
      if (!silent) {
        showNotice(t('common.error'), e?.message || t('notice.daemonError'), 'danger');
      }
      return false;
    }
  };

  const handleChangeDaemonMode = async (nextMode: 'auto' | 'privileged' | 'foreground') => {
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
      await saveStateToNative(
        configsRef.current,
        scriptsRef.current,
        remoteSettingsRef.current,
        true,
        dynamicLibrariesRef.current,
        bundlesRef.current,
      );
    }
  };

  const updateThemeMode = useCallback((next: ThemeMode) => {
    setThemeMode(next);
    themeModeRef.current = next;
    saveStateToNative(
      configsRef.current,
      scriptsRef.current,
      remoteSettingsRef.current,
      true,
      dynamicLibrariesRef.current,
      bundlesRef.current,
    );
  }, []);

  const updateNavLayout = useCallback((next: NavLayoutMode) => {
    setNavLayout(next);
    navLayoutRef.current = next;
    saveStateToNative(
      configsRef.current,
      scriptsRef.current,
      remoteSettingsRef.current,
      true,
      dynamicLibrariesRef.current,
      bundlesRef.current,
    );
  }, []);

  const updateLanguageMode = useCallback((next: LanguageMode) => {
    setLanguageMode(next);
    languageModeRef.current = next;
    saveStateToNative(
      configsRef.current,
      scriptsRef.current,
      remoteSettingsRef.current,
      true,
      dynamicLibrariesRef.current,
      bundlesRef.current,
    );
  }, []);

  useEffect(() => {
    if (!XHermesModule) return;
    // Register native event listeners FIRST before querying initial state to avoid 0ms startup race condition
    const emitter = new NativeEventEmitter(XHermesModule);
    const logSub = emitter.addListener('XHermesLogEntry', (entry: any) => {
      if (!entry) return;
      const stamped: LiveLogItem = { ...entry, _uid: `log-${logSeqRef.current++}` };
      setLiveLogs(prev => {
        const next = prev.length >= 250 ? prev.slice(prev.length - 249) : prev;
        return [...next, stamped];
      });
      xhmpClientRef.current?.notify('logs.entry', entry);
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
    const appStateSub = AppState.addEventListener('change', (nextState) => {
      if (nextState === 'active') {
        refreshShizukuStatus();
        refreshDaemonStatus();
        hydrateRecentLogs();
      }
    });
    return () => {
      logSub.remove();
      shizukuSub.remove();
      daemonRemoteStateSub.remove();
      daemonRpcSub.remove();
      appStateSub.remove();
    };
  }, [refreshShizukuStatus, refreshDaemonStatus, hydrateRecentLogs]);

  const buildDaemonSnapshot = useCallback(() => ({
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
  }), []);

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

  useEffect(() => {
    // Wait until initial settings & daemon backend detection finish (<50ms) so JS never opens a throwaway WS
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
  ]);

  const handleResetHookStatus = async (silent = false) => {
    try {
      if (XHermesModule?.clearHookedStatus) {
        await XHermesModule.clearHookedStatus();
        setHookedPackages([]);
        await checkModuleActive();
        await fetchHookedPackages();
        if (!silent) {
          showToast(t('toast.hooksReset'));
        }
      }
    } catch (e) {
      console.warn('Failed to clear hooked status:', e);
    }
  };

  const handleRestartPackage = async (pkg: string) => {
    try {
      if (!XHermesModule?.restartPackage) {
        showNotice(t('common.error'), t('notice.restartUnsupported'), 'danger');
        return;
      }
      const raw = await XHermesModule.restartPackage(pkg);
      const res = JSON.parse(raw);
      if (res.ok && res.launched) {
        showToast(t('toast.appRestarted', { pkg, backend: shizukuStatus.isSui ? 'Sui' : 'Shizuku' }));
      } else {
        showNotice(t('notice.warning'), t('notice.restartNotLaunched', { pkg }), 'warning', pkg);
      }
    } catch (e: any) {
      showNotice(t('notice.restartErrorTitle'), e?.message || t('notice.restartErrorMsg'), 'danger');
    }
  };

  const handleToggleLogStream = async () => {
    try {
      if (logStreaming) {
        if (XHermesModule?.stopLogStream) {
          await XHermesModule.stopLogStream();
        }
        setLogStreaming(false);
        showToast(t('toast.logsStopped'));
      } else {
        if (!XHermesModule?.startLogStream) {
          throw new Error(t('notice.logsErrorMsg'));
        }
        const ok = await XHermesModule.startLogStream(null);
        if (!ok) {
          throw new Error(t('notice.logsErrorMsg'));
        }
        setLogStreaming(true);
        showToast(t('toast.logsStarted'));
      }
    } catch (e: any) {
      showNotice(t('notice.logsErrorTitle'), e?.message || t('notice.logsErrorMsg'), 'danger');
    }
  };

  const handleClearLogs = async () => {
    setLiveLogs([]);
    try { await XHermesModule?.clearRecentLogs?.(); } catch {}
  };

  const handleExportLogs = async () => {
    if (liveLogs.length === 0) {
      showToast(t('toast.logsEmpty'));
      return;
    }
    const text = liveLogs
      .map(l => `[${l.timestamp || ''}] [${String(l.level).toUpperCase()}] [${l.tag}] ${l.message}`)
      .join('\n');
    try {
      await Share.share({ message: text, title: t('logs.shareTitle') });
    } catch {}
  };

  const handleExportBackup = async () => {
    const payload = {
      schemaVersion: 1,
      appVersion: appVersion.versionName,
      exportedAt: new Date().toISOString(),
      configs,
      scripts: scripts.filter(sc => !sc.id.startsWith('default-')),
      librariesMeta: dynamicLibraries,
    };
    try {
      await Share.share({
        message: JSON.stringify(payload, null, 2),
        title: `xhermes-backup-v${appVersion.versionName}.json`,
      });
    } catch {}
  };

  const handleImportBackup = async () => {
    try {
      if (!XHermesModule?.pickBackupJson) {
        showNotice(t('common.error'), t('notice.filePickerUnsupported'), 'danger');
        return;
      }
      const raw = await XHermesModule.pickBackupJson();
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object' || (!Array.isArray(parsed.configs) && !Array.isArray(parsed.scripts))) {
        showNotice(t('notice.invalidBackupTitle'), t('notice.invalidBackupMsg'), 'warning');
        return;
      }
      const incomingConfigs = Array.isArray(parsed.configs) ? (parsed.configs as any[]) : [];
      const incomingScripts = Array.isArray(parsed.scripts) ? (parsed.scripts as any[]) : [];

      if (scriptSaveTimerRef.current) {
        clearTimeout(scriptSaveTimerRef.current);
        scriptSaveTimerRef.current = null;
      }

      // Read refs AFTER await so remote mutations arriving while picker was open are preserved
      const mergedScripts = [...DEFAULT_SCRIPTS];
      for (const sc of scriptsRef.current) {
        if (!sc.id.startsWith('default-') && !mergedScripts.some(x => x.id === sc.id)) {
          mergedScripts.push(sc);
        }
      }
      let importedScripts = 0;
      for (const sc of incomingScripts) {
        if (typeof sc?.id !== 'string' || !sc.id.trim() || sc.id.startsWith('default-')) continue;
        if (typeof sc.name !== 'string' || typeof sc.code !== 'string') continue;
        const cleanScript: SavedScript = {
          id: sc.id.trim(),
          name: sc.name,
          code: sc.code,
          type: sc.type === 'post' ? 'post' : 'pre',
        };
        const idx = mergedScripts.findIndex(x => x.id === cleanScript.id);
        if (idx >= 0) mergedScripts[idx] = cleanScript;
        else mergedScripts.push(cleanScript);
        importedScripts++;
      }

      const mergedConfigs = [...configsRef.current];
      let importedConfigs = 0;
      for (let i = 0; i < incomingConfigs.length; i++) {
        const rawCfg = incomingConfigs[i];
        if (typeof rawCfg?.targetPackage !== 'string') continue;
        const targetPkg = rawCfg.targetPackage.trim();
        if (!targetPkg || targetPkg === '__xhermes_metadata__') continue;
        const pkgLower = targetPkg.toLowerCase();
        let safeId =
          typeof rawCfg.id === 'string' && rawCfg.id.trim() && rawCfg.id.trim() !== '__metadata__'
            ? rawCfg.id.trim()
            : `cfg-imp-${Date.now()}-${i}`;
        const idxByPkg = mergedConfigs.findIndex(
          c => c.targetPackage.trim().toLowerCase() === pkgLower,
        );
        if (idxByPkg >= 0) {
          mergedConfigs[idxByPkg] = { ...rawCfg, id: safeId, targetPackage: targetPkg };
        } else {
          if (mergedConfigs.some(c => c.id === safeId)) {
            safeId = `cfg-imp-${Date.now()}-${i}`;
          }
          mergedConfigs.push({ ...rawCfg, id: safeId, targetPackage: targetPkg });
        }
        importedConfigs++;
      }

      scriptsRef.current = mergedScripts;
      configsRef.current = mergedConfigs;
      setScripts(mergedScripts);
      setConfigs(mergedConfigs);
      await saveStateToNative(
        mergedConfigs,
        mergedScripts,
        remoteSettingsRef.current,
        true,
        dynamicLibrariesRef.current,
        bundlesRef.current,
      );
      showToast(t('toast.backupImported', { apps: importedConfigs, scripts: importedScripts }));
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice(t('notice.restoreErrorTitle'), e?.message || t('notice.restoreErrorMsg'), 'danger');
    }
  };

  const fetchWithTimeout = async (url: string, init: RequestInit, timeoutMs = 12000): Promise<Response> => {
    const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    const timer = controller ? setTimeout(() => controller.abort(), timeoutMs) : null;
    try {
      return await fetch(url, controller ? { ...init, signal: controller.signal } : init);
    } finally {
      if (timer) clearTimeout(timer);
    }
  };

  const handleCheckForUpdates = async (silent = false, currentVersionOverride?: string) => {
    if (!silent) setUpdateCheck({ checking: true, error: null });
    try {
      const res = await fetchWithTimeout('https://api.github.com/repos/GokturkA1/XHermes/releases/latest', {
        headers: { Accept: 'application/vnd.github+json' },
      });
      if (!res.ok) throw new Error(`GitHub API HTTP ${res.status}`);
      const data = await res.json();
      const latestTag = String(data.tag_name || '').replace(/^v/i, '');
      const releaseUrl = String(data.html_url || 'https://github.com/GokturkA1/XHermes/releases');
      const currentVer = currentVersionOverride || appVersionRef.current.versionName;
      const hasUpdate = latestTag ? compareSemver(latestTag, currentVer) > 0 : false;
      setUpdateCheck({
        checking: false,
        latestVersion: latestTag,
        releaseUrl,
        hasUpdate,
        error: null,
      });
      if (hasUpdate) {
        setUpdateBannerDismissed(false);
        if (!silent) showToast(t('toast.updateAvailable', { version: latestTag }));
      } else if (!silent) {
        showToast(t('toast.upToDate'));
      }
    } catch (e: any) {
      if (!silent) {
        setUpdateCheck({
          checking: false,
          error: e?.message || t('notice.updateCheckFailed'),
        });
      }
    }
  };

  const fetchFridaReleases = async () => {
    setFridaReleasesLoading(true);
    try {
      const res = await fetchWithTimeout('https://api.github.com/repos/frida/frida/releases?per_page=8', {
        headers: { Accept: 'application/vnd.github+json' },
      });
      if (!res.ok) throw new Error(`GitHub API HTTP ${res.status}`);
      const list = await res.json();
      const archMap: Record<string, string> = {
        'arm64-v8a': 'android-arm64',
        'armeabi-v7a': 'android-arm',
        x86_64: 'android-x86_64',
        x86: 'android-x86',
      };
      const fridaArch = archMap[deviceAbiRef.current.toLowerCase()] || 'android-arm64';
      const parsed: FridaReleaseInfo[] = (Array.isArray(list) ? list : [])
        .filter((r: any) => r && !r.draft && !r.prerelease && typeof r.tag_name === 'string')
        .slice(0, 6)
        .map((r: any) => {
          const rawTag = String(r.tag_name);
          const ver = rawTag.replace(/^v/i, '');
          const expectedAsset = `frida-gadget-${ver}-${fridaArch}.so.xz`;
          const asset = Array.isArray(r.assets)
            ? r.assets.find((a: any) => a?.name === expectedAsset)
            : null;
          return {
            version: ver,
            publishedAt: String(r.published_at || ''),
            downloadUrl: asset?.browser_download_url
              ? String(asset.browser_download_url)
              : `https://github.com/frida/frida/releases/download/${rawTag}/${expectedAsset}`,
          };
        });
      setFridaReleases(parsed);
    } catch (e: any) {
      showNotice(t('notice.fridaFetchErrorTitle'), e?.message || t('notice.fridaFetchErrorMsg'), 'danger');
    } finally {
      setFridaReleasesLoading(false);
    }
  };

  const handleDownloadFridaGadget = async (version: string, downloadUrl?: string) => {
    if (fridaDownloadingVersion) return;
    if (!XHermesModule?.downloadFridaGadget) {
      showNotice(t('common.error'), t('notice.fridaDownloadErrorTitle'), 'danger');
      return;
    }
    setFridaDownloadingVersion(version);
    try {
      const abi = deviceAbiRef.current;
      const json: string = await XHermesModule.downloadFridaGadget(version, abi, downloadUrl || null);
      const info = JSON.parse(json);
      const libId = `frida-official-${version}-${abi}`;
      const newLib: DynamicLibrary = {
        id: libId,
        name: info.name || `Frida Gadget v${version} (${abi})`,
        fileName: info.fileName,
        abi: (info.abi as LibraryAbi) || (abi as LibraryAbi) || 'arm64-v8a',
        loadStage: 'early',
        enabled: true,
        sizeBytes: info.sizeBytes,
        sha256: info.sha256,
        sourcePath: info.path,
      };
      const nextLibs = [
        ...dynamicLibrariesRef.current.filter(l => l.id !== libId),
        newLib,
      ];
      dynamicLibrariesRef.current = nextLibs;
      setDynamicLibraries(nextLibs);

      let nextConfigs = configsRef.current;
      if (selectedConfigId) {
        nextConfigs = configsRef.current.map(c => {
          if (c.id !== selectedConfigId) return c;
          const prevFg = c.fridaGadget || {
            enabled: true,
            source: 'official' as const,
            libraryId: null,
            mode: 'listen' as const,
            address: '127.0.0.1',
            port: 27042,
            scriptCode: "console.log('[XHermes] Frida Gadget script active');",
            loadStage: 'early' as const,
          };
          return {
            ...c,
            fridaGadget: {
              ...prevFg,
              enabled: true,
              source: 'official',
              officialVersion: version,
              libraryId: libId,
            },
          };
        });
        configsRef.current = nextConfigs;
        setConfigs(nextConfigs);
      }

      await saveStateToNative(nextConfigs, scriptsRef.current, remoteSettingsRef.current, true, nextLibs);
      showToast(t('toast.fridaDownloaded', { version }));
    } catch (e: any) {
      showNotice(t('notice.fridaDownloadErrorTitle'), e?.message || String(e), 'danger');
    } finally {
      setFridaDownloadingVersion(null);
    }
  };

  useEffect(() => {
    if (!isActive) {
      pulseAnim.setValue(1);
      return;
    }
    const loop = Animated.loop(
      Animated.sequence([
        Animated.timing(pulseAnim, { toValue: 0.4, duration: 1200, useNativeDriver: true }),
        Animated.timing(pulseAnim, { toValue: 1, duration: 1200, useNativeDriver: true }),
      ]),
    );
    loop.start();
    return () => {
      loop.stop();
    };
  }, [isActive, pulseAnim]);

  // ── Data Methods ───────────────────────────────────────────────────────────
  const fetchHookedPackages = async () => {
    try {
      if (XHermesModule?.getHookedPackages) {
        const json = await XHermesModule.getHookedPackages();
        const parsed: string[] = JSON.parse(json);
        setHookedPackages(parsed);
      }
    } catch (e) {
      console.warn('Failed to fetch hooked packages:', e);
    }
  };

  const fetchInstalledApps = async () => {
    setInstalledAppsLoading(true);
    try {
      if (XHermesModule?.getInstalledApps) {
        const json = await XHermesModule.getInstalledApps();
        const parsed: InstalledApp[] = JSON.parse(json);
        parsed.sort((a, b) => {
          if (a.isReactNative && !b.isReactNative) return -1;
          if (!a.isReactNative && b.isReactNative) return 1;
          return a.label.localeCompare(b.label);
        });
        setInstalledApps(parsed);
      }
    } catch (e) {
      console.warn('Failed to fetch installed apps:', e);
    } finally {
      setInstalledAppsLoading(false);
    }
  };

  const showToast = useCallback((message: string) => {
    if (toastAnimRef.current) {
      toastAnimRef.current.stop();
      toastAnimRef.current = null;
    }
    setToastMessage(message);
    const anim = Animated.sequence([
      Animated.timing(toastOpacity, { toValue: 1, duration: 150, useNativeDriver: true }),
      Animated.delay(1800),
      Animated.timing(toastOpacity, { toValue: 0, duration: 300, useNativeDriver: true }),
    ]);
    toastAnimRef.current = anim;
    anim.start(({ finished }) => {
      if (finished) {
        setToastMessage('');
      }
    });
  }, [toastOpacity]);

  const loadSettings = async () => {
    try {
      if (XHermesModule) {
        const json = await XHermesModule.getConfigs();
        if (json?.trim()) {
          const parsed = JSON.parse(json);
          const metadata = parsed.find((item: any) => item.targetPackage === '__xhermes_metadata__');
          if (metadata) {
            const loadedScripts = JSON.parse(metadata.preScript);
            const loadedConfigs = JSON.parse(metadata.postScript);
            scriptsRef.current = loadedScripts;
            configsRef.current = loadedConfigs;
            setScripts(loadedScripts);
            setConfigs(loadedConfigs);
            if (loadedConfigs.length > 0) {
              setSelectedConfigId(prev =>
                prev && loadedConfigs.some((c: PackageConfig) => c.id === prev) ? prev : loadedConfigs[0].id,
              );
            }
            if (metadata.webViewUrl && metadata.webViewUrl.trim().startsWith('{')) {
              try {
                const extra = JSON.parse(metadata.webViewUrl);
                if (extra.remote || extra.libraries || extra.bundles || extra.uiPrefs) {
                  if (extra.remote) {
                    const nextRemote = { ...remoteSettingsRef.current, ...extra.remote };
                    remoteSettingsRef.current = nextRemote;
                    setRemoteSettings(nextRemote);
                  }
                  if (Array.isArray(extra.libraries)) {
                    dynamicLibrariesRef.current = extra.libraries;
                    setDynamicLibraries(extra.libraries);
                  }
                  if (Array.isArray(extra.bundles)) {
                    bundlesRef.current = extra.bundles;
                    setBundles(extra.bundles);
                  }
                  if (extra.uiPrefs) {
                    if (extra.uiPrefs.themeMode === 'light' || extra.uiPrefs.themeMode === 'dark') {
                      themeModeRef.current = extra.uiPrefs.themeMode;
                      setThemeMode(extra.uiPrefs.themeMode);
                    }
                    if (extra.uiPrefs.navLayout === 'sidebar' || extra.uiPrefs.navLayout === 'floating') {
                      navLayoutRef.current = extra.uiPrefs.navLayout;
                      setNavLayout(extra.uiPrefs.navLayout);
                    }
                    if (extra.uiPrefs.language === 'system' || extra.uiPrefs.language === 'en' || extra.uiPrefs.language === 'tr') {
                      languageModeRef.current = extra.uiPrefs.language;
                      setLanguageMode(extra.uiPrefs.language);
                    }
                    if (typeof extra.uiPrefs.daemonEnabled === 'boolean') {
                      daemonPrefRef.current = extra.uiPrefs.daemonEnabled;
                    }
                    if (
                      extra.uiPrefs.daemonMode === 'auto' ||
                      extra.uiPrefs.daemonMode === 'privileged' ||
                      extra.uiPrefs.daemonMode === 'foreground'
                    ) {
                      setDaemonMode(extra.uiPrefs.daemonMode);
                      daemonModeRef.current = extra.uiPrefs.daemonMode;
                    }
                  }
                } else {
                  const nextRemote = { ...remoteSettingsRef.current, ...extra };
                  remoteSettingsRef.current = nextRemote;
                  setRemoteSettings(nextRemote);
                }
              } catch {}
            }
          } else {
            reconstructLegacyConfig(parsed);
          }
        }
      }
    } catch (e) {
      console.error(e);
      showNotice(t('common.error'), t('notice.loadSettingsFailed'), 'danger');
    } finally {
      setLoading(false);
      // Auto-start Background Daemon by default unless user explicitly disabled it
      if (daemonPrefRef.current) {
        await handleToggleDaemon(true, true);
      } else {
        await refreshDaemonStatus();
      }
      setDaemonInitialized(true);
    }
  };

  const reconstructLegacyConfig = (parsedConfigs: any[]) => {
    const { scripts: newScriptsList, configs: newConfigsList } = reconstructLegacyConfigs(parsedConfigs);
    setScripts(newScriptsList);
    setConfigs(newConfigsList);
    if (newConfigsList.length > 0) setSelectedConfigId(newConfigsList[0].id);
  };

  const fetchAppVersion = async () => {
    let resolvedVersion = pkgJson.version || '1.0.0';
    try {
      if (XHermesModule?.getAppVersion) {
        const json = await XHermesModule.getAppVersion();
        const parsed: AppVersionInfo = JSON.parse(json);
        setAppVersion(parsed);
        appVersionRef.current = parsed;
        if (parsed.versionName) resolvedVersion = parsed.versionName;
      }
    } catch {}
    // Automatic silent update check on app startup
    handleCheckForUpdates(true, resolvedVersion);
  };

  const fetchDeviceAbi = async () => {
    try {
      if (XHermesModule?.getDeviceAbi) {
        const json = await XHermesModule.getDeviceAbi();
        const parsed = JSON.parse(json);
        if (parsed?.primary) setDeviceAbi(parsed.primary);
      }
    } catch {}
  };

  const checkModuleActive = async () => {
    try {
      if (XHermesModule?.getModuleStatusDetail) {
        const json = await XHermesModule.getModuleStatusDetail();
        const detail: ModuleStatusDetail = JSON.parse(json);
        setModuleStatus(detail);
        setIsActive(Boolean(detail.active));
      } else if (XHermesModule) {
        const active = await XHermesModule.isModuleActive();
        setIsActive(active);
      }
    } catch (e) {
      setIsActive(false);
    }
  };

  const saveStateToNative = (
    currentConfigs: PackageConfig[],
    currentScripts: SavedScript[],
    currentRemote: RemoteSettings = remoteSettingsRef.current,
    fromRemote = false,
    currentLibraries: DynamicLibrary[] = dynamicLibrariesRef.current,
    currentBundles: InstalledBundle[] = bundlesRef.current,
  ): Promise<void> => {
    // Serialize writes in FIFO order so concurrent UI / XHMP saves never overwrite a newer snapshot
    const run = async () => {
      try {
        if (XHermesModule) {
          const payload = buildNativeConfigsPayload({
            configs: currentConfigs,
            scripts: currentScripts,
            remote: currentRemote,
            libraries: currentLibraries,
            bundles: currentBundles,
            uiPrefs: {
              themeMode: themeModeRef.current,
              navLayout: navLayoutRef.current,
              language: languageModeRef.current,
              daemonEnabled: daemonPrefRef.current,
              daemonMode: daemonModeRef.current,
            },
          });
          await XHermesModule.saveConfigs(JSON.stringify(payload));
          await checkModuleActive();
          await fetchHookedPackages();
          if (!fromRemote) {
            xhmpClientRef.current?.notify('scripts.changed', { count: currentScripts.length });
            xhmpClientRef.current?.notify('configs.changed', { count: currentConfigs.length });
            xhmpClientRef.current?.notify('libs.changed', { count: currentLibraries.length });
            xhmpClientRef.current?.notify('bundles.changed', { count: currentBundles.length });
            showToast(t('toast.saved'));
          }
        }
      } catch (e) {
        showNotice(t('common.error'), t('notice.saveSettingsFailed'), 'danger');
      }
    };
    const chained = saveQueueRef.current.then(run, run);
    saveQueueRef.current = chained;
    return chained;
  };

  const handlePickAndInstallBundle = async () => {
    try {
      if (!XHermesModule?.pickAndInstallBundle) {
        showNotice(t('common.error'), t('notice.bundleInstallerUnsupported'), 'danger');
        return;
      }
      const resJson = await XHermesModule.pickAndInstallBundle();
      const installedRaw: InstalledBundle = JSON.parse(resJson);
      const currentBundles = bundlesRef.current;
      const prevBundle = currentBundles.find(b => b.id === installedRaw.id);
      const mergedOptionValues: Record<string, any> = { ...(installedRaw.optionValues || {}) };
      if (prevBundle?.optionValues && installedRaw.optionsSchema) {
        for (const opt of installedRaw.optionsSchema) {
          if (opt.key in prevBundle.optionValues) {
            mergedOptionValues[opt.key] = prevBundle.optionValues[opt.key];
          }
        }
      }
      const installed: InstalledBundle = { ...installedRaw, optionValues: mergedOptionValues };
      const exists = Boolean(prevBundle);
      const updated = exists
        ? currentBundles.map(b => (b.id === installed.id ? installed : b))
        : [...currentBundles, installed];
      bundlesRef.current = updated;
      setBundles(updated);
      await saveStateToNative(
        configsRef.current,
        scriptsRef.current,
        remoteSettingsRef.current,
        true,
        dynamicLibrariesRef.current,
        updated,
      );
      showToast(exists ? t('toast.bundleUpdated', { name: installed.name }) : t('toast.bundleInstalled', { name: installed.name }));
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice(
        e?.code === 'INVALID_BUNDLE' ? t('notice.invalidBundleTitle') : t('notice.bundleInstallErrorTitle'),
        e?.message || t('notice.bundleInstallErrorMsg'),
        'danger',
      );
    }
  };

  const handleToggleBundle = (id: string, enabled: boolean) => {
    const updated = bundlesRef.current.map(b => (b.id === id ? { ...b, enabled } : b));
    bundlesRef.current = updated;
    setBundles(updated);
    saveStateToNative(
      configsRef.current,
      scriptsRef.current,
      remoteSettingsRef.current,
      false,
      dynamicLibrariesRef.current,
      updated,
    );
  };

  const handleUpdateBundleOptions = (id: string, nextValues: Record<string, any>) => {
    const updated = bundlesRef.current.map(b => (b.id === id ? { ...b, optionValues: nextValues } : b));
    bundlesRef.current = updated;
    setBundles(updated);
    if (bundleOptSaveTimerRef.current) clearTimeout(bundleOptSaveTimerRef.current);
    bundleOptSaveTimerRef.current = setTimeout(() => {
      saveStateToNative(
        configsRef.current,
        scriptsRef.current,
        remoteSettingsRef.current,
        false,
        dynamicLibrariesRef.current,
        bundlesRef.current,
      );
    }, 350);
  };

  const handleDeleteBundle = (bundle: InstalledBundle) => {
    setConfirmDialog({
      visible: true,
      title: t('dialog.removeBundleTitle'),
      subtitle: `${bundle.targetPackage} • v${bundle.version}`,
      highlightTag: bundle.name,
      message: t('dialog.removeBundleMsg'),
      confirmLabel: t('dialog.removeBundleConfirm'),
      cancelLabel: t('common.cancel'),
      tone: 'danger',
      onConfirm: async () => {
        if (bundleOptSaveTimerRef.current) {
          clearTimeout(bundleOptSaveTimerRef.current);
          bundleOptSaveTimerRef.current = null;
        }
        if (XHermesModule?.deleteBundleFiles) {
          try { await XHermesModule.deleteBundleFiles(bundle.id); } catch {}
        }
        const filtered = bundlesRef.current.filter(b => b.id !== bundle.id);
        bundlesRef.current = filtered;
        setBundles(filtered);
        if (selectedBundleDetailId === bundle.id) setSelectedBundleDetailId(null);
        await saveStateToNative(
          configsRef.current,
          scriptsRef.current,
          remoteSettingsRef.current,
          false,
          dynamicLibrariesRef.current,
          filtered,
        );
      },
    });
  };

  const handlePickLibraryFile = async () => {
    try {
      if (!XHermesModule?.pickAndImportDynamicLibrary) {
        showNotice(t('common.error'), t('notice.filePickerUnsupported'), 'danger');
        return;
      }
      const resJson = await XHermesModule.pickAndImportDynamicLibrary(newLibName.trim());
      const meta = JSON.parse(resJson);
      const fileLower = String(meta.fileName || '').toLowerCase();
      const existing = dynamicLibrariesRef.current.find(
        l => String(l.fileName || '').toLowerCase() === fileLower,
      );
      const id = existing?.id || `lib-${Math.random().toString(36).substring(2, 9)}`;
      const newLib: DynamicLibrary = {
        ...(existing || {}),
        id,
        name: meta.name || meta.fileName,
        fileName: meta.fileName,
        sourcePath: meta.path || '',
        abi: newLibAbi,
        loadStage: newLibStage,
        enabled: true,
        sizeBytes: meta.sizeBytes,
        sha256: meta.sha256,
        hermesExportHint: newLibExportHint.trim() || undefined,
      };
      let inserted = false;
      const updated: DynamicLibrary[] = [];
      for (const l of dynamicLibrariesRef.current) {
        if (l.id === id || String(l.fileName || '').toLowerCase() === fileLower) {
          if (!inserted) {
            updated.push(newLib);
            inserted = true;
          }
        } else {
          updated.push(l);
        }
      }
      if (!inserted) updated.push(newLib);
      dynamicLibrariesRef.current = updated;
      setDynamicLibraries(updated);
      setNewLibName('');
      setNewLibExportHint('');
      await saveStateToNative(
        configsRef.current,
        scriptsRef.current,
        remoteSettingsRef.current,
        true,
        updated,
        bundlesRef.current,
      );
      showToast(t('toast.libAdded', { name: newLib.name }));
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice(t('notice.filePickErrorTitle'), e?.message || t('notice.libAddFailed'), 'danger');
    }
  };

  const handleInspectLibrarySymbols = async (lib: DynamicLibrary) => {
    const reqId = ++symbolsReqIdRef.current;
    setSymbolsModalLib(lib);
    setSymbolsLoading(true);
    setSymbolsData(null);
    setSymbolsError(null);
    setSymbolsSearch('');
    try {
      if (!XHermesModule?.listLibrarySymbols) {
        throw new Error(t('notice.symbolsUnsupported'));
      }
      const resJson = await XHermesModule.listLibrarySymbols(lib.fileName);
      if (reqId !== symbolsReqIdRef.current) return;
      setSymbolsData(JSON.parse(resJson));
    } catch (e: any) {
      if (reqId !== symbolsReqIdRef.current) return;
      setSymbolsError(e?.message || t('notice.symbolsReadFailed'));
    } finally {
      if (reqId === symbolsReqIdRef.current) {
        setSymbolsLoading(false);
      }
    }
  };

  const handleDeleteLibrary = (id: string) => {
    const target = dynamicLibrariesRef.current.find(l => l.id === id);
    setConfirmDialog({
      visible: true,
      title: t('dialog.deleteLibTitle'),
      subtitle: target ? `${target.abi} • ${target.loadStage}` : undefined,
      highlightTag: target?.name || target?.fileName,
      message: t('dialog.deleteLibMsg'),
      confirmLabel: t('common.delete'),
      cancelLabel: t('common.cancel'),
      tone: 'danger',
      onConfirm: async () => {
        const lib = dynamicLibrariesRef.current.find(l => l.id === id);
        const filtered = dynamicLibrariesRef.current.filter(l => l.id !== id);
        const targetFileLower = String(lib?.fileName || '').toLowerCase();
        const stillReferenced =
          targetFileLower.length > 0 &&
          filtered.some(l => String(l.fileName || '').toLowerCase() === targetFileLower);
        if (lib?.fileName && !stillReferenced && XHermesModule?.deleteDynamicLibraryFile) {
          try { await XHermesModule.deleteDynamicLibraryFile(lib.fileName); } catch {}
        }
        const updatedConfigs = configsRef.current.map(c => ({
          ...c,
          dynamicLibraryIds: (c.dynamicLibraryIds || []).filter(lid => lid !== id),
          fridaGadget:
            c.fridaGadget && c.fridaGadget.libraryId === id
              ? { ...c.fridaGadget, libraryId: null }
              : c.fridaGadget,
        }));
        dynamicLibrariesRef.current = filtered;
        configsRef.current = updatedConfigs;
        setDynamicLibraries(filtered);
        setConfigs(updatedConfigs);
        await saveStateToNative(
          updatedConfigs,
          scriptsRef.current,
          remoteSettingsRef.current,
          false,
          filtered,
          bundlesRef.current,
        );
      },
    });
  };

  const togglePackageLibrary = (libId: string) => {
    if (!selectedConfig) return;
    const currentIds = selectedConfig.dynamicLibraryIds || [];
    const nextIds = currentIds.includes(libId)
      ? currentIds.filter(id => id !== libId)
      : [...currentIds, libId];
    updateConfigField('dynamicLibraryIds', nextIds);
  };

  const applyPairingPayload = useCallback((raw: string, silentInvalid = false): boolean => {
    const parsed = parsePairingPayload(raw);
    if (!parsed) {
      if (!silentInvalid) {
        showNotice(t('notice.invalidQrTitle'), t('notice.invalidQrMsg'), 'warning');
      }
      return false;
    }
    if (remoteSaveTimerRef.current) {
      clearTimeout(remoteSaveTimerRef.current);
      remoteSaveTimerRef.current = null;
    }
    const next: RemoteSettings = {
      ...remoteSettingsRef.current,
      enabled: true,
      serverUrl: parsed.serverUrl,
      ...(parsed.token !== undefined ? { token: parsed.token } : {}),
    };
    remoteSettingsRef.current = next;
    setRemoteSettings(next);
    saveStateToNative(configsRef.current, scriptsRef.current, next, true);
    if (daemonBackendRef.current === 'privileged') {
      // Push updated snapshot FIRST before enabling daemon remote so daemon never connects with stale URL/token
      (async () => {
        try {
          await XHermesModule?.syncRemoteSnapshotToDaemon?.(JSON.stringify(buildDaemonSnapshot()));
          await XHermesModule?.setDaemonRemoteEnabled?.(true);
        } catch {}
      })();
    }
    showNotice(
      t('notice.pairedTitle'),
      `${parsed.token ? t('notice.pairedTokenAdded') : ''}${t('notice.pairedConnecting')}`,
      'success',
      parsed.serverUrl,
    );
    return true;
  }, [buildDaemonSnapshot, showNotice, t]);

  const settingsReadyRef = useRef(false);
  settingsReadyRef.current = !loading && daemonInitialized;

  useEffect(() => {
    Linking.getInitialURL()
      .then(url => {
        if (url && url.toLowerCase().startsWith('xhermes://pair')) {
          if (settingsReadyRef.current) {
            applyPairingPayload(url, true);
          } else {
            // Buffer cold-start deep link until loadSettings() populates refs (prevents wiping saved user data!)
            pendingPairingUrlRef.current = url;
          }
        }
      })
      .catch(() => {});

    const sub = Linking.addEventListener('url', event => {
      if (event?.url && event.url.toLowerCase().startsWith('xhermes://pair')) {
        if (settingsReadyRef.current) {
          applyPairingPayload(event.url, true);
        } else {
          pendingPairingUrlRef.current = event.url;
        }
      }
    });
    return () => {
      sub.remove();
    };
  }, [applyPairingPayload]);

  useEffect(() => {
    if (!loading && daemonInitialized && pendingPairingUrlRef.current) {
      const queuedUrl = pendingPairingUrlRef.current;
      pendingPairingUrlRef.current = null;
      applyPairingPayload(queuedUrl, true);
    }
  }, [loading, daemonInitialized, applyPairingPayload]);

  const handleScanQrPair = async () => {
    try {
      if (!XHermesModule?.scanQrCode) {
        showNotice(t('common.error'), t('notice.qrScanErrorTitle'), 'danger');
        return;
      }
      if (Platform.OS === 'android') {
        const granted = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.CAMERA, {
          title: t('notice.cameraPermTitle'),
          message: t('notice.cameraPermMsg'),
          buttonPositive: t('notice.cameraPermAllow'),
          buttonNegative: t('common.cancel'),
        });
        if (granted !== PermissionsAndroid.RESULTS.GRANTED) {
          showNotice(t('notice.permRequiredTitle'), t('notice.cameraPermDenied'), 'warning');
          return;
        }
      }
      const raw: string = await XHermesModule.scanQrCode();
      applyPairingPayload(raw);
    } catch (e: any) {
      if (e?.code === 'QR_CANCELLED') return;
      showNotice(t('notice.qrScanErrorTitle'), e?.message || String(e), 'danger');
    }
  };

  const updateRemoteSetting = <K extends keyof RemoteSettings>(key: K, value: RemoteSettings[K]) => {
    if (key === 'serverUrl' && typeof value === 'string' && value.trim().toLowerCase().startsWith('xhermes://pair')) {
      if (applyPairingPayload(value, true)) return;
    }
    const next = { ...remoteSettingsRef.current, [key]: value };
    remoteSettingsRef.current = next;
    setRemoteSettings(next);
    if (remoteSaveTimerRef.current) clearTimeout(remoteSaveTimerRef.current);
    if (key === 'enabled') {
      saveStateToNative(configsRef.current, scriptsRef.current, next, true);
    } else {
      remoteSaveTimerRef.current = setTimeout(() => {
        saveStateToNative(configsRef.current, scriptsRef.current, remoteSettingsRef.current, true);
      }, 450);
    }
  };

  // ── App Management ─────────────────────────────────────────────────────────
  const handleAddNewPackage = (packageNameStr: string) => {
    const pkg = packageNameStr.trim();
    if (!pkg) { showNotice(t('notice.warning'), t('notice.invalidPackageMsg'), 'warning'); return; }
    if (configsRef.current.some(c => c.targetPackage.toLowerCase() === pkg.toLowerCase())) {
      showNotice(t('notice.warning'), t('notice.duplicatePackageMsg'), 'warning', pkg); return;
    }
    const newId = Math.random().toString(36).substring(2, 9);
    const defaultPre = scriptsRef.current.find(sc => sc.type === 'pre')?.id || null;
    const defaultPost = scriptsRef.current.find(sc => sc.type === 'post')?.id || null;
    const newConfig: PackageConfig = {
      id: newId, targetPackage: pkg, enabled: true,
      preScriptId: defaultPre, postScriptId: defaultPost,
      preScriptEnabled: true, postScriptEnabled: true,
      blockOriginalBundle: false, injectWebView: false,
      enableWebViewDebugging: false, webViewUrl: '',
      hollowProcess: false,
    };
    const newConfigs = [...configsRef.current, newConfig];
    configsRef.current = newConfigs;
    setConfigs(newConfigs);
    setSelectedConfigId(newId);
    setNewPackageInput('');
    saveStateToNative(newConfigs, scriptsRef.current);
  };

  const handleDeletePackage = (id: string) => {
    const target = configsRef.current.find(c => c.id === id);
    setConfirmDialog({
      visible: true,
      title: t('dialog.removeAppTitle'),
      subtitle: t('dialog.removeAppSub'),
      highlightTag: target?.targetPackage,
      message: t('dialog.removeAppMsg'),
      confirmLabel: t('dialog.removeAppConfirm'),
      cancelLabel: t('common.cancel'),
      destructive: true,
      onConfirm: () => {
        if (configSaveTimerRef.current) {
          clearTimeout(configSaveTimerRef.current);
          configSaveTimerRef.current = null;
        }
        const filtered = configsRef.current.filter(c => c.id !== id);
        configsRef.current = filtered;
        setConfigs(filtered);
        if (selectedConfigId === id) setSelectedConfigId(filtered[0]?.id || null);
        saveStateToNative(filtered, scriptsRef.current);
      },
    });
  };

  const updateConfigField = (field: keyof PackageConfig, value: any) => {
    if (!selectedConfigId) return;
    const updated = configsRef.current.map(c => {
      if (c.id === selectedConfigId) {
        if (field === 'injectWebView' && value === true)
          return { ...c, injectWebView: true, blockOriginalBundle: true, preScriptEnabled: false, postScriptEnabled: false };
        if (field === 'blockOriginalBundle' && value === false)
          return { ...c, blockOriginalBundle: false, injectWebView: false, enableWebViewDebugging: false };
        return { ...c, [field]: value };
      }
      return c;
    });
    configsRef.current = updated;
    setConfigs(updated);
    const shouldDebounce = field === 'webViewUrl' || field === 'fridaGadget';
    if (configSaveTimerRef.current) {
      clearTimeout(configSaveTimerRef.current);
      configSaveTimerRef.current = null;
    }
    if (shouldDebounce) {
      configSaveTimerRef.current = setTimeout(() => {
        saveStateToNative(configsRef.current, scriptsRef.current);
      }, 350);
    } else {
      saveStateToNative(updated, scriptsRef.current);
    }
  };

  // ── Script Management ──────────────────────────────────────────────────────
  const handleAddNewScript = () => {
    const name = newScriptName.trim();
    if (!name) { showNotice(t('common.error'), t('notice.emptyScriptNameMsg'), 'warning'); return; }
    const newId = `script-custom-${Math.random().toString(36).substring(2, 9)}`;
    const newScript: SavedScript = {
      id: newId,
      name,
      code: newScriptCode.trim() || t('scripts.defaultNewCode'),
      type: newScriptType,
    };
    const updatedScripts = [...scriptsRef.current, newScript];
    scriptsRef.current = updatedScripts;
    setScripts(updatedScripts);
    setSelectedScriptId(newId);
    setNewScriptName('');
    setNewScriptCode('');
    saveStateToNative(configsRef.current, updatedScripts);
  };

  const handleUpdateScript = (id: string, updatedCode: string, updatedName?: string) => {
    const updated = scriptsRef.current.map(sc => {
      if (sc.id === id) return { ...sc, code: updatedCode, name: updatedName?.trim() || sc.name };
      return sc;
    });
    scriptsRef.current = updated;
    setScripts(updated);
    if (scriptSaveTimerRef.current) clearTimeout(scriptSaveTimerRef.current);
    scriptSaveTimerRef.current = setTimeout(() => {
      saveStateToNative(configsRef.current, scriptsRef.current);
    }, 600);
  };

  const handleDeleteScript = (id: string) => {
    if (id.startsWith('default-')) { showNotice(t('common.error'), t('notice.defaultScriptLockedMsg'), 'warning'); return; }
    const target = scriptsRef.current.find(sc => sc.id === id);
    setConfirmDialog({
      visible: true,
      title: t('dialog.deleteScriptTitle'),
      subtitle: target ? `${target.type.toUpperCase()} script` : undefined,
      highlightTag: target?.name,
      message: t('dialog.deleteScriptMsg'),
      confirmLabel: t('common.delete'),
      cancelLabel: t('common.cancel'),
      tone: 'danger',
      onConfirm: () => {
        if (scriptSaveTimerRef.current) {
          clearTimeout(scriptSaveTimerRef.current);
          scriptSaveTimerRef.current = null;
        }
        const filteredScripts = scriptsRef.current.filter(sc => sc.id !== id);
        const updatedConfigs = configsRef.current.map(c => ({
          ...c,
          preScriptId: c.preScriptId === id ? null : c.preScriptId,
          postScriptId: c.postScriptId === id ? null : c.postScriptId,
        }));
        scriptsRef.current = filteredScripts;
        configsRef.current = updatedConfigs;
        setScripts(filteredScripts);
        setConfigs(updatedConfigs);
        if (selectedScriptId === id) setSelectedScriptId(filteredScripts[0]?.id || null);
        saveStateToNative(updatedConfigs, filteredScripts);
      },
    });
  };

  const resetAllData = () => {
    setConfirmDialog({
      visible: true,
      title: t('dialog.factoryResetTitle'),
      subtitle: t('dialog.factoryResetSub'),
      message: t('dialog.factoryResetMsg'),
      confirmLabel: t('dialog.factoryResetConfirm'),
      cancelLabel: t('common.cancel'),
      tone: 'danger',
      onConfirm: async () => {
        if (scriptSaveTimerRef.current) { clearTimeout(scriptSaveTimerRef.current); scriptSaveTimerRef.current = null; }
        if (remoteSaveTimerRef.current) { clearTimeout(remoteSaveTimerRef.current); remoteSaveTimerRef.current = null; }
        if (configSaveTimerRef.current) { clearTimeout(configSaveTimerRef.current); configSaveTimerRef.current = null; }
        if (bundleOptSaveTimerRef.current) { clearTimeout(bundleOptSaveTimerRef.current); bundleOptSaveTimerRef.current = null; }

        for (const b of bundlesRef.current) {
          try { await XHermesModule?.deleteBundleFiles?.(b.id); } catch {}
        }
        for (const l of dynamicLibrariesRef.current) {
          try { await XHermesModule?.deleteDynamicLibraryFile?.(l.fileName); } catch {}
        }

        xhmpClientRef.current?.disconnect();
        try { await XHermesModule?.setDaemonRemoteEnabled?.(false); } catch {}

        const freshRemote = createDefaultRemoteSettings();
        configsRef.current = [];
        scriptsRef.current = DEFAULT_SCRIPTS;
        dynamicLibrariesRef.current = [];
        bundlesRef.current = [];
        remoteSettingsRef.current = freshRemote;

        setConfigs([]);
        setScripts(DEFAULT_SCRIPTS);
        setDynamicLibraries([]);
        setBundles([]);
        setRemoteSettings(freshRemote);
        setSelectedConfigId(null);
        setSelectedScriptId(null);
        setSelectedBundleDetailId(null);
        await saveStateToNative([], DEFAULT_SCRIPTS, freshRemote, true, [], []);
        showToast(t('toast.allDataReset'));
      },
    });
  };

  // ── Computed ────────────────────────────────────────────────────────────────
  const selectedConfig = configs.find(c => c.id === selectedConfigId);
  const selectedScript = scripts.find(sc => sc.id === selectedScriptId);
  const selectedBundleDetail = useMemo(
    () => (selectedBundleDetailId ? bundles.find(b => b.id === selectedBundleDetailId) ?? null : null),
    [bundles, selectedBundleDetailId],
  );
  const activeHookCount = configs.filter(c => c.enabled).length;
  const activeBundleCount = bundles.filter(b => b.enabled).length;
  const topBarTitle =
    currentTab === 'home'
      ? 'XHermes'
      : currentTab === 'apps'
        ? t('nav.apps')
        : currentTab === 'modules'
          ? t('nav.modules')
          : currentTab === 'scripts'
            ? t('nav.scripts')
            : currentTab === 'logs'
              ? t('nav.logs')
              : t('nav.settings');

  // ── Render ──────────────────────────────────────────────────────────────────
  return (
    <SafeAreaProvider
      initialMetrics={initialWindowMetrics}
      style={{ flex: 1, backgroundColor: C.bg }}
    >
      {loading && configs.length === 0 ? (
        <View style={s.loadingWrap}>
          <StatusBar
            barStyle={themeMode === 'light' ? 'dark-content' : 'light-content'}
            backgroundColor={C.bg}
          />
          <ActivityIndicator size="large" color={C.primary} />
          <Text style={s.loadingText}>{t('common.loading')}</Text>
        </View>
      ) : (
        <I18nProvider languageMode={languageMode} onChangeLanguageMode={updateLanguageMode}>
        <ThemeCtx.Provider value={themeCtxValue}>
        <AppShell
      themeMode={themeMode}
      navLayout={navLayout}
      uiOffset={uiOffset}
      currentTab={currentTab}
      onSelectTab={tab => {
        setCurrentTab(tab);
        if (tab === 'logs') hydrateRecentLogs();
      }}
      topBarTitle={topBarTitle}
      appVersion={appVersion}
      isActive={isActive}
      daemonRunning={daemonRunning}
      remoteState={remoteState}
      updateCheck={updateCheck}
      updateBannerDismissed={updateBannerDismissed}
      onDismissUpdateBanner={() => setUpdateBannerDismissed(true)}
      toastMessage={toastMessage}
      toastOpacity={toastOpacity}
      modals={
        <>
          <BundleDetailModal
            bundle={selectedBundleDetail}
            shizukuReady={shizukuReady}
            onClose={() => setSelectedBundleDetailId(null)}
            onToggleEnabled={(bundle, enabled) => {
              handleToggleBundle(bundle.id, enabled);
            }}
            onUpdateOptions={(bundle, nextValues) => {
              handleUpdateBundleOptions(bundle.id, nextValues);
            }}
            onRestartPackage={handleRestartPackage}
            onDeleteBundle={handleDeleteBundle}
            onInspectLibrarySymbols={lib => {
              returnBundleDetailIdRef.current = selectedBundleDetailId;
              setSelectedBundleDetailId(null);
              handleInspectLibrarySymbols(lib);
            }}
          />

          <SymbolsModal
            lib={symbolsModalLib}
            loading={symbolsLoading}
            data={symbolsData}
            error={symbolsError}
            search={symbolsSearch}
            onChangeSearch={setSymbolsSearch}
            onClose={() => {
              symbolsReqIdRef.current++;
              setSymbolsModalLib(null);
              if (returnBundleDetailIdRef.current) {
                setSelectedBundleDetailId(returnBundleDetailIdRef.current);
                returnBundleDetailIdRef.current = null;
              }
            }}
          />

          <ConfirmDialog
            dialog={confirmDialog}
            onClose={() => setConfirmDialog(null)}
          />
        </>
      }
    >
          {currentTab === 'home' && (
            <HomeScreen
              isActive={isActive}
              pulseAnim={pulseAnim}
              moduleStatus={moduleStatus}
              deviceAbi={deviceAbi}
              shizukuStatus={shizukuStatus}
              shizukuReady={shizukuReady}
              logStreaming={logStreaming}
              configs={configs}
              bundles={bundles}
              scripts={scripts}
              activeHookCount={activeHookCount}
              activeBundleCount={activeBundleCount}
              onResetHookStatus={() => handleResetHookStatus(false)}
              onOpenLogs={() => {
                setCurrentTab('logs');
                hydrateRecentLogs();
              }}
              onRequestShizukuPermission={handleRequestShizukuPermission}
              onRefreshShizukuStatus={refreshShizukuStatus}
              onNavigateTab={setCurrentTab}
            />
          )}

          {currentTab === 'apps' && (
            <AppsScreen
              installedApps={installedApps}
              installedAppsLoading={installedAppsLoading}
              searchQuery={searchQuery}
              onChangeSearchQuery={setSearchQuery}
              filterRNOnly={filterRNOnly}
              onToggleFilterRNOnly={setFilterRNOnly}
              newPackageInput={newPackageInput}
              onChangeNewPackageInput={setNewPackageInput}
              onAddPackage={pkg => handleAddNewPackage(pkg ?? newPackageInput)}
              configs={configs}
              selectedConfigId={selectedConfigId}
              onSelectConfig={setSelectedConfigId}
              selectedConfig={selectedConfig}
              hookedPackages={hookedPackages}
              shizukuReady={shizukuReady}
              onRestartPackage={handleRestartPackage}
              onDeletePackage={handleDeletePackage}
              onUpdateConfigField={updateConfigField}
              scripts={scripts}
              dynamicLibraries={dynamicLibraries}
              deviceAbi={deviceAbi}
              onTogglePackageLibrary={togglePackageLibrary}
              fridaReleases={fridaReleases}
              fridaReleasesLoading={fridaReleasesLoading}
              fridaDownloadingVersion={fridaDownloadingVersion}
              onFetchFridaReleases={fetchFridaReleases}
              onDownloadFridaGadget={handleDownloadFridaGadget}
            />
          )}

          {currentTab === 'modules' && (
            <ModulesScreen
              bundles={bundles}
              shizukuReady={shizukuReady}
              onPickAndInstallBundle={handlePickAndInstallBundle}
              onOpenBundleDetail={b => setSelectedBundleDetailId(b.id)}
              onToggleBundle={handleToggleBundle}
              onRestartPackage={handleRestartPackage}
              onDeleteBundle={handleDeleteBundle}
            />
          )}

          {currentTab === 'scripts' && (
            <ScriptsScreen
              newScriptName={newScriptName}
              onChangeNewScriptName={setNewScriptName}
              newScriptType={newScriptType}
              onChangeNewScriptType={setNewScriptType}
              newScriptCode={newScriptCode}
              onChangeNewScriptCode={setNewScriptCode}
              onAddNewScript={handleAddNewScript}
              scripts={scripts}
              selectedScriptId={selectedScriptId}
              selectedScript={selectedScript}
              onSelectScript={sc => {
                setSelectedScriptId(sc.id);
              }}
              onUpdateScript={(id, code) => handleUpdateScript(id, code)}
              onDeleteScript={handleDeleteScript}
              onShowToast={showToast}
              dynamicLibraries={dynamicLibraries}
              deviceAbi={deviceAbi}
              newLibName={newLibName}
              onChangeNewLibName={setNewLibName}
              newLibExportHint={newLibExportHint}
              onChangeNewLibExportHint={setNewLibExportHint}
              newLibStage={newLibStage}
              onChangeNewLibStage={setNewLibStage}
              newLibAbi={newLibAbi}
              onChangeNewLibAbi={setNewLibAbi}
              onPickLibraryFile={handlePickLibraryFile}
              onInspectLibrarySymbols={handleInspectLibrarySymbols}
              onDeleteLibrary={handleDeleteLibrary}
            />
          )}

          {currentTab === 'logs' && (
            <LogsScreen
              liveLogs={liveLogs}
              logStreaming={logStreaming}
              logFilterCat={logFilterCat}
              onChangeFilterCat={setLogFilterCat}
              shizukuReady={shizukuReady}
              onToggleLogStream={handleToggleLogStream}
              onRefreshLogs={hydrateRecentLogs}
              onClearLogs={handleClearLogs}
              onExportLogs={handleExportLogs}
            />
          )}

          {currentTab === 'settings' && (
            <SettingsScreen
              uiOffset={uiOffset}
              onChangeUiOffset={setUiOffset}
              remoteSettings={remoteSettings}
              remoteState={remoteState}
              remoteError={remoteError}
              onUpdateRemoteSetting={updateRemoteSetting}
              onConnectRemoteNow={() => {
                if (remoteSaveTimerRef.current) {
                  clearTimeout(remoteSaveTimerRef.current);
                  remoteSaveTimerRef.current = null;
                }
                const next = { ...remoteSettingsRef.current, enabled: true };
                remoteSettingsRef.current = next;
                setRemoteSettings(next);
                saveStateToNative(configsRef.current, scriptsRef.current, next, true);
                if (daemonBackendRef.current === 'privileged') {
                  (async () => {
                    try {
                      await XHermesModule?.syncRemoteSnapshotToDaemon?.(JSON.stringify(buildDaemonSnapshot()));
                      await XHermesModule?.setDaemonRemoteEnabled?.(true);
                    } catch {}
                  })();
                } else {
                  xhmpClientRef.current?.connect(next);
                }
              }}
              onScanQrPair={handleScanQrPair}
              languageMode={languageMode}
              onChangeLanguageMode={updateLanguageMode}
              themeMode={themeMode}
              onChangeThemeMode={updateThemeMode}
              navLayout={navLayout}
              onChangeNavLayout={updateNavLayout}
              daemonRunning={daemonRunning}
              daemonMode={daemonMode}
              daemonBackend={daemonBackend}
              onToggleDaemon={handleToggleDaemon}
              onChangeDaemonMode={handleChangeDaemonMode}
              onExportBackup={handleExportBackup}
              onImportBackup={handleImportBackup}
              appVersion={appVersion}
              updateCheck={updateCheck}
              onCheckForUpdates={() => handleCheckForUpdates(false)}
              deviceAbi={deviceAbi}
              moduleStatus={moduleStatus}
              isActive={isActive}
              onResetAllData={resetAllData}
            />
          )}
        </AppShell>
        </ThemeCtx.Provider>
        </I18nProvider>
      )}
    </SafeAreaProvider>
  );
}
