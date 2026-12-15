import {
  DynamicLibrary,
  InstalledApp,
  InstalledBundle,
  PackageConfig,
  RemoteConnectionState,
  RemoteSettings,
  SavedScript,
} from '../types/xhermes';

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
  private backoffMs = 2000;
  private manualStop = false;
  private state: RemoteConnectionState = 'disconnected';
  private lastError: string | null = null;

  constructor(
    private readonly bridge: XhmpDeviceBridge,
    private readonly onStateChange: (state: RemoteConnectionState, error?: string | null) => void,
  ) {}

  public connect(settings: RemoteSettings): void {
    this.settings = settings;
    this.manualStop = false;
    this.clearTimers();

    if (!settings.enabled || !settings.serverUrl.trim() || !settings.token.trim()) {
      this.disconnect();
      return;
    }

    const wsUrl = this.normalizeDeviceWsUrl(settings.serverUrl.trim());
    if (!wsUrl) {
      this.setState('error', 'Geçersiz sunucu adresi (örn: ws://192.168.1.100:8787)');
      return;
    }
    this.setState('connecting', null);

    try {
      if (this.ws) {
        this.ws.onclose = null;
        this.ws.onerror = null;
        this.ws.onmessage = null;
        this.ws.close();
      }

      // Pass ngrok-skip-browser-warning & explicit User-Agent so reverse-proxy tunnels
      // (ngrok free tier, Cloudflare Tunnel, etc.) do not intercept the WebSocket upgrade with HTTP 400/interstitial.
      const appVer = this.bridge.getModuleStatus().appVersion || '0.0.0';
      const ws = new (WebSocket as any)(wsUrl, undefined, {
        headers: {
          'ngrok-skip-browser-warning': 'true',
          'User-Agent': `XHermes-Android/${appVer}`,
        },
      }) as WebSocket;
      this.ws = ws;

      ws.onopen = () => {
        this.backoffMs = 2000;
        const status = this.bridge.getModuleStatus();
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
      };

      ws.onmessage = (event) => {
        this.handleRawMessage(String(event.data || ''));
      };

      ws.onerror = (ev: any) => {
        const detail = ev?.message ? String(ev.message) : 'Sunucuya bağlanılamadı';
        this.setState('error', `${detail} (${wsUrl})`);
      };

      ws.onclose = (ev: any) => {
        this.clearPing();
        if (this.manualStop) {
          this.setState('disconnected', null);
          return;
        }
        const reason =
          ev?.code === 4001
            ? 'Yetkisiz token (4001)'
            : ev?.reason
              ? `Bağlantı kapandı: ${ev.reason} (${ev.code})`
              : this.lastError;
        this.setState(reason ? 'error' : 'disconnected', reason);
        if (ev?.code !== 4001) {
          this.scheduleReconnect();
        }
      };
    } catch (e: any) {
      this.setState('error', e?.message || 'Bağlantı hatası');
      this.scheduleReconnect();
    }
  }

  public disconnect(): void {
    this.manualStop = true;
    this.clearTimers();
    if (this.ws) {
      try {
        this.ws.close();
      } catch {}
      this.ws = null;
    }
    this.setState('disconnected', null);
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

  private async handleRawMessage(raw: string): Promise<void> {
    let msg: any;
    try {
      msg = JSON.parse(raw);
    } catch {
      return;
    }

    if (msg.id && !msg.method) {
      if (String(msg.id).startsWith('hello-')) {
        if (msg.error) {
          this.setState('error', msg.error.message || 'Kimlik doğrulama hatası');
          this.ws?.close(4001);
        } else {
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
      if (id !== null) {
        this.sendResult(id, result);
      }
    } catch (e: any) {
      if (id !== null) {
        this.sendError(id, typeof e?.code === 'number' ? e.code : -32603, e?.message || 'Internal device error');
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
          const saved = await this.bridge.upsertScript(params.script);
          result = { ok: true, script: saved };
          break;
        }
        case 'scripts.delete': {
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
          const saved = await this.bridge.upsertConfig(params.config);
          result = { ok: true, config: saved };
          break;
        }
        case 'configs.delete': {
          const ok = await this.bridge.deleteConfig(params.id);
          result = { ok };
          break;
        }
        case 'configs.toggle': {
          const updated = await this.bridge.toggleConfig(params.id, params.field, Boolean(params.value));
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
          if (!params.lib || typeof params.base64Data !== 'string') {
            throw new Error('Missing lib metadata or base64Data');
          }
          const saved = await this.bridge.uploadLibrary(params.lib, params.base64Data);
          result = { ok: true, lib: saved };
          break;
        }
        case 'libs.upsert': {
          const saved = await this.bridge.upsertLibrary(params.lib);
          result = { ok: true, lib: saved };
          break;
        }
        case 'libs.delete': {
          const ok = await this.bridge.deleteLibrary(params.id);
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

  private sendResult(id: string | number, result: unknown): void {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ jsonrpc: '2.0', id, result }));
    }
  }

  private sendError(id: string | number | null, code: number, message: string): void {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ jsonrpc: '2.0', id, error: { code, message } }));
    }
  }

  private startPing(): void {
    this.clearPing();
    this.pingTimer = setInterval(() => {
      if (this.ws && this.ws.readyState === WebSocket.OPEN) {
        this.ws.send(JSON.stringify({ jsonrpc: '2.0', id: `ping-${Date.now()}`, method: 'session.ping' }));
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

    // Strip any accidental query string or fragment pasted from browser URLs
    const qIdx = url.search(/[?#]/);
    if (qIdx !== -1) {
      url = url.slice(0, qIdx).trim();
    }

    // Case-insensitive scheme handling (mobile keyboards often capitalize Https:// or Wss://)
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
      // Default to wss:// for well-known HTTPS tunnel providers (ngrok, Cloudflare, localtunnel, etc.)
      const hostOnly = url.split('/')[0].toLowerCase();
      const isHttpsTunnel =
        hostOnly.endsWith(':443') ||
        /\.(ngrok-free\.app|ngrok-free\.dev|ngrok\.io|ngrok\.app|trycloudflare\.com|loca\.lt|serveo\.net|pinggy\.link)$/.test(
          hostOnly.replace(/:\d+$/, ''),
        );
      url = (isHttpsTunnel ? 'wss://' : 'ws://') + url;
    }

    url = url.replace(/\/+$/, '');

    // Strictly validate scheme, non-empty host, optional port (1..65535), and optional path
    // Prevents OkHttp IllegalArgumentException ("Invalid URL host") on Android native thread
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
