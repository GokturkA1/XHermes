export interface SavedScript {
  id: string;
  name: string;
  code: string;
  type: 'pre' | 'post';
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

export type RemoteConnectionState =
  | 'disconnected'
  | 'connecting'
  | 'connected'
  | 'error';
