export interface SavedScript {
  id: string;
  name: string;
  code: string;
  type: 'pre' | 'post';
}

export type LibraryLoadStage = 'early' | 'before_bundle' | 'after_bundle';
export type LibraryAbi = 'any' | 'arm64-v8a' | 'armeabi-v7a' | 'x86_64' | 'x86';
export type FridaGadgetMode = 'listen' | 'wait' | 'script';
export type FridaGadgetSource = 'official' | 'custom';

export interface FridaGadgetConfig {
  enabled: boolean;
  source?: FridaGadgetSource;
  officialVersion?: string;
  libraryId: string | null;
  mode: FridaGadgetMode;
  address: string;
  port: number;
  scriptCode: string;
  loadStage: LibraryLoadStage;
}

export interface FridaReleaseInfo {
  version: string;
  publishedAt: string;
  downloadUrl?: string;
}

export interface DynamicLibrary {
  id: string;
  name: string;
  fileName: string;
  abi: LibraryAbi;
  loadStage: LibraryLoadStage;
  enabled: boolean;
  sizeBytes?: number;
  sha256?: string;
  sourcePath?: string;
  hermesExportHint?: string;
}

export interface BundleSettings {
  blockOriginalBundle: boolean;
  injectWebView: boolean;
  enableWebViewDebugging: boolean;
  webViewUrl: string;
  hollowProcess: boolean;
}

export type BundleOptionType = 'boolean' | 'string' | 'number' | 'select';

export interface BundleOptionSchema {
  key: string;
  label: string;
  type: BundleOptionType;
  description?: string;
  choices?: string[];
  default?: boolean | string | number;
}

export interface InstalledBundle {
  id: string;
  manifestVersion: number;
  name: string;
  version: string;
  author?: string;
  description?: string;
  targetPackage: string;
  enabled: boolean;
  installedAt: number;
  settings: BundleSettings;
  preScript: string;
  postScript: string;
  preScriptFile?: string;
  postScriptFile?: string;
  libraries: DynamicLibrary[];
  optionsSchema?: BundleOptionSchema[];
  optionValues?: Record<string, boolean | string | number>;
}

export interface PackageConfig {
  id: string;
  targetPackage: string;
  enabled: boolean;
  preScriptId: string | null;
  postScriptId: string | null;
  preScriptEnabled: boolean;
  postScriptEnabled: boolean;
  blockOriginalBundle: boolean;
  injectWebView: boolean;
  enableWebViewDebugging: boolean;
  webViewUrl: string;
  hollowProcess: boolean;
  dynamicLibrariesEnabled?: boolean;
  dynamicLibraryIds?: string[];
  fridaGadget?: FridaGadgetConfig;
}

export interface InstalledApp {
  label: string;
  packageName: string;
  isSystem: boolean;
  isReactNative: boolean;
}

export interface RemoteSettings {
  enabled: boolean;
  serverUrl: string;
  token: string;
  deviceId: string;
  deviceName: string;
}

export interface ModuleStatusDetail {
  active: boolean;
  method: 'self-scope' | 'fallback-env' | 'fallback-ipc' | 'inactive' | 'error';
  frameworkInfo: string;
}

export interface AppVersionInfo {
  versionName: string;
  versionCode: number;
  baseVersion?: string;
  channel?: 'stable' | 'ci' | 'pr' | 'local' | string;
  commitSha?: string;
  branch?: string;
  buildNumber?: string;
  buildTime?: string;
  builtAbis?: string;
}

export type RemoteConnectionState =
  | 'disconnected'
  | 'connecting'
  | 'connected'
  | 'error';

export interface LiveLogItem {
  _uid?: string;
  timestamp: string;
  ts: number;
  pid: number;
  level: 'debug' | 'info' | 'warn' | 'error';
  tag: string;
  category: string;
  message: string;
}

export interface ShizukuStatus {
  available: boolean;
  granted: boolean;
  shouldShowRationale: boolean;
  version: number;
  uid: number;
  isSui: boolean;
  serviceBound: boolean;
  mode: string;
}

export interface UpdateCheckState {
  checking: boolean;
  latestVersion?: string;
  releaseUrl?: string;
  hasUpdate?: boolean;
  error?: string | null;
}

export interface LibrarySymbolsData {
  functions: string[];
  objects: string[];
  other: string[];
  total: number;
}

export interface PersistStateOverrides {
  configs?: PackageConfig[];
  scripts?: SavedScript[];
  remote?: RemoteSettings;
  fromRemote?: boolean;
  libraries?: DynamicLibrary[];
  bundles?: InstalledBundle[];
}

export type PersistStateFn = (overrides?: PersistStateOverrides) => Promise<void>;
