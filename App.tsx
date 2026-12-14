import React, { useEffect, useState, useRef, useCallback, useMemo } from 'react';
import {
  ActivityIndicator,
  Animated,
  AppState,
  KeyboardAvoidingView,
  Linking,
  NativeEventEmitter,
  NativeModules,
  PermissionsAndroid,
  Platform,
  SafeAreaView,
  Share,
  StatusBar,
  Text,
  TouchableOpacity,
  View,
} from 'react-native';
import { BundleDetailModal } from './src/components/BundleDetailModal';
import { ConfirmDialog, ConfirmDialogState, DialogTone } from './src/components/ConfirmDialog';
import { NavIcon, NavTabKey } from './src/components/NavIcons';
import { SymbolsModal } from './src/components/SymbolsModal';
import { compareSemver, createDefaultRemoteSettings, DEFAULT_SCRIPTS } from './src/constants/defaults';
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
  const [daemonRunning, setDaemonRunning] = useState<boolean>(false);
  const [selectedBundleDetail, setSelectedBundleDetail] = useState<InstalledBundle | null>(null);
  const returnBundleDetailRef = useRef<InstalledBundle | null>(null);
  const themeModeRef = useRef<ThemeMode>('dark');
  const navLayoutRef = useRef<NavLayoutMode>('floating');
  themeModeRef.current = themeMode;
  navLayoutRef.current = navLayout;

  const C = themeMode === 'light' ? LIGHT_PALETTE : DARK_PALETTE;
  const s = useMemo(() => createStyles(C), [C]);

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
  const [searchQuery, setSearchQuery] = useState('');
  const [filterRNOnly, setFilterRNOnly] = useState(true);

  // Accessibility offset
  const [uiOffset, setUiOffset] = useState(0);

