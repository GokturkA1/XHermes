import React, { useEffect, useState, useRef, useCallback, useMemo } from 'react';
import {
  ActivityIndicator,
  Animated,
  AppState,
  Linking,
  NativeModules,
  PermissionsAndroid,
  Platform,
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
import { createDefaultRemoteSettings, DEFAULT_SCRIPTS } from './src/constants/defaults';
import { useBackupManager } from './src/hooks/useBackupManager';
import { DaemonMode, useDaemonBridge } from './src/hooks/useDaemonBridge';
import { useFridaManager } from './src/hooks/useFridaManager';
import { useLibrariesAndBundles } from './src/hooks/useLibrariesAndBundles';
import { useLiveLogs } from './src/hooks/useLiveLogs';
import { useUpdateChecker } from './src/hooks/useUpdateChecker';
import { useXhmpRemote } from './src/hooks/useXhmpRemote';
import { I18nProvider, LanguageMode, resolveLocale, translate } from './src/i18n';
import { XhmpDeviceClient } from './src/remote/xhmpClient';
import { AppsScreen } from './src/screens/AppsScreen';
import { HomeScreen } from './src/screens/HomeScreen';
import { LogsScreen } from './src/screens/LogsScreen';
import { ModulesScreen } from './src/screens/ModulesScreen';
import { OnboardingScreen } from './src/screens/OnboardingScreen';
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
  InstalledApp,
  InstalledBundle,
  ModuleStatusDetail,
  PackageConfig,
  PersistStateOverrides,
  RemoteConnectionState,
  RemoteSettings,
  SavedScript,
} from './src/types/xhermes';
import pkgJson from './package.json';

const { XHermesModule } = NativeModules;

