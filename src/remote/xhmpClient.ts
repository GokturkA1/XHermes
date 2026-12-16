import {
  DynamicLibrary,
  InstalledApp,
  InstalledBundle,
  PackageConfig,
  RemoteConnectionState,
  RemoteSettings,
  SavedScript,
} from '../types/xhermes';

const ALLOWED_TOGGLE_FIELDS = new Set<keyof PackageConfig>([
  'enabled',
  'preScriptEnabled',
  'postScriptEnabled',
  'blockOriginalBundle',
  'injectWebView',
  'enableWebViewDebugging',
  'hollowProcess',
  'dynamicLibrariesEnabled',
]);

export interface XhmpDeviceBridge {
  getScripts: () => SavedScript[];
  upsertScript: (script: SavedScript) => Promise<SavedScript>;
  deleteScript: (id: string) => Promise<boolean>;
  getConfigs: () => PackageConfig[];
  upsertConfig: (config: PackageConfig) => Promise<PackageConfig>;
  deleteConfig: (id: string) => Promise<boolean>;
  toggleConfig: (id: string, field: keyof PackageConfig, value: boolean) => Promise<PackageConfig | null>;
  getLibraries: () => DynamicLibrary[];
  getLibrarySymbols: (fileName: string) => Promise<{ functions: string[]; objects: string[]; other: string[]; total: number }>;
  uploadLibrary: (lib: DynamicLibrary, base64Data: string) => Promise<DynamicLibrary>;
  upsertLibrary: (lib: DynamicLibrary) => Promise<DynamicLibrary>;
  deleteLibrary: (id: string) => Promise<boolean>;
  getBundles: () => InstalledBundle[];
  installBundle: (base64Data: string) => Promise<InstalledBundle>;
  toggleBundle: (id: string, enabled: boolean) => Promise<InstalledBundle | null>;
  setBundleOptions: (id: string, optionValues: Record<string, any>) => Promise<InstalledBundle | null>;
  deleteBundle: (id: string) => Promise<boolean>;
  getDeviceAbi: () => string;
  getInstalledApps: () => Promise<InstalledApp[]>;
  getHookedPackages: () => Promise<string[]>;
  restartApp: (packageName: string) => Promise<{ ok: boolean; packageName: string; usedRoot: boolean; launched: boolean }>;
  forceStopApp?: (packageName: string) => Promise<{ ok: boolean; packageName: string }>;
  getFridaStatus?: () => Promise<Record<string, unknown>>;
  configureFrida?: (packageName: string, config: Record<string, unknown>) => Promise<{ ok: boolean; config?: PackageConfig }>;
  evalInTargetApp: (
    packageName: string,
    code: string,
    timeoutMs?: number,
  ) => Promise<{ ok: boolean; packageName: string; value: string; error: string | null; durationMs: number }>;
  startLogStream: (packageFilter?: string) => Promise<boolean>;
  stopLogStream: () => Promise<boolean>;
  getRecentLogs: (limit?: number) => Promise<any[]>;
  exportBackup: () => Promise<Record<string, unknown>>;
  importBackup: (payload: Record<string, unknown>) => Promise<{ ok: boolean; configsCount: number; scriptsCount: number }>;
  getModuleStatus: () => {
    moduleActive: boolean;
    appVersion: string;
    activationMethod?: string;
    frameworkInfo?: string;
    shizukuAvailable?: boolean;
    shizukuGranted?: boolean;
    shizukuMode?: string;
  };
}

export class XhmpDeviceClient {
  private ws: WebSocket | null = null;
  private settings: RemoteSettings | null = null;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private pingTimer: ReturnType<typeof setInterval> | null = null;
  private helloTimer: ReturnType<typeof setTimeout> | null = null;
  private backoffMs = 2000;
  private manualStop = false;
  private state: RemoteConnectionState = 'disconnected';
  private lastError: string | null = null;
  private authErrorMessage: string | null = null;

  constructor(
    private readonly bridge: XhmpDeviceBridge,
    private readonly onStateChange: (state: RemoteConnectionState, error?: string | null) => void,
  ) {}

  public isActive(): boolean {
    return this.ws !== null || this.state === 'connected' || this.state === 'connecting';
  }

  private closeSocket(sock: WebSocket | null, code?: number): void {
    if (!sock) return;
    try {
      sock.onopen = null;
      sock.onmessage = null;
      sock.onerror = null;
      sock.onclose = null;
      if (typeof code === 'number') {
        sock.close(code);
      } else {
        sock.close();
      }
    } catch {}
  }

