import { DEFAULT_SCRIPTS } from '../constants/defaults';
import { NavLayoutMode, ThemeMode } from '../theme/theme';
import {
  DynamicLibrary,
  InstalledBundle,
  PackageConfig,
  RemoteSettings,
  SavedScript,
} from '../types/xhermes';

export interface UiPreferencesPayload {
  themeMode: ThemeMode;
  navLayout: NavLayoutMode;
  language?: string;
  daemonEnabled?: boolean;
  daemonMode?: 'auto' | 'privileged' | 'foreground';
}

export function reconstructLegacyConfigs(parsedConfigs: any[]): {
  scripts: SavedScript[];
  configs: PackageConfig[];
} {
  const scripts: SavedScript[] = [...DEFAULT_SCRIPTS];
  const configs: PackageConfig[] = [];
  parsedConfigs.forEach((c: any) => {
    if (c.targetPackage === '__xhermes_metadata__') return;
    const preId = `script-pre-${c.id}`;
    const postId = `script-post-${c.id}`;
    scripts.push({ id: preId, name: `${c.targetPackage} Pre`, code: c.preScript || '', type: 'pre' });
    scripts.push({ id: postId, name: `${c.targetPackage} Post`, code: c.postScript || '', type: 'post' });
    configs.push({
      id: c.id,
      targetPackage: c.targetPackage,
      enabled: c.enabled,
      preScriptId: preId,
      postScriptId: postId,
      preScriptEnabled: c.preScriptEnabled,
      postScriptEnabled: c.postScriptEnabled,
      blockOriginalBundle: c.blockOriginalBundle || false,
      injectWebView: c.injectWebView || false,
      enableWebViewDebugging: c.enableWebViewDebugging || false,
      webViewUrl: c.webViewUrl || '',
      hollowProcess: c.hollowProcess || false,
    });
  });
  return { scripts, configs };
}

/**
 * Zero-conflict merge: combines manual PackageConfigs + enabled InstalledBundles
 * per targetPackage and appends the `__xhermes_metadata__` persistence entry.
 */
export function buildNativeConfigsPayload(params: {
  configs: PackageConfig[];
  scripts: SavedScript[];
  remote: RemoteSettings;
  libraries: DynamicLibrary[];
  bundles: InstalledBundle[];
  uiPrefs: UiPreferencesPayload;
}): any[] {
  const { configs, scripts, remote, libraries, bundles, uiPrefs } = params;

  const targetPackages = new Set<string>();
  configs.forEach(c => targetPackages.add(c.targetPackage.trim().toLowerCase()));
  bundles.filter(b => b.enabled).forEach(b => targetPackages.add(b.targetPackage.trim().toLowerCase()));

  const resolvedConfigs: any[] = [];
  for (const pkgLower of targetPackages) {
    const manual = configs.find(c => c.targetPackage.trim().toLowerCase() === pkgLower);
    const matchingBundles = bundles.filter(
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
      const manualPre = scripts.find(sc => sc.id === manual.preScriptId)?.code || '';
      if (manualPre.trim().length > 0) preParts.push(manualPre);
    }

    // Merge Post-Scripts (manual + enabled bundles)
    const postParts: string[] = [];
    if (manual && manual.enabled && manual.postScriptEnabled) {
      const manualPost = scripts.find(sc => sc.id === manual.postScriptId)?.code || '';
      if (manualPost.trim().length > 0) postParts.push(manualPost);
    }
    for (const b of matchingBundles) {
      if (b.postScript && b.postScript.trim().length > 0) {
        postParts.push(`/* [XHermes Bundle Post: ${b.name} v${b.version}] */\n${b.postScript}`);
      }
    }

    // Merge Dynamic Libraries (enabled bundles + manual)
    const manualLibIds =
      manual && manual.enabled && manual.dynamicLibrariesEnabled
        ? manual.dynamicLibraryIds || []
        : [];
    const manualResolvedLibs = libraries.filter(l => l.enabled && manualLibIds.includes(l.id));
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

    const bundleOptions: Record<string, Record<string, any>> = {};
    for (const b of matchingBundles) {
      if (b.optionValues && Object.keys(b.optionValues).length > 0) {
        bundleOptions[b.id] = b.optionValues;
      }
    }

    // Resolve Frida Gadget Ready Mode config
    let resolvedFridaGadget: any = null;
    if (manualEnabled && manual?.fridaGadget?.enabled) {
      const fg = manual.fridaGadget;
      const fgLib =
        libraries.find(l => l.id === fg.libraryId) ||
        libraries.find(
          l =>
            l.name.toLowerCase().includes('frida') ||
            l.fileName.toLowerCase().includes('frida') ||
            l.name.toLowerCase().includes('gadget'),
        );
      if (fgLib) {
        resolvedFridaGadget = {
          enabled: true,
          libraryId: fgLib.id,
          name: fgLib.name,
          fileName: fgLib.fileName,
          abi: fgLib.abi || 'any',
          sourcePath: fgLib.sourcePath || '',
          mode: fg.mode || 'listen',
          address: (fg.address || '127.0.0.1').trim() || '127.0.0.1',
          port: Number(fg.port) > 0 && Number(fg.port) <= 65535 ? Number(fg.port) : 27042,
          scriptCode: fg.scriptCode || '',
          loadStage: fg.loadStage || 'early',
        };
      }
    }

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
      dynamicLibrariesEnabled: combinedLibs.length > 0 || Boolean(resolvedFridaGadget?.enabled),
      dynamicLibraries: combinedLibs,
      bundleOptions,
      fridaGadget: resolvedFridaGadget,
    });
  }

  const metadataEntry = {
    id: '__metadata__',
    targetPackage: '__xhermes_metadata__',
    enabled: false,
    preScript: JSON.stringify(scripts),
    postScript: JSON.stringify(configs),
    preScriptEnabled: false,
    postScriptEnabled: false,
    blockOriginalBundle: false,
    injectWebView: false,
    enableWebViewDebugging: false,
    webViewUrl: JSON.stringify({
      remote,
      libraries,
      bundles,
      uiPrefs,
    }),
  };

  return [...resolvedConfigs, metadataEntry];
}
