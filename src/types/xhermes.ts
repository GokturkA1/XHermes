export interface SavedScript {
  id: string;
  name: string;
  code: string;
  type: 'pre' | 'post';
}

export type LibraryLoadStage = 'early' | 'before_bundle' | 'after_bundle';
export type LibraryAbi = 'any' | 'arm64-v8a' | 'armeabi-v7a' | 'x86_64' | 'x86';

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
}

export type RemoteConnectionState =
  | 'disconnected'
  | 'connecting'
  | 'connected'
  | 'error';