// ── Main App ─────────────────────────────────────────────────────────────────
export default function App() {
  const [themeMode, setThemeMode] = useState<ThemeMode>('dark');
  const [navLayout, setNavLayout] = useState<NavLayoutMode>('floating');
  const [languageMode, setLanguageMode] = useState<LanguageMode>('system');
  const [onboardingCompleted, setOnboardingCompleted] = useState<boolean>(false);

  const daemonPrefRef = useRef<boolean>(true);
  const daemonModeRef = useRef<DaemonMode>('auto');
  const onboardingCompletedRef = useRef<boolean>(false);
  const pendingPairingUrlRef = useRef<string | null>(null);
  const saveQueueRef = useRef<Promise<void>>(Promise.resolve());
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
  const [remoteError, setRemoteError] = useState<string | null>(null);

  // Styled MD3 Confirm Dialog state
  const [confirmDialog, setConfirmDialog] = useState<ConfirmDialogState | null>(null);
  const showNotice = useCallback(
    (title: string, message: string, tone: DialogTone = 'warning', highlightTag?: string) => {
      setConfirmDialog({
        visible: true,
        title,
        message,
        tone,
        highlightTag,
        singleAction: true,
        confirmLabel: t('common.ok'),
      });
    },
    [t],
  );

  // Module status detail, APK version, ABI, Dynamic Libraries (.so), and Bundles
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

  // Refs for fresh state inside WebSocket RPC & async callbacks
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

  const showToast = useCallback(
    (message: string) => {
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
    },
    [toastOpacity],
  );

  // Core runtime status fetchers
  const fetchHookedPackages = useCallback(async () => {
    try {
      if (XHermesModule?.getHookedPackages) {
        const json = await XHermesModule.getHookedPackages();
        const parsed: string[] = JSON.parse(json);
        setHookedPackages(parsed);
      }
    } catch (e) {
      console.warn('Failed to fetch hooked packages:', e);
    }
  }, []);

  const checkModuleActive = useCallback(async () => {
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
    } catch {
      setIsActive(false);
    }
  }, []);

  // Serialized FIFO persistence to native SharedPreferences / ContentProvider
  const saveStateToNative = useCallback(
    (
      currentConfigs: PackageConfig[],
      currentScripts: SavedScript[],
      currentRemote: RemoteSettings = remoteSettingsRef.current,
      fromRemote = false,
      currentLibraries: DynamicLibrary[] = dynamicLibrariesRef.current,
      currentBundles: InstalledBundle[] = bundlesRef.current,
    ): Promise<void> => {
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
                onboardingCompleted: onboardingCompletedRef.current,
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
        } catch {
          showNotice(t('common.error'), t('notice.saveSettingsFailed'), 'danger');
        }
      };
      const chained = saveQueueRef.current.then(run, run);
      saveQueueRef.current = chained;
      return chained;
    },
    [checkModuleActive, fetchHookedPackages, showNotice, showToast, t],
  );

  const persistCurrentState = useCallback(
    (overrides: PersistStateOverrides = {}): Promise<void> =>
      saveStateToNative(
        overrides.configs ?? configsRef.current,
        overrides.scripts ?? scriptsRef.current,
        overrides.remote ?? remoteSettingsRef.current,
        overrides.fromRemote ?? false,
        overrides.libraries ?? dynamicLibrariesRef.current,
        overrides.bundles ?? bundlesRef.current,
      ),
    [saveStateToNative],
  );

  // Extracted focused hooks
  const {
    liveLogs,
    logStreaming,
    logStreamingRef,
    setLogStreaming,
    logFilterCat,
    setLogFilterCat,
    appendLiveLog,
    hydrateRecentLogs,
    syncLogStreamState,
    handleToggleLogStream,
    handleClearLogs,
    handleExportLogs,
  } = useLiveLogs({
    showToast,
    showNotice,
    t,
    onStreamingChange: streaming => {
      xhmpClientRef.current?.notify('logs.status', { streaming });
    },
  });

  const {
    updateCheck,
    updateBannerDismissed,
    setUpdateBannerDismissed,
    handleCheckForUpdates,
  } = useUpdateChecker({ appVersionRef, showToast, t });

  const {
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
  } = useDaemonBridge({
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
  });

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
    logStreamingRef,
    setConfigs,
    setScripts,
    setDynamicLibraries,
    setBundles,
    setLogStreaming,
    setRemoteState,
    setRemoteError,
    saveStateToNative,
    showToast,
    t,
  });

  const {
    selectedBundleDetailId,
    setSelectedBundleDetailId,
    returnBundleDetailIdRef,
    newLibName,
    setNewLibName,
    newLibStage,
    setNewLibStage,
    newLibAbi,
    setNewLibAbi,
    newLibExportHint,
    setNewLibExportHint,
    symbolsModalLib,
    symbolsLoading,
    symbolsData,
    symbolsError,
    symbolsSearch,
    setSymbolsSearch,
    handlePickAndInstallBundle,
    handleToggleBundle,
    handleUpdateBundleOptions,
    handleDeleteBundle,
    handlePickLibraryFile,
    handleInspectLibrarySymbols,
    handleCloseSymbolsModal,
    handleDeleteLibrary,
  } = useLibrariesAndBundles({
    configsRef,
    dynamicLibrariesRef,
    bundlesRef,
    setConfigs,
    setDynamicLibraries,
    setBundles,
    setConfirmDialog,
    bundleOptSaveTimerRef,
    persistCurrentState,
    showToast,
    showNotice,
    t,
  });

  const {
    fridaReleases,
    fridaReleasesLoading,
    fridaDownloadingVersion,
    fetchFridaReleases,
    handleDownloadFridaGadget,
  } = useFridaManager({
    deviceAbiRef,
    dynamicLibrariesRef,
    configsRef,
    selectedConfigId,
    setDynamicLibraries,
    setConfigs,
    persistCurrentState,
    showToast,
    showNotice,
    t,
  });

  const { handleExportBackup, handleImportBackup, resetAllData } = useBackupManager({
    appVersion,
    configsRef,
    scriptsRef,
    dynamicLibrariesRef,
    bundlesRef,
    remoteSettingsRef,
    xhmpClientRef,
    scriptSaveTimerRef,
    remoteSaveTimerRef,
    configSaveTimerRef,
    bundleOptSaveTimerRef,
    setConfigs,
    setScripts,
    setDynamicLibraries,
    setBundles,
    setRemoteSettings,
    setSelectedConfigId,
    setSelectedScriptId,
    setSelectedBundleDetailId,
    setConfirmDialog,
    persistCurrentState,
    showToast,
    showNotice,
    t,
  });

  // Status pulse animation
  const pulseAnim = useRef(new Animated.Value(1)).current;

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

  useEffect(() => {
    if (currentTab === 'logs') {
      void syncLogStreamState();
    }
  }, [currentTab, syncLogStreamState]);

  // ── UI Preference Updaters ──────────────────────────────────────────────────
  const updateThemeMode = useCallback(
    (next: ThemeMode) => {
      setThemeMode(next);
      themeModeRef.current = next;
      persistCurrentState({ fromRemote: true });
    },
    [persistCurrentState],
  );

  const updateNavLayout = useCallback(
    (next: NavLayoutMode) => {
      setNavLayout(next);
      navLayoutRef.current = next;
      persistCurrentState({ fromRemote: true });
    },
    [persistCurrentState],
  );

  const updateLanguageMode = useCallback(
    (next: LanguageMode) => {
      setLanguageMode(next);
      languageModeRef.current = next;
      persistCurrentState({ fromRemote: true });
    },
    [persistCurrentState],
  );

  // ── Initial Bootstrap & Periodic Foreground Polling ─────────────────────────
  const reconstructLegacyConfig = (parsedConfigs: any[]) => {
    const { scripts: newScriptsList, configs: newConfigsList } = reconstructLegacyConfigs(parsedConfigs);
    setScripts(newScriptsList);
    setConfigs(newConfigsList);
    if (newConfigsList.length > 0) setSelectedConfigId(newConfigsList[0].id);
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
                    if (
                      extra.uiPrefs.language === 'system' ||
                      extra.uiPrefs.language === 'en' ||
                      extra.uiPrefs.language === 'tr'
                    ) {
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
                    const done =
                      typeof extra.uiPrefs.onboardingCompleted === 'boolean'
                        ? extra.uiPrefs.onboardingCompleted
                        : true;
                    onboardingCompletedRef.current = done;
                    setOnboardingCompleted(done);
                  } else {
                    onboardingCompletedRef.current = true;
                    setOnboardingCompleted(true);
                  }
                } else {
                  const nextRemote = { ...remoteSettingsRef.current, ...extra };
                  remoteSettingsRef.current = nextRemote;
                  setRemoteSettings(nextRemote);
                  onboardingCompletedRef.current = true;
                  setOnboardingCompleted(true);
                }
              } catch {}
            } else {
              onboardingCompletedRef.current = true;
              setOnboardingCompleted(true);
            }
          } else {
            reconstructLegacyConfig(parsed);
            onboardingCompletedRef.current = true;
            setOnboardingCompleted(true);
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

  useEffect(() => {
    loadSettings();
    checkModuleActive();
    fetchAppVersion();
    fetchDeviceAbi();
    fetchInstalledApps();
    fetchHookedPackages();

    // Periodic refresh every 5 seconds ONLY while UI is active in the foreground
    const interval = setInterval(() => {
      if (AppState.currentState === 'active') {
        checkModuleActive();
        fetchHookedPackages();
        void syncLogStreamState();
      }
    }, 5000);

    return () => {
      clearInterval(interval);
      if (toastAnimRef.current) {
        toastAnimRef.current.stop();
        toastAnimRef.current = null;
      }
      if (scriptSaveTimerRef.current) clearTimeout(scriptSaveTimerRef.current);
      if (remoteSaveTimerRef.current) clearTimeout(remoteSaveTimerRef.current);
      if (configSaveTimerRef.current) clearTimeout(configSaveTimerRef.current);
      if (bundleOptSaveTimerRef.current) clearTimeout(bundleOptSaveTimerRef.current);
      xhmpClientRef.current?.disconnect(true);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // ── Runtime Actions ─────────────────────────────────────────────────────────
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

  // ── Remote Pairing & Settings ───────────────────────────────────────────────
  const applyPairingPayload = useCallback(
    (raw: string, silentInvalid = false): boolean => {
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
      persistCurrentState({ remote: next, fromRemote: true });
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
    },
    [buildDaemonSnapshot, daemonBackendRef, persistCurrentState, showNotice, t],
  );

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
      persistCurrentState({ remote: next, fromRemote: true });
    } else {
      remoteSaveTimerRef.current = setTimeout(() => {
        persistCurrentState({ fromRemote: true });
      }, 450);
    }
  };

  // ── App Management ──────────────────────────────────────────────────────────
  const handleAddNewPackage = (packageNameStr: string) => {
    const pkg = packageNameStr.trim();
    if (!pkg) {
      showNotice(t('notice.warning'), t('notice.invalidPackageMsg'), 'warning');
      return;
    }
    if (configsRef.current.some(c => c.targetPackage.toLowerCase() === pkg.toLowerCase())) {
      showNotice(t('notice.warning'), t('notice.duplicatePackageMsg'), 'warning', pkg);
      return;
    }
    const newId = Math.random().toString(36).substring(2, 9);
    const defaultPre = scriptsRef.current.find(sc => sc.type === 'pre')?.id || null;
    const defaultPost = scriptsRef.current.find(sc => sc.type === 'post')?.id || null;
    const newConfig: PackageConfig = {
      id: newId,
      targetPackage: pkg,
      enabled: true,
      preScriptId: defaultPre,
      postScriptId: defaultPost,
      preScriptEnabled: true,
      postScriptEnabled: true,
      blockOriginalBundle: false,
      injectWebView: false,
      enableWebViewDebugging: false,
      webViewUrl: '',
      hollowProcess: false,
    };
    const newConfigs = [...configsRef.current, newConfig];
    configsRef.current = newConfigs;
    setConfigs(newConfigs);
    setSelectedConfigId(newId);
    setNewPackageInput('');
    persistCurrentState({ configs: newConfigs });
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
        persistCurrentState({ configs: filtered });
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
        persistCurrentState();
      }, 350);
    } else {
      persistCurrentState({ configs: updated });
    }
  };

  const togglePackageLibrary = (libId: string) => {
    if (!selectedConfig) return;
    const currentIds = selectedConfig.dynamicLibraryIds || [];
    const nextIds = currentIds.includes(libId)
      ? currentIds.filter(id => id !== libId)
      : [...currentIds, libId];
    updateConfigField('dynamicLibraryIds', nextIds);
  };

  // ── Script Management ───────────────────────────────────────────────────────
  const handleAddNewScript = () => {
    const name = newScriptName.trim();
    if (!name) {
      showNotice(t('common.error'), t('notice.emptyScriptNameMsg'), 'warning');
      return;
    }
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
    persistCurrentState({ scripts: updatedScripts });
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
      persistCurrentState();
    }, 600);
  };

  const handleDeleteScript = (id: string) => {
    if (id.startsWith('default-')) {
      showNotice(t('common.error'), t('notice.defaultScriptLockedMsg'), 'warning');
      return;
    }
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
        persistCurrentState({ configs: updatedConfigs, scripts: filteredScripts });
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
            {!onboardingCompleted ? (
              <OnboardingScreen
                themeMode={themeMode}
                shizukuStatus={shizukuStatus}
                onRequestShizukuPermission={handleRequestShizukuPermission}
                onRefreshShizukuStatus={refreshShizukuStatus}
                onComplete={() => {
                  onboardingCompletedRef.current = true;
                  setOnboardingCompleted(true);
                  persistCurrentState({ fromRemote: true });
                }}
              />
            ) : (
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
                    onClose={handleCloseSymbolsModal}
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
                    persistCurrentState({ remote: next, fromRemote: true });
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
            )}
          </ThemeCtx.Provider>
        </I18nProvider>
      )}
    </SafeAreaProvider>
  );
}
