import React, { useEffect, useState, useRef, useCallback, useContext, useMemo } from 'react';
import {
  ActivityIndicator,
  Alert,
  Animated,
  AppState,
  KeyboardAvoidingView,
  Linking,
  Modal,
  NativeEventEmitter,
  NativeModules,
  PermissionsAndroid,
  Platform,
  SafeAreaView,
  ScrollView,
  Share,
  StatusBar,
  StyleSheet,
  Switch,
  Text,
  TextInput,
  TouchableOpacity,
  View,
  Dimensions,
} from 'react-native';
import { CodeEditor } from './src/components/CodeEditor';
import { NavIcon, NavTabKey } from './src/components/NavIcons';
import { XhmpDeviceClient } from './src/remote/xhmpClient';
import {
  AppVersionInfo,
  DynamicLibrary,
  InstalledApp,
  InstalledBundle,
  LibraryAbi,
  LibraryLoadStage,
  ModuleStatusDetail,
  PackageConfig,
  RemoteConnectionState,
  RemoteSettings,
  SavedScript,
} from './src/types/xhermes';
import pkgJson from './package.json';

const { XHermesModule } = NativeModules;
const { width: SCREEN_WIDTH } = Dimensions.get('window');

// ── MD3 Material You Palettes (Dark & Light) ─────────────────────────────────
const DARK_PALETTE = {
  bg:               '#110F15',
  surfaceLowest:    '#15131A',
  surface:          '#1B1921',
  surfaceContainer: '#1D1A24',
  surfaceHigh:      '#26232F',
  surfaceBright:    '#332F3D',
  primary:          '#D0BCFF',
  primaryDim:       '#B69DF8',
  onPrimary:        '#381E72',
  primaryContainer: '#4F378B',
  onPrimaryContainer:'#EADDFF',
  secondary:        '#CCC2DC',
  secondaryContainer:'#4A4458',
  onSecondaryContainer:'#E8DEF8',
  tertiary:         '#EFB8C8',
  tertiaryContainer:'#633B48',
  onBg:             '#E6E0E9',
  onSurface:        '#ECE6F0',
  onSurfaceVar:     '#B8B2C2',
  outline:          '#8E8899',
  outlineVar:       '#363240',
  success:          '#A8DAB5',
  successContainer: '#174A24',
  error:            '#F2B8B5',
  errorContainer:   '#6E1915',
  onError:          '#601410',
  warning:          '#FFD599',
  warningContainer: '#4A3615',
  scrim:            '#000000',
};

const LIGHT_PALETTE: typeof DARK_PALETTE = {
  bg:               '#F6F4FA',
  surfaceLowest:    '#FFFFFF',
  surface:          '#FFFFFF',
  surfaceContainer: '#EFEBF7',
  surfaceHigh:      '#E7E1F2',
  surfaceBright:    '#DDD5EC',
  primary:          '#6750A4',
  primaryDim:       '#7E67BE',
  onPrimary:        '#FFFFFF',
  primaryContainer: '#EADDFF',
  onPrimaryContainer:'#21005D',
  secondary:        '#625B71',
  secondaryContainer:'#E8DEF8',
  onSecondaryContainer:'#1D192B',
  tertiary:         '#7D5260',
  tertiaryContainer:'#FFD8E4',
  onBg:             '#1C1B1F',
  onSurface:        '#1D1B20',
  onSurfaceVar:     '#49454F',
  outline:          '#79747E',
  outlineVar:       '#D6CFE3',
  success:          '#1B6E33',
  successContainer: '#D7F3DF',
  error:            '#B3261E',
  errorContainer:   '#F9DEDC',
  onError:          '#FFFFFF',
  warning:          '#8A5200',
  warningContainer: '#FFE8C2',
  scrim:            '#000000',
};

type ThemePalette = typeof DARK_PALETTE;
type ThemeMode = 'dark' | 'light';
type NavLayoutMode = 'floating' | 'sidebar';

const ThemeCtx = React.createContext<{ C: ThemePalette; s: ReturnType<typeof createStyles> }>({
  C: DARK_PALETTE,
  s: null as any,
});

// ── Default Remote Settings ──────────────────────────────────────────────────
const createDefaultRemoteSettings = (): RemoteSettings => ({
  enabled: false,
  serverUrl: 'ws://192.168.1.100:8787',
  token: '',
  deviceId: `android-${Math.random().toString(36).substring(2, 10)}`,
  deviceName: 'Android Device',
});

// ── Default Scripts ──────────────────────────────────────────────────────────
const DEFAULT_SCRIPTS: SavedScript[] = [
  {
    id: 'default-pre-empty',
    name: 'Boş Öncül Şablon',
    code: '// Buraya orijinal bundle yüklenmeden önce çalışacak kodları yazın\n',
    type: 'pre',
  },
  {
    id: 'default-post-empty',
    name: 'Boş Ardıl Şablon',
    code: '// Buraya orijinal bundle yüklendikten sonra çalışacak kodları yazın\n',
    type: 'post',
  },
  {
    id: 'default-pre-logger',
    name: 'Konsol Log Yakala',
    code: `// console.log, info ve error çağrılarını yakalayıp özelleştirme şablonu
(function() {
  const originalLog = console.log;
  console.log = function(...args) {
    originalLog("[XHermes-Pre][Log]", ...args);
  };
  
  const originalError = console.error;
  console.error = function(...args) {
    originalError("[XHermes-Pre][Error]", ...args);
  };
  
  originalLog("[+] XHermes: Konsol logları dinleniyor.");
})();
`,
    type: 'pre',
  },
  {
    id: 'default-pre-fetch',
    name: 'Fetch Spy (API İzleyici)',
    code: `// Ağ isteklerini (fetch) konsola yazdıran şablon
(function() {
  const originalFetch = globalThis.fetch;
  if (originalFetch) {
    globalThis.fetch = function(input, init) {
      const url = typeof input === 'string' ? input : (input && input.url) ? input.url : 'Bilinmeyen URL';
      const method = (init && init.method) ? init.method : 'GET';
      console.log(\`[XHermes-Pre][Fetch] İstek: [\${method}] \${url}\`);
      
      return originalFetch.apply(this, arguments)
        .then(response => {
          console.log(\`[XHermes-Pre][Fetch] Yanıt: [\${response.status}] \${url}\`);
          return response;
        })
        .catch(err => {
          console.error(\`[XHermes-Pre][Fetch] Hata: \${url} - \${err.message}\`);
          throw err;
        });
    };
    console.log("[+] XHermes: Fetch API dinleniyor.");
  }
})();
`,
    type: 'pre',
  },
  {
    id: 'default-post-vars',
    name: 'Global Bayrak Tanımla',
    code: `// Orijinal kod çalıştıktan sonra global değişkenler atama şablonu
(function() {
  globalThis.__XHERMES_INJECTED__ = true;
  globalThis.__XHERMES_VERSION__ = "1.2.1";
  console.log("[+] XHermes: Ardıl modül yüklendi ve global değişkenler tanımlandı.");
})();
`,
    type: 'post',
  },
  {
    id: 'default-pre-dynlib',
    name: 'Dynamic Library (.so) FFI Köprüsü',
    code: `// Enjekte edilen .so kütüphanelerinden düz C fonksiyonlarını Hermes üstünden çağırma şablonu
(async function() {
  if (typeof globalThis.__XHermes === 'undefined') {
    console.log("[-] __XHermes köprüsü bulunamadı.");
    return;
  }
  console.log("[+] XHermes v" + globalThis.__XHermes.version + " | ABI: " + globalThis.__XHermes.abi + " | FFI: " + globalThis.__XHermes.ffiReady);
  console.log("[+] Enjekte edilen kütüphaneler:", JSON.stringify(globalThis.__XHermes.libs));

  // Örnek: libsum.so içindeki extern "C" int sum(int a, int b) fonksiyonunu bağla ve çağır
  // if (globalThis.__XHermes.hasLib("libsum.so")) {
  //   const sum = globalThis.__XHermes.bind("libsum.so", "sum", "i32", ["i32", "i32"]);
  //   const res = await sum(3, 5);
  //   console.log("[+] sum(3, 5) =", res);
  // }
})();
`,
    type: 'pre',
  },
];

// ── Reusable Components ──────────────────────────────────────────────────────

// Icon characters (emoji-free unicode approach)
const ICONS = {
  home: '⌂',
  apps: '◈',
  scripts: '❮❯',
  settings: '⚙',
  active: '●',
  add: '+',
  remove: '✕',
  chevron: '›',
  check: '✓',
  warning: '⚠',
  code: '</>',
  modules: '◫',
  webview: '⊞',
  shield: '◆',
};

const SectionHeader = ({ title, subtitle }: { title: string; subtitle?: string }) => {
  const { s } = useContext(ThemeCtx);
  return (
    <View style={s.sectionHeader}>
      <Text style={s.sectionTitle}>{title}</Text>
      {subtitle && <Text style={s.sectionSubtitle}>{subtitle}</Text>}
    </View>
  );
};

const SettingRow = ({
  title,
  description,
  value,
  onToggle,
  disabled = false,
}: {
  title: string;
  description?: string;
  value: boolean;
  onToggle: (val: boolean) => void;
  disabled?: boolean;
}) => {
  const { C, s } = useContext(ThemeCtx);
  return (
    <TouchableOpacity
      style={[s.settingRow, disabled && { opacity: 0.4 }]}
      activeOpacity={0.65}
      disabled={disabled}
      onPress={() => onToggle(!value)}
    >
      <View style={s.settingTextWrap}>
        <Text style={s.settingTitle}>{title}</Text>
        {description && <Text style={s.settingDesc}>{description}</Text>}
      </View>
      <Switch
        value={value}
        onValueChange={onToggle}
        disabled={disabled}
        trackColor={{ false: C.outlineVar, true: C.primaryContainer }}
        thumbColor={value && !disabled ? C.primary : C.outline}
      />
    </TouchableOpacity>
  );
};

const Pill = ({
  label,
  selected,
  onPress,
  disabled,
}: {
  label: string;
  selected: boolean;
  onPress: () => void;
  disabled?: boolean;
}) => {
  const { s } = useContext(ThemeCtx);
  return (
    <TouchableOpacity
      style={[s.pill, selected && s.pillSelected, disabled && { opacity: 0.45 }]}
      onPress={onPress}
      disabled={disabled}
      activeOpacity={0.7}
    >
      <Text style={[s.pillText, selected && s.pillTextSelected]} numberOfLines={1}>
        {selected ? `✓ ${label}` : label}
      </Text>
    </TouchableOpacity>
  );
};

const Divider = () => {
  const { s } = useContext(ThemeCtx);
  return <View style={s.divider} />;
};