// Adaptive top offset based on status bar and screen dimensions
const ADAPTIVE_TOP_OFFSET = Math.max(60, Platform.OS === 'android' ? (StatusBar.currentHeight || 0) + 20 : 44);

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
      confirmLabel: 'Tamam',
    });
  }, []);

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
    frameworkInfo: 'Kontrol ediliyor...',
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

    // 1. AppState listener for Foreground/Background transitions (Açılış - Kapanış)
    const subscription = AppState.addEventListener('change', (nextAppState) => {
      if (nextAppState === 'active') {
        checkModuleActive();
        fetchHookedPackages();
      }
    });

    // 2. Periodic background refresh every 5 seconds while UI is open
    const interval = setInterval(() => {
      checkModuleActive();
      fetchHookedPackages();
    }, 5000);

    return () => {
      subscription.remove();
      clearInterval(interval);
      xhmpClientRef.current?.disconnect();
    };
  }, []);

  // Initialize XHMP v1 Remote Device Client
  useEffect(() => {
    const client = new XhmpDeviceClient(
      {
        getScripts: () => scriptsRef.current,
        upsertScript: async (script: SavedScript) => {
          const current = scriptsRef.current;
          const exists = current.some(sc => sc.id === script.id);
          const updated = exists
            ? current.map(sc => (sc.id === script.id ? { ...sc, ...script } : sc))
            : [...current, script];
          setScripts(updated);
          await saveStateToNative(configsRef.current, updated, remoteSettingsRef.current, true);
          showToast(`Uzak senkronizasyon: ${script.name}`);
          return script;
        },
        deleteScript: async (id: string) => {
          if (id.startsWith('default-')) return false;
          const filteredScripts = scriptsRef.current.filter(sc => sc.id !== id);
          const updatedConfigs = configsRef.current.map(c => ({
            ...c,
            preScriptId: c.preScriptId === id ? null : c.preScriptId,
            postScriptId: c.postScriptId === id ? null : c.postScriptId,
          }));
          setScripts(filteredScripts);
          setConfigs(updatedConfigs);
          await saveStateToNative(updatedConfigs, filteredScripts, remoteSettingsRef.current, true);
          return true;
        },
        getConfigs: () => configsRef.current,
        upsertConfig: async (config: PackageConfig) => {
          const current = configsRef.current;
          const exists = current.some(c => c.id === config.id);
          const updated = exists
            ? current.map(c => (c.id === config.id ? { ...c, ...config } : c))
            : [...current, config];
          setConfigs(updated);
          await saveStateToNative(updated, scriptsRef.current, remoteSettingsRef.current, true);
          showToast(`Uzak ayar güncellendi: ${config.targetPackage}`);
          return config;
        },
        deleteConfig: async (id: string) => {
          const filtered = configsRef.current.filter(c => c.id !== id);
          setConfigs(filtered);
          await saveStateToNative(filtered, scriptsRef.current, remoteSettingsRef.current, true);
          return true;
        },
        toggleConfig: async (id: string, field: keyof PackageConfig, value: boolean) => {
          let matched: PackageConfig | null = null;
          const updated = configsRef.current.map(c => {
            if (c.id === id) {
              matched = { ...c, [field]: value };
              return matched;
            }
            return c;
          });
          if (!matched) return null;
          setConfigs(updated);
          await saveStateToNative(updated, scriptsRef.current, remoteSettingsRef.current, true);
          return matched;
        },
        getLibraries: () => dynamicLibrariesRef.current,
        getLibrarySymbols: async (fileName: string) => {
          if (!XHermesModule?.listLibrarySymbols) {
            throw new Error('Native listLibrarySymbols unsupported');
          }
          const resJson = await XHermesModule.listLibrarySymbols(fileName);
          return JSON.parse(resJson);
        },
        uploadLibrary: async (lib: DynamicLibrary, base64Data: string) => {
          if (!XHermesModule?.saveDynamicLibrary) {
            throw new Error('Native saveDynamicLibrary unsupported');
          }
          const fileName = lib.fileName || `${lib.id}.so`;
          const resJson = await XHermesModule.saveDynamicLibrary(fileName, base64Data);
          const meta = JSON.parse(resJson);
          const storedLib: DynamicLibrary = {
            ...lib,
            fileName: meta.fileName,
            sizeBytes: meta.sizeBytes,
            sha256: meta.sha256,
          };
          const current = dynamicLibrariesRef.current;
          const exists = current.some(l => l.id === storedLib.id);
          const updated = exists
            ? current.map(l => (l.id === storedLib.id ? storedLib : l))
            : [...current, storedLib];
          setDynamicLibraries(updated);
          await saveStateToNative(configsRef.current, scriptsRef.current, remoteSettingsRef.current, true, updated);
          showToast(`Uzak .so yüklendi: ${storedLib.name}`);
          return storedLib;
        },
        upsertLibrary: async (lib: DynamicLibrary) => {
          const current = dynamicLibrariesRef.current;
          const exists = current.some(l => l.id === lib.id);
          const updated = exists
            ? current.map(l => (l.id === lib.id ? { ...l, ...lib } : l))
            : [...current, lib];
          setDynamicLibraries(updated);
          await saveStateToNative(configsRef.current, scriptsRef.current, remoteSettingsRef.current, true, updated);
          return lib;
        },
        deleteLibrary: async (id: string) => {
          const target = dynamicLibrariesRef.current.find(l => l.id === id);
          if (target?.fileName && XHermesModule?.deleteDynamicLibraryFile) {
            try {
              await XHermesModule.deleteDynamicLibraryFile(target.fileName);
            } catch {}
          }
          const filteredLibs = dynamicLibrariesRef.current.filter(l => l.id !== id);
          const updatedConfigs = configsRef.current.map(c => ({
            ...c,
            dynamicLibraryIds: (c.dynamicLibraryIds || []).filter(lid => lid !== id),
          }));
          setDynamicLibraries(filteredLibs);
          setConfigs(updatedConfigs);
          await saveStateToNative(updatedConfigs, scriptsRef.current, remoteSettingsRef.current, true, filteredLibs, bundlesRef.current);
          return true;
        },
        getBundles: () => bundlesRef.current,
        installBundle: async (base64Data: string) => {
          if (!XHermesModule?.installBundleFromBase64) {
            throw new Error('Native bundle installer unsupported');
          }
          const resJson = await XHermesModule.installBundleFromBase64(base64Data);
          const installedRaw: InstalledBundle = JSON.parse(resJson);
          const current = bundlesRef.current;
          const prevBundle = current.find(b => b.id === installedRaw.id);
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
            ? current.map(b => (b.id === installed.id ? installed : b))
            : [...current, installed];
          setBundles(updated);
          await saveStateToNative(configsRef.current, scriptsRef.current, remoteSettingsRef.current, true, dynamicLibrariesRef.current, updated);
          showToast(`Uzak modül kuruldu: ${installed.name}`);
          return installed;
        },
        toggleBundle: async (id: string, enabled: boolean) => {
          let matched: InstalledBundle | null = null;
          const updated = bundlesRef.current.map(b => {
            if (b.id === id) {
              matched = { ...b, enabled };
              return matched;
            }
            return b;
          });
          if (!matched) return null;
          setBundles(updated);
          await saveStateToNative(configsRef.current, scriptsRef.current, remoteSettingsRef.current, true, dynamicLibrariesRef.current, updated);
          return matched;
        },
        setBundleOptions: async (id: string, optionValues: Record<string, any>) => {
          let matched: InstalledBundle | null = null;
          const updated = bundlesRef.current.map(b => {
            if (b.id === id) {
              matched = { ...b, optionValues: { ...(b.optionValues || {}), ...optionValues } };
              return matched;
            }
            return b;
          });
          if (!matched) return null;
          setBundles(updated);
          await saveStateToNative(configsRef.current, scriptsRef.current, remoteSettingsRef.current, true, dynamicLibrariesRef.current, updated);
          return matched;
        },
        deleteBundle: async (id: string) => {
          if (XHermesModule?.deleteBundleFiles) {
            try { await XHermesModule.deleteBundleFiles(id); } catch {}
          }
          const filtered = bundlesRef.current.filter(b => b.id !== id);
          setBundles(filtered);
          await saveStateToNative(configsRef.current, scriptsRef.current, remoteSettingsRef.current, true, dynamicLibrariesRef.current, filtered);
          return true;
        },
        getDeviceAbi: () => deviceAbiRef.current,
        getInstalledApps: async () => installedAppsRef.current,
        getHookedPackages: async () => hookedPackagesRef.current,
        restartApp: async (packageName: string) => {
          if (!XHermesModule?.restartPackage) {
            throw new Error('Native restartPackage unsupported');
          }
          const raw = await XHermesModule.restartPackage(packageName);
          return JSON.parse(raw);
        },
        evalInTargetApp: async (packageName: string, code: string, timeoutMs = 10000) => {
          if (!XHermesModule?.evalInTargetApp) {
            throw new Error('Native evalInTargetApp unsupported');
          }
          const raw = await XHermesModule.evalInTargetApp(packageName, code, timeoutMs);
          return JSON.parse(raw);
        },
        startLogStream: async (packageFilter?: string) => {
          if (!XHermesModule?.startLogStream) {
            throw new Error('Native startLogStream unsupported');
          }
          const ok = await XHermesModule.startLogStream(packageFilter ?? null);
          setLogStreaming(Boolean(ok));
          return Boolean(ok);
        },
        stopLogStream: async () => {
          if (XHermesModule?.stopLogStream) {
            await XHermesModule.stopLogStream();
          }
          setLogStreaming(false);
          return true;
        },
        getRecentLogs: async (limit = 100) => {
          if (!XHermesModule?.getRecentLogs) return [];
          const raw = await XHermesModule.getRecentLogs(limit);
          return JSON.parse(raw);
        },
        exportBackup: async () => ({
          schemaVersion: 1,
          appVersion: appVersionRef.current.versionName,
          exportedAt: new Date().toISOString(),
          configs: configsRef.current,
          scripts: scriptsRef.current.filter(sc => !sc.id.startsWith('default-')),
          librariesMeta: dynamicLibrariesRef.current,
        }),
        importBackup: async (payload: Record<string, unknown>) => {
          const incomingConfigs = Array.isArray(payload.configs) ? (payload.configs as PackageConfig[]) : [];
          const incomingScripts = Array.isArray(payload.scripts) ? (payload.scripts as SavedScript[]) : [];

          const mergedScripts = [...DEFAULT_SCRIPTS];
          for (const sc of scriptsRef.current) {
            if (!sc.id.startsWith('default-') && !mergedScripts.some(x => x.id === sc.id)) {
              mergedScripts.push(sc);
            }
          }
          for (const sc of incomingScripts) {
            if (!sc?.id || sc.id.startsWith('default-')) continue;
            const idx = mergedScripts.findIndex(x => x.id === sc.id);
            if (idx >= 0) mergedScripts[idx] = sc;
            else mergedScripts.push(sc);
          }

          const mergedConfigs = [...configsRef.current];
          for (const cfg of incomingConfigs) {
            if (!cfg?.targetPackage) continue;
            const idx = mergedConfigs.findIndex(
              c => c.id === cfg.id || c.targetPackage === cfg.targetPackage,
            );
            if (idx >= 0) mergedConfigs[idx] = cfg;
            else mergedConfigs.push(cfg);
          }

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
          showToast(`Yedek yüklendi (${incomingConfigs.length} uyg., ${incomingScripts.length} script)`);
          return {
            ok: true,
            configsCount: incomingConfigs.length,
            scriptsCount: incomingScripts.length,
          };
        },
        getModuleStatus: () => ({
          moduleActive: isActiveRef.current,
          appVersion: appVersionRef.current.versionName,
          activationMethod: moduleStatusRef.current.method,
          frameworkInfo: moduleStatusRef.current.frameworkInfo,
          shizukuAvailable: shizukuStatusRef.current.available,
          shizukuGranted: shizukuStatusRef.current.granted,
          shizukuMode: shizukuStatusRef.current.mode,
        }),
      },
      (state, err) => {
        setRemoteState(state);
        setRemoteError(err ?? null);
      },
    );
    xhmpClientRef.current = client;
    return () => {
      client.disconnect();
      xhmpClientRef.current = null;
    };
  }, []);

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
        showNotice('Hata', 'Shizuku desteği bu sürümde bulunamadı.', 'danger');
        return;
      }
      await XHermesModule.requestShizukuPermission();
      await refreshShizukuStatus();
    } catch (e: any) {
      showNotice('Shizuku / Sui', e?.message || 'Shizuku izni istenemedi.', 'warning');
    }
  };

  const refreshDaemonStatus = useCallback(async () => {
    try {
      if (XHermesModule?.isDaemonRunning) {
        const running = await XHermesModule.isDaemonRunning();
        setDaemonRunning(Boolean(running));
      }
    } catch {}
  }, []);

  const hydrateRecentLogs = useCallback(async () => {
    try {
      if (XHermesModule?.getRecentLogs) {
        const raw = await XHermesModule.getRecentLogs(250);
        const parsed = JSON.parse(raw);
        if (Array.isArray(parsed) && parsed.length > 0) {
          setLiveLogs(parsed);
        }
      }
    } catch {}
  }, []);

  const handleToggleDaemon = async (enable: boolean) => {
    try {
      if (enable) {
        if (Platform.OS === 'android' && Platform.Version >= 33) {
          try {
            await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
          } catch {}
        }
        await XHermesModule?.startDaemonService?.();
        setDaemonRunning(true);
        showToast('Arkaplan Daemon başlatıldı');
      } else {
        await XHermesModule?.stopDaemonService?.();
        setDaemonRunning(false);
        showToast('Arkaplan Daemon durduruldu');
      }
    } catch (e: any) {
      showNotice('Daemon Hatası', e?.message || 'Arkaplan servisi değiştirilemedi.', 'danger');
    }
  };

  const updateThemeMode = (next: ThemeMode) => {
    setThemeMode(next);
    themeModeRef.current = next;
    saveStateToNative(configs, scripts, remoteSettings, true, dynamicLibraries, bundles);
  };

  const updateNavLayout = (next: NavLayoutMode) => {
    setNavLayout(next);
    navLayoutRef.current = next;
    saveStateToNative(configs, scripts, remoteSettings, true, dynamicLibraries, bundles);
  };

  useEffect(() => {
    if (!XHermesModule) return;
    refreshShizukuStatus();
    refreshDaemonStatus();
    hydrateRecentLogs();
    const emitter = new NativeEventEmitter(XHermesModule);
    const logSub = emitter.addListener('XHermesLogEntry', (entry: any) => {
      if (!entry) return;
      setLiveLogs(prev => {
        const next = prev.length >= 250 ? prev.slice(prev.length - 249) : prev;
        return [...next, entry];
      });
      xhmpClientRef.current?.notify('logs.entry', entry);
    });
    const shizukuSub = emitter.addListener('XHermesShizukuStateChanged', (raw: string) => {
      try {
        const parsed = JSON.parse(raw);
        setShizukuStatus(parsed);
      } catch {}
    });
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
      appStateSub.remove();
    };
  }, [refreshShizukuStatus, refreshDaemonStatus, hydrateRecentLogs]);

  useEffect(() => {
    if (!remoteSettings.enabled || !remoteSettings.serverUrl.trim() || !remoteSettings.token.trim()) {
      xhmpClientRef.current?.disconnect();
      return;
    }
    // Debounce connection attempts while user is typing URL/token
    const timer = setTimeout(() => {
      xhmpClientRef.current?.connect(remoteSettings);
    }, 800);
    return () => clearTimeout(timer);
  }, [remoteSettings.enabled, remoteSettings.serverUrl, remoteSettings.token, remoteSettings.deviceName]);

  const handleResetHookStatus = async (silent = false) => {
    try {
      if (XHermesModule?.clearHookedStatus) {
        await XHermesModule.clearHookedStatus();
        setHookedPackages([]);
        await checkModuleActive();
        await fetchHookedPackages();
        if (!silent) {
          showToast('Kanca durumları temizlendi. Uygulamalar yeniden açıldığında güncellenecek.');
        }
      }
    } catch (e) {
      console.warn('Failed to clear hooked status:', e);
    }
  };

  const handleRestartPackage = async (pkg: string) => {
    try {
      if (!XHermesModule?.restartPackage) {
        showNotice('Hata', 'Yeniden başlatma bu sürümde desteklenmiyor.', 'danger');
        return;
      }
      const raw = await XHermesModule.restartPackage(pkg);
      const res = JSON.parse(raw);
      if (res.ok) {
        showToast(`${pkg} yeniden başlatıldı (${shizukuStatus.isSui ? 'Sui' : 'Shizuku'})`);
      } else {
        showNotice('Uyarı', `${pkg} başlatılamadı.`, 'warning', pkg);
      }
    } catch (e: any) {
      showNotice('Yeniden Başlatma Hatası', e?.message || 'Uygulama yeniden başlatılamadı.', 'danger');
    }
  };

  const handleToggleLogStream = async () => {
    try {
      if (logStreaming) {
        await XHermesModule?.stopLogStream?.();
        setLogStreaming(false);
        showToast('Canlı log akışı durduruldu');
      } else {
        await XHermesModule?.startLogStream?.(null);
        setLogStreaming(true);
        showToast('Canlı log akışı başlatıldı');
      }
    } catch (e: any) {
      showNotice('Log Akışı Hatası', e?.message || 'Logcat başlatılamadı.', 'danger');
    }
  };

  const handleClearLogs = async () => {
    setLiveLogs([]);
    try { await XHermesModule?.clearRecentLogs?.(); } catch {}
  };

  const handleExportLogs = async () => {
    if (liveLogs.length === 0) {
      showToast('Dışa aktarılacak log yok');
      return;
    }
    const text = liveLogs
      .map(l => `[${l.timestamp || ''}] [${String(l.level).toUpperCase()}] [${l.tag}] ${l.message}`)
      .join('\n');
    try {
      await Share.share({ message: text, title: 'XHermes Canlı Loglar' });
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
        showNotice('Hata', 'Dosya seçici bu sürümde desteklenmiyor.', 'danger');
        return;
      }
      const raw = await XHermesModule.pickBackupJson();
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object' || (!Array.isArray(parsed.configs) && !Array.isArray(parsed.scripts))) {
        showNotice('Geçersiz Yedek', 'Seçilen dosya geçerli bir XHermes yedek JSON dosyası değil.', 'warning');
        return;
      }
      const incomingConfigs = Array.isArray(parsed.configs) ? (parsed.configs as PackageConfig[]) : [];
      const incomingScripts = Array.isArray(parsed.scripts) ? (parsed.scripts as SavedScript[]) : [];

      const mergedScripts = [...DEFAULT_SCRIPTS];
      for (const sc of scripts) {
        if (!sc.id.startsWith('default-') && !mergedScripts.some(x => x.id === sc.id)) {
          mergedScripts.push(sc);
        }
      }
      for (const sc of incomingScripts) {
        if (!sc?.id || sc.id.startsWith('default-')) continue;
        const idx = mergedScripts.findIndex(x => x.id === sc.id);
        if (idx >= 0) mergedScripts[idx] = sc;
        else mergedScripts.push(sc);
      }

      const mergedConfigs = [...configs];
      for (const cfg of incomingConfigs) {
        if (!cfg?.targetPackage) continue;
        const idx = mergedConfigs.findIndex(c => c.id === cfg.id || c.targetPackage === cfg.targetPackage);
        if (idx >= 0) mergedConfigs[idx] = cfg;
        else mergedConfigs.push(cfg);
      }

      setScripts(mergedScripts);
      setConfigs(mergedConfigs);
      await saveStateToNative(mergedConfigs, mergedScripts, remoteSettings, false, dynamicLibraries, bundles);
      showToast(`Yedek geri yüklendi (${incomingConfigs.length} uyg., ${incomingScripts.length} script)`);
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice('Geri Yükleme Hatası', e?.message || 'Yedek dosyası okunamadı.', 'danger');
    }
  };

  const handleCheckForUpdates = async (silent = false, currentVersionOverride?: string) => {
    if (!silent) setUpdateCheck({ checking: true, error: null });
    try {
      const res = await fetch('https://api.github.com/repos/GokturkA1/XHermes/releases/latest', {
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
        if (!silent) showToast(`Yeni sürüm mevcut: v${latestTag}`);
      } else if (!silent) {
        showToast('XHermes güncel');
      }
    } catch (e: any) {
      if (!silent) {
        setUpdateCheck({
          checking: false,
          error: e?.message || 'Güncelleme kontrol edilemedi',
        });
      }
    }
  };

  const fetchFridaReleases = async () => {
    setFridaReleasesLoading(true);
    try {
      const res = await fetch('https://api.github.com/repos/frida/frida/releases?per_page=8', {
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
      const fridaArch = archMap[deviceAbi.toLowerCase()] || 'android-arm64';
      const parsed: FridaReleaseInfo[] = (Array.isArray(list) ? list : [])
        .filter((r: any) => r && !r.draft && !r.prerelease && typeof r.tag_name === 'string')
        .slice(0, 6)
        .map((r: any) => {
          const ver = String(r.tag_name).replace(/^v/i, '');
          const expectedAsset = `frida-gadget-${ver}-${fridaArch}.so.xz`;
          const asset = Array.isArray(r.assets)
            ? r.assets.find((a: any) => a?.name === expectedAsset)
            : null;
          return {
            version: ver,
            publishedAt: String(r.published_at || ''),
            downloadUrl: asset?.browser_download_url
              ? String(asset.browser_download_url)
              : `https://github.com/frida/frida/releases/download/${ver}/${expectedAsset}`,
          };
        });
      setFridaReleases(parsed);
    } catch (e: any) {
      showNotice('Frida Sürümleri Alınamadı', e?.message || 'GitHub bağlantısı başarısız.', 'danger');
    } finally {
      setFridaReleasesLoading(false);
    }
  };

  const handleDownloadFridaGadget = async (version: string, downloadUrl?: string) => {
    if (fridaDownloadingVersion) return;
    setFridaDownloadingVersion(version);
    try {
      const json: string = await XHermesModule.downloadFridaGadget(version, deviceAbi, downloadUrl || null);
      const info = JSON.parse(json);
      const libId = `frida-official-${version}-${deviceAbi}`;
      const newLib: DynamicLibrary = {
        id: libId,
        name: info.name || `Frida Gadget v${version} (${deviceAbi})`,
        fileName: info.fileName,
        abi: (deviceAbi as LibraryAbi) || 'arm64-v8a',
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
      setDynamicLibraries(nextLibs);
      dynamicLibrariesRef.current = nextLibs;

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
        setConfigs(nextConfigs);
        configsRef.current = nextConfigs;
      }

      await saveStateToNative(nextConfigs, scriptsRef.current, remoteSettingsRef.current, false, nextLibs);
      showToast(`Frida Gadget v${version} indirildi ve bağlandı`);
    } catch (e: any) {
      showNotice('Frida Gadget İndirme Hatası', e?.message || String(e), 'danger');
    } finally {
      setFridaDownloadingVersion(null);
    }
  };

  useEffect(() => {
    if (isActive) {
      Animated.loop(
        Animated.sequence([
          Animated.timing(pulseAnim, { toValue: 0.4, duration: 1200, useNativeDriver: true }),
          Animated.timing(pulseAnim, { toValue: 1, duration: 1200, useNativeDriver: true }),
        ])
      ).start();
    }
  }, [isActive]);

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
    }
  };

  const showToast = useCallback((message: string) => {
    setToastMessage(message);
    Animated.sequence([
      Animated.timing(toastOpacity, { toValue: 1, duration: 150, useNativeDriver: true }),
      Animated.delay(1800),
      Animated.timing(toastOpacity, { toValue: 0, duration: 300, useNativeDriver: true }),
    ]).start();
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
            setScripts(loadedScripts);
            setConfigs(loadedConfigs);
            if (loadedConfigs.length > 0) setSelectedConfigId(loadedConfigs[0].id);
            if (metadata.webViewUrl && metadata.webViewUrl.trim().startsWith('{')) {
              try {
                const extra = JSON.parse(metadata.webViewUrl);
                if (extra.remote || extra.libraries || extra.bundles || extra.uiPrefs) {
                  if (extra.remote) setRemoteSettings(prev => ({ ...prev, ...extra.remote }));
                  if (Array.isArray(extra.libraries)) setDynamicLibraries(extra.libraries);
                  if (Array.isArray(extra.bundles)) setBundles(extra.bundles);
                  if (extra.uiPrefs) {
                    if (extra.uiPrefs.themeMode === 'light' || extra.uiPrefs.themeMode === 'dark') {
                      setThemeMode(extra.uiPrefs.themeMode);
                    }
                    if (extra.uiPrefs.navLayout === 'sidebar' || extra.uiPrefs.navLayout === 'floating') {
                      setNavLayout(extra.uiPrefs.navLayout);
                    }
                  }
                } else {
                  setRemoteSettings(prev => ({ ...prev, ...extra }));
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
      showNotice('Hata', 'Ayarlar yüklenemedi.', 'danger');
    } finally {
      setLoading(false);
    }
  };

  const reconstructLegacyConfig = (parsedConfigs: any[]) => {
    const newScriptsList: SavedScript[] = [...DEFAULT_SCRIPTS];
    const newConfigsList: PackageConfig[] = [];
    parsedConfigs.forEach((c: any) => {
      if (c.targetPackage === '__xhermes_metadata__') return;
      const preId = `script-pre-${c.id}`;
      const postId = `script-post-${c.id}`;
      newScriptsList.push({ id: preId, name: `${c.targetPackage} Öncül`, code: c.preScript || '', type: 'pre' });
      newScriptsList.push({ id: postId, name: `${c.targetPackage} Ardıl`, code: c.postScript || '', type: 'post' });
      newConfigsList.push({
        id: c.id, targetPackage: c.targetPackage, enabled: c.enabled,
        preScriptId: preId, postScriptId: postId,
        preScriptEnabled: c.preScriptEnabled, postScriptEnabled: c.postScriptEnabled,
        blockOriginalBundle: c.blockOriginalBundle || false,
        injectWebView: c.injectWebView || false,
        enableWebViewDebugging: c.enableWebViewDebugging || false,
        webViewUrl: c.webViewUrl || '',
        hollowProcess: c.hollowProcess || false,
      });
    });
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

  const saveStateToNative = async (
    currentConfigs: PackageConfig[],
    currentScripts: SavedScript[],
    currentRemote: RemoteSettings = remoteSettingsRef.current,
    fromRemote = false,
    currentLibraries: DynamicLibrary[] = dynamicLibrariesRef.current,
    currentBundles: InstalledBundle[] = bundlesRef.current,
  ) => {
    try {
      if (XHermesModule) {
        // Zero-conflict merge: combine manual PackageConfigs + enabled InstalledBundles per targetPackage
        const targetPackages = new Set<string>();
        currentConfigs.forEach(c => targetPackages.add(c.targetPackage.trim().toLowerCase()));
        currentBundles.filter(b => b.enabled).forEach(b => targetPackages.add(b.targetPackage.trim().toLowerCase()));

        const resolvedConfigs: any[] = [];
        for (const pkgLower of targetPackages) {
          const manual = currentConfigs.find(c => c.targetPackage.trim().toLowerCase() === pkgLower);
          const matchingBundles = currentBundles.filter(
            b => b.enabled && b.targetPackage.trim().toLowerCase() === pkgLower,
          );

          const canonicalPkg = manual?.targetPackage || matchingBundles[0]?.targetPackage || pkgLower;
          const manualEnabled = manual ? manual.enabled : false;
          const enabled = manualEnabled || matchingBundles.length > 0;

          // Merge Pre-Scripts (enabled bundles + manual)
          const preParts: string[] = [];
          for (const b of matchingBundles) {
            if (b.preScript && b.preScript.trim().length > 0) {
              preParts.push(`/* [XHermes Bundle Pre: ${b.name} v${b.version}] */\n${b.preScript}`);
            }
          }
          if (manual && manual.enabled && manual.preScriptEnabled) {
            const manualPre = currentScripts.find(sc => sc.id === manual.preScriptId)?.code || '';
            if (manualPre.trim().length > 0) preParts.push(manualPre);
          }

          // Merge Post-Scripts (manual + enabled bundles)
          const postParts: string[] = [];
          if (manual && manual.enabled && manual.postScriptEnabled) {
            const manualPost = currentScripts.find(sc => sc.id === manual.postScriptId)?.code || '';
            if (manualPost.trim().length > 0) postParts.push(manualPost);
          }
          for (const b of matchingBundles) {
            if (b.postScript && b.postScript.trim().length > 0) {
              postParts.push(`/* [XHermes Bundle Post: ${b.name} v${b.version}] */\n${b.postScript}`);
            }
          }

          // Merge Dynamic Libraries (manual + enabled bundles)
          const manualLibIds = manual && manual.enabled && manual.dynamicLibrariesEnabled
            ? (manual.dynamicLibraryIds || [])
            : [];
          const manualResolvedLibs = currentLibraries.filter(
            l => l.enabled && manualLibIds.includes(l.id),
          );
          const bundleResolvedLibs: DynamicLibrary[] = [];
          for (const b of matchingBundles) {
            if (Array.isArray(b.libraries)) {
              for (const bl of b.libraries) {
                if (bl.enabled !== false) bundleResolvedLibs.push(bl);
              }
            }
          }
          const combinedLibs = [...bundleResolvedLibs, ...manualResolvedLibs];

          // Merge boolean settings (OR across manual + enabled bundles)
          const blockOriginalBundle =
            (manualEnabled && Boolean(manual?.blockOriginalBundle)) ||
            matchingBundles.some(b => Boolean(b.settings?.blockOriginalBundle));
          const injectWebView =
            (manualEnabled && Boolean(manual?.injectWebView)) ||
            matchingBundles.some(b => Boolean(b.settings?.injectWebView));
          const enableWebViewDebugging =
            (manualEnabled && Boolean(manual?.enableWebViewDebugging)) ||
            matchingBundles.some(b => Boolean(b.settings?.enableWebViewDebugging));
          const hollowProcess =
            (manualEnabled && Boolean(manual?.hollowProcess)) ||
            matchingBundles.some(b => Boolean(b.settings?.hollowProcess));
          const webViewUrl =
            (manualEnabled && manual?.webViewUrl?.trim()) ||
            matchingBundles.find(b => b.settings?.webViewUrl?.trim())?.settings?.webViewUrl ||
            '';

          const bundleOptions: Record<string, Record<string, any>> = {};
          for (const b of matchingBundles) {
            if (b.optionValues && Object.keys(b.optionValues).length > 0) {
              bundleOptions[b.id] = b.optionValues;
            }
          }

          // Resolve Frida Gadget Ready Mode config
          let resolvedFridaGadget: any = null;
          if (manualEnabled && manual?.fridaGadget?.enabled) {
            const fg = manual.fridaGadget;
            const fgLib =
              currentLibraries.find(l => l.id === fg.libraryId) ||
              currentLibraries.find(
                l =>
                  l.name.toLowerCase().includes('frida') ||
                  l.fileName.toLowerCase().includes('frida') ||
                  l.name.toLowerCase().includes('gadget'),
              );
            if (fgLib) {
              resolvedFridaGadget = {
                enabled: true,
                libraryId: fgLib.id,
                name: fgLib.name,
                fileName: fgLib.fileName,
                abi: fgLib.abi || 'any',
                sourcePath: fgLib.sourcePath || '',
                mode: fg.mode || 'listen',
                address: (fg.address || '127.0.0.1').trim() || '127.0.0.1',
                port: Number(fg.port) > 0 && Number(fg.port) <= 65535 ? Number(fg.port) : 27042,
                scriptCode: fg.scriptCode || '',
                loadStage: fg.loadStage || 'early',
              };
            }
          }

          resolvedConfigs.push({
            id: manual?.id || `bundle-pkg-${canonicalPkg}`,
            targetPackage: canonicalPkg,
            enabled,
            preScript: preParts.join('\n\n'),
            postScript: postParts.join('\n\n'),
            preScriptEnabled: preParts.length > 0,
            postScriptEnabled: postParts.length > 0,
            blockOriginalBundle,
            injectWebView,
            enableWebViewDebugging,
            webViewUrl,
            hollowProcess,
            dynamicLibrariesEnabled: combinedLibs.length > 0 || Boolean(resolvedFridaGadget?.enabled),
            dynamicLibraries: combinedLibs,
            bundleOptions,
            fridaGadget: resolvedFridaGadget,
          });
        }

        const metadataEntry = {
          id: '__metadata__', targetPackage: '__xhermes_metadata__', enabled: false,
          preScript: JSON.stringify(currentScripts), postScript: JSON.stringify(currentConfigs),
          preScriptEnabled: false, postScriptEnabled: false, blockOriginalBundle: false,
          injectWebView: false, enableWebViewDebugging: false,
          webViewUrl: JSON.stringify({
            remote: currentRemote,
            libraries: currentLibraries,
            bundles: currentBundles,
            uiPrefs: {
              themeMode: themeModeRef.current,
              navLayout: navLayoutRef.current,
            },
          }),
        };
        await XHermesModule.saveConfigs(JSON.stringify([...resolvedConfigs, metadataEntry]));
        await checkModuleActive();
        await fetchHookedPackages();
        if (!fromRemote) {
          xhmpClientRef.current?.notify('scripts.changed', { count: currentScripts.length });
          xhmpClientRef.current?.notify('configs.changed', { count: currentConfigs.length });
          xhmpClientRef.current?.notify('libs.changed', { count: currentLibraries.length });
          xhmpClientRef.current?.notify('bundles.changed', { count: currentBundles.length });
          showToast('Değişiklikler kaydedildi');
        }
      }
    } catch (e) {
      showNotice('Hata', 'Değişiklikler kaydedilemedi.', 'danger');
    }
  };

  const handlePickAndInstallBundle = async () => {
    try {
      if (!XHermesModule?.pickAndInstallBundle) {
        showNotice('Hata', 'Paket yükleyici bu sürümde desteklenmiyor.', 'danger');
        return;
      }
      const resJson = await XHermesModule.pickAndInstallBundle();
      const installedRaw: InstalledBundle = JSON.parse(resJson);
      const prevBundle = bundles.find(b => b.id === installedRaw.id);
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
        ? bundles.map(b => (b.id === installed.id ? installed : b))
        : [...bundles, installed];
      setBundles(updated);
      await saveStateToNative(configs, scripts, remoteSettings, false, dynamicLibraries, updated);
      showToast(exists ? `Modül güncellendi: ${installed.name}` : `Modül kuruldu: ${installed.name}`);
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice(
        e?.code === 'INVALID_BUNDLE' ? 'Geçersiz Paket / Manifest' : 'Paket Yükleme Hatası',
        e?.message || 'Paket kurulamadı.',
        'danger',
      );
    }
  };

  const handleToggleBundle = (id: string, enabled: boolean) => {
    const updated = bundles.map(b => (b.id === id ? { ...b, enabled } : b));
    setBundles(updated);
    saveStateToNative(configs, scripts, remoteSettings, false, dynamicLibraries, updated);
  };

  const handleUpdateBundleOptions = (id: string, nextValues: Record<string, any>) => {
    const updated = bundles.map(b => (b.id === id ? { ...b, optionValues: nextValues } : b));
    setBundles(updated);
    saveStateToNative(configs, scripts, remoteSettings, false, dynamicLibraries, updated);
  };

  const handleDeleteBundle = (bundle: InstalledBundle) => {
    setConfirmDialog({
      visible: true,
      title: 'Modülü Kaldır',
      subtitle: `${bundle.targetPackage} • v${bundle.version}`,
      highlightTag: bundle.name,
      message: 'Bu modül ve içeriğindeki gömülü kütüphaneler kaldırılacak. Manuel ayarlarınız etkilenmez. Devam etmek istiyor musunuz?',
      confirmLabel: 'Modülü Kaldır',
      cancelLabel: 'Vazgeç',
      tone: 'danger',
      onConfirm: async () => {
        if (XHermesModule?.deleteBundleFiles) {
          try { await XHermesModule.deleteBundleFiles(bundle.id); } catch {}
        }
        const filtered = bundlesRef.current.filter(b => b.id !== bundle.id);
        setBundles(filtered);
        await saveStateToNative(configsRef.current, scriptsRef.current, remoteSettingsRef.current, false, dynamicLibrariesRef.current, filtered);
      },
    });
  };

  const handlePickLibraryFile = async () => {
    try {
      if (!XHermesModule?.pickAndImportDynamicLibrary) {
        showNotice('Hata', 'Native dosya seçici bu sürümde desteklenmiyor.', 'danger');
        return;
      }
      const resJson = await XHermesModule.pickAndImportDynamicLibrary(newLibName.trim());
      const meta = JSON.parse(resJson);
      const id = `lib-${Math.random().toString(36).substring(2, 9)}`;
      const newLib: DynamicLibrary = {
        id,
        name: meta.name || meta.fileName,
        fileName: meta.fileName,
        abi: newLibAbi,
        loadStage: newLibStage,
        enabled: true,
        sizeBytes: meta.sizeBytes,
        sha256: meta.sha256,
        hermesExportHint: newLibExportHint.trim() || undefined,
      };
      const updated = [...dynamicLibraries, newLib];
      setDynamicLibraries(updated);
      setNewLibName('');
      setNewLibExportHint('');
      await saveStateToNative(configs, scripts, remoteSettings, false, updated);
      showToast(`'${newLib.name}' eklendi`);
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice('Dosya Seçim Hatası', e?.message || 'Kütüphane eklenemedi.', 'danger');
    }
  };

  const handleInspectLibrarySymbols = async (lib: DynamicLibrary) => {
    setSymbolsModalLib(lib);
    setSymbolsLoading(true);
    setSymbolsData(null);
    setSymbolsError(null);
    setSymbolsSearch('');
    try {
      if (!XHermesModule?.listLibrarySymbols) {
        throw new Error('Sembol tarayıcı bu sürümde desteklenmiyor.');
      }
      const resJson = await XHermesModule.listLibrarySymbols(lib.fileName);
      setSymbolsData(JSON.parse(resJson));
    } catch (e: any) {
      setSymbolsError(e?.message || 'Semboller okunamadı.');
    } finally {
      setSymbolsLoading(false);
    }
  };

  const handleDeleteLibrary = (id: string) => {
    const target = dynamicLibraries.find(l => l.id === id);
    setConfirmDialog({
      visible: true,
      title: 'Kütüphaneyi Sil',
      subtitle: target ? `${target.abi} • ${target.loadStage}` : undefined,
      highlightTag: target?.name || target?.fileName,
      message: 'Bu .so kütüphanesi cihaz deposundan silinecek ve tüm uygulamalardan bağlantısı kaldırılacak. Devam etmek istiyor musunuz?',
      confirmLabel: 'Sil',
      cancelLabel: 'Vazgeç',
      tone: 'danger',
      onConfirm: async () => {
        const lib = dynamicLibrariesRef.current.find(l => l.id === id);
        if (lib?.fileName && XHermesModule?.deleteDynamicLibraryFile) {
          try { await XHermesModule.deleteDynamicLibraryFile(lib.fileName); } catch {}
        }
        const filtered = dynamicLibrariesRef.current.filter(l => l.id !== id);
        const updatedConfigs = configsRef.current.map(c => ({
          ...c,
          dynamicLibraryIds: (c.dynamicLibraryIds || []).filter(lid => lid !== id),
        }));
        setDynamicLibraries(filtered);
        setConfigs(updatedConfigs);
        await saveStateToNative(updatedConfigs, scriptsRef.current, remoteSettingsRef.current, false, filtered);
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

  const parsePairingPayload = useCallback((raw: string): { serverUrl: string; token?: string } | null => {
    const trimmed = (raw || '').trim();
    if (!trimmed) return null;

    // 1. Deep-link URI: xhermes://pair?url=...&token=...
    if (trimmed.toLowerCase().startsWith('xhermes://')) {
      const qIdx = trimmed.indexOf('?');
      if (qIdx === -1) return null;
      const query = trimmed.slice(qIdx + 1);
      const params: Record<string, string> = {};
      for (const pair of query.split('&')) {
        const eq = pair.indexOf('=');
        if (eq > 0) {
          const k = decodeURIComponent(pair.slice(0, eq)).trim();
          const v = decodeURIComponent(pair.slice(eq + 1).replace(/\+/g, ' ')).trim();
          params[k] = v;
        }
      }
      if (!params.url) return null;
      return { serverUrl: params.url, token: params.token || undefined };
    }

    // 2. JSON payload: {"url":"wss://...","token":"..."}
    if (trimmed.startsWith('{') && trimmed.endsWith('}')) {
      try {
        const obj = JSON.parse(trimmed);
        const url = typeof obj.url === 'string' ? obj.url.trim() : typeof obj.serverUrl === 'string' ? obj.serverUrl.trim() : '';
        if (url) {
          return { serverUrl: url, token: typeof obj.token === 'string' ? obj.token.trim() : undefined };
        }
      } catch {}
    }

    // 3. Direct ws:// or wss:// URL
    if (/^(wss?|https?):\/\//i.test(trimmed)) {
      const normalized = trimmed.replace(/^http:\/\//i, 'ws://').replace(/^https:\/\//i, 'wss://');
      return { serverUrl: normalized };
    }
    return null;
  }, []);

  const applyPairingPayload = useCallback((raw: string, silentInvalid = false): boolean => {
    const parsed = parsePairingPayload(raw);
    if (!parsed) {
      if (!silentInvalid) {
        showNotice('Geçersiz QR / Link', 'Geçerli bir XHermes eşleştirme QR kodu (xhermes://pair?url=...) bulunamadı.', 'warning');
      }
      return false;
    }
    const next: RemoteSettings = {
      ...remoteSettingsRef.current,
      enabled: true,
      serverUrl: parsed.serverUrl,
      ...(parsed.token !== undefined ? { token: parsed.token } : {}),
    };
    setRemoteSettings(next);
    remoteSettingsRef.current = next;
    saveStateToNative(configsRef.current, scriptsRef.current, next, true);
    xhmpClientRef.current?.connect(next);
    showNotice(
      'Uzak Sunucu Eşleştirildi',
      `${parsed.token ? 'Auth Token otomatik eklendi.\n' : ''}Sunucuya bağlantı başlatılıyor...`,
      'success',
      parsed.serverUrl,
    );
    return true;
  }, [parsePairingPayload]);

  useEffect(() => {
    Linking.getInitialURL()
      .then(url => {
        if (url && url.toLowerCase().startsWith('xhermes://pair')) {
          applyPairingPayload(url, true);
        }
      })
      .catch(() => {});

    const sub = Linking.addEventListener('url', event => {
      if (event?.url && event.url.toLowerCase().startsWith('xhermes://pair')) {
        applyPairingPayload(event.url, true);
      }
    });
    return () => {
      sub.remove();
    };
  }, [applyPairingPayload]);

  const handleScanQrPair = async () => {
    try {
      if (Platform.OS === 'android') {
        const granted = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.CAMERA, {
          title: 'Kamera İzni',
          message: 'Web Studio QR kodunu taramak için kamera izni gereklidir.',
          buttonPositive: 'İzin Ver',
          buttonNegative: 'İptal',
        });
        if (granted !== PermissionsAndroid.RESULTS.GRANTED) {
          showNotice('İzin Gerekli', 'QR taramak için kamera iznine izin vermelisiniz.', 'warning');
          return;
        }
      }
      const raw: string = await XHermesModule.scanQrCode();
      applyPairingPayload(raw);
    } catch (e: any) {
      if (e?.code === 'QR_CANCELLED') return;
      showNotice('QR Tarama Hatası', e?.message || String(e), 'danger');
    }
  };

  const updateRemoteSetting = <K extends keyof RemoteSettings>(key: K, value: RemoteSettings[K]) => {
    if (key === 'serverUrl' && typeof value === 'string' && value.trim().toLowerCase().startsWith('xhermes://pair')) {
      if (applyPairingPayload(value, true)) return;
    }
    const next = { ...remoteSettingsRef.current, [key]: value };
    setRemoteSettings(next);
    if (remoteSaveTimerRef.current) clearTimeout(remoteSaveTimerRef.current);
    if (key === 'enabled') {
      saveStateToNative(configsRef.current, scriptsRef.current, next, true);
    } else {
      remoteSaveTimerRef.current = setTimeout(() => {
        saveStateToNative(configsRef.current, scriptsRef.current, next, true);
      }, 450);
    }
  };

  // ── App Management ─────────────────────────────────────────────────────────
  const handleAddNewPackage = (packageNameStr: string) => {
    const pkg = packageNameStr.trim();
    if (!pkg) { showNotice('Uyarı', 'Lütfen geçerli bir paket adı girin.', 'warning'); return; }
    if (configs.some(c => c.targetPackage.toLowerCase() === pkg.toLowerCase())) {
      showNotice('Uyarı', 'Bu paket zaten eklenmiş.', 'warning', pkg); return;
    }
    const newId = Math.random().toString(36).substring(2, 9);
    const defaultPre = scripts.find(sc => sc.type === 'pre')?.id || null;
    const defaultPost = scripts.find(sc => sc.type === 'post')?.id || null;
    const newConfig: PackageConfig = {
      id: newId, targetPackage: pkg, enabled: true,
      preScriptId: defaultPre, postScriptId: defaultPost,
      preScriptEnabled: true, postScriptEnabled: true,
      blockOriginalBundle: false, injectWebView: false,
      enableWebViewDebugging: false, webViewUrl: '',
      hollowProcess: false,
    };
    const newConfigs = [...configs, newConfig];
    setConfigs(newConfigs);
    setSelectedConfigId(newId);
    setNewPackageInput('');
    saveStateToNative(newConfigs, scripts);
  };

  const handleDeletePackage = (id: string) => {
    const target = configs.find(c => c.id === id);
    setConfirmDialog({
      visible: true,
      title: 'Uygulamayı Kaldır',
      subtitle: 'Hedef yapılandırması silinecek',
      highlightTag: target?.targetPackage,
      message: 'Bu uygulamanın tüm enjeksiyon, betik, kütüphane ve Frida Gadget yapılandırması listeden kaldırılacak. Devam etmek istiyor musunuz?',
      confirmLabel: 'Uygulamayı Kaldır',
      cancelLabel: 'Vazgeç',
      destructive: true,
      onConfirm: () => {
        const filtered = configsRef.current.filter(c => c.id !== id);
        setConfigs(filtered);
        if (selectedConfigId === id) setSelectedConfigId(filtered[0]?.id || null);
        saveStateToNative(filtered, scriptsRef.current);
      },
    });
  };

  const updateConfigField = (field: keyof PackageConfig, value: any) => {
    if (!selectedConfigId) return;
    const updated = configs.map(c => {
      if (c.id === selectedConfigId) {
        if (field === 'injectWebView' && value === true)
          return { ...c, injectWebView: true, preScriptEnabled: false, postScriptEnabled: false };
        if (field === 'blockOriginalBundle' && value === false)
          return { ...c, blockOriginalBundle: false, injectWebView: false, enableWebViewDebugging: false };
        return { ...c, [field]: value };
      }
      return c;
    });
    setConfigs(updated);
    saveStateToNative(updated, scripts);
  };

  // ── Script Management ──────────────────────────────────────────────────────
  const handleAddNewScript = () => {
    const name = newScriptName.trim();
    if (!name) { showNotice('Hata', 'Script adı boş olamaz.', 'warning'); return; }
    const newId = `script-custom-${Math.random().toString(36).substring(2, 9)}`;
    const newScript: SavedScript = { id: newId, name, code: newScriptCode.trim() || '// Yeni kod buraya\n', type: newScriptType };
    const updatedScripts = [...scripts, newScript];
    setScripts(updatedScripts);
    setSelectedScriptId(newId);
    setNewScriptName('');
    setNewScriptCode('');
    saveStateToNative(configs, updatedScripts);
  };

  const handleUpdateScript = (id: string, updatedCode: string, updatedName?: string) => {
    const updated = scripts.map(sc => {
      if (sc.id === id) return { ...sc, code: updatedCode, name: updatedName?.trim() || sc.name };
      return sc;
    });
    setScripts(updated);
    if (scriptSaveTimerRef.current) clearTimeout(scriptSaveTimerRef.current);
    scriptSaveTimerRef.current = setTimeout(() => {
      saveStateToNative(configsRef.current, updated);
    }, 600);
  };

  const handleDeleteScript = (id: string) => {
    if (id.startsWith('default-')) { showNotice('Hata', 'Varsayılan şablonlar silinemez.', 'warning'); return; }
    const target = scripts.find(sc => sc.id === id);
    setConfirmDialog({
      visible: true,
      title: 'Scripti Sil',
      subtitle: target ? `${target.type.toUpperCase()} script` : undefined,
      highlightTag: target?.name,
      message: 'Bu script kalıcı olarak silinecek ve bağlı olduğu uygulamalardan kaldırılacak. Devam etmek istiyor musunuz?',
      confirmLabel: 'Sil',
      cancelLabel: 'Vazgeç',
      tone: 'danger',
      onConfirm: () => {
        const filteredScripts = scriptsRef.current.filter(sc => sc.id !== id);
        const updatedConfigs = configsRef.current.map(c => ({
          ...c,
          preScriptId: c.preScriptId === id ? null : c.preScriptId,
          postScriptId: c.postScriptId === id ? null : c.postScriptId,
        }));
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
      title: 'Fabrika Sıfırlama',
      subtitle: 'Geri alınamaz işlem',
      message: 'Tüm kayıtlı uygulamalar ve özel scriptler kalıcı olarak silinecek. Devam etmek istiyor musunuz?',
      confirmLabel: 'Tümünü Sıfırla',
      cancelLabel: 'Vazgeç',
      tone: 'danger',
      onConfirm: async () => {
        setConfigs([]);
        setScripts(DEFAULT_SCRIPTS);
        setSelectedConfigId(null);
        setSelectedScriptId(null);
        if (XHermesModule) await XHermesModule.saveConfigs('[]');
        showToast('Tüm veriler sıfırlandı');
      },
    });
  };

  // ── Computed ────────────────────────────────────────────────────────────────
  const selectedConfig = configs.find(c => c.id === selectedConfigId);
  const selectedScript = scripts.find(sc => sc.id === selectedScriptId);
  const activeHookCount = configs.filter(c => c.enabled).length;
  const activeBundleCount = bundles.filter(b => b.enabled).length;
  const topBarTitle =
    currentTab === 'home'
      ? 'XHermes'
      : currentTab === 'apps'
        ? 'Uygulamalar'
        : currentTab === 'modules'
          ? 'Modüller'
          : currentTab === 'scripts'
            ? 'Scriptler'
            : currentTab === 'logs'
              ? 'Canlı Loglar'
              : 'Ayarlar';

  // ── Render ──────────────────────────────────────────────────────────────────
  if (loading && configs.length === 0) {
    return (
      <View style={s.loadingWrap}>
        <StatusBar barStyle={themeMode === 'light' ? 'dark-content' : 'light-content'} backgroundColor={C.bg} />
        <ActivityIndicator size="large" color={C.primary} />
        <Text style={s.loadingText}>Yükleniyor…</Text>
      </View>
    );
  }

  const navTabs: { key: NavTabKey; label: string; shortLabel: string }[] = [
    { key: 'home', label: 'Ana Sayfa', shortLabel: 'Ana' },
    { key: 'apps', label: 'Uygulamalar', shortLabel: 'Uyg.' },
    { key: 'modules', label: 'Modüller', shortLabel: 'Modül' },
    { key: 'scripts', label: 'Scriptler', shortLabel: 'Kod' },
    { key: 'logs', label: 'Loglar', shortLabel: 'Log' },
    { key: 'settings', label: 'Ayarlar', shortLabel: 'Ayar' },
  ];

  return (
    <ThemeCtx.Provider value={{ C, s }}>
    <SafeAreaView style={s.root}>
      <StatusBar barStyle={themeMode === 'light' ? 'dark-content' : 'light-content'} backgroundColor={C.bg} />

      {/* ── Toast ──────────────────────────────────────────────────────── */}
      <Animated.View style={[s.toast, { opacity: toastOpacity }]} pointerEvents="none">
        <Text style={s.toastText}>{toastMessage}</Text>
      </Animated.View>

      <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : 'height'} style={{ flex: 1 }}>
        <View style={{ flex: 1, flexDirection: navLayout === 'sidebar' ? 'row' : 'column' }}>

        {/* ── Sidebar Navigation Rail (when navLayout === 'sidebar') ─── */}
        {navLayout === 'sidebar' && (
          <View style={[s.sidebarRail, { paddingTop: Math.max(14, (Platform.OS === 'android' ? (StatusBar.currentHeight || 0) : 8) + 8 + uiOffset) }]}>
            {navTabs.map(tab => {
              const active = currentTab === tab.key;
              return (
                <TouchableOpacity
                  key={tab.key}
                  style={s.sidebarItem}
                  onPress={() => {
                    setCurrentTab(tab.key);
                    if (tab.key === 'logs') hydrateRecentLogs();
                  }}
                  activeOpacity={0.75}
                >
                  <View style={[s.sidebarIndicator, active && s.navIndicatorActive]}>
                    <NavIcon
                      name={tab.key}
                      active={active}
                      color={active ? C.onPrimaryContainer : C.onSurfaceVar}
                      bgColor={C.surfaceContainer}
                    />
                  </View>
                  <Text
                    style={[s.navLabel, { fontSize: 10 }, active && s.navLabelActive]}
                    numberOfLines={1}
                    allowFontScaling={false}
                  >
                    {tab.shortLabel}
                  </Text>
                </TouchableOpacity>
              );
            })}
          </View>
        )}

        {/* ── Content ────────────────────────────────────────────────── */}
        <View style={{ flex: 1 }}>
          {/* ── MD3 Top App Bar ──────────────────────────────────────── */}
          <View style={[s.topBar, { paddingTop: Math.max(12, (Platform.OS === 'android' ? (StatusBar.currentHeight || 0) : 8) + 8 + uiOffset) }]}>
            <View style={s.topBarLeft}>
              <Text style={s.topBarTitle} numberOfLines={1}>{topBarTitle}</Text>
              {currentTab === 'home' && (
                <View style={s.versionChip}>
                  <Text style={s.versionChipText}>v{appVersion.versionName}</Text>
                </View>
              )}
            </View>
            <View style={s.topBarRight}>
              {daemonRunning && (
                <TouchableOpacity
                  style={[s.topRemotePill, { backgroundColor: C.tertiaryContainer }]}
                  onPress={() => setCurrentTab('settings')}
                  activeOpacity={0.7}>
                  <View style={[s.topDot, { backgroundColor: C.tertiary }]} />
                  <Text style={[s.topRemoteText, { color: C.tertiary }]}>BG</Text>
                </TouchableOpacity>
              )}
              {remoteState === 'connected' && (
                <TouchableOpacity
                  style={s.topRemotePill}
                  onPress={() => setCurrentTab('settings')}
                  activeOpacity={0.7}>
                  <View style={[s.topDot, { backgroundColor: C.primary }]} />
                  <Text style={s.topRemoteText}>WS</Text>
                </TouchableOpacity>
              )}
              <View style={[s.topStatusPill, { backgroundColor: isActive ? C.successContainer : C.errorContainer }]}>
                <View style={[s.topDot, { backgroundColor: isActive ? C.success : C.error }]} />
                <Text style={[s.topStatusText, { color: isActive ? C.success : C.error }]}>
                  {isActive ? 'Aktif' : 'Pasif'}
                </Text>
              </View>
            </View>
          </View>


          {/* ── Subtle Auto-Update Notification Banner ───────────────── */}
          {updateCheck.hasUpdate && updateCheck.latestVersion && !updateBannerDismissed && (
            <View
              style={{
                marginHorizontal: 14,
                marginTop: 8,
                marginBottom: 2,
                paddingHorizontal: 12,
                paddingVertical: 9,
                borderRadius: 14,
                backgroundColor: C.primaryContainer,
                borderWidth: 1,
                borderColor: C.primary,
                flexDirection: 'row',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 8,
              }}
            >
              <View style={{ flex: 1 }}>
                <Text style={{ fontSize: 12.5, fontWeight: '800', color: C.onPrimaryContainer }}>
                  Yeni XHermes sürümü hazır: v{updateCheck.latestVersion}
                </Text>
                <Text style={{ fontSize: 11, color: C.onSurfaceVar, marginTop: 1 }}>
                  Mevcut: v{appVersion.versionName}
                </Text>
              </View>
              {updateCheck.releaseUrl && (
                <TouchableOpacity
                  onPress={() => Linking.openURL(updateCheck.releaseUrl!)}
                  activeOpacity={0.8}
                  style={{
                    paddingHorizontal: 11,
                    paddingVertical: 6,
                    borderRadius: 10,
                    backgroundColor: C.primary,
                  }}
                >
                  <Text style={{ fontSize: 11.5, fontWeight: '800', color: C.onPrimary }}>İndir ↗</Text>
                </TouchableOpacity>
              )}
              <TouchableOpacity
                onPress={() => setUpdateBannerDismissed(true)}
                hitSlop={{ top: 8, bottom: 8, left: 8, right: 8 }}
                style={{ paddingHorizontal: 4 }}
              >
                <Text style={{ fontSize: 14, fontWeight: '700', color: C.onPrimaryContainer }}>✕</Text>
              </TouchableOpacity>
            </View>
          )}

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
              onOpenBundleDetail={setSelectedBundleDetail}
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
                setNewScriptCode(sc.code);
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
                const next = { ...remoteSettingsRef.current, enabled: true };
                setRemoteSettings(next);
                saveStateToNative(configsRef.current, scriptsRef.current, next, true);
                xhmpClientRef.current?.connect(next);
              }}
              onScanQrPair={handleScanQrPair}
              themeMode={themeMode}
              onChangeThemeMode={updateThemeMode}
              navLayout={navLayout}
              onChangeNavLayout={updateNavLayout}
              daemonRunning={daemonRunning}
              onToggleDaemon={handleToggleDaemon}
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
        </View>

        {/* ── Floating Rounded Navigation Bar (when navLayout === 'floating') ── */}
        {navLayout === 'floating' && (
          <View style={s.floatingNavWrap}>
            <View style={s.floatingNav}>
              {navTabs.map(tab => {
                const active = currentTab === tab.key;
                return (
                  <TouchableOpacity
                    key={tab.key}
                    style={s.navItem}
                    onPress={() => {
                      setCurrentTab(tab.key);
                      if (tab.key === 'logs') hydrateRecentLogs();
                    }}
                    activeOpacity={0.75}
                  >
                    <View style={[s.navIndicator, active && s.navIndicatorActive]}>
                      <NavIcon
                        name={tab.key}
                        active={active}
                        color={active ? C.onPrimaryContainer : C.onSurfaceVar}
                        bgColor={C.surfaceContainer}
                      />
                    </View>
                    <Text
                      style={[s.navLabel, active && s.navLabelActive]}
                      numberOfLines={1}
                      adjustsFontSizeToFit
                      minimumFontScale={0.78}
                      allowFontScaling={false}
                    >
                      {tab.shortLabel}
                    </Text>
                  </TouchableOpacity>
                );
              })}
            </View>
          </View>
        )}

        </View>
      </KeyboardAvoidingView>

      <BundleDetailModal
        bundle={selectedBundleDetail}
        shizukuReady={shizukuReady}
        onClose={() => setSelectedBundleDetail(null)}
        onToggleEnabled={(bundle, enabled) => {
          handleToggleBundle(bundle.id, enabled);
          setSelectedBundleDetail({ ...bundle, enabled });
        }}
        onUpdateOptions={(bundle, nextValues) => {
          handleUpdateBundleOptions(bundle.id, nextValues);
          setSelectedBundleDetail({ ...bundle, optionValues: nextValues });
        }}
        onRestartPackage={handleRestartPackage}
        onDeleteBundle={handleDeleteBundle}
        onInspectLibrarySymbols={lib => {
          returnBundleDetailRef.current = selectedBundleDetail;
          setSelectedBundleDetail(null);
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
          setSymbolsModalLib(null);
          if (returnBundleDetailRef.current) {
            setSelectedBundleDetail(returnBundleDetailRef.current);
            returnBundleDetailRef.current = null;
          }
        }}
      />

      <ConfirmDialog
        dialog={confirmDialog}
        onClose={() => setConfirmDialog(null)}
      />
    </SafeAreaView>
    </ThemeCtx.Provider>
  );
}