  public connect(settings: RemoteSettings): void {
    this.settings = settings;
    this.manualStop = false;
    this.authErrorMessage = null;
    this.clearTimers();

    // Always detach and close any existing socket BEFORE validating the new settings
    if (this.ws) {
      const prev = this.ws;
      this.ws = null;
      this.closeSocket(prev);
    }

    if (!settings.enabled || !settings.serverUrl.trim() || !settings.token.trim()) {
      this.manualStop = true;
      this.setState('disconnected', null);
      return;
    }

    const wsUrl = this.normalizeDeviceWsUrl(settings.serverUrl.trim());
    if (!wsUrl) {
      this.setState('error', 'Invalid server URL (e.g. ws://192.168.1.100:8787)');
      return;
    }
    this.setState('connecting', null);

    try {
      const appVer = this.bridge.getModuleStatus().appVersion || '0.0.0';
      const ws = new (WebSocket as any)(wsUrl, undefined, {
        headers: {
          'ngrok-skip-browser-warning': 'true',
          'User-Agent': `XHermes-Android/${appVer}`,
        },
      }) as WebSocket;
      this.ws = ws;

      ws.onopen = () => {
        if (this.ws !== ws) {
          this.closeSocket(ws);
          return;
        }
        const status = this.bridge.getModuleStatus();
        try {
          ws.send(
            JSON.stringify({
              jsonrpc: '2.0',
              id: `hello-${Date.now()}`,
              method: 'session.hello',
              params: {
                protocolVersion: '1.0',
                role: 'device',
                deviceId: settings.deviceId,
                deviceName: settings.deviceName || 'Android Device',
                appVersion: status.appVersion,
                platform: 'android',
                capabilities: [
                  'scripts.crud',
                  'configs.crud',
                  'libs.crud',
                  'libs.symbols',
                  'bundles.crud',
                  'apps.list',
                  'apps.restart',
                  'apps.forceStop',
                  'repl.eval',
                  'logs.subscribe',
                  'frida.control',
                  'backup.export',
                  'backup.import',
                  'status.read',
                ],
                auth: { token: settings.token.trim() },
              },
            }),
          );
          this.startHelloTimeout(ws);
        } catch (e: any) {
          this.setState('error', e?.message || 'Failed to send handshake');
          this.closeSocket(ws);
          if (this.ws === ws) this.ws = null;
          this.scheduleReconnect();
        }
      };

      ws.onmessage = (event) => {
        if (this.ws !== ws) return;
        this.handleRawMessage(ws, String(event.data || ''));
      };

      ws.onerror = (ev: any) => {
        if (this.ws !== ws) return;
        const detail = ev?.message ? String(ev.message) : 'Failed to connect to server';
        this.setState('error', `${detail} (${wsUrl})`);
      };

      ws.onclose = (ev: any) => {
        if (this.ws !== ws) return;
        this.ws = null;
        this.clearPing();
        this.clearHelloTimeout();
        if (this.manualStop) {
          this.setState('disconnected', null);
          return;
        }
        const isAuthFailure = ev?.code === 4001 || this.authErrorMessage !== null;
        const reason = isAuthFailure
          ? this.authErrorMessage || 'Unauthorized token (4001)'
          : ev?.reason
            ? `Connection closed: ${ev.reason} (${ev.code})`
            : this.lastError;
        this.setState(reason ? 'error' : 'disconnected', reason);
        if (!isAuthFailure) {
          this.scheduleReconnect();
        }
      };
    } catch (e: any) {
      this.setState('error', e?.message || 'Connection error');
      this.scheduleReconnect();
    }
  }

  public disconnect(silent = false): void {
    this.manualStop = true;
    this.clearTimers();
    if (this.ws) {
      const prev = this.ws;
      this.ws = null;
      this.closeSocket(prev);
    }
    if (!silent) {
      this.setState('disconnected', null);
    } else {
      this.state = 'disconnected';
      this.lastError = null;
    }
  }

  private daemonNotifySink: ((method: string, params: Record<string, unknown>) => void) | null = null;

  public setDaemonNotifySink(sink: ((method: string, params: Record<string, unknown>) => void) | null): void {
    this.daemonNotifySink = sink;
  }

  public notify(method: string, params: Record<string, unknown> = {}): void {
    if (this.daemonNotifySink) {
      try {
        this.daemonNotifySink(method, params);
      } catch {}
      return;
    }
    if (this.ws && this.ws.readyState === WebSocket.OPEN && this.state === 'connected') {
      try {
        this.ws.send(JSON.stringify({ jsonrpc: '2.0', method, params }));
      } catch {}
    }
  }

