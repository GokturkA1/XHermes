import { XhmpDeviceBridge, XhmpDeviceClient } from '../src/remote/xhmpClient';

function createMockBridge(): XhmpDeviceBridge {
  return {
    getScripts: () => [{ id: 's1', name: 'Test', type: 'pre', code: '1+1' }],
    upsertScript: async s => s,
    deleteScript: async () => true,
    getConfigs: () => [],
    upsertConfig: async c => c,
    deleteConfig: async () => true,
    toggleConfig: async () => null,
    getLibraries: () => [],
    getLibrarySymbols: async () => ({ functions: ['foo'], objects: [], other: [], total: 1 }),
    uploadLibrary: async l => l,
    upsertLibrary: async l => l,
    deleteLibrary: async () => true,
    getBundles: () => [],
    installBundle: async () => ({
      id: 'b1',
      manifestVersion: 1,
      name: 'B1',
      version: '1.0.0',
      targetPackage: 'com.demo.app',
      enabled: true,
      installedAt: 0,
      preScript: '',
      postScript: '',
      libraries: [],
      settings: {
        blockOriginalBundle: false,
        injectWebView: false,
        enableWebViewDebugging: false,
        webViewUrl: '',
        hollowProcess: false,
      },
    }),
    toggleBundle: async () => null,
    setBundleOptions: async () => null,
    deleteBundle: async () => true,
    getDeviceAbi: () => 'arm64-v8a',
    getInstalledApps: async () => [],
    getHookedPackages: async () => ['com.demo.app'],
    restartApp: async pkg => ({ ok: true, packageName: pkg, usedRoot: true, launched: true }),
    forceStopApp: async pkg => ({ ok: true, packageName: pkg }),
    getFridaStatus: async () => ({ installed: true, abi: 'arm64-v8a' }),
    configureFrida: async () => ({ ok: true }),
    evalInTargetApp: async pkg => ({ ok: true, packageName: pkg, value: '2', error: null, durationMs: 5 }),
    startLogStream: async () => true,
    stopLogStream: async () => true,
    getRecentLogs: async () => [],
    exportBackup: async () => ({ configs: [], scripts: [] }),
    importBackup: async () => ({ ok: true, configsCount: 0, scriptsCount: 0 }),
    getModuleStatus: () => ({ moduleActive: true, appVersion: '2.6.1' }),
  };
}

describe('XhmpDeviceClient', () => {
  test('dispatchRpc handles session.ping, apps.forceStop, frida.status, frida.configure, and apps.hooked', async () => {
    const client = new XhmpDeviceClient(createMockBridge(), () => {});

    const ping = (await client.dispatchRpc('session.ping', {})) as any;
    expect(ping.pong).toBe(true);

    const hooked = (await client.dispatchRpc('apps.hooked', {})) as any;
    expect(hooked.packages).toEqual(['com.demo.app']);
    expect(hooked.hooked).toEqual(['com.demo.app']);

    const fsRes = (await client.dispatchRpc('apps.forceStop', { packageName: 'com.demo.app' })) as any;
    expect(fsRes.ok).toBe(true);

    const frida = (await client.dispatchRpc('frida.status', {})) as any;
    expect(frida.installed).toBe(true);

    const fridaCfg = (await client.dispatchRpc('frida.configure', {
      packageName: 'com.demo.app',
      config: { enabled: true, port: 27042 },
    })) as any;
    expect(fridaCfg.ok).toBe(true);

    await expect(client.dispatchRpc('unknown.method', {})).rejects.toThrow(/Method not found/);
  });

  test('configs.toggle enforces strict boolean field whitelist', async () => {
    const client = new XhmpDeviceClient(createMockBridge(), () => {});
    await expect(
      client.dispatchRpc('configs.toggle', { id: 'c1', field: 'webViewUrl', value: true }),
    ).rejects.toThrow(/Unsupported toggle field/i);
    await expect(
      client.dispatchRpc('configs.toggle', { id: 'c1', field: 'enabled', value: true }),
    ).resolves.toEqual({ ok: false, config: null });
  });

  test('stale socket close does not overwrite newer socket state and 4001 preserves auth error', () => {
    const sockets: any[] = [];
    const OriginalWS = (globalThis as any).WebSocket;
    class FakeWS {
      static OPEN = 1;
      readyState = 0;
      onopen: any = null;
      onmessage: any = null;
      onerror: any = null;
      onclose: any = null;
      sent: string[] = [];
      closed = false;
      constructor(public url: string) {
        sockets.push(this);
      }
      send(data: string) {
        this.sent.push(data);
      }
      close() {
        this.closed = true;
      }
    }
    (globalThis as any).WebSocket = FakeWS;
    try {
      const transitions: Array<{ state: string; err?: string | null }> = [];
      const client = new XhmpDeviceClient(createMockBridge(), (state, err) => {
        transitions.push({ state, err });
      });

      client.connect({
        enabled: true,
        serverUrl: 'ws://127.0.0.1:8787',
        token: 'bad-tok',
        deviceId: 'dev-1',
        deviceName: 'Dev',
      });
      const ws1 = sockets[0];
      expect(ws1).toBeDefined();

      // Reconnect with a new socket before ws1 closes
      client.connect({
        enabled: true,
        serverUrl: 'ws://127.0.0.1:8787',
        token: 'good-tok',
        deviceId: 'dev-1',
        deviceName: 'Dev',
      });
      const ws2 = sockets[1];
      expect(ws1.closed).toBe(true);
      expect(ws1.onclose).toBeNull();

      // Invalid URL closes existing ws2 cleanly
      client.connect({
        enabled: true,
        serverUrl: 'ftp://invalid',
        token: 'good-tok',
        deviceId: 'dev-1',
        deviceName: 'Dev',
      });
      expect(ws2.closed).toBe(true);
      expect(transitions[transitions.length - 1].state).toBe('error');

      // Test 4001 auth rejection preserving server auth error message across onclose
      client.connect({
        enabled: true,
        serverUrl: 'ws://127.0.0.1:8787',
        token: 'wrong',
        deviceId: 'dev-1',
        deviceName: 'Dev',
      });
      const ws3 = sockets[2];
      ws3.onopen?.();
      const helloMsg = JSON.parse(ws3.sent[0]);
      ws3.onmessage?.({
        data: JSON.stringify({
          jsonrpc: '2.0',
          id: helloMsg.id,
          error: { code: 4001, message: 'Invalid token' },
        }),
      });
      ws3.onclose?.({ code: 4001, reason: '' });
      const last = transitions[transitions.length - 1];
      expect(last.state).toBe('error');
      expect(last.err).toContain('Invalid token');
    } finally {
      (globalThis as any).WebSocket = OriginalWS;
    }
  });
});
