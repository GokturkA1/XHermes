import { buildNativeConfigsPayload, reconstructLegacyConfigs } from '../src/utils/settingsSerializer';

describe('settingsSerializer', () => {
  test('buildNativeConfigsPayload merges manual configs + enabled bundles and appends metadata', () => {
    const payload = buildNativeConfigsPayload({
      configs: [
        {
          id: 'cfg-1',
          targetPackage: 'com.demo.app',
          enabled: true,
          preScriptId: 'sc-1',
          postScriptId: null,
          preScriptEnabled: true,
          postScriptEnabled: false,
          blockOriginalBundle: false,
          injectWebView: false,
          enableWebViewDebugging: false,
          webViewUrl: '',
          hollowProcess: false,
        },
      ],
      scripts: [{ id: 'sc-1', name: 'MyPre', type: 'pre', code: 'console.log("manual-pre");' }],
      remote: {
        enabled: true,
        serverUrl: 'ws://127.0.0.1:8787',
        token: 'secret-tok',
        deviceId: 'dev-1',
        deviceName: 'Pixel',
      },
      libraries: [],
      bundles: [
        {
          id: 'com.demo.bundle',
          manifestVersion: 1,
          name: 'Demo Bundle',
          version: '1.0.0',
          targetPackage: 'com.demo.app',
          enabled: true,
          installedAt: 1700000000000,
          preScript: 'console.log("bundle-pre");',
          postScript: '',
          libraries: [],
          settings: {
            blockOriginalBundle: false,
            injectWebView: false,
            enableWebViewDebugging: false,
            webViewUrl: '',
            hollowProcess: false,
          },
          optionValues: { debug: true },
        },
      ],
      uiPrefs: { themeMode: 'dark', navLayout: 'floating', language: 'en', daemonEnabled: true, daemonMode: 'auto' },
    });

    const targetEntry = payload.find(x => x.targetPackage === 'com.demo.app');
    expect(targetEntry).toBeDefined();
    expect(targetEntry.preScript).toContain('manual-pre');
    expect(targetEntry.preScript).toContain('bundle-pre');

    const meta = payload.find(x => x.targetPackage === '__xhermes_metadata__');
    expect(meta).toBeDefined();
    const extra = JSON.parse(meta.webViewUrl);
    expect(extra.remote.token).toBe('secret-tok');
    expect(extra.bundles).toHaveLength(1);
  });

  test('reconstructLegacyConfigs skips metadata and reconstructs scripts + configs', () => {
    const res = reconstructLegacyConfigs([
      { targetPackage: '__xhermes_metadata__', scripts: [] },
      {
        id: 'legacy-1',
        targetPackage: 'com.legacy.app',
        enabled: true,
        preScript: 'pre();',
        postScript: 'post();',
        preScriptEnabled: true,
        postScriptEnabled: true,
      },
    ]);
    expect(res.configs).toHaveLength(1);
    expect(res.configs[0].targetPackage).toBe('com.legacy.app');
    expect(res.scripts.some(s => s.code === 'pre();')).toBe(true);
    expect(res.scripts.some(s => s.code === 'post();')).toBe(true);
  });
});
