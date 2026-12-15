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
});
