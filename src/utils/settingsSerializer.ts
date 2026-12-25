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
  onboardingCompleted?: boolean;
}

/**
 * Resolves whether first-launch onboarding has already been completed from a
 * parsed native configs array:
 * - Empty / non-array (`[]` on fresh install) => `false`
 * - Metadata entry with explicit boolean `uiPrefs.onboardingCompleted` => that value
 * - Existing metadata entry without `onboardingCompleted` (upgrade from older version) => `true`
 * - Non-empty legacy config array without metadata => `true`
 */
export function resolveOnboardingCompletedFromConfigs(parsed: unknown): boolean {
  if (!Array.isArray(parsed) || parsed.length === 0) {
    return false;
  }
  const metadata = parsed.find((item: any) => item?.targetPackage === '__xhermes_metadata__');
  if (!metadata) {
    return parsed.some((item: any) => item && typeof item === 'object');
  }
  if (typeof metadata.webViewUrl === 'string' && metadata.webViewUrl.trim().startsWith('{')) {
    try {
      const extra = JSON.parse(metadata.webViewUrl);
      if (typeof extra?.uiPrefs?.onboardingCompleted === 'boolean') {
        return extra.uiPrefs.onboardingCompleted;
      }
    } catch {
      // Treat existing metadata with unparseable extra as an upgraded install
    }
  }
  return true;
}

function sanitizeCommentHeader(raw: string): string {
  return String(raw || '')
    .replace(/\*\//g, '* /')
    .replace(/[\r\n]+/g, ' ');
}

export function reconstructLegacyConfigs(parsedConfigs: any[]): {
  scripts: SavedScript[];
  configs: PackageConfig[];
} {
  const scripts: SavedScript[] = [...DEFAULT_SCRIPTS];
  const configs: PackageConfig[] = [];
  parsedConfigs.forEach((c: any) => {
    if (!c || c.targetPackage === '__xhermes_metadata__') return;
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
  configs.forEach(c => {
    if (typeof c?.targetPackage === 'string') {
      const p = c.targetPackage.trim().toLowerCase();
      if (p && p !== '__xhermes_metadata__') targetPackages.add(p);
    }
  });
  bundles
    .filter(b => b.enabled && typeof b?.targetPackage === 'string')
    .forEach(b => {
      const p = b.targetPackage.trim().toLowerCase();
      if (p && p !== '__xhermes_metadata__') targetPackages.add(p);
    });

  const resolvedConfigs: any[] = [];
  for (const pkgLower of targetPackages) {
    const manual = configs.find(
      c => typeof c?.targetPackage === 'string' && c.targetPackage.trim().toLowerCase() === pkgLower,
    );
    const matchingBundles = bundles.filter(
      b => b.enabled && typeof b?.targetPackage === 'string' && b.targetPackage.trim().toLowerCase() === pkgLower,
    );

    const canonicalPkg = manual?.targetPackage || matchingBundles[0]?.targetPackage || pkgLower;
    const manualEnabled = manual ? manual.enabled : false;
    const enabled = manualEnabled || matchingBundles.length > 0;

    // Merge Pre-Scripts (enabled bundles + manual)
    const preParts: string[] = [];
    for (const b of matchingBundles) {
      if (b.preScript && b.preScript.trim().length > 0) {
        const hdr = sanitizeCommentHeader(`${b.name} v${b.version}`);
        preParts.push(`/* [XHermes Bundle Pre: ${hdr}] */\n${b.preScript}`);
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
        const hdr = sanitizeCommentHeader(`${b.name} v${b.version}`);
        postParts.push(`/* [XHermes Bundle Post: ${hdr}] */\n${b.postScript}`);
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
    // Only use manual webViewUrl when manual injectWebView is actually enabled (never hijack an active bundle's URL)
    const webViewUrl =
      (manualEnabled && manual?.injectWebView && manual?.webViewUrl?.trim()) ||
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
      const fg = manual.fridaGadget as any;
      const explicitId = typeof fg.libraryId === 'string' ? fg.libraryId.trim() : '';
      const fgLib = explicitId
        ? libraries.find(l => l.enabled && l.id === explicitId)
        : libraries.find(
            l =>
              l.enabled &&
              (l.name.toLowerCase().includes('frida') ||
                l.fileName.toLowerCase().includes('frida') ||
                l.name.toLowerCase().includes('gadget')),
          );
      if (fgLib) {
        const rawPort = Number(fg.port);
        const validPort = Number.isInteger(rawPort) && rawPort >= 1 && rawPort <= 65535 ? rawPort : 27042;
        const addr = String(fg.address || fg.host || '127.0.0.1').trim() || '127.0.0.1';
        resolvedFridaGadget = {
          enabled: true,
          libraryId: fgLib.id,
          name: fgLib.name,
          fileName: fgLib.fileName,
          abi: fgLib.abi || 'any',
          sourcePath: fgLib.sourcePath || '',
          mode: fg.mode || 'listen',
          address: addr,
          port: validPort,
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
