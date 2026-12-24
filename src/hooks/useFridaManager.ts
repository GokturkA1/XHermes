import { useCallback, useState } from 'react';
import { NativeModules } from 'react-native';
import type { DialogTone } from '../components/ConfirmDialog';
import { IS_FDROID } from '../constants/buildFlags';
import { fetchWithTimeout } from './useUpdateChecker';
import type {
  DynamicLibrary,
  FridaReleaseInfo,
  LibraryAbi,
  PackageConfig,
  PersistStateFn,
} from '../types/xhermes';

const { XHermesModule } = NativeModules;

interface UseFridaManagerParams {
  deviceAbiRef: React.MutableRefObject<string>;
  dynamicLibrariesRef: React.MutableRefObject<DynamicLibrary[]>;
  configsRef: React.MutableRefObject<PackageConfig[]>;
  selectedConfigId: string | null;
  setDynamicLibraries: React.Dispatch<React.SetStateAction<DynamicLibrary[]>>;
  setConfigs: React.Dispatch<React.SetStateAction<PackageConfig[]>>;
  persistCurrentState: PersistStateFn;
  showToast: (msg: string) => void;
  showNotice: (title: string, message: string, tone?: DialogTone, highlightTag?: string) => void;
  t: (key: string, params?: Record<string, string | number>) => string;
}

export function useFridaManager({
  deviceAbiRef,
  dynamicLibrariesRef,
  configsRef,
  selectedConfigId,
  setDynamicLibraries,
  setConfigs,
  persistCurrentState,
  showToast,
  showNotice,
  t,
}: UseFridaManagerParams) {
  const [fridaReleases, setFridaReleases] = useState<FridaReleaseInfo[]>([]);
  const [fridaReleasesLoading, setFridaReleasesLoading] = useState(false);
  const [fridaDownloadingVersion, setFridaDownloadingVersion] = useState<string | null>(null);

  const fetchFridaReleases = useCallback(async () => {
    if (IS_FDROID) return;
    setFridaReleasesLoading(true);
    try {
      const res = await fetchWithTimeout('https://api.github.com/repos/frida/frida/releases?per_page=8', {
        headers: { Accept: 'application/vnd.github+json' },
      });
      if (!res.ok) throw new Error(`GitHub API HTTP ${res.status}`);
      const list = await res.json();
      const archMap: Record<string, string> = {
        'arm64-v8a': 'android-arm64',
        'armeabi-v7a': 'android-arm',
        x86_64: 'android-x86_64',
        x86: 'android-x86',
      };
      const fridaArch = archMap[deviceAbiRef.current.toLowerCase()] || 'android-arm64';
      const parsed: FridaReleaseInfo[] = (Array.isArray(list) ? list : [])
        .filter((r: any) => r && !r.draft && !r.prerelease && typeof r.tag_name === 'string')
        .slice(0, 6)
        .map((r: any) => {
          const rawTag = String(r.tag_name);
          const ver = rawTag.replace(/^v/i, '');
          const expectedAsset = `frida-gadget-${ver}-${fridaArch}.so.xz`;
          const asset = Array.isArray(r.assets)
            ? r.assets.find((a: any) => a?.name === expectedAsset)
            : null;
          return {
            version: ver,
            publishedAt: String(r.published_at || ''),
            downloadUrl: asset?.browser_download_url
              ? String(asset.browser_download_url)
              : `https://github.com/frida/frida/releases/download/${rawTag}/${expectedAsset}`,
          };
        });
      setFridaReleases(parsed);
    } catch (e: any) {
      showNotice(t('notice.fridaFetchErrorTitle'), e?.message || t('notice.fridaFetchErrorMsg'), 'danger');
    } finally {
      setFridaReleasesLoading(false);
    }
  }, [deviceAbiRef, showNotice, t]);

  const handleDownloadFridaGadget = useCallback(
    async (version: string, downloadUrl?: string) => {
      if (IS_FDROID || fridaDownloadingVersion) return;
      if (!XHermesModule?.downloadFridaGadget) {
        showNotice(t('common.error'), t('notice.fridaDownloadErrorTitle'), 'danger');
        return;
      }
      setFridaDownloadingVersion(version);
      try {
        const abi = deviceAbiRef.current;
        const json: string = await XHermesModule.downloadFridaGadget(version, abi, downloadUrl || null);
        const info = JSON.parse(json);
        const libId = `frida-official-${version}-${abi}`;
        const newLib: DynamicLibrary = {
          id: libId,
          name: info.name || `Frida Gadget v${version} (${abi})`,
          fileName: info.fileName,
          abi: (info.abi as LibraryAbi) || (abi as LibraryAbi) || 'arm64-v8a',
          loadStage: 'early',
          enabled: true,
          sizeBytes: info.sizeBytes,
          sha256: info.sha256,
          sourcePath: info.path,
        };
        const nextLibs = [...dynamicLibrariesRef.current.filter(l => l.id !== libId), newLib];
        dynamicLibrariesRef.current = nextLibs;
        setDynamicLibraries(nextLibs);

        let nextConfigs = configsRef.current;
        if (selectedConfigId) {
          nextConfigs = configsRef.current.map(c => {
            if (c.id !== selectedConfigId) return c;
            const prevFg = c.fridaGadget || {
              enabled: true,
              source: 'official' as const,
              libraryId: null,
              mode: 'listen' as const,
              address: '127.0.0.1',
              port: 27042,
              scriptCode: "console.log('[XHermes] Frida Gadget script active');",
              loadStage: 'early' as const,
            };
            return {
              ...c,
              fridaGadget: {
                ...prevFg,
                enabled: true,
                source: 'official',
                officialVersion: version,
                libraryId: libId,
              },
            };
          });
          configsRef.current = nextConfigs;
          setConfigs(nextConfigs);
        }

        await persistCurrentState({ configs: nextConfigs, fromRemote: true, libraries: nextLibs });
        showToast(t('toast.fridaDownloaded', { version }));
      } catch (e: any) {
        showNotice(t('notice.fridaDownloadErrorTitle'), e?.message || String(e), 'danger');
      } finally {
        setFridaDownloadingVersion(null);
      }
    },
    [
      configsRef,
      deviceAbiRef,
      dynamicLibrariesRef,
      fridaDownloadingVersion,
      persistCurrentState,
      selectedConfigId,
      setConfigs,
      setDynamicLibraries,
      showNotice,
      showToast,
      t,
    ],
  );

  return {
    fridaReleases,
    fridaReleasesLoading,
    fridaDownloadingVersion,
    fetchFridaReleases,
    handleDownloadFridaGadget,
  };
}
