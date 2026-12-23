import { useCallback, useEffect, useRef, useState } from 'react';
import { NativeModules } from 'react-native';
import type { ConfirmDialogState, DialogTone } from '../components/ConfirmDialog';
import type {
  DynamicLibrary,
  InstalledBundle,
  LibraryAbi,
  LibraryLoadStage,
  LibrarySymbolsData,
  PackageConfig,
  PersistStateFn,
} from '../types/xhermes';

const { XHermesModule } = NativeModules;

interface UseLibrariesAndBundlesParams {
  configsRef: React.MutableRefObject<PackageConfig[]>;
  dynamicLibrariesRef: React.MutableRefObject<DynamicLibrary[]>;
  bundlesRef: React.MutableRefObject<InstalledBundle[]>;
  setConfigs: React.Dispatch<React.SetStateAction<PackageConfig[]>>;
  setDynamicLibraries: React.Dispatch<React.SetStateAction<DynamicLibrary[]>>;
  setBundles: React.Dispatch<React.SetStateAction<InstalledBundle[]>>;
  setConfirmDialog: React.Dispatch<React.SetStateAction<ConfirmDialogState | null>>;
  bundleOptSaveTimerRef: React.MutableRefObject<ReturnType<typeof setTimeout> | null>;
  persistCurrentState: PersistStateFn;
  showToast: (msg: string) => void;
  showNotice: (title: string, message: string, tone?: DialogTone, highlightTag?: string) => void;
  t: (key: string, params?: Record<string, string | number>) => string;
}