  private async handleRawMessage(ws: WebSocket, raw: string): Promise<void> {
    if (this.ws !== ws) return;
    let msg: any;
    try {
      msg = JSON.parse(raw);
    } catch {
      return;
    }

    if (msg.id && !msg.method) {
      if (String(msg.id).startsWith('hello-')) {
        this.clearHelloTimeout();
        if (msg.error) {
          const errMsg = msg.error.message || 'Authentication failed';
          this.authErrorMessage = errMsg;
          this.setState('error', errMsg);
          try {
            ws.close(4001);
          } catch {}
        } else {
          this.backoffMs = 2000;
          this.authErrorMessage = null;
          this.setState('connected', null);
          this.startPing();
        }
      }
      return;
    }

    if (!msg.method) return;

    const id = msg.id ?? null;
    const params = msg.params || {};

    try {
      const result = await this.dispatchRpc(msg.method, params);
      if (id !== null && this.ws === ws) {
        this.sendResult(ws, id, result);
      }
    } catch (e: any) {
      if (id !== null && this.ws === ws) {
        this.sendError(ws, id, typeof e?.code === 'number' ? e.code : -32603, e?.message || 'Internal device error');
      }
    }
  }

  public async dispatchRpc(method: string, params: Record<string, any> = {}): Promise<unknown> {
    let result: unknown;
    switch (method) {
      case 'scripts.list':
        result = { scripts: this.bridge.getScripts() };
        break;
      case 'scripts.get': {
        const found = this.bridge.getScripts().find((s) => s.id === params.id);
        if (!found) throw new Error(`Script not found: ${params.id}`);
        result = { script: found };
        break;
      }
      case 'scripts.upsert': {
        if (!params.script || typeof params.script !== 'object' || typeof params.script.id !== 'string' || !params.script.id.trim()) {
          throw new Error('Missing or invalid script object');
        }
        const saved = await this.bridge.upsertScript(params.script);
        result = { ok: true, script: saved };
        break;
      }
      case 'scripts.delete': {
        if (typeof params.id !== 'string' || !params.id.trim()) {
          throw new Error('Missing script id');
        }
        const ok = await this.bridge.deleteScript(params.id);
        result = { ok };
        break;
      }
      case 'configs.list':
        result = { configs: this.bridge.getConfigs() };
        break;
      case 'configs.get': {
        const found = this.bridge.getConfigs().find((c) => c.id === params.id);
        if (!found) throw new Error(`Config not found: ${params.id}`);
        result = { config: found };
        break;
      }
      case 'configs.upsert': {
        if (
          !params.config ||
          typeof params.config !== 'object' ||
          typeof params.config.id !== 'string' ||
          !params.config.id.trim() ||
          typeof params.config.targetPackage !== 'string' ||
          !params.config.targetPackage.trim()
        ) {
          throw new Error('Missing or invalid config object');
        }
        if (params.config.targetPackage.trim() === '__xhermes_metadata__' || params.config.id.trim() === '__metadata__') {
          throw new Error('Reserved config identifier');
        }
        const saved = await this.bridge.upsertConfig(params.config);
        result = { ok: true, config: saved };
        break;
      }
      case 'configs.delete': {
        if (typeof params.id !== 'string' || !params.id.trim()) {
          throw new Error('Missing config id');
        }
        const ok = await this.bridge.deleteConfig(params.id);
        result = { ok };
        break;
      }
      case 'configs.toggle': {
        const field = String(params.field || '').trim() as keyof PackageConfig;
        if (!ALLOWED_TOGGLE_FIELDS.has(field)) {
          throw new Error(`Unsupported toggle field: ${String(params.field || '')}`);
        }
        const updated = await this.bridge.toggleConfig(String(params.id || ''), field, Boolean(params.value));
        result = { ok: Boolean(updated), config: updated };
        break;
      }
      case 'libs.list':
        result = {
          libs: this.bridge.getLibraries(),
          deviceAbi: this.bridge.getDeviceAbi(),
        };
        break;
      case 'libs.symbols': {
        const targetFile = String(params.fileName || '').trim();
        const libEntry = !targetFile && params.id
          ? this.bridge.getLibraries().find((l) => l.id === params.id)
          : null;
        const resolvedFile = targetFile || libEntry?.fileName || '';
        if (!resolvedFile) {
          throw new Error('Missing fileName or id for libs.symbols');
        }
        const symbols = await this.bridge.getLibrarySymbols(resolvedFile);
        result = { fileName: resolvedFile, symbols };
        break;
      }
      case 'libs.upload': {
        if (!params.lib || typeof params.lib !== 'object' || typeof params.base64Data !== 'string') {
          throw new Error('Missing lib metadata or base64Data');
        }
        const saved = await this.bridge.uploadLibrary(params.lib, params.base64Data);
        result = { ok: true, lib: saved };
        break;
      }
      case 'libs.upsert': {
        if (!params.lib || typeof params.lib !== 'object' || typeof params.lib.id !== 'string' || !params.lib.id.trim()) {
          throw new Error('Missing or invalid lib object');
        }
        const saved = await this.bridge.upsertLibrary(params.lib);
        result = { ok: true, lib: saved };
        break;
      }
      case 'libs.delete': {
        const ok = await this.bridge.deleteLibrary(String(params.id || ''));
        result = { ok };
        break;
      }
      case 'bundles.list':
        result = { bundles: this.bridge.getBundles() };
        break;
      case 'bundles.install': {
        if (typeof params.base64Data !== 'string' || !params.base64Data.trim()) {
          throw new Error('Missing base64Data for bundle installation');
        }
        const installed = await this.bridge.installBundle(params.base64Data);
        result = { ok: true, bundle: installed };
        break;
      }
      case 'bundles.toggle': {
        const updated = await this.bridge.toggleBundle(String(params.id || ''), Boolean(params.enabled));
        result = { ok: Boolean(updated), bundle: updated };
        break;
      }
      case 'bundles.setOptions': {
        const vals =
          params.optionValues && typeof params.optionValues === 'object'
            ? (params.optionValues as Record<string, any>)
            : {};
        const updated = await this.bridge.setBundleOptions(String(params.id || ''), vals);
        result = { ok: Boolean(updated), bundle: updated };
        break;
      }
      case 'bundles.delete': {
        const ok = await this.bridge.deleteBundle(String(params.id || ''));
        result = { ok };
        break;
      }
      case 'apps.list': {
        const apps = await this.bridge.getInstalledApps();
        result = { apps };
        break;
      }
      case 'session.ping': {
        result = { pong: true, ts: Date.now(), daemonOwned: false, uiAttached: true };
        break;
      }
      case 'apps.hooked': {
        const packages = await this.bridge.getHookedPackages();
        result = { packages, hooked: packages };
        break;
      }
      case 'apps.restart': {
        const pkg = String(params.packageName || '').trim();
        if (!pkg) throw new Error('Missing packageName for apps.restart');
        result = await this.bridge.restartApp(pkg);
        break;
      }
      case 'apps.forceStop': {
        const pkg = String(params.packageName || '').trim();
        if (!pkg) throw new Error('Missing packageName for apps.forceStop');
        if (!this.bridge.forceStopApp) throw new Error('forceStopApp not available');
        result = await this.bridge.forceStopApp(pkg);
        break;
      }
      case 'frida.status': {
        if (!this.bridge.getFridaStatus) throw new Error('frida.status not available');
        result = await this.bridge.getFridaStatus();
        break;
      }
      case 'frida.configure': {
        const pkg = String(params.packageName || '').trim();
        if (!pkg || !params.config || typeof params.config !== 'object') {
          throw new Error('Missing packageName or config for frida.configure');
        }
        if (!this.bridge.configureFrida) throw new Error('frida.configure not available');
        result = await this.bridge.configureFrida(pkg, params.config as Record<string, unknown>);
        break;
      }
      case 'repl.eval': {
        const pkg = String(params.packageName || '').trim();
        const code = String(params.code || '');
        const timeoutMs = typeof params.timeoutMs === 'number' ? params.timeoutMs : 10000;
        if (!pkg) throw new Error('Missing packageName for repl.eval');
        if (!code.trim()) throw new Error('Missing code for repl.eval');
        result = await this.bridge.evalInTargetApp(pkg, code, timeoutMs);
        break;
      }
      case 'logs.start': {
        const ok = await this.bridge.startLogStream(
          typeof params.packageFilter === 'string' ? params.packageFilter : undefined,
        );
        result = { ok, streaming: ok };
        break;
      }
      case 'logs.stop': {
        const ok = await this.bridge.stopLogStream();
        result = { ok, streaming: false };
        break;
      }
      case 'logs.recent': {
        const limit = typeof params.limit === 'number' ? params.limit : 100;
        const logs = await this.bridge.getRecentLogs(limit);
        result = { logs };
        break;
      }
      case 'backup.export': {
        const backup = await this.bridge.exportBackup();
        result = { ok: true, backup };
        break;
      }
      case 'backup.import': {
        const payload = (params.backup && typeof params.backup === 'object') ? params.backup : params;
        result = await this.bridge.importBackup(payload as Record<string, unknown>);
        break;
      }
      case 'status.read':
        result = this.bridge.getModuleStatus();
        break;
      default: {
        const err: any = new Error(`Method not found: ${method}`);
        err.code = -32601;
        throw err;
      }
    }
    return result;
  }