// ── Main App ─────────────────────────────────────────────────────────────────
export default function App() {
  const [themeMode, setThemeMode] = useState<ThemeMode>('dark');
  const [navLayout, setNavLayout] = useState<NavLayoutMode>('floating');
  const [daemonRunning, setDaemonRunning] = useState<boolean>(false);
  const [selectedBundleDetail, setSelectedBundleDetail] = useState<InstalledBundle | null>(null);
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
  type LiveLogItem = {
    timestamp: string;
    ts: number;
    pid: number;
    level: 'debug' | 'info' | 'warn' | 'error';
    tag: string;
    category: string;
    message: string;
  };
  const [liveLogs, setLiveLogs] = useState<LiveLogItem[]>([]);
  const [logStreaming, setLogStreaming] = useState(false);
  const [logFilterCat, setLogFilterCat] = useState<'all' | 'xhermes' | 'js' | 'ffi' | 'error'>('all');

  // GitHub Release Update Checker state
  const [updateCheck, setUpdateCheck] = useState<{
    checking: boolean;
    latestVersion?: string;
    releaseUrl?: string;
    hasUpdate?: boolean;
    error?: string | null;
  }>({ checking: false });

  // Shizuku / Sui state
  type ShizukuStatus = {
    available: boolean;
    granted: boolean;
    shouldShowRationale: boolean;
    version: number;
    uid: number;
    isSui: boolean;
    serviceBound: boolean;
    mode: string;
  };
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
          const installed: InstalledBundle = JSON.parse(resJson);
          const current = bundlesRef.current;
          const exists = current.some(b => b.id === installed.id);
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
        Alert.alert('Hata', 'Shizuku desteği bu sürümde bulunamadı.');
        return;
      }
      await XHermesModule.requestShizukuPermission();
      await refreshShizukuStatus();
    } catch (e: any) {
      Alert.alert('Shizuku / Sui', e?.message || 'Shizuku izni istenemedi.');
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
      Alert.alert('Daemon Hatası', e?.message || 'Arkaplan servisi değiştirilemedi.');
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
        Alert.alert('Hata', 'Yeniden başlatma bu sürümde desteklenmiyor.');
        return;
      }
      const raw = await XHermesModule.restartPackage(pkg);
      const res = JSON.parse(raw);
      if (res.ok) {
        showToast(`${pkg} yeniden başlatıldı (${shizukuStatus.isSui ? 'Sui' : 'Shizuku'})`);
      } else {
        Alert.alert('Uyarı', `${pkg} başlatılamadı.`);
      }
    } catch (e: any) {
      Alert.alert('Yeniden Başlatma Hatası', e?.message || 'Uygulama yeniden başlatılamadı.');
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
      Alert.alert('Log Akışı Hatası', e?.message || 'Logcat başlatılamadı.');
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
        Alert.alert('Hata', 'Dosya seçici bu sürümde desteklenmiyor.');
        return;
      }
      const raw = await XHermesModule.pickBackupJson();
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object' || (!Array.isArray(parsed.configs) && !Array.isArray(parsed.scripts))) {
        Alert.alert('Geçersiz Yedek', 'Seçilen dosya geçerli bir XHermes yedek JSON dosyası değil.');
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
      Alert.alert('Geri Yükleme Hatası', e?.message || 'Yedek dosyası okunamadı.');
    }
  };

  const compareSemver = (a: string, b: string): number => {
    const pa = a.replace(/^v/i, '').split('.').map(n => parseInt(n, 10) || 0);
    const pb = b.replace(/^v/i, '').split('.').map(n => parseInt(n, 10) || 0);
    for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
      const da = pa[i] || 0;
      const db = pb[i] || 0;
      if (da !== db) return da > db ? 1 : -1;
    }
    return 0;
  };

  const handleCheckForUpdates = async () => {
    setUpdateCheck({ checking: true, error: null });
    try {
      const res = await fetch('https://api.github.com/repos/GokturkA1/XHermes/releases/latest', {
        headers: { Accept: 'application/vnd.github+json' },
      });
      if (!res.ok) throw new Error(`GitHub API HTTP ${res.status}`);
      const data = await res.json();
      const latestTag = String(data.tag_name || '').replace(/^v/i, '');
      const releaseUrl = String(data.html_url || 'https://github.com/GokturkA1/XHermes/releases');
      const hasUpdate = latestTag ? compareSemver(latestTag, appVersion.versionName) > 0 : false;
      setUpdateCheck({
        checking: false,
        latestVersion: latestTag,
        releaseUrl,
        hasUpdate,
        error: null,
      });
      showToast(hasUpdate ? `Yeni sürüm mevcut: v${latestTag}` : 'XHermes güncel');
    } catch (e: any) {
      setUpdateCheck({
        checking: false,
        error: e?.message || 'Güncelleme kontrol edilemedi',
      });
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
      Alert.alert('Hata', 'Ayarlar yüklenemedi.');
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
    try {
      if (XHermesModule?.getAppVersion) {
        const json = await XHermesModule.getAppVersion();
        const parsed: AppVersionInfo = JSON.parse(json);
        setAppVersion(parsed);
      }
    } catch {}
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
            dynamicLibrariesEnabled: combinedLibs.length > 0,
            dynamicLibraries: combinedLibs,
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
      Alert.alert('Hata', 'Değişiklikler kaydedilemedi.');
    }
  };

  const handlePickAndInstallBundle = async () => {
    try {
      if (!XHermesModule?.pickAndInstallBundle) {
        Alert.alert('Hata', 'Paket yükleyici bu sürümde desteklenmiyor.');
        return;
      }
      const resJson = await XHermesModule.pickAndInstallBundle();
      const installed: InstalledBundle = JSON.parse(resJson);
      const exists = bundles.some(b => b.id === installed.id);
      const updated = exists
        ? bundles.map(b => (b.id === installed.id ? installed : b))
        : [...bundles, installed];
      setBundles(updated);
      await saveStateToNative(configs, scripts, remoteSettings, false, dynamicLibraries, updated);
      showToast(exists ? `Modül güncellendi: ${installed.name}` : `Modül kuruldu: ${installed.name}`);
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      Alert.alert(
        e?.code === 'INVALID_BUNDLE' ? 'Geçersiz Paket / Manifest' : 'Paket Yükleme Hatası',
        e?.message || 'Paket kurulamadı.',
      );
    }
  };

  const handleToggleBundle = (id: string, enabled: boolean) => {
    const updated = bundles.map(b => (b.id === id ? { ...b, enabled } : b));
    setBundles(updated);
    saveStateToNative(configs, scripts, remoteSettings, false, dynamicLibraries, updated);
  };

  const handleDeleteBundle = (bundle: InstalledBundle) => {
    Alert.alert(
      'Modülü Kaldır',
      `'${bundle.name}' modülü ve içeriğindeki kütüphaneler kaldırılacak. Manuel ayarlarınız etkilenmez. Devam edilsin mi?`,
      [
        { text: 'İptal', style: 'cancel' },
        {
          text: 'Kaldır',
          style: 'destructive',
          onPress: async () => {
            if (XHermesModule?.deleteBundleFiles) {
              try { await XHermesModule.deleteBundleFiles(bundle.id); } catch {}
            }
            const filtered = bundles.filter(b => b.id !== bundle.id);
            setBundles(filtered);
            await saveStateToNative(configs, scripts, remoteSettings, false, dynamicLibraries, filtered);
          },
        },
      ],
    );
  };

  const handlePickLibraryFile = async () => {
    try {
      if (!XHermesModule?.pickAndImportDynamicLibrary) {
        Alert.alert('Hata', 'Native dosya seçici bu sürümde desteklenmiyor.');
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
      Alert.alert('Dosya Seçim Hatası', e?.message || 'Kütüphane eklenemedi.');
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
    Alert.alert('Kütüphaneyi Sil', 'Bu .so kütüphanesi silinecek. Devam edilsin mi?', [
      { text: 'İptal', style: 'cancel' },
      {
        text: 'Sil',
        style: 'destructive',
        onPress: async () => {
          const target = dynamicLibraries.find(l => l.id === id);
          if (target?.fileName && XHermesModule?.deleteDynamicLibraryFile) {
            try { await XHermesModule.deleteDynamicLibraryFile(target.fileName); } catch {}
          }
          const filtered = dynamicLibraries.filter(l => l.id !== id);
          const updatedConfigs = configs.map(c => ({
            ...c,
            dynamicLibraryIds: (c.dynamicLibraryIds || []).filter(lid => lid !== id),
          }));
          setDynamicLibraries(filtered);
          setConfigs(updatedConfigs);
          await saveStateToNative(updatedConfigs, scripts, remoteSettings, false, filtered);
        },
      },
    ]);
  };

  const togglePackageLibrary = (libId: string) => {
    if (!selectedConfig) return;
    const currentIds = selectedConfig.dynamicLibraryIds || [];
    const nextIds = currentIds.includes(libId)
      ? currentIds.filter(id => id !== libId)
      : [...currentIds, libId];
    updateConfigField('dynamicLibraryIds', nextIds);
  };

  const updateRemoteSetting = <K extends keyof RemoteSettings>(key: K, value: RemoteSettings[K]) => {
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
    if (!pkg) { Alert.alert('Uyarı', 'Lütfen geçerli bir paket adı girin.'); return; }
    if (configs.some(c => c.targetPackage.toLowerCase() === pkg.toLowerCase())) {
      Alert.alert('Uyarı', 'Bu paket zaten eklenmiş.'); return;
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
    Alert.alert('Uygulamayı Kaldır', 'Bu uygulamanın tüm yapılandırması silinecek. Devam edilsin mi?', [
      { text: 'İptal', style: 'cancel' },
      { text: 'Kaldır', style: 'destructive', onPress: () => {
        const filtered = configs.filter(c => c.id !== id);
        setConfigs(filtered);
        if (selectedConfigId === id) setSelectedConfigId(filtered[0]?.id || null);
        saveStateToNative(filtered, scripts);
      }},
    ]);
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
    if (!name) { Alert.alert('Hata', 'Script adı boş olamaz.'); return; }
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
    if (id.startsWith('default-')) { Alert.alert('Hata', 'Varsayılan şablonlar silinemez.'); return; }
    Alert.alert('Scripti Sil', 'Bu script kalıcı olarak silinecek. Devam edilsin mi?', [
      { text: 'İptal', style: 'cancel' },
      { text: 'Sil', style: 'destructive', onPress: () => {
        const filteredScripts = scripts.filter(sc => sc.id !== id);
        const updatedConfigs = configs.map(c => ({
          ...c,
          preScriptId: c.preScriptId === id ? null : c.preScriptId,
          postScriptId: c.postScriptId === id ? null : c.postScriptId,
        }));
        setScripts(filteredScripts);
        setConfigs(updatedConfigs);
        if (selectedScriptId === id) setSelectedScriptId(filteredScripts[0]?.id || null);
        saveStateToNative(updatedConfigs, filteredScripts);
      }},
    ]);
  };

  const resetAllData = () => {
    Alert.alert('Fabrika Sıfırlama', 'Tüm uygulamalar ve scriptler silinecek. Bu işlem geri alınamaz.', [
      { text: 'İptal', style: 'cancel' },
      { text: 'Sıfırla', style: 'destructive', onPress: async () => {
        setConfigs([]);
        setScripts(DEFAULT_SCRIPTS);
        setSelectedConfigId(null);
        setSelectedScriptId(null);
        if (XHermesModule) await XHermesModule.saveConfigs('[]');
        showToast('Tüm veriler sıfırlandı');
      }},
    ]);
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

          {/* ═══════════ HOME TAB ═══════════ */}
          {currentTab === 'home' && (
            <ScrollView contentContainerStyle={s.scroll} showsVerticalScrollIndicator={false}>
              {/* Hero status card */}
              <View style={[s.heroCard, { borderColor: isActive ? 'rgba(168,218,181,0.32)' : 'rgba(242,184,181,0.28)' }]}>
                <View style={s.heroTop}>
                  <View style={s.heroIconWrap}>
                    <Animated.View style={[
                      s.heroPulse,
                      { backgroundColor: isActive ? C.success : C.error, opacity: pulseAnim }
                    ]} />
                    <View style={[s.heroDot, { backgroundColor: isActive ? C.success : C.error }]} />
                  </View>
                  <View style={s.heroTextWrap}>
                    <Text style={s.heroTitle}>
                      {isActive ? 'Modül Çalışıyor' : 'Modül Pasif'}
                    </Text>
                    <Text style={s.heroVersion} numberOfLines={1}>
                      {moduleStatus.frameworkInfo || 'libxposed API 101'} · {deviceAbi}
                    </Text>
                  </View>
                </View>
                <View style={s.heroActionsRow}>
                  <View style={[s.statusBadge, { backgroundColor: isActive ? C.successContainer : C.errorContainer }]}>
                    <Text style={[s.statusBadgeText, { color: isActive ? C.success : C.error }]}>
                      {isActive
                        ? moduleStatus.method === 'self-scope'
                          ? 'Self-Scope Doğrulandı'
                          : 'Fallback Aktif'
                        : 'Framework Pasif'}
                    </Text>
                  </View>
                  <TouchableOpacity style={s.refreshBtn} onPress={() => handleResetHookStatus(false)} activeOpacity={0.7}>
                    <Text style={s.refreshBtnText}>↻ Kancaları Temizle</Text>
                  </TouchableOpacity>
                  <TouchableOpacity
                    style={[
                      s.refreshBtn,
                      logStreaming && { backgroundColor: C.primaryContainer, borderColor: C.primary },
                    ]}
                    onPress={() => {
                      setCurrentTab('logs');
                      hydrateRecentLogs();
                    }}
                    activeOpacity={0.7}>
                    <Text style={[s.refreshBtnText, logStreaming && { color: C.onPrimaryContainer }]}>
                      {logStreaming ? '● Canlı Loglar' : 'Canlı Loglar ›'}
                    </Text>
                  </TouchableOpacity>
                </View>
                {!isActive && (
                  <Text style={s.heroHint}>
                    Modülün çalışması için Vector / LSPosed / LSPatch yöneticisinde XHermes etkinleştirilmelidir.
                  </Text>
                )}
              </View>

              {/* Shizuku / Sui Indicator Card */}
              <View style={[s.card, { borderColor: shizukuReady ? C.successContainer : shizukuStatus.available ? C.warningContainer : C.outlineVar }]}>
                <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
                  <View style={{ flexDirection: 'row', alignItems: 'center', gap: 10, flex: 1 }}>
                    <View
                      style={[
                        s.heroDot,
                        {
                          width: 10,
                          height: 10,
                          borderRadius: 5,
                          backgroundColor: shizukuReady
                            ? C.success
                            : shizukuStatus.available
                              ? C.warning
                              : C.outline,
                        },
                      ]}
                    />
                    <View style={{ flex: 1 }}>
                      <Text style={{ fontSize: 14, fontWeight: '700', color: C.onSurface }}>
                        {shizukuReady
                          ? shizukuStatus.isSui
                            ? 'Sui Aktif'
                            : 'Shizuku Aktif'
                          : shizukuStatus.available
                            ? 'Shizuku / Sui İzni Gerekli'
                            : 'Shizuku / Sui Bağlı Değil'}
                      </Text>
                      <Text style={{ fontSize: 11.5, color: C.onSurfaceVar, marginTop: 2 }} numberOfLines={2}>
                        {shizukuReady
                          ? `${shizukuStatus.uid === 0 ? 'Root (UID 0)' : `Shell (UID ${shizukuStatus.uid})`} · API v${shizukuStatus.version} · Yeniden başlatma & canlı log hazır`
                          : shizukuStatus.available
                            ? 'Uygulama yeniden başlatma ve canlı log akışı için izin verin.'
                            : 'İzin gerektiren özellikler (yeniden başlatma, canlı logcat) pasiftir.'}
                      </Text>
                    </View>
                  </View>
                  {shizukuReady ? (
                    <View style={[s.statusBadge, { backgroundColor: C.successContainer }]}>
                      <Text style={[s.statusBadgeText, { color: C.success }]}>
                        {shizukuStatus.isSui ? 'Sui ✓' : 'Shizuku ✓'}
                      </Text>
                    </View>
                  ) : shizukuStatus.available ? (
                    <TouchableOpacity
                      style={[s.btnPrimary, { paddingVertical: 7, paddingHorizontal: 12 }]}
                      onPress={handleRequestShizukuPermission}
                      activeOpacity={0.75}>
                      <Text style={[s.btnPrimaryText, { fontSize: 12 }]}>İzin İste</Text>
                    </TouchableOpacity>
                  ) : (
                    <TouchableOpacity
                      style={s.refreshBtn}
                      onPress={refreshShizukuStatus}
                      activeOpacity={0.75}>
                      <Text style={s.refreshBtnText}>↻ Kontrol Et</Text>
                    </TouchableOpacity>
                  )}
                </View>
              </View>

              {/* Stats row (4 compact MD3 tonal tiles) */}
              <View style={s.statsRow}>
                <TouchableOpacity style={s.statCard} onPress={() => setCurrentTab('apps')} activeOpacity={0.75}>
                  <Text style={s.statValue}>{configs.length}</Text>
                  <Text style={s.statLabel} numberOfLines={1}>Uygulama</Text>
                </TouchableOpacity>
                <TouchableOpacity style={s.statCard} onPress={() => setCurrentTab('apps')} activeOpacity={0.75}>
                  <Text style={[s.statValue, { color: C.success }]}>{activeHookCount}</Text>
                  <Text style={s.statLabel} numberOfLines={1}>Aktif</Text>
                </TouchableOpacity>
                <TouchableOpacity style={s.statCard} onPress={() => setCurrentTab('modules')} activeOpacity={0.75}>
                  <Text style={[s.statValue, { color: C.tertiary }]}>{bundles.length}</Text>
                  <Text style={s.statLabel} numberOfLines={1}>Modül</Text>
                </TouchableOpacity>
                <TouchableOpacity style={s.statCard} onPress={() => setCurrentTab('scripts')} activeOpacity={0.75}>
                  <Text style={s.statValue}>{scripts.length}</Text>
                  <Text style={s.statLabel} numberOfLines={1}>Script</Text>
                </TouchableOpacity>
              </View>

              {/* Quick guide */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Başlarken</Text>
                <View style={s.guideStep}>
                  <View style={s.guideNum}><Text style={s.guideNumText}>1</Text></View>
                  <Text style={s.guideText}>
                    <Text style={s.bold}>Uygulamalar</Text> sekmesinden hedef uygulamayı seçin veya <Text style={s.bold}>Modüller</Text> sekmesinden hazır <Text style={s.bold}>.xhermes</Text> paketi kurun.
                  </Text>
                </View>
                <View style={s.guideStep}>
                  <View style={s.guideNum}><Text style={s.guideNumText}>2</Text></View>
                  <Text style={s.guideText}>
                    <Text style={s.bold}>Scriptler</Text> sekmesinde JS betiklerini ve <Text style={s.bold}>.so</Text> kütüphanelerini yönetin.
                  </Text>
                </View>
                <View style={[s.guideStep, { marginBottom: 0 }]}>
                  <View style={s.guideNum}><Text style={s.guideNumText}>3</Text></View>
                  <Text style={s.guideText}>
                    Vector / LSPosed yöneticisinde hedef uygulamayı XHermes kapsamına ekleyip yeniden başlatın.
                  </Text>
                </View>
              </View>

              {/* Active hooks & modules list */}
              {(activeHookCount > 0 || activeBundleCount > 0) && (
                <View style={s.card}>
                  <Text style={s.cardTitle}>Aktif Hedefler & Modüller</Text>
                  {configs.filter(c => c.enabled).map((c, idx, arr) => (
                    <View
                      key={c.id}
                      style={[
                        s.hookItem,
                        idx === arr.length - 1 && activeBundleCount === 0 && { borderBottomWidth: 0, paddingBottom: 2 },
                      ]}>
                      <View style={s.hookDot} />
                      <Text style={s.hookText} numberOfLines={1} ellipsizeMode="middle">{c.targetPackage}</Text>
                      {c.injectWebView && (
                        <View style={s.hookBadge}><Text style={s.hookBadgeText}>WebView</Text></View>
                      )}
                    </View>
                  ))}
                  {bundles.filter(b => b.enabled).map((b, idx, arr) => (
                    <View
                      key={b.id}
                      style={[
                        s.hookItem,
                        idx === arr.length - 1 && { borderBottomWidth: 0, paddingBottom: 2 },
                      ]}>
                      <View style={[s.hookDot, { backgroundColor: C.tertiary }]} />
                      <Text style={s.hookText} numberOfLines={1} ellipsizeMode="middle">{b.name} ({b.targetPackage})</Text>
                      <View style={[s.hookBadge, { backgroundColor: C.primaryContainer }]}>
                        <Text style={[s.hookBadgeText, { color: C.onPrimaryContainer }]}>Modül</Text>
                      </View>
                    </View>
                  ))}
                </View>
              )}
            </ScrollView>
          )}

          {/* ═══════════ APPS TAB ═══════════ */}
          {currentTab === 'apps' && (
            <ScrollView contentContainerStyle={s.scroll} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false}>
              {/* Search & Add */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Uygulama Ekle</Text>
                <View style={s.searchBarWrap}>
                  <TextInput
                    style={s.searchBarInput}
                    placeholder="Uygulama veya paket adı ara…"
                    placeholderTextColor={C.outline}
                    value={searchQuery}
                    onChangeText={setSearchQuery}
                    autoCapitalize="none"
                    autoCorrect={false}
                  />
                  {searchQuery.length > 0 && (
                    <TouchableOpacity onPress={() => setSearchQuery('')} style={s.searchClearBtn}>
                      <Text style={s.searchClearText}>✕</Text>
                    </TouchableOpacity>
                  )}
                </View>

                <TouchableOpacity style={s.filterRow} onPress={() => setFilterRNOnly(!filterRNOnly)} activeOpacity={0.7}>
                  <Text style={s.filterText}>Sadece React Native uygulamalar</Text>
                  <Switch
                    value={filterRNOnly}
                    onValueChange={setFilterRNOnly}
                    trackColor={{ false: C.outlineVar, true: C.primaryContainer }}
                    thumbColor={filterRNOnly ? C.primary : C.outline}
                  />
                </TouchableOpacity>

                <View style={s.appListContainer}>
                  <ScrollView style={s.appListScroll} nestedScrollEnabled keyboardShouldPersistTaps="handled">
                    {installedApps
                      .filter(app => {
                        const q = searchQuery.toLowerCase();
                        const match = app.label.toLowerCase().includes(q) || app.packageName.toLowerCase().includes(q);
                        return filterRNOnly ? (match && app.isReactNative) : match;
                      })
                      .map(app => (
                        <TouchableOpacity key={app.packageName} style={s.appItem} onPress={() => handleAddNewPackage(app.packageName)} activeOpacity={0.6}>
                          <View style={{ flex: 1, marginRight: 8 }}>
                            <Text style={s.appLabel} numberOfLines={1}>{app.label}</Text>
                            <Text style={s.appPkg} numberOfLines={1}>{app.packageName}</Text>
                          </View>
                          {app.isReactNative && <View style={s.rnBadge}><Text style={s.rnBadgeText}>RN</Text></View>}
                        </TouchableOpacity>
                      ))}
                  </ScrollView>
                </View>

                <Divider />
                <Text style={s.miniLabel}>Manuel Paket Ekle</Text>
                <View style={s.addRow}>
                  <TextInput
                    style={[s.input, { flex: 1, marginRight: 10, marginBottom: 0 }]}
                    placeholder="com.target.app"
                    placeholderTextColor={C.outline}
                    value={newPackageInput}
                    onChangeText={setNewPackageInput}
                    autoCapitalize="none"
                    autoCorrect={false}
                  />
                  <TouchableOpacity style={s.btnPrimary} onPress={() => handleAddNewPackage(newPackageInput)}>
                    <Text style={s.btnPrimaryText}>Ekle</Text>
                  </TouchableOpacity>
                </View>
              </View>

              {/* Registered packages */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Kayıtlı Uygulamalar ({configs.length})</Text>
                {configs.length === 0 ? (
                  <Text style={s.emptyText}>Henüz uygulama eklenmedi.</Text>
                ) : (
                  configs.map(config => {
                    const isHooked = hookedPackages.includes(config.targetPackage);
                    return (
                    <View key={config.id} style={[s.pkgItem, selectedConfigId === config.id && s.pkgItemActive]}>
                      <TouchableOpacity style={s.pkgTouch} onPress={() => setSelectedConfigId(config.id)}>
                        <View style={[s.pkgDot, { backgroundColor: config.enabled ? C.success : C.outlineVar }]} />
                        <View style={{ flex: 1, marginRight: 8 }}>
                          <Text style={[s.pkgName, selectedConfigId === config.id && { color: C.primary }]} numberOfLines={1} ellipsizeMode="middle">
                            {config.targetPackage}
                          </Text>
                          <View style={{ flexDirection: 'row', marginTop: 4 }}>
                            {isHooked ? (
                              <View style={s.hookedBadge}><Text style={s.hookedBadgeText}>LSP ✓</Text></View>
                            ) : (
                              <View style={s.notHookedBadge}><Text style={s.notHookedBadgeText}>Kapsam Dışı</Text></View>
                            )}
                          </View>
                        </View>
                      </TouchableOpacity>
                      <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6, paddingRight: 10 }}>
                        <TouchableOpacity
                          style={[s.pkgIconBtn, { backgroundColor: C.surfaceHigh }, !shizukuReady && { opacity: 0.35 }]}
                          disabled={!shizukuReady}
                          onPress={() => handleRestartPackage(config.targetPackage)}>
                          <Text style={[s.pkgDelText, { color: C.primary, fontSize: 15 }]}>↻</Text>
                        </TouchableOpacity>
                        <TouchableOpacity
                          style={[s.pkgIconBtn, { backgroundColor: C.errorContainer }]}
                          onPress={() => handleDeletePackage(config.id)}>
                          <Text style={[s.pkgDelText, { fontSize: 13 }]}>{ICONS.remove}</Text>
                        </TouchableOpacity>
                      </View>
                    </View>
                  )})
                )}
              </View>

              {/* Selected config detail */}
              {selectedConfig && (
                <View style={s.card}>
                  <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, marginBottom: 4 }}>
                    <Text style={[s.cardTitle, { flex: 1, marginBottom: 0 }]} numberOfLines={1} ellipsizeMode="middle">
                      {selectedConfig.targetPackage}
                    </Text>
                    <TouchableOpacity
                      style={[s.refreshBtn, { paddingVertical: 6, paddingHorizontal: 10 }, !shizukuReady && { opacity: 0.4 }]}
                      disabled={!shizukuReady}
                      onPress={() => handleRestartPackage(selectedConfig.targetPackage)}
                      activeOpacity={0.7}>
                      <Text style={s.refreshBtnText}>↻ Yeniden Başlat</Text>
                    </TouchableOpacity>
                  </View>

                  <SettingRow
                    title="Enjeksiyonu Etkinleştir"
                    description="Bu uygulama için tüm kancalamaları etkinleştirir."
                    value={selectedConfig.enabled}
                    onToggle={(val) => updateConfigField('enabled', val)}
                  />
                  <Divider />
                  <SettingRow
                    title="Orijinal Bundle'ı Engelle"
                    description="Uygulamanın kendi JS kodunun yüklenmesini engeller."
                    value={selectedConfig.blockOriginalBundle}
                    onToggle={(val) => updateConfigField('blockOriginalBundle', val)}
                  />
                  <Divider />
                  <SettingRow
                    title="WebView Enjekte Et"
                    description="React Native yerine tam ekran WebView yükler."
                    value={selectedConfig.injectWebView && selectedConfig.blockOriginalBundle}
                    onToggle={(val) => updateConfigField('injectWebView', val)}
                    disabled={!selectedConfig.blockOriginalBundle}
                  />
                  <Divider />
                  <SettingRow
                    title="Hollow Process (Agresif İçi Boş Süreç)"
                    description="Uygulamanın TTI/Analitik sınıflarını ve ContentProvider'larını en ilk kapıda durdurarak tamamen içi boş bir kabuk yaratır."
                    value={selectedConfig.hollowProcess || false}
                    onToggle={(val) => updateConfigField('hollowProcess', val)}
                  />

                  {selectedConfig.injectWebView && selectedConfig.blockOriginalBundle && (
                    <>
                      <View style={{ paddingHorizontal: 4, marginTop: 12 }}>
                        <Text style={s.miniLabel}>WebView URL</Text>
                        <TextInput
                          style={[s.input, { marginBottom: 0 }]}
                          placeholder="https://example.com"
                          placeholderTextColor={C.outline}
                          value={selectedConfig.webViewUrl}
                          onChangeText={(val) => updateConfigField('webViewUrl', val)}
                          autoCapitalize="none"
                          autoCorrect={false}
                          keyboardType="url"
                        />
                      </View>
                      <Divider />
                      <SettingRow
                        title="WebView Debugging"
                        description="Chrome DevTools ile uzaktan hata ayıklamayı açar."
                        value={selectedConfig.enableWebViewDebugging && selectedConfig.injectWebView}
                        onToggle={(val) => updateConfigField('enableWebViewDebugging', val)}
                        disabled={!selectedConfig.injectWebView}
                      />
                    </>
                  )}

                  <Divider />

                  {/* Pre Script assignment */}
                  <View style={[selectedConfig.injectWebView && { opacity: 0.4 }]}>
                    <SettingRow
                      title="Öncül Script (Pre)"
                      value={selectedConfig.preScriptEnabled && !selectedConfig.injectWebView}
                      onToggle={(val) => updateConfigField('preScriptEnabled', val)}
                      disabled={selectedConfig.injectWebView}
                    />
                    <Text style={s.miniLabel}>Bağlı script seçin:</Text>
                    <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
                      {scripts.filter(sc => sc.type === 'pre').map(sc => (
                        <Pill
                          key={sc.id}
                          label={sc.name}
                          selected={selectedConfig.preScriptId === sc.id}
                          onPress={() => updateConfigField('preScriptId', sc.id)}
                          disabled={selectedConfig.injectWebView}
                        />
                      ))}
                    </ScrollView>
                  </View>

                  <Divider />

                  {/* Post Script assignment */}
                  <View style={[selectedConfig.injectWebView && { opacity: 0.4 }]}>
                    <SettingRow
                      title="Ardıl Script (Post)"
                      value={selectedConfig.postScriptEnabled && !selectedConfig.injectWebView}
                      onToggle={(val) => updateConfigField('postScriptEnabled', val)}
                      disabled={selectedConfig.injectWebView}
                    />
                    <Text style={s.miniLabel}>Bağlı script seçin:</Text>
                    <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
                      {scripts.filter(sc => sc.type === 'post').map(sc => (
                        <Pill
                          key={sc.id}
                          label={sc.name}
                          selected={selectedConfig.postScriptId === sc.id}
                          onPress={() => updateConfigField('postScriptId', sc.id)}
                          disabled={selectedConfig.injectWebView}
                        />
                      ))}
                    </ScrollView>
                  </View>

                  <Divider />

                  {/* Dynamic Library Injection (.so) assignment */}
                  <View>
                    <SettingRow
                      title="Dynamic Library Injection (.so)"
                      description="Seçili native .so kütüphanelerini hedef sürece yükler ve Hermes globalThis.__XHermes köprüsüne bağlar."
                      value={selectedConfig.dynamicLibrariesEnabled || false}
                      onToggle={(val) => updateConfigField('dynamicLibrariesEnabled', val)}
                    />
                    {selectedConfig.dynamicLibrariesEnabled && (
                      <>
                        <Text style={s.miniLabel}>
                          Enjekte edilecek .so kütüphaneleri ({(selectedConfig.dynamicLibraryIds || []).length} seçili • Cihaz ABI: {deviceAbi}):
                        </Text>
                        {dynamicLibraries.length === 0 ? (
                          <Text style={s.hintText}>
                            Henüz .so kütüphanesi eklenmedi. Scriptler sekmesinden veya VSCode uzantısından .so yükleyebilirsiniz.
                          </Text>
                        ) : (
                          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
                            {dynamicLibraries.map(lib => (
                              <Pill
                                key={lib.id}
                                label={`${lib.name} (${lib.loadStage})`}
                                selected={(selectedConfig.dynamicLibraryIds || []).includes(lib.id)}
                                onPress={() => togglePackageLibrary(lib.id)}
                              />
                            ))}
                          </ScrollView>
                        )}
                      </>
                    )}
                  </View>
                </View>
              )}
            </ScrollView>
          )}

          {/* ═══════════ MODULES (BUNDLES) TAB ═══════════ */}
          {currentTab === 'modules' && (
            <ScrollView contentContainerStyle={s.scroll} showsVerticalScrollIndicator={false}>
              <View style={s.card}>
                <Text style={s.cardTitle}>Modüller ({bundles.length})</Text>
                <Text style={s.cardDesc}>
                  ZIP / .xhermes paketleri yükleyin. Her paket kendi manifest.json, hedef kapsam, Pre/Post betik ve .so kütüphanelerini mevcut manuel ayarlarınızla çakışmadan birleştirir.
                </Text>
                <TouchableOpacity
                  style={[s.btnPrimary, { marginTop: 10, alignSelf: 'stretch' }]}
                  onPress={handlePickAndInstallBundle}>
                  <Text style={s.btnPrimaryText}>Paket Yükle (.zip / .xhermes)</Text>
                </TouchableOpacity>
              </View>

              {bundles.length === 0 ? (
                <View style={s.card}>
                  <Text style={[s.cardDesc, { textAlign: 'center', marginBottom: 0 }]}>
                    Henüz kurulu modül paketi yok. Cihazdan dosya seçebilir veya XHermes-VSCode / Web Studio üzerinden uzaktan kurabilirsiniz.
                  </Text>
                </View>
              ) : (
                bundles.map(b => (
                  <TouchableOpacity
                    key={b.id}
                    activeOpacity={0.85}
                    onPress={() => setSelectedBundleDetail(b)}
                    style={[s.card, b.enabled && { borderColor: C.primaryDim }]}>
                    <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' }}>
                      <View style={{ flex: 1, marginRight: 12 }}>
                        <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
                          <View style={[s.pkgDot, { marginRight: 0, backgroundColor: b.enabled ? C.success : C.outlineVar }]} />
                          <Text style={[s.cardTitle, { marginBottom: 0, flexShrink: 1 }]} numberOfLines={1}>{b.name}</Text>
                        </View>
                        <Text style={{ color: C.primary, fontSize: 11, fontWeight: '600', marginTop: 4 }} numberOfLines={1}>
                          v{b.version}{b.author ? ` · ${b.author}` : ''}
                        </Text>
                        <Text style={{ color: C.onSurfaceVar, fontSize: 11, fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace', marginTop: 2 }} numberOfLines={1} ellipsizeMode="middle">
                          {b.targetPackage}
                        </Text>
                      </View>
                      <Switch
                        value={b.enabled}
                        onValueChange={(val) => handleToggleBundle(b.id, val)}
                        trackColor={{ false: C.outlineVar, true: C.primaryContainer }}
                        thumbColor={b.enabled ? C.primary : C.outline}
                      />
                    </View>
                    {!!b.description && (
                      <Text style={[s.cardDesc, { marginTop: 10, marginBottom: 6 }]}>{b.description}</Text>
                    )}
                    <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6, marginTop: 8 }}>
                      {!!b.preScript && (
                        <View style={[s.metaChip, { backgroundColor: C.primaryContainer }]}>
                          <Text style={[s.metaChipText, { color: C.onPrimaryContainer }]}>Pre-Script</Text>
                        </View>
                      )}
                      {!!b.postScript && (
                        <View style={[s.metaChip, { backgroundColor: C.primaryContainer }]}>
                          <Text style={[s.metaChipText, { color: C.onPrimaryContainer }]}>Post-Script</Text>
                        </View>
                      )}
                      {b.libraries.length > 0 && (
                        <View style={[s.metaChip, { backgroundColor: C.successContainer }]}>
                          <Text style={[s.metaChipText, { color: C.success }]}>{b.libraries.length} .so</Text>
                        </View>
                      )}
                      {b.settings?.blockOriginalBundle && (
                        <View style={[s.metaChip, { backgroundColor: C.warningContainer }]}>
                          <Text style={[s.metaChipText, { color: C.warning }]}>Block</Text>
                        </View>
                      )}
                      {b.settings?.injectWebView && (
                        <View style={[s.metaChip, { backgroundColor: C.surfaceHigh }]}>
                          <Text style={[s.metaChipText, { color: C.onSurface }]}>WebView</Text>
                        </View>
                      )}
                      {b.settings?.hollowProcess && (
                        <View style={[s.metaChip, { backgroundColor: C.tertiaryContainer }]}>
                          <Text style={[s.metaChipText, { color: C.tertiary }]}>Hollow</Text>
                        </View>
                      )}
                    </View>
                    <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8, marginTop: 12 }}>
                      <TouchableOpacity
                        style={[s.refreshBtn, { flex: 1, alignItems: 'center', paddingVertical: 9 }]}
                        onPress={() => setSelectedBundleDetail(b)}
                        activeOpacity={0.75}>
                        <Text style={s.refreshBtnText}>Detaylar ›</Text>
                      </TouchableOpacity>
                      <TouchableOpacity
                        style={[s.pkgIconBtn, { backgroundColor: C.surfaceHigh }, !shizukuReady && { opacity: 0.35 }]}
                        disabled={!shizukuReady}
                        onPress={() => handleRestartPackage(b.targetPackage)}
                        activeOpacity={0.75}>
                        <Text style={[s.pkgDelText, { color: C.primary, fontSize: 15 }]}>↻</Text>
                      </TouchableOpacity>
                      <TouchableOpacity
                        style={[s.pkgIconBtn, { backgroundColor: C.errorContainer }]}
                        onPress={() => handleDeleteBundle(b)}
                        activeOpacity={0.75}>
                        <Text style={[s.pkgDelText, { fontSize: 13 }]}>{ICONS.remove}</Text>
                      </TouchableOpacity>
                    </View>
                  </TouchableOpacity>
                ))
              )}
            </ScrollView>
          )}

          {/* ═══════════ SCRIPTS TAB ═══════════ */}
          {currentTab === 'scripts' && (
            <ScrollView contentContainerStyle={s.scroll} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false}>
              {/* New script form */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Yeni Script Oluştur</Text>
                <TextInput
                  style={s.input}
                  placeholder="Script Adı"
                  placeholderTextColor={C.outline}
                  value={newScriptName}
                  onChangeText={setNewScriptName}
                />
                <View style={s.typeRow}>
                  <Text style={s.miniLabel}>Tip: </Text>
                  <Pill label="Öncül (Pre)" selected={newScriptType === 'pre'} onPress={() => setNewScriptType('pre')} />
                  <Pill label="Ardıl (Post)" selected={newScriptType === 'post'} onPress={() => setNewScriptType('post')} />
                </View>
                <CodeEditor
                  value={newScriptCode}
                  onChangeText={setNewScriptCode}
                  placeholder="// JavaScript kodlarınızı yazın…"
                  minHeight={180}
                  title={newScriptName.trim() || 'Yeni Script'}
                />
                <TouchableOpacity style={[s.btnPrimary, { marginTop: 12, alignSelf: 'stretch' }]} onPress={handleAddNewScript}>
                  <Text style={s.btnPrimaryText}>Kütüphaneye Kaydet</Text>
                </TouchableOpacity>
              </View>

              {/* Script library */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Script Kütüphanesi ({scripts.length})</Text>
                <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
                  {scripts.map(sc => (
                    <Pill
                      key={sc.id}
                      label={`${sc.name} (${sc.type === 'pre' ? 'Pre' : 'Post'})`}
                      selected={selectedScriptId === sc.id}
                      onPress={() => { setSelectedScriptId(sc.id); setNewScriptCode(sc.code); }}
                    />
                  ))}
                </ScrollView>
              </View>

              {/* Edit selected script */}
              {selectedScript && (
                <View style={s.card}>
                  <Text style={s.cardTitle}>Düzenle: {selectedScript.name}</Text>
                  <CodeEditor
                    key={selectedScript.id}
                    value={selectedScript.code}
                    onChangeText={(val) => handleUpdateScript(selectedScript.id, val)}
                    minHeight={260}
                    title={`Düzenle: ${selectedScript.name}`}
                    onSave={() => showToast('Script kaydedildi')}
                  />
                  <Text style={s.hintText}>Değişiklikler otomatik kaydedilir.</Text>
                  {!selectedScript.id.startsWith('default-') && (
                    <TouchableOpacity style={s.btnDanger} onPress={() => handleDeleteScript(selectedScript.id)}>
                      <Text style={s.btnDangerText}>Scripti Kalıcı Olarak Sil</Text>
                    </TouchableOpacity>
                  )}
                </View>
              )}

              {/* Dynamic Libraries (.so) Manager */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Dynamic Libraries (.so) ({dynamicLibraries.length})</Text>
                <Text style={s.cardDesc}>
                  Cihaz ABI: {deviceAbi}. Cihazdan .so dosyası seçebilir veya XHermes-VSCode / Web Dashboard üzerinden yükleyebilirsiniz.
                </Text>
                <TextInput
                  style={s.input}
                  placeholder="Özel Kütüphane Adı (opsiyonel, örn: libsum.so)"
                  placeholderTextColor={C.outline}
                  value={newLibName}
                  onChangeText={setNewLibName}
                  autoCapitalize="none"
                  autoCorrect={false}
                />
                <TextInput
                  style={[s.input, { marginTop: 8 }]}
                  placeholder="Hermes Export Adı (opsiyonel, örn: MyNativePlugin)"
                  placeholderTextColor={C.outline}
                  value={newLibExportHint}
                  onChangeText={setNewLibExportHint}
                  autoCapitalize="none"
                  autoCorrect={false}
                />

                <Text style={[s.miniLabel, { marginTop: 12, marginBottom: 6 }]}>Yükleme Aşaması</Text>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6 }}>
                  <Pill label="Early" selected={newLibStage === 'early'} onPress={() => setNewLibStage('early')} />
                  <Pill label="Before Bundle" selected={newLibStage === 'before_bundle'} onPress={() => setNewLibStage('before_bundle')} />
                  <Pill label="After Bundle" selected={newLibStage === 'after_bundle'} onPress={() => setNewLibStage('after_bundle')} />
                </View>

                <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 6 }]}>Hedef ABI</Text>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6 }}>
                  <Pill label="Any" selected={newLibAbi === 'any'} onPress={() => setNewLibAbi('any')} />
                  <Pill label="arm64-v8a" selected={newLibAbi === 'arm64-v8a'} onPress={() => setNewLibAbi('arm64-v8a')} />
                  <Pill label="armeabi-v7a" selected={newLibAbi === 'armeabi-v7a'} onPress={() => setNewLibAbi('armeabi-v7a')} />
                  <Pill label="x86_64" selected={newLibAbi === 'x86_64'} onPress={() => setNewLibAbi('x86_64')} />
                </View>

                <TouchableOpacity
                  style={[s.btnPrimary, { marginTop: 14, alignSelf: 'stretch' }]}
                  onPress={handlePickLibraryFile}>
                  <Text style={s.btnPrimaryText}>Dosya Seç (.so)</Text>
                </TouchableOpacity>

                {dynamicLibraries.length > 0 && (
                  <View style={{ marginTop: 14, gap: 10 }}>
                    {dynamicLibraries.map(lib => (
                      <View
                        key={lib.id}
                        style={{
                          padding: 12,
                          borderRadius: 12,
                          backgroundColor: C.surfaceHigh,
                          borderWidth: 1,
                          borderColor: C.outlineVar,
                        }}>
                        <Text style={{ color: C.onSurface, fontWeight: '700', fontSize: 14 }} numberOfLines={1}>
                          {lib.name}
                        </Text>
                        {lib.fileName && lib.fileName !== lib.name && (
                          <Text style={{ color: C.outline, fontSize: 11, marginTop: 1 }} numberOfLines={1}>
                            Dosya: {lib.fileName}
                          </Text>
                        )}
                        <Text style={{ color: C.onSurfaceVar, fontSize: 11, marginTop: 4 }}>
                          {lib.loadStage} • ABI: {lib.abi}
                          {lib.sizeBytes ? ` • ${(lib.sizeBytes / 1024).toFixed(1)} KB` : ''}
                          {lib.hermesExportHint ? ` • Export: ${lib.hermesExportHint}` : ''}
                        </Text>
                        <View style={{ flexDirection: 'row', gap: 8, marginTop: 10 }}>
                          <TouchableOpacity
                            onPress={() => handleInspectLibrarySymbols(lib)}
                            style={{
                              flex: 1,
                              paddingVertical: 8,
                              borderRadius: 8,
                              backgroundColor: C.primaryContainer,
                              alignItems: 'center',
                            }}>
                            <Text style={{ color: C.onPrimaryContainer, fontSize: 12, fontWeight: '700' }}>
                              Sembolleri Göster
                            </Text>
                          </TouchableOpacity>
                          <TouchableOpacity
                            onPress={() => handleDeleteLibrary(lib.id)}
                            style={{
                              paddingHorizontal: 14,
                              paddingVertical: 8,
                              borderRadius: 8,
                              backgroundColor: C.errorContainer,
                              alignItems: 'center',
                            }}>
                            <Text style={{ color: C.error, fontSize: 12, fontWeight: '700' }}>Sil</Text>
                          </TouchableOpacity>
                        </View>
                      </View>
                    ))}
                  </View>
                )}
              </View>

              {/* Exported Symbols Viewer Modal */}
              <Modal
                visible={symbolsModalLib !== null}
                animationType="slide"
                transparent
                onRequestClose={() => setSymbolsModalLib(null)}>
                <View style={{ flex: 1, backgroundColor: 'rgba(0,0,0,0.72)', justifyContent: 'flex-end' }}>
                  <View
                    style={{
                      backgroundColor: C.surface,
                      borderTopLeftRadius: 28,
                      borderTopRightRadius: 28,
                      paddingHorizontal: 16,
                      paddingTop: 10,
                      paddingBottom: 18,
                      maxHeight: '82%',
                      borderTopWidth: 1,
                      borderColor: C.outlineVar,
                    }}>
                    <View style={s.sheetHandle} />
                    <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
                      <View style={{ flex: 1, marginRight: 8 }}>
                        <Text style={{ color: C.primary, fontSize: 16, fontWeight: '700' }} numberOfLines={1}>
                          {symbolsModalLib?.name} — Export Semboller
                        </Text>
                        {symbolsData && (
                          <Text style={{ color: C.onSurfaceVar, fontSize: 11, marginTop: 2 }}>
                            {symbolsData.functions.length} fonksiyon • {symbolsData.objects.length} nesne • Toplam {symbolsData.total}
                          </Text>
                        )}
                      </View>
                      <TouchableOpacity
                        onPress={() => setSymbolsModalLib(null)}
                        style={{ paddingHorizontal: 12, paddingVertical: 6, borderRadius: 8, backgroundColor: C.surfaceHigh }}>
                        <Text style={{ color: C.onSurface, fontWeight: '700', fontSize: 12 }}>Kapat</Text>
                      </TouchableOpacity>
                    </View>

                    <TextInput
                      style={[s.input, { marginBottom: 10 }]}
                      placeholder="Sembol ara (örn: sum, JNI_OnLoad)..."
                      placeholderTextColor={C.outline}
                      value={symbolsSearch}
                      onChangeText={setSymbolsSearch}
                      autoCapitalize="none"
                      autoCorrect={false}
                    />

                    {symbolsLoading && (
                      <View style={{ paddingVertical: 28, alignItems: 'center' }}>
                        <ActivityIndicator color={C.primary} />
                        <Text style={{ color: C.onSurfaceVar, marginTop: 8, fontSize: 12 }}>ELF .dynsym okunuyor...</Text>
                      </View>
                    )}

                    {symbolsError && (
                      <Text style={{ color: C.error, fontSize: 13, paddingVertical: 12 }}>{symbolsError}</Text>
                    )}

                    {symbolsData && !symbolsLoading && (
                      <ScrollView style={{ maxHeight: 380 }} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator>
                        {(() => {
                          const q = symbolsSearch.trim().toLowerCase();
                          const fns = symbolsData.functions.filter(n => !q || n.toLowerCase().includes(q));
                          const objs = [...symbolsData.objects, ...symbolsData.other].filter(n => !q || n.toLowerCase().includes(q));
                          if (fns.length === 0 && objs.length === 0) {
                            return <Text style={{ color: C.outline, fontSize: 12, paddingVertical: 12 }}>Eşleşen sembol bulunamadı.</Text>;
                          }
                          return (
                            <View style={{ gap: 6 }}>
                              {fns.length > 0 && (
                                <Text style={[s.miniLabel, { color: C.primary, marginTop: 4 }]}>Fonksiyonlar ({fns.length})</Text>
                              )}
                              {fns.slice(0, 300).map((sym, idx) => (
                                <View
                                  key={`fn-${idx}`}
                                  style={{
                                    paddingHorizontal: 10,
                                    paddingVertical: 8,
                                    borderRadius: 8,
                                    backgroundColor: C.surfaceHigh,
                                  }}>
                                  <Text style={{ color: C.success, fontFamily: 'monospace', fontSize: 12 }}>{sym}</Text>
                                </View>
                              ))}
                              {objs.length > 0 && (
                                <Text style={[s.miniLabel, { color: C.tertiary, marginTop: 10 }]}>Diğer / Nesneler ({objs.length})</Text>
                              )}
                              {objs.slice(0, 150).map((sym, idx) => (
                                <View
                                  key={`obj-${idx}`}
                                  style={{
                                    paddingHorizontal: 10,
                                    paddingVertical: 7,
                                    borderRadius: 8,
                                    backgroundColor: C.bg,
                                  }}>
                                  <Text style={{ color: C.onSurfaceVar, fontFamily: 'monospace', fontSize: 12 }}>{sym}</Text>
                                </View>
                              ))}
                            </View>
                          );
                        })()}
                      </ScrollView>
                    )}
                  </View>
                </View>
              </Modal>
            </ScrollView>
          )}

          {/* ═══════════ SETTINGS TAB ═══════════ */}
          {currentTab === 'settings' && (
            <ScrollView contentContainerStyle={s.scroll} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false}>
              {/* Accessibility offset */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Ekran Konumu Ayarla</Text>
                <Text style={s.cardDesc}>Dokunmatik ölü bölgeler varsa arayüzü kaydırın.</Text>
                <View style={s.offsetRow}>
                  <TouchableOpacity style={s.offsetBtn} onPress={() => setUiOffset(prev => Math.max(0, prev - 30))}>
                    <Text style={s.offsetBtnText}>↑ Yukarı</Text>
                  </TouchableOpacity>
                  <TouchableOpacity style={[s.offsetBtn, { backgroundColor: C.surfaceBright }]} onPress={() => setUiOffset(0)}>
                    <Text style={s.offsetBtnText}>Sıfırla</Text>
                  </TouchableOpacity>
                  <TouchableOpacity style={s.offsetBtn} onPress={() => setUiOffset(prev => Math.min(300, prev + 30))}>
                    <Text style={s.offsetBtnText}>↓ Aşağı</Text>
                  </TouchableOpacity>
                </View>
                {uiOffset > 0 && (
                  <Text style={[s.hintText, { textAlign: 'center', marginTop: 10, color: C.primary }]}>
                    Ofset: {uiOffset}px
                  </Text>
                )}
              </View>

              {/* Remote Server (XHMP v1) */}
              <View style={s.card}>
                <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
                  <Text style={[s.cardTitle, { marginBottom: 0 }]}>Uzak Bağlantı</Text>
                  <View
                    style={[
                      s.metaChip,
                      {
                        backgroundColor:
                          remoteState === 'connected'
                            ? C.successContainer
                            : remoteState === 'connecting'
                              ? C.warningContainer
                              : remoteState === 'error'
                                ? C.errorContainer
                                : C.surfaceHigh,
                      },
                    ]}>
                    <Text
                      style={[
                        s.metaChipText,
                        {
                          color:
                            remoteState === 'connected'
                              ? C.success
                              : remoteState === 'connecting'
                                ? C.warning
                                : remoteState === 'error'
                                  ? C.error
                                  : C.outline,
                        },
                      ]}>
                      {remoteState === 'connected'
                        ? '● Bağlı'
                        : remoteState === 'connecting'
                          ? '● Bağlanıyor…'
                          : remoteState === 'error'
                            ? '● Hata'
                            : '○ Bağlı Değil'}
                    </Text>
                  </View>
                </View>
                <Text style={s.cardDesc}>
                  XHermes-Remote-Server ve XHermes-VSCode uzantısı ile çift yönlü betik ve ayar senkronizasyonu.
                </Text>
                <SettingRow
                  title="Uzak Bağlantıyı Etkinleştir"
                  description="Sunucuya otomatik WebSocket bağlantısı kur"
                  value={remoteSettings.enabled}
                  onToggle={(val) => updateRemoteSetting('enabled', val)}
                />
                <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 4 }]}>Sunucu Adresi (WS / WSS)</Text>
                <TextInput
                  style={s.input}
                  placeholder="ws://192.168.1.100:8787"
                  placeholderTextColor={C.outline}
                  value={remoteSettings.serverUrl}
                  onChangeText={(val) => updateRemoteSetting('serverUrl', val)}
                  autoCapitalize="none"
                  autoCorrect={false}
                />
                <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 4 }]}>Erişim Tokenı</Text>
                <TextInput
                  style={s.input}
                  placeholder="Sunucu konsolundaki XHERMES_TOKEN"
                  placeholderTextColor={C.outline}
                  value={remoteSettings.token}
                  onChangeText={(val) => updateRemoteSetting('token', val)}
                  autoCapitalize="none"
                  autoCorrect={false}
                  secureTextEntry
                />
                <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 4 }]}>Cihaz Adı</Text>
                <TextInput
                  style={s.input}
                  placeholder="Android Device"
                  placeholderTextColor={C.outline}
                  value={remoteSettings.deviceName}
                  onChangeText={(val) => updateRemoteSetting('deviceName', val)}
                />
                {remoteError && (
                  <Text style={[s.hintText, { color: C.error, marginTop: 8 }]}>Hata: {remoteError}</Text>
                )}
                <TouchableOpacity
                  style={[s.btnPrimary, { marginTop: 12, alignSelf: 'stretch' }]}
                  onPress={() => {
                    const next = { ...remoteSettingsRef.current, enabled: true };
                    setRemoteSettings(next);
                    saveStateToNative(configsRef.current, scriptsRef.current, next, true);
                    xhmpClientRef.current?.connect(next);
                  }}>
                  <Text style={s.btnPrimaryText}>
                    {remoteState === 'connected' ? 'Bağlantıyı Yenile' : 'Şimdi Bağlan / Test Et'}
                  </Text>
                </TouchableOpacity>
                <Text style={[s.hintText, { marginTop: 8 }]}>Cihaz ID: {remoteSettings.deviceId}</Text>
              </View>

              {/* Appearance & Style Card */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Görünüm & Stil</Text>
                <Text style={s.miniLabel}>Tema</Text>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', marginBottom: 10 }}>
                  <Pill label="Koyu Tema" selected={themeMode === 'dark'} onPress={() => updateThemeMode('dark')} />
                  <Pill label="Açık Tema" selected={themeMode === 'light'} onPress={() => updateThemeMode('light')} />
                </View>
                <Text style={s.miniLabel}>Navigasyon Stili</Text>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>
                  <Pill label="Yüzen Alt Çubuk" selected={navLayout === 'floating'} onPress={() => updateNavLayout('floating')} />
                  <Pill label="Kenar Çubuğu (Sidebar)" selected={navLayout === 'sidebar'} onPress={() => updateNavLayout('sidebar')} />
                </View>
              </View>

              {/* Background Daemon Card */}
              <View style={s.card}>
                <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' }}>
                  <Text style={s.cardTitle}>Arkaplan Daemon Servisi</Text>
                  <View style={[s.metaChip, { backgroundColor: daemonRunning ? C.successContainer : C.surfaceHigh }]}>
                    <Text style={[s.metaChipText, { color: daemonRunning ? C.success : C.outline }]}>
                      {daemonRunning ? '● Çalışıyor' : '○ Kapalı'}
                    </Text>
                  </View>
                </View>
                <Text style={s.cardDesc}>
                  Başka bir uygulamaya geçtiğinizde veya ekran kapandığında uzak sunucu bağlantısını ve canlı logcat toplama akışını canlı tutar.
                </Text>
                <SettingRow
                  title="Arkaplan Daemon'u Etkinleştir"
                  description="Kalıcı düşük öncelikli bildirimle süreci uyanık tutar"
                  value={daemonRunning}
                  onToggle={handleToggleDaemon}
                />
              </View>

              {/* Backup & Restore Card */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Yedekleme & Geri Yükleme</Text>
                <Text style={s.cardDesc}>
                  Tüm hedef uygulama yapılandırmalarını ve özel betikleri tek bir JSON dosyası olarak dışa aktarın veya geri yükleyin.
                </Text>
                <View style={{ flexDirection: 'row', gap: 8, marginTop: 8 }}>
                  <TouchableOpacity style={[s.btnPrimary, { flex: 1 }]} onPress={handleExportBackup}>
                    <Text style={s.btnPrimaryText}>Yedeği Dışa Aktar</Text>
                  </TouchableOpacity>
                  <TouchableOpacity
                    style={[s.refreshBtn, { flex: 1, alignItems: 'center', justifyContent: 'center', paddingVertical: 11 }]}
                    onPress={handleImportBackup}>
                    <Text style={s.refreshBtnText}>JSON Geri Yükle</Text>
                  </TouchableOpacity>
                </View>
              </View>

              {/* Update Checker Card */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Güncelleme Kontrolü</Text>
                <Text style={s.cardDesc}>
                  Mevcut sürüm: v{appVersion.versionName} (build {appVersion.versionCode})
                </Text>
                {updateCheck.error && (
                  <Text style={[s.hintText, { color: C.error, marginBottom: 8 }]}>Hata: {updateCheck.error}</Text>
                )}
                {updateCheck.latestVersion && !updateCheck.error && (
                  <Text style={[s.hintText, { color: updateCheck.hasUpdate ? C.warning : C.success, marginBottom: 8 }]}>
                    {updateCheck.hasUpdate
                      ? `Yeni sürüm mevcut: v${updateCheck.latestVersion}`
                      : `En güncel sürümü kullanıyorsunuz (v${updateCheck.latestVersion}).`}
                  </Text>
                )}
                <View style={{ flexDirection: 'row', gap: 8 }}>
                  <TouchableOpacity
                    style={[s.btnPrimary, { flex: 1 }]}
                    disabled={updateCheck.checking}
                    onPress={handleCheckForUpdates}>
                    <Text style={s.btnPrimaryText}>
                      {updateCheck.checking ? 'Kontrol ediliyor…' : 'Güncellemeleri Kontrol Et'}
                    </Text>
                  </TouchableOpacity>
                  {updateCheck.hasUpdate && updateCheck.releaseUrl && (
                    <TouchableOpacity
                      style={[s.refreshBtn, { flex: 1, alignItems: 'center', justifyContent: 'center', paddingVertical: 11 }]}
                      onPress={() => Linking.openURL(updateCheck.releaseUrl!)}>
                      <Text style={s.refreshBtnText}>GitHub Release ↗</Text>
                    </TouchableOpacity>
                  )}
                </View>
              </View>

              {/* About */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Hakkında</Text>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Sürüm</Text><Text style={s.aboutValue}>{appVersion.versionName} (build {appVersion.versionCode})</Text></View>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Geliştirici</Text><Text style={s.aboutValue}>GokturkA</Text></View>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Cihaz ABI</Text><Text style={s.aboutValue}>{deviceAbi}</Text></View>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Framework</Text><Text style={s.aboutValue}>{moduleStatus.frameworkInfo || 'libxposed (API 101)'}</Text></View>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Algılama Yöntemi</Text><Text style={s.aboutValue}>{moduleStatus.method === 'self-scope' ? 'Vector Self-Scope (Birincil)' : moduleStatus.method}</Text></View>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Protokol</Text><Text style={s.aboutValue}>XHMP v1.0 (JSON-RPC / WS)</Text></View>
                <View style={[s.aboutRow, { borderBottomWidth: 0, paddingBottom: 2 }]}><Text style={s.aboutLabel}>Modül Durumu</Text><Text style={[s.aboutValue, { color: isActive ? C.success : C.error }]}>{isActive ? 'Aktif' : 'Pasif'}</Text></View>
              </View>

              {/* Danger zone */}
              <View style={[s.card, { borderColor: C.errorContainer }]}>
                <Text style={[s.cardTitle, { color: C.error }]}>Tehlikeli Bölge</Text>
                <Text style={s.cardDesc}>
                  Bu işlem tüm uygulama yapılandırmalarını ve özel scriptleri kalıcı olarak siler.
                </Text>
                <TouchableOpacity style={s.btnDanger} onPress={resetAllData}>
                  <Text style={s.btnDangerText}>Tüm Verileri Sıfırla</Text>
                </TouchableOpacity>
              </View>
            </ScrollView>
          )}

          {/* ═══════════ LIVE LOGS TAB ═══════════ */}
          {currentTab === 'logs' && (
            <View style={{ flex: 1 }}>
              <View style={[s.card, { marginHorizontal: 16, marginTop: 12, marginBottom: 8 }]}>
                <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginBottom: 8 }}>
                  <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
                    <Text style={[s.cardTitle, { marginBottom: 0 }]}>Logcat Akışı</Text>
                    <View style={s.versionChip}>
                      <Text style={s.versionChipText}>{liveLogs.length}</Text>
                    </View>
                  </View>
                  <View style={[s.metaChip, { backgroundColor: logStreaming ? C.successContainer : C.surfaceHigh }]}>
                    <Text style={[s.metaChipText, { color: logStreaming ? C.success : C.outline }]}>
                      {logStreaming ? '● Akıyor' : '○ Durduruldu'}
                    </Text>
                  </View>
                </View>

                {!shizukuReady && (
                  <Text style={[s.hintText, { color: C.warning, marginTop: 0, marginBottom: 8 }]}>
                    Canlı logcat akışı için Ana Sayfa üzerinden Shizuku / Sui izni verilmelidir.
                  </Text>
                )}

                <View style={{ flexDirection: 'row', gap: 8, flexWrap: 'wrap' }}>
                  <TouchableOpacity
                    style={[s.btnPrimary, { paddingVertical: 8, paddingHorizontal: 14 }, !shizukuReady && { opacity: 0.4 }]}
                    disabled={!shizukuReady}
                    onPress={handleToggleLogStream}>
                    <Text style={s.btnPrimaryText}>{logStreaming ? '⏹ Durdur' : '▶ Başlat'}</Text>
                  </TouchableOpacity>
                  <TouchableOpacity style={s.refreshBtn} onPress={hydrateRecentLogs}>
                    <Text style={s.refreshBtnText}>↻ Yenile</Text>
                  </TouchableOpacity>
                  <TouchableOpacity style={s.refreshBtn} onPress={handleClearLogs}>
                    <Text style={s.refreshBtnText}>Temizle</Text>
                  </TouchableOpacity>
                  <TouchableOpacity style={s.refreshBtn} onPress={handleExportLogs}>
                    <Text style={s.refreshBtnText}>Paylaş</Text>
                  </TouchableOpacity>
                </View>

                <ScrollView horizontal showsHorizontalScrollIndicator={false} style={{ marginTop: 10 }}>
                  {([
                    { k: 'all', label: 'Tümü' },
                    { k: 'xhermes', label: 'XHermes' },
                    { k: 'js', label: 'JS' },
                    { k: 'ffi', label: 'FFI' },
                    { k: 'error', label: 'Hatalar' },
                  ] as const).map(f => (
                    <Pill
                      key={f.k}
                      label={f.label}
                      selected={logFilterCat === f.k}
                      onPress={() => setLogFilterCat(f.k)}
                    />
                  ))}
                </ScrollView>
              </View>

              <ScrollView style={{ flex: 1, paddingHorizontal: 16 }} contentContainerStyle={{ paddingBottom: 24 }}>
                {liveLogs
                  .filter(l => {
                    if (logFilterCat === 'all') return true;
                    if (logFilterCat === 'error') return l.level === 'error' || l.level === 'warn';
                    return l.category === logFilterCat;
                  })
                  .slice(-200)
                  .reverse()
                  .map((l, idx) => (
                    <View
                      key={`${l.ts}-${idx}`}
                      style={{
                        backgroundColor: C.surfaceContainer,
                        borderLeftWidth: 3,
                        borderLeftColor:
                          l.level === 'error' ? C.error : l.level === 'warn' ? C.warning : l.category === 'ffi' ? C.tertiary : C.primary,
                        borderRadius: 10,
                        padding: 9,
                        marginBottom: 6,
                        borderWidth: 1,
                        borderColor: C.outlineVar,
                      }}>
                      <Text style={{ fontSize: 10, color: C.onSurfaceVar, fontFamily: 'monospace' }}>
                        {l.timestamp} · [{l.tag}] ({String(l.category || 'xhermes').toUpperCase()})
                      </Text>
                      <Text style={{ fontSize: 12, color: C.onSurface, fontFamily: 'monospace', marginTop: 2 }}>
                        {l.message}
                      </Text>
                    </View>
                  ))}
                {liveLogs.length === 0 && (
                  <View style={s.card}>
                    <Text style={[s.emptyText, { paddingVertical: 12 }]}>
                      Henüz log kaydı yok. Shizuku izni verdikten sonra ▶ Başlat butonuna dokunun; arkaplanda log toplamak için Ayarlar'dan Arkaplan Daemon'u açabilirsiniz.
                    </Text>
                  </View>
                )}
              </ScrollView>
            </View>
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

      {/* ── Module (Bundle) Detail Modal ─────────────────────────────────── */}
      <Modal
        visible={Boolean(selectedBundleDetail)}
        animationType="slide"
        onRequestClose={() => setSelectedBundleDetail(null)}
      >
        {selectedBundleDetail && (
          <SafeAreaView style={s.root}>
            <View style={[s.topBar, { paddingTop: Math.max(12, (Platform.OS === 'android' ? (StatusBar.currentHeight || 0) : 8) + 8) }]}>
              <View style={s.topBarLeft}>
                <Text style={s.topBarTitle} numberOfLines={1}>{selectedBundleDetail.name}</Text>
                <View style={s.versionChip}>
                  <Text style={s.versionChipText}>v{selectedBundleDetail.version}</Text>
                </View>
              </View>
              <TouchableOpacity style={s.refreshBtn} onPress={() => setSelectedBundleDetail(null)}>
                <Text style={s.refreshBtnText}>✕ Kapat</Text>
              </TouchableOpacity>
            </View>

            <ScrollView contentContainerStyle={s.scroll} showsVerticalScrollIndicator={false}>
              {/* Action bar */}
              <View style={[s.card, { flexDirection: 'row', gap: 8, flexWrap: 'wrap', alignItems: 'center' }]}>
                <TouchableOpacity
                  style={[s.btnPrimary, { flex: 1 }]}
                  onPress={() => {
                    const nextEnabled = !selectedBundleDetail.enabled;
                    handleToggleBundle(selectedBundleDetail.id, nextEnabled);
                    setSelectedBundleDetail({ ...selectedBundleDetail, enabled: nextEnabled });
                  }}>
                  <Text style={s.btnPrimaryText}>
                    {selectedBundleDetail.enabled ? '● Aktif (Kapat)' : '○ Pasif (Aç)'}
                  </Text>
                </TouchableOpacity>
                <TouchableOpacity
                  style={[s.refreshBtn, { paddingVertical: 11, paddingHorizontal: 14 }, !shizukuReady && { opacity: 0.4 }]}
                  disabled={!shizukuReady}
                  onPress={() => handleRestartPackage(selectedBundleDetail.targetPackage)}>
                  <Text style={s.refreshBtnText}>↻ Yeniden Başlat</Text>
                </TouchableOpacity>
                <TouchableOpacity
                  style={[s.btnDangerCompact, { paddingVertical: 11 }]}
                  onPress={() => {
                    const target = selectedBundleDetail;
                    setSelectedBundleDetail(null);
                    handleDeleteBundle(target);
                  }}>
                  <Text style={s.btnDangerText}>Kaldır</Text>
                </TouchableOpacity>
              </View>

              {/* Metadata */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Modül Bilgileri</Text>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>ID</Text><Text style={s.aboutValue}>{selectedBundleDetail.id}</Text></View>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Hedef Paket</Text><Text style={s.aboutValue}>{selectedBundleDetail.targetPackage}</Text></View>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Yazar</Text><Text style={s.aboutValue}>{selectedBundleDetail.author || '—'}</Text></View>
                <View style={s.aboutRow}><Text style={s.aboutLabel}>Kurulum</Text><Text style={s.aboutValue}>{selectedBundleDetail.installedAt ? new Date(selectedBundleDetail.installedAt).toLocaleString() : '—'}</Text></View>
                {!!selectedBundleDetail.description && (
                  <Text style={[s.cardDesc, { marginTop: 10, marginBottom: 0 }]}>{selectedBundleDetail.description}</Text>
                )}
              </View>

              {/* Target Settings */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Hedef Uygulama Ayarları</Text>
                {[
                  ['Orijinal Bundle Engelle', Boolean(selectedBundleDetail.settings?.blockOriginalBundle)],
                  ['WebView Enjekte Et', Boolean(selectedBundleDetail.settings?.injectWebView)],
                  ['WebView Debugging', Boolean(selectedBundleDetail.settings?.enableWebViewDebugging)],
                  ['Hollow Process', Boolean(selectedBundleDetail.settings?.hollowProcess)],
                ].map(([label, on], idx, arr) => (
                  <View key={String(label)} style={[s.aboutRow, idx === arr.length - 1 && !selectedBundleDetail.settings?.webViewUrl && { borderBottomWidth: 0 }]}>
                    <Text style={s.aboutLabel}>{String(label)}</Text>
                    <Text style={[s.aboutValue, { color: on ? C.success : C.outline }]}>{on ? 'Açık' : 'Kapalı'}</Text>
                  </View>
                ))}
                {!!selectedBundleDetail.settings?.webViewUrl && (
                  <View style={[s.aboutRow, { borderBottomWidth: 0 }]}>
                    <Text style={s.aboutLabel}>WebView URL</Text>
                    <Text style={s.aboutValue}>{selectedBundleDetail.settings.webViewUrl}</Text>
                  </View>
                )}
              </View>

              {/* Embedded Libraries */}
              <View style={s.card}>
                <Text style={s.cardTitle}>Gömülü Kütüphaneler ({selectedBundleDetail.libraries.length})</Text>
                {selectedBundleDetail.libraries.length === 0 ? (
                  <Text style={s.cardDesc}>Bu modül .so kütüphanesi içermiyor.</Text>
                ) : (
                  selectedBundleDetail.libraries.map((bl, idx) => (
                    <View key={`${bl.fileName}-${idx}`} style={[s.aboutRow, { flexDirection: 'column', alignItems: 'flex-start', gap: 3 }]}>
                      <Text style={{ color: C.onSurface, fontWeight: '700', fontSize: 13 }}>{bl.name}</Text>
                      <Text style={{ color: C.primary, fontSize: 11 }}>{bl.loadStage} · ABI: {bl.abi}{bl.sizeBytes ? ` · ${(bl.sizeBytes / 1024).toFixed(1)} KB` : ''}</Text>
                      {!!bl.sha256 && (
                        <Text style={{ color: C.onSurfaceVar, fontSize: 10, fontFamily: 'monospace' }} numberOfLines={1} ellipsizeMode="middle">
                          SHA256: {bl.sha256}
                        </Text>
                      )}
                    </View>
                  ))
                )}
              </View>

              {/* Pre-Script Preview */}
              {!!selectedBundleDetail.preScript && (
                <View style={s.card}>
                  <Text style={s.cardTitle}>Pre-Script Önizleme</Text>
                  <ScrollView horizontal style={{ backgroundColor: C.surfaceLowest, borderRadius: 10, padding: 10, maxHeight: 220 }}>
                    <Text style={{ fontFamily: 'monospace', fontSize: 11, color: C.onSurface }}>{selectedBundleDetail.preScript}</Text>
                  </ScrollView>
                </View>
              )}

              {/* Post-Script Preview */}
              {!!selectedBundleDetail.postScript && (
                <View style={s.card}>
                  <Text style={s.cardTitle}>Post-Script Önizleme</Text>
                  <ScrollView horizontal style={{ backgroundColor: C.surfaceLowest, borderRadius: 10, padding: 10, maxHeight: 220 }}>
                    <Text style={{ fontFamily: 'monospace', fontSize: 11, color: C.onSurface }}>{selectedBundleDetail.postScript}</Text>
                  </ScrollView>
                </View>
              )}
            </ScrollView>
          </SafeAreaView>
        )}
      </Modal>
    </SafeAreaView>
    </ThemeCtx.Provider>
  );
}

// ── Styles ────────────────────────────────────────────────────────────────────
const createStyles = (C: ThemePalette) => StyleSheet.create({
  root: {
    flex: 1,
    backgroundColor: C.bg,
  },
  loadingWrap: {
    flex: 1,
    backgroundColor: C.bg,
    justifyContent: 'center',
    alignItems: 'center',
  },
  loadingText: {
    color: C.primary,
    marginTop: 16,
    fontSize: 15,
    fontWeight: '600',
  },
  scroll: {
    paddingHorizontal: 16,
    paddingTop: 12,
    paddingBottom: 24,
  },

  // ─ MD3 Top App Bar ─
  topBar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 18,
    paddingBottom: 12,
    backgroundColor: C.bg,
    borderBottomWidth: 1,
    borderBottomColor: C.outlineVar,
  },
  topBarLeft: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    flex: 1,
    marginRight: 10,
  },
  topBarTitle: {
    fontSize: 22,
    fontWeight: '700',
    color: C.onSurface,
    letterSpacing: -0.3,
  },
  versionChip: {
    backgroundColor: C.surfaceHigh,
    borderRadius: 999,
    paddingHorizontal: 9,
    paddingVertical: 3,
    borderWidth: 1,
    borderColor: C.outlineVar,
  },
  versionChipText: {
    color: C.primary,
    fontSize: 11,
    fontWeight: '700',
  },
  topBarRight: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
  },
  topStatusPill: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 5,
    paddingHorizontal: 10,
    paddingVertical: 5,
    borderRadius: 999,
  },
  topStatusText: {
    fontSize: 11,
    fontWeight: '700',
  },
  topRemotePill: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 5,
    paddingHorizontal: 9,
    paddingVertical: 5,
    borderRadius: 999,
    backgroundColor: C.primaryContainer,
  },
  topRemoteText: {
    color: C.onPrimaryContainer,
    fontSize: 11,
    fontWeight: '700',
  },
  topDot: {
    width: 6,
    height: 6,
    borderRadius: 3,
  },

  // ─ Toast ─
  toast: {
    position: 'absolute',
    bottom: 100,
    left: 24,
    right: 24,
    backgroundColor: C.surfaceHigh,
    paddingVertical: 14,
    paddingHorizontal: 20,
    borderRadius: 16,
    alignItems: 'center',
    zIndex: 9999,
    elevation: 8,
    borderWidth: 1,
    borderColor: C.outlineVar,
  },
  toastText: {
    color: C.onSurface,
    fontSize: 14,
    fontWeight: '500',
  },

  // ─ Hero Card ─
  heroCard: {
    backgroundColor: C.surfaceContainer,
    borderRadius: 24,
    padding: 20,
    marginBottom: 16,
    borderWidth: 1,
  },
  heroTop: {
    flexDirection: 'row',
    alignItems: 'center',
    marginBottom: 14,
  },
  heroIconWrap: {
    width: 48,
    height: 48,
    justifyContent: 'center',
    alignItems: 'center',
    marginRight: 14,
  },
  heroPulse: {
    position: 'absolute',
    width: 48,
    height: 48,
    borderRadius: 24,
  },
  heroDot: {
    width: 16,
    height: 16,
    borderRadius: 8,
  },
  heroTextWrap: {
    flex: 1,
  },
  heroTitle: {
    fontSize: 21,
    fontWeight: '700',
    color: C.onSurface,
    letterSpacing: -0.3,
  },
  heroVersion: {
    fontSize: 12,
    color: C.onSurfaceVar,
    marginTop: 2,
  },
  heroActionsRow: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    flexWrap: 'wrap',
    gap: 8,
  },
  statusBadge: {
    alignSelf: 'flex-start',
    paddingHorizontal: 12,
    paddingVertical: 6,
    borderRadius: 999,
  },
  statusBadgeText: {
    fontSize: 12,
    fontWeight: '700',
    letterSpacing: 0.2,
  },
  heroHint: {
    fontSize: 12,
    color: C.onSurfaceVar,
    marginTop: 10,
    lineHeight: 17,
  },

  // ─ Stats ─
  statsRow: {
    flexDirection: 'row',
    gap: 8,
    marginBottom: 16,
  },
  statCard: {
    flex: 1,
    backgroundColor: C.surfaceContainer,
    borderRadius: 18,
    paddingVertical: 14,
    paddingHorizontal: 6,
    alignItems: 'center',
    borderWidth: 1,
    borderColor: C.outlineVar,
  },
  statValue: {
    fontSize: 22,
    fontWeight: '700',
    color: C.primary,
  },
  statLabel: {
    fontSize: 11,
    color: C.onSurfaceVar,
    marginTop: 3,
    fontWeight: '600',
  },

  // ─ Card ─
  card: {
    backgroundColor: C.surfaceContainer,
    borderRadius: 20,
    padding: 18,
    marginBottom: 14,
    borderWidth: 1,
    borderColor: C.outlineVar,
  },
  cardTitle: {
    fontSize: 17,
    fontWeight: '700',
    color: C.onSurface,
    marginBottom: 14,
    letterSpacing: -0.2,
  },
  cardDesc: {
    fontSize: 13,
    color: C.onSurfaceVar,
    lineHeight: 19,
    marginBottom: 8,
  },

  // ─ Guide Steps ─
  guideStep: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    marginBottom: 12,
  },
  guideNum: {
    width: 24,
    height: 24,
    borderRadius: 12,
    backgroundColor: C.primaryContainer,
    justifyContent: 'center',
    alignItems: 'center',
    marginRight: 12,
    marginTop: 1,
  },
  guideNumText: {
    color: C.primary,
    fontSize: 12,
    fontWeight: '700',
  },
  guideText: {
    flex: 1,
    fontSize: 13,
    color: C.onSurfaceVar,
    lineHeight: 19,
  },
  bold: {
    fontWeight: '700',
    color: C.primary,
  },

  // ─ Hook List ─
  hookItem: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 10,
    borderBottomWidth: 1,
    borderBottomColor: C.outlineVar,
  },
  hookDot: {
    width: 8,
    height: 8,
    borderRadius: 4,
    backgroundColor: C.success,
    marginRight: 12,
  },
  hookText: {
    flex: 1,
    color: C.onSurface,
    fontSize: 13,
    fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace',
  },
  hookBadge: {
    backgroundColor: C.tertiaryContainer,
    paddingHorizontal: 8,
    paddingVertical: 3,
    borderRadius: 8,
    marginLeft: 8,
  },
  hookBadgeText: {
    color: C.tertiary,
    fontSize: 10,
    fontWeight: '700',
  },

  // ─ Input & MD3 Search Bar ─
  input: {
    backgroundColor: C.surfaceLowest,
    borderColor: C.outlineVar,
    borderWidth: 1,
    borderRadius: 14,
    color: C.onSurface,
    paddingHorizontal: 14,
    paddingVertical: 11,
    fontSize: 14,
    marginBottom: 12,
  },
  searchBarWrap: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: C.surfaceHigh,
    borderRadius: 999,
    borderWidth: 1,
    borderColor: C.outlineVar,
    paddingLeft: 16,
    paddingRight: 8,
    marginBottom: 12,
  },
  searchBarInput: {
    flex: 1,
    color: C.onSurface,
    fontSize: 14,
    paddingVertical: 10,
  },
  searchClearBtn: {
    width: 28,
    height: 28,
    borderRadius: 14,
    backgroundColor: C.surfaceBright,
    alignItems: 'center',
    justifyContent: 'center',
  },
  searchClearText: {
    color: C.onSurfaceVar,
    fontSize: 12,
    fontWeight: '700',
  },
  metaChip: {
    paddingHorizontal: 10,
    paddingVertical: 4,
    borderRadius: 999,
  },
  metaChipText: {
    fontSize: 11,
    fontWeight: '700',
  },
  sheetHandle: {
    width: 36,
    height: 4,
    borderRadius: 2,
    backgroundColor: C.outline,
    opacity: 0.45,
    alignSelf: 'center',
    marginBottom: 12,
  },

  // ─ Filter ─
  filterRow: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    marginBottom: 12,
    paddingHorizontal: 4,
  },
  filterText: {
    color: C.onSurface,
    fontSize: 14,
    fontWeight: '500',
  },

  // ─ App List ─
  appListContainer: {
    height: 220,
    borderRadius: 14,
    borderColor: C.outlineVar,
    borderWidth: 1,
    backgroundColor: C.surfaceLowest,
    overflow: 'hidden',
    marginBottom: 12,
  },
  appListScroll: {
    flex: 1,
  },
  appItem: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 14,
    paddingHorizontal: 16,
    borderBottomWidth: 1,
    borderBottomColor: C.outlineVar,
  },
  appLabel: {
    color: C.onSurface,
    fontSize: 14,
    fontWeight: '600',
  },
  appPkg: {
    color: C.onSurfaceVar,
    fontSize: 11,
    fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace',
    marginTop: 2,
  },
  rnBadge: {
    backgroundColor: C.primaryContainer,
    borderRadius: 8,
    paddingHorizontal: 8,
    paddingVertical: 4,
  },
  rnBadgeText: {
    color: C.primary,
    fontSize: 10,
    fontWeight: '700',
  },

  // ─ Add Row ─
  addRow: {
    flexDirection: 'row',
    alignItems: 'center',
  },

  // ─ MD3 Stadium Buttons ─
  btnPrimary: {
    backgroundColor: C.primaryContainer,
    borderRadius: 999,
    paddingHorizontal: 22,
    paddingVertical: 13,
    alignItems: 'center',
    justifyContent: 'center',
  },
  btnPrimaryText: {
    color: C.onPrimaryContainer,
    fontSize: 14,
    fontWeight: '700',
    letterSpacing: 0.1,
  },
  btnDanger: {
    backgroundColor: C.errorContainer,
    borderRadius: 999,
    paddingVertical: 13,
    paddingHorizontal: 20,
    alignItems: 'center',
    marginTop: 14,
  },
  btnDangerCompact: {
    backgroundColor: C.errorContainer,
    borderRadius: 999,
    paddingVertical: 10,
    paddingHorizontal: 16,
    alignItems: 'center',
  },
  btnDangerText: {
    color: C.error,
    fontSize: 13,
    fontWeight: '700',
  },

  // ─ Package List ─
  pkgItem: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: C.surfaceLowest,
    borderRadius: 14,
    marginBottom: 8,
    borderWidth: 1,
    borderColor: C.outlineVar,
    overflow: 'hidden',
  },
  pkgItemActive: {
    borderColor: C.primary,
    backgroundColor: C.secondaryContainer,
  },
  pkgTouch: {
    flex: 1,
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 16,
    paddingHorizontal: 16,
  },
  pkgDot: {
    width: 8,
    height: 8,
    borderRadius: 4,
    marginRight: 12,
  },
  pkgName: {
    flex: 1,
    color: C.onSurface,
    fontSize: 14,
    fontWeight: '600',
  },
  pkgDel: {
    paddingHorizontal: 14,
    paddingVertical: 14,
  },
  pkgIconBtn: {
    width: 34,
    height: 34,
    borderRadius: 17,
    alignItems: 'center',
    justifyContent: 'center',
    borderWidth: 1,
    borderColor: C.outlineVar,
  },
  pkgDelText: {
    color: C.error,
    fontSize: 16,
    fontWeight: '700',
  },

  // ─ Setting Row ─
  settingRow: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    paddingVertical: 14,
    paddingHorizontal: 4,
  },
  settingTextWrap: {
    flex: 1,
    marginRight: 14,
  },
  settingTitle: {
    fontSize: 15,
    fontWeight: '600',
    color: C.onSurface,
  },
  settingDesc: {
    fontSize: 12,
    color: C.onSurfaceVar,
    lineHeight: 17,
    marginTop: 3,
  },

  // ─ Divider ─
  divider: {
    height: 1,
    backgroundColor: C.outlineVar,
    marginVertical: 12,
  },

  // ─ Pill (MD3 Filter Chip) ─
  pill: {
    borderColor: C.outlineVar,
    borderWidth: 1,
    borderRadius: 10,
    backgroundColor: C.surfaceLowest,
    paddingHorizontal: 14,
    paddingVertical: 8,
    marginRight: 8,
    marginBottom: 4,
  },
  pillSelected: {
    borderColor: C.primary,
    backgroundColor: C.primaryContainer,
  },
  pillText: {
    color: C.onSurfaceVar,
    fontSize: 12,
    fontWeight: '600',
  },
  pillTextSelected: {
    color: C.onPrimaryContainer,
    fontWeight: '700',
  },

  // ─ Labels / Hints ─
  miniLabel: {
    color: C.onSurfaceVar,
    fontSize: 12,
    fontWeight: '600',
    marginBottom: 8,
  },
  emptyText: {
    color: C.onSurfaceVar,
    fontSize: 13,
    textAlign: 'center',
    paddingVertical: 20,
  },
  hintText: {
    fontSize: 12,
    color: C.onSurfaceVar,
    marginTop: 10,
    lineHeight: 16,
  },

  // ─ Code Editor ─
  codeEditor: {
    backgroundColor: C.surfaceLowest,
    borderColor: C.outlineVar,
    borderWidth: 1,
    borderRadius: 14,
    color: C.primary,
    fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace',
    fontSize: 13,
    padding: 14,
    height: 150,
    textAlignVertical: 'top',
  },

  // ─ Type Row ─
  typeRow: {
    flexDirection: 'row',
    alignItems: 'center',
    marginBottom: 12,
  },

  // ─ Section Header ─
  sectionHeader: {
    marginBottom: 14,
  },
  sectionTitle: {
    fontSize: 20,
    fontWeight: '700',
    color: C.onSurface,
    letterSpacing: -0.3,
  },
  sectionSubtitle: {
    fontSize: 13,
    color: C.onSurfaceVar,
    marginTop: 2,
  },

  // ─ About ─
  aboutRow: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    paddingVertical: 10,
    borderBottomWidth: 1,
    borderBottomColor: C.outlineVar,
  },
  aboutLabel: {
    fontSize: 13,
    color: C.onSurfaceVar,
    marginRight: 12,
  },
  aboutValue: {
    fontSize: 13,
    color: C.onSurface,
    fontWeight: '600',
    flexShrink: 1,
    textAlign: 'right',
  },

  // ─ Offset ─
  offsetRow: {
    flexDirection: 'row',
    gap: 8,
    marginTop: 12,
  },
  offsetBtn: {
    flex: 1,
    backgroundColor: C.primaryContainer,
    borderRadius: 999,
    paddingVertical: 12,
    alignItems: 'center',
  },
  offsetBtnText: {
    color: C.onPrimaryContainer,
    fontSize: 13,
    fontWeight: '700',
  },

  refreshBtn: {
    backgroundColor: C.surfaceHigh,
    borderRadius: 999,
    paddingHorizontal: 12,
    paddingVertical: 6,
    borderWidth: 1,
    borderColor: C.outlineVar,
  },
  refreshBtnText: {
    color: C.primary,
    fontSize: 12,
    fontWeight: '600',
  },

  // ─ Floating Pill Navigation Bar ─
  floatingNavWrap: {
    paddingHorizontal: 12,
    paddingTop: 4,
    paddingBottom: Platform.OS === 'ios' ? 20 : 14,
    backgroundColor: 'transparent',
  },
  floatingNav: {
    flexDirection: 'row',
    backgroundColor: C.surfaceContainer,
    borderRadius: 28,
    borderWidth: 1,
    borderColor: C.outlineVar,
    paddingVertical: 8,
    paddingHorizontal: 6,
    elevation: 10,
    shadowColor: '#000',
    shadowOpacity: 0.28,
    shadowRadius: 12,
    shadowOffset: { width: 0, height: 6 },
  },
  // ─ Sidebar Navigation Rail ─
  sidebarRail: {
    width: 68,
    backgroundColor: C.surfaceContainer,
    borderRightWidth: 1,
    borderRightColor: C.outlineVar,
    alignItems: 'center',
    paddingBottom: 16,
    gap: 8,
  },
  sidebarItem: {
    width: 56,
    alignItems: 'center',
    justifyContent: 'center',
    paddingVertical: 4,
  },
  sidebarIndicator: {
    width: 44,
    height: 32,
    borderRadius: 999,
    justifyContent: 'center',
    alignItems: 'center',
    marginBottom: 3,
  },
  bottomNav: {
    flexDirection: 'row',
    backgroundColor: C.surfaceContainer,
    borderTopWidth: 1,
    borderTopColor: C.outlineVar,
    paddingTop: 8,
    paddingBottom: Platform.OS === 'ios' ? 22 : 10,
    paddingHorizontal: 4,
  },
  navItem: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    paddingVertical: 2,
    paddingHorizontal: 2,
  },
  navIndicator: {
    width: 44,
    height: 28,
    borderRadius: 999,
    justifyContent: 'center',
    alignItems: 'center',
    marginBottom: 3,
  },
  navIndicatorActive: {
    backgroundColor: C.primaryContainer,
    borderWidth: 1,
    borderColor: 'rgba(208, 188, 255, 0.22)',
  },
  navLabel: {
    fontSize: 11,
    fontWeight: '500',
    color: C.onSurfaceVar,
    letterSpacing: -0.1,
    textAlign: 'center',
  },
  navLabelActive: {
    color: C.primary,
    fontWeight: '700',
  },

  // ─ Framework Hooked Badges ─
  hookedBadge: {
    backgroundColor: C.successContainer,
    borderRadius: 6,
    paddingHorizontal: 7,
    paddingVertical: 2,
  },
  hookedBadgeText: {
    color: C.success,
    fontSize: 10,
    fontWeight: '700',
  },
  notHookedBadge: {
    backgroundColor: C.errorContainer,
    borderRadius: 6,
    paddingHorizontal: 7,
    paddingVertical: 2,
  },
  notHookedBadgeText: {
    color: C.error,
    fontSize: 10,
    fontWeight: '700',
  },
});