export function useLibrariesAndBundles({
  configsRef,
  dynamicLibrariesRef,
  bundlesRef,
  setConfigs,
  setDynamicLibraries,
  setBundles,
  setConfirmDialog,
  bundleOptSaveTimerRef,
  persistCurrentState,
  showToast,
  showNotice,
  t,
}: UseLibrariesAndBundlesParams) {
  const [selectedBundleDetailId, setSelectedBundleDetailId] = useState<string | null>(null);
  const returnBundleDetailIdRef = useRef<string | null>(null);
  const symbolsReqIdRef = useRef<number>(0);

  const [newLibName, setNewLibName] = useState('');
  const [newLibStage, setNewLibStage] = useState<LibraryLoadStage>('before_bundle');
  const [newLibAbi, setNewLibAbi] = useState<LibraryAbi>('any');
  const [newLibExportHint, setNewLibExportHint] = useState('');

  const [symbolsModalLib, setSymbolsModalLib] = useState<DynamicLibrary | null>(null);
  const [symbolsLoading, setSymbolsLoading] = useState(false);
  const [symbolsData, setSymbolsData] = useState<LibrarySymbolsData | null>(null);
  const [symbolsError, setSymbolsError] = useState<string | null>(null);
  const [symbolsSearch, setSymbolsSearch] = useState('');

  useEffect(() => {
    return () => {
      if (bundleOptSaveTimerRef.current) {
        clearTimeout(bundleOptSaveTimerRef.current);
        bundleOptSaveTimerRef.current = null;
      }
    };
  }, [bundleOptSaveTimerRef]);

  const handlePickAndInstallBundle = useCallback(async () => {
    try {
      if (!XHermesModule?.pickAndInstallBundle) {
        showNotice(t('common.error'), t('notice.bundleInstallerUnsupported'), 'danger');
        return;
      }
      const resJson = await XHermesModule.pickAndInstallBundle();
      const installedRaw: InstalledBundle = JSON.parse(resJson);
      const currentBundles = bundlesRef.current;
      const prevBundle = currentBundles.find(b => b.id === installedRaw.id);
      const mergedOptionValues: Record<string, any> = { ...(installedRaw.optionValues || {}) };
      if (prevBundle?.optionValues && installedRaw.optionsSchema) {
        for (const opt of installedRaw.optionsSchema) {
          if (opt.key in prevBundle.optionValues) {
            mergedOptionValues[opt.key] = prevBundle.optionValues[opt.key];
          }
        }
      }
      const installed: InstalledBundle = { ...installedRaw, optionValues: mergedOptionValues };
      const exists = Boolean(prevBundle);
      const updated = exists
        ? currentBundles.map(b => (b.id === installed.id ? installed : b))
        : [...currentBundles, installed];
      bundlesRef.current = updated;
      setBundles(updated);
      await persistCurrentState({ fromRemote: true, bundles: updated });
      showToast(
        exists
          ? t('toast.bundleUpdated', { name: installed.name })
          : t('toast.bundleInstalled', { name: installed.name }),
      );
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice(
        e?.code === 'INVALID_BUNDLE' ? t('notice.invalidBundleTitle') : t('notice.bundleInstallErrorTitle'),
        e?.message || t('notice.bundleInstallErrorMsg'),
        'danger',
      );
    }
  }, [bundlesRef, persistCurrentState, setBundles, showNotice, showToast, t]);

  const handleToggleBundle = useCallback(
    (id: string, enabled: boolean) => {
      const updated = bundlesRef.current.map(b => (b.id === id ? { ...b, enabled } : b));
      bundlesRef.current = updated;
      setBundles(updated);
      persistCurrentState({ bundles: updated });
    },
    [bundlesRef, persistCurrentState, setBundles],
  );

  const handleUpdateBundleOptions = useCallback(
    (id: string, nextValues: Record<string, any>) => {
      const updated = bundlesRef.current.map(b => (b.id === id ? { ...b, optionValues: nextValues } : b));
      bundlesRef.current = updated;
      setBundles(updated);
      if (bundleOptSaveTimerRef.current) clearTimeout(bundleOptSaveTimerRef.current);
      bundleOptSaveTimerRef.current = setTimeout(() => {
        persistCurrentState();
      }, 350);
    },
    [bundleOptSaveTimerRef, bundlesRef, persistCurrentState, setBundles],
  );

  const handleDeleteBundle = useCallback(
    (bundle: InstalledBundle) => {
      setConfirmDialog({
        visible: true,
        title: t('dialog.removeBundleTitle'),
        subtitle: `${bundle.targetPackage} • v${bundle.version}`,
        highlightTag: bundle.name,
        message: t('dialog.removeBundleMsg'),
        confirmLabel: t('dialog.removeBundleConfirm'),
        cancelLabel: t('common.cancel'),
        tone: 'danger',
        onConfirm: async () => {
          if (bundleOptSaveTimerRef.current) {
            clearTimeout(bundleOptSaveTimerRef.current);
            bundleOptSaveTimerRef.current = null;
          }
          if (XHermesModule?.deleteBundleFiles) {
            try {
              await XHermesModule.deleteBundleFiles(bundle.id);
            } catch {}
          }
          const filtered = bundlesRef.current.filter(b => b.id !== bundle.id);
          bundlesRef.current = filtered;
          setBundles(filtered);
          if (selectedBundleDetailId === bundle.id) setSelectedBundleDetailId(null);
          await persistCurrentState({ bundles: filtered });
        },
      });
    },
    [bundleOptSaveTimerRef, bundlesRef, persistCurrentState, selectedBundleDetailId, setBundles, setConfirmDialog, t],
  );

  const handlePickLibraryFile = useCallback(async () => {
    try {
      if (!XHermesModule?.pickAndImportDynamicLibrary) {
        showNotice(t('common.error'), t('notice.filePickerUnsupported'), 'danger');
        return;
      }
      const resJson = await XHermesModule.pickAndImportDynamicLibrary(newLibName.trim());
      const meta = JSON.parse(resJson);
      const fileLower = String(meta.fileName || '').toLowerCase();
      const existing = dynamicLibrariesRef.current.find(
        l => String(l.fileName || '').toLowerCase() === fileLower,
      );
      const id = existing?.id || `lib-${Math.random().toString(36).substring(2, 9)}`;
      const newLib: DynamicLibrary = {
        ...(existing || {}),
        id,
        name: meta.name || meta.fileName,
        fileName: meta.fileName,
        sourcePath: meta.path || '',
        abi: newLibAbi,
        loadStage: newLibStage,
        enabled: true,
        sizeBytes: meta.sizeBytes,
        sha256: meta.sha256,
        hermesExportHint: newLibExportHint.trim() || undefined,
      };
      let inserted = false;
      const updated: DynamicLibrary[] = [];
      for (const l of dynamicLibrariesRef.current) {
        if (l.id === id || String(l.fileName || '').toLowerCase() === fileLower) {
          if (!inserted) {
            updated.push(newLib);
            inserted = true;
          }
        } else {
          updated.push(l);
        }
      }
      if (!inserted) updated.push(newLib);
      dynamicLibrariesRef.current = updated;
      setDynamicLibraries(updated);
      setNewLibName('');
      setNewLibExportHint('');
      await persistCurrentState({ fromRemote: true, libraries: updated });
      showToast(t('toast.libAdded', { name: newLib.name }));
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice(t('notice.filePickErrorTitle'), e?.message || t('notice.libAddFailed'), 'danger');
    }
  }, [
    dynamicLibrariesRef,
    newLibAbi,
    newLibExportHint,
    newLibName,
    newLibStage,
    persistCurrentState,
    setDynamicLibraries,
    showNotice,
    showToast,
    t,
  ]);

  const handleInspectLibrarySymbols = useCallback(
    async (lib: DynamicLibrary) => {
      const reqId = ++symbolsReqIdRef.current;
      setSymbolsModalLib(lib);
      setSymbolsLoading(true);
      setSymbolsData(null);
      setSymbolsError(null);
      setSymbolsSearch('');
      try {
        if (!XHermesModule?.listLibrarySymbols) {
          throw new Error(t('notice.symbolsUnsupported'));
        }
        const resJson = await XHermesModule.listLibrarySymbols(lib.fileName);
        if (reqId !== symbolsReqIdRef.current) return;
        setSymbolsData(JSON.parse(resJson));
      } catch (e: any) {
        if (reqId !== symbolsReqIdRef.current) return;
        setSymbolsError(e?.message || t('notice.symbolsReadFailed'));
      } finally {
        if (reqId === symbolsReqIdRef.current) {
          setSymbolsLoading(false);
        }
      }
    },
    [t],
  );

  const handleCloseSymbolsModal = useCallback(() => {
    symbolsReqIdRef.current++;
    setSymbolsModalLib(null);
    if (returnBundleDetailIdRef.current) {
      setSelectedBundleDetailId(returnBundleDetailIdRef.current);
      returnBundleDetailIdRef.current = null;
    }
  }, []);

  const handleDeleteLibrary = useCallback(
    (id: string) => {
      const target = dynamicLibrariesRef.current.find(l => l.id === id);
      setConfirmDialog({
        visible: true,
        title: t('dialog.deleteLibTitle'),
        subtitle: target ? `${target.abi} • ${target.loadStage}` : undefined,
        highlightTag: target?.name || target?.fileName,
        message: t('dialog.deleteLibMsg'),
        confirmLabel: t('common.delete'),
        cancelLabel: t('common.cancel'),
        tone: 'danger',
        onConfirm: async () => {
          const lib = dynamicLibrariesRef.current.find(l => l.id === id);
          const filtered = dynamicLibrariesRef.current.filter(l => l.id !== id);
          const targetFileLower = String(lib?.fileName || '').toLowerCase();
          const stillReferenced =
            targetFileLower.length > 0 &&
            filtered.some(l => String(l.fileName || '').toLowerCase() === targetFileLower);
          if (lib?.fileName && !stillReferenced && XHermesModule?.deleteDynamicLibraryFile) {
            try {
              await XHermesModule.deleteDynamicLibraryFile(lib.fileName);
            } catch {}
          }
          const updatedConfigs = configsRef.current.map(c => ({
            ...c,
            dynamicLibraryIds: (c.dynamicLibraryIds || []).filter(lid => lid !== id),
            fridaGadget:
              c.fridaGadget && c.fridaGadget.libraryId === id
                ? { ...c.fridaGadget, libraryId: null }
                : c.fridaGadget,
          }));
          dynamicLibrariesRef.current = filtered;
          configsRef.current = updatedConfigs;
          setDynamicLibraries(filtered);
          setConfigs(updatedConfigs);
          await persistCurrentState({ configs: updatedConfigs, libraries: filtered });
        },
      });
    },
    [configsRef, dynamicLibrariesRef, persistCurrentState, setConfigs, setConfirmDialog, setDynamicLibraries, t],
  );

  return {
    selectedBundleDetailId,
    setSelectedBundleDetailId,
    returnBundleDetailIdRef,
    newLibName,
    setNewLibName,
    newLibStage,
    setNewLibStage,
    newLibAbi,
    setNewLibAbi,
    newLibExportHint,
    setNewLibExportHint,
    symbolsModalLib,
    symbolsLoading,
    symbolsData,
    symbolsError,
    symbolsSearch,
    setSymbolsSearch,
    handlePickAndInstallBundle,
    handleToggleBundle,
    handleUpdateBundleOptions,
    handleDeleteBundle,
    handlePickLibraryFile,
    handleInspectLibrarySymbols,
    handleCloseSymbolsModal,
    handleDeleteLibrary,
  };
}
