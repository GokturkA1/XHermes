import {
  buildNativeConfigsPayload,
  reconstructLegacyConfigs,
  resolveOnboardingCompletedFromConfigs,
} from '../src/utils/settingsSerializer';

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

  test('sanitizes */ in bundle header comments, gates manual webViewUrl on injectWebView, and validates Frida config', () => {
    const payload = buildNativeConfigsPayload({
      configs: [
        {
          id: 'cfg-2',
          targetPackage: 'com.sec.app',
          enabled: true,
          preScriptId: null,
          postScriptId: null,
          preScriptEnabled: false,
          postScriptEnabled: false,
          blockOriginalBundle: false,
          injectWebView: false,
          enableWebViewDebugging: false,
          webViewUrl: 'https://stale.example.com',
          hollowProcess: false,
          fridaGadget: {
            enabled: true,
            source: 'custom',
            libraryId: 'missing-lib-id',
            mode: 'listen',
            address: '',
            host: '0.0.0.0',
            port: 99999.5,
            scriptCode: '',
            loadStage: 'early',
          } as any,
        },
      ],
      scripts: [],
      remote: { enabled: false, serverUrl: '', token: '', deviceId: 'd1', deviceName: 'Dev' },
      libraries: [
        {
          id: 'other-frida-lib',
          name: 'libfrida-gadget.so',
          fileName: 'libfrida-gadget.so',
          abi: 'arm64-v8a',
          loadStage: 'early',
          enabled: true,
        },
      ],
      bundles: [
        {
          id: 'com.sec.bnd',
          manifestVersion: 1,
          name: 'Evil */ alert(1); /* Name',
          version: '1.0 */',
          targetPackage: 'com.sec.app',
          enabled: true,
          installedAt: 1,
          preScript: 'console.log(1);',
          postScript: '',
          libraries: [],
          settings: {
            blockOriginalBundle: false,
            injectWebView: true,
            enableWebViewDebugging: false,
            webViewUrl: 'https://bundle.example.com',
            hollowProcess: false,
          },
        },
      ],
      uiPrefs: { themeMode: 'dark', navLayout: 'floating', language: 'en', daemonEnabled: false, daemonMode: 'auto' },
    });

    const entry = payload.find(x => x.targetPackage === 'com.sec.app');
    expect(entry).toBeDefined();
    // No unescaped comment breakout inside bundle header
    expect(entry.preScript).not.toContain('Evil */ alert(1)');
    // Stale manual webViewUrl ignored when manual injectWebView=false, bundle webViewUrl wins
    expect(entry.webViewUrl).toBe('https://bundle.example.com');
    // Explicit missing libraryId must NOT silently swap to other-frida-lib
    expect(entry.fridaGadget).toBeNull();

    // Now test host fallback + invalid port normalization when libraryId is omitted
    const payload2 = buildNativeConfigsPayload({
      configs: [
        {
          id: 'cfg-3',
          targetPackage: 'com.frida.app',
          enabled: true,
          preScriptId: null,
          postScriptId: null,
          preScriptEnabled: false,
          postScriptEnabled: false,
          blockOriginalBundle: false,
          injectWebView: false,
          enableWebViewDebugging: false,
          webViewUrl: '',
          hollowProcess: false,
          fridaGadget: {
            enabled: true,
            source: 'custom',
            libraryId: null,
            mode: 'listen',
            address: '',
            host: '0.0.0.0',
            port: 123.45,
            scriptCode: '',
            loadStage: 'early',
          } as any,
        },
      ],
      scripts: [],
      remote: { enabled: false, serverUrl: '', token: '', deviceId: 'd1', deviceName: 'Dev' },
      libraries: [
        {
          id: 'other-frida-lib',
          name: 'libfrida-gadget.so',
          fileName: 'libfrida-gadget.so',
          abi: 'arm64-v8a',
          loadStage: 'early',
          enabled: true,
        },
      ],
      bundles: [],
      uiPrefs: { themeMode: 'dark', navLayout: 'floating', language: 'en', daemonEnabled: false, daemonMode: 'auto' },
    });
    const fridaEntry = payload2.find(x => x.targetPackage === 'com.frida.app');
    expect(fridaEntry.fridaGadget).toBeTruthy();
    expect(fridaEntry.fridaGadget.address).toBe('0.0.0.0');
    expect(fridaEntry.fridaGadget.port).toBe(27042);
  });

  test('persists optional onboardingCompleted in uiPrefs while remaining backwards-compatible when omitted', () => {
    const withOnboarding = buildNativeConfigsPayload({
      configs: [],
      scripts: [],
      remote: { enabled: false, serverUrl: '', token: '', deviceId: 'd1', deviceName: 'Dev' },
      libraries: [],
      bundles: [],
      uiPrefs: {
        themeMode: 'dark',
        navLayout: 'floating',
        language: 'tr',
        daemonEnabled: true,
        daemonMode: 'auto',
        onboardingCompleted: true,
      },
    });
    const metaWith = withOnboarding.find(x => x.targetPackage === '__xhermes_metadata__');
    expect(JSON.parse(metaWith.webViewUrl).uiPrefs.onboardingCompleted).toBe(true);

    const withoutOnboarding = buildNativeConfigsPayload({
      configs: [],
      scripts: [],
      remote: { enabled: false, serverUrl: '', token: '', deviceId: 'd1', deviceName: 'Dev' },
      libraries: [],
      bundles: [],
      uiPrefs: {
        themeMode: 'light',
        navLayout: 'sidebar',
      },
    });
    const metaWithout = withoutOnboarding.find(x => x.targetPackage === '__xhermes_metadata__');
    expect(JSON.parse(metaWithout.webViewUrl).uiPrefs.onboardingCompleted).toBeUndefined();
  });

  test('resolveOnboardingCompletedFromConfigs keeps fresh install false and upgrades true', () => {
    // Fresh install: native getConfigs() returns "[]"
    expect(resolveOnboardingCompletedFromConfigs([])).toBe(false);
    expect(resolveOnboardingCompletedFromConfigs(null)).toBe(false);

    // Explicit false in metadata keeps onboarding visible
    expect(
      resolveOnboardingCompletedFromConfigs([
        {
          targetPackage: '__xhermes_metadata__',
          webViewUrl: JSON.stringify({ uiPrefs: { onboardingCompleted: false } }),
        },
      ]),
    ).toBe(false);

    // Explicit true in metadata skips onboarding
    expect(
      resolveOnboardingCompletedFromConfigs([
        {
          targetPackage: '__xhermes_metadata__',
          webViewUrl: JSON.stringify({ uiPrefs: { onboardingCompleted: true } }),
        },
      ]),
    ).toBe(true);

    // Upgraded install: metadata exists without onboardingCompleted field
    expect(
      resolveOnboardingCompletedFromConfigs([
        {
          targetPackage: '__xhermes_metadata__',
          webViewUrl: JSON.stringify({ uiPrefs: { themeMode: 'dark' } }),
        },
      ]),
    ).toBe(true);

    // Non-empty legacy config array (no metadata) skips onboarding
    expect(
      resolveOnboardingCompletedFromConfigs([
        { id: 'legacy-1', targetPackage: 'com.legacy.app', enabled: true },
      ]),
    ).toBe(true);
  });
});