  private sendResult(ws: WebSocket, id: string | number, result: unknown): void {
    if (ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ jsonrpc: '2.0', id, result }));
      } catch {}
    }
  }

  private sendError(ws: WebSocket, id: string | number | null, code: number, message: string): void {
    if (ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ jsonrpc: '2.0', id, error: { code, message } }));
      } catch {}
    }
  }

  private startHelloTimeout(ws: WebSocket): void {
    this.clearHelloTimeout();
    this.helloTimer = setTimeout(() => {
      if (this.ws !== ws || this.state === 'connected') return;
      this.setState('error', 'Handshake timed out');
      this.ws = null;
      this.closeSocket(ws);
      this.scheduleReconnect();
    }, 10000);
  }

  private clearHelloTimeout(): void {
    if (this.helloTimer) {
      clearTimeout(this.helloTimer);
      this.helloTimer = null;
    }
  }

  private startPing(): void {
    this.clearPing();
    this.pingTimer = setInterval(() => {
      if (this.ws && this.ws.readyState === WebSocket.OPEN) {
        try {
          this.ws.send(JSON.stringify({ jsonrpc: '2.0', id: `ping-${Date.now()}`, method: 'session.ping' }));
        } catch {}
      }
    }, 25000);
  }

  private clearPing(): void {
    if (this.pingTimer) {
      clearInterval(this.pingTimer);
      this.pingTimer = null;
    }
  }

  private scheduleReconnect(): void {
    if (this.manualStop || !this.settings?.enabled) return;
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    const delay = this.backoffMs;
    this.backoffMs = Math.min(this.backoffMs * 2, 30000);
    this.reconnectTimer = setTimeout(() => {
      if (this.settings && !this.manualStop) {
        this.connect(this.settings);
      }
    }, delay);
  }

  private clearTimers(): void {
    this.clearPing();
    this.clearHelloTimeout();
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private setState(next: RemoteConnectionState, error?: string | null): void {
    this.state = next;
    this.lastError = error ?? null;
    this.onStateChange(next, this.lastError);
  }

  private normalizeDeviceWsUrl(input: string): string | null {
    let url = input.trim();
    if (!url) return null;

    const qIdx = url.search(/[?#]/);
    if (qIdx !== -1) {
      url = url.slice(0, qIdx).trim();
    }

    const lower = url.toLowerCase();
    if (lower.startsWith('http://')) {
      url = 'ws://' + url.slice(7);
    } else if (lower.startsWith('https://')) {
      url = 'wss://' + url.slice(8);
    } else if (lower.startsWith('ws://')) {
      url = 'ws://' + url.slice(5);
    } else if (lower.startsWith('wss://')) {
      url = 'wss://' + url.slice(6);
    } else {
      if (url.includes('://')) return null;
      const hostOnly = url.split('/')[0].toLowerCase();
      const isHttpsTunnel =
        hostOnly.endsWith(':443') ||
        /\.(ngrok-free\.app|ngrok-free\.dev|ngrok\.io|ngrok\.app|trycloudflare\.com|loca\.lt|serveo\.net|pinggy\.link)$/.test(
          hostOnly.replace(/:\d+$/, ''),
        );
      url = (isHttpsTunnel ? 'wss://' : 'ws://') + url;
    }

    url = url.replace(/\/+$/, '');

    const match = url.match(/^(wss?):\/\/(\[[0-9a-fA-F:]+\]|[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*)(?::(\d{1,5}))?(\/[^\s]*)?$/);
    if (!match) return null;

    const [, scheme, host, portStr, rawPath] = match;
    if (!host || host === 'ws' || host === 'wss' || host === 'http' || host === 'https') {
      return null;
    }
    if (portStr) {
      const port = Number(portStr);
      if (!Number.isInteger(port) || port < 1 || port > 65535) return null;
    }

    let pathPart = (rawPath || '').replace(/\/+$/, '');
    if (!pathPart.endsWith('/ws/device') && !pathPart.endsWith('/ws')) {
      pathPart += '/ws/device';
    }

    return `${scheme}://${host}${portStr ? `:${portStr}` : ''}${pathPart}`;
  }
}
