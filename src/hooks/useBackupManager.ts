import { useCallback } from 'react';
import { NativeModules, Share } from 'react-native';
import type { ConfirmDialogState, DialogTone } from '../components/ConfirmDialog';
import { createDefaultRemoteSettings, DEFAULT_SCRIPTS } from '../constants/defaults';
import type { XhmpDeviceClient } from '../remote/xhmpClient';
import type {
  AppVersionInfo,
  DynamicLibrary,
  InstalledBundle,
  PackageConfig,
  PersistStateFn,
  RemoteSettings,
  SavedScript,
} from '../types/xhermes';

const { XHermesModule } = NativeModules;

interface UseBackupManagerParams {
  appVersion: AppVersionInfo;
  configsRef: React.MutableRefObject<PackageConfig[]>;
  scriptsRef: React.MutableRefObject<SavedScript[]>;
  dynamicLibrariesRef: React.MutableRefObject<DynamicLibrary[]>;
  bundlesRef: React.MutableRefObject<InstalledBundle[]>;
  remoteSettingsRef: React.MutableRefObject<RemoteSettings>;
  xhmpClientRef: React.MutableRefObject<XhmpDeviceClient | null>;
  scriptSaveTimerRef: React.MutableRefObject<ReturnType<typeof setTimeout> | null>;
  remoteSaveTimerRef: React.MutableRefObject<ReturnType<typeof setTimeout> | null>;
  configSaveTimerRef: React.MutableRefObject<ReturnType<typeof setTimeout> | null>;
  bundleOptSaveTimerRef: React.MutableRefObject<ReturnType<typeof setTimeout> | null>;
  setConfigs: React.Dispatch<React.SetStateAction<PackageConfig[]>>;
  setScripts: React.Dispatch<React.SetStateAction<SavedScript[]>>;
  setDynamicLibraries: React.Dispatch<React.SetStateAction<DynamicLibrary[]>>;
  setBundles: React.Dispatch<React.SetStateAction<InstalledBundle[]>>;
  setRemoteSettings: React.Dispatch<React.SetStateAction<RemoteSettings>>;
  setSelectedConfigId: React.Dispatch<React.SetStateAction<string | null>>;
  setSelectedScriptId: React.Dispatch<React.SetStateAction<string | null>>;
  setSelectedBundleDetailId: React.Dispatch<React.SetStateAction<string | null>>;
  setConfirmDialog: React.Dispatch<React.SetStateAction<ConfirmDialogState | null>>;
  persistCurrentState: PersistStateFn;
  showToast: (msg: string) => void;
  showNotice: (title: string, message: string, tone?: DialogTone, highlightTag?: string) => void;
  t: (key: string, params?: Record<string, string | number>) => string;
}

export function useBackupManager({
  appVersion,
  configsRef,
  scriptsRef,
  dynamicLibrariesRef,
  bundlesRef,
  remoteSettingsRef,
  xhmpClientRef,
  scriptSaveTimerRef,
  remoteSaveTimerRef,
  configSaveTimerRef,
  bundleOptSaveTimerRef,
  setConfigs,
  setScripts,
  setDynamicLibraries,
  setBundles,
  setRemoteSettings,
  setSelectedConfigId,
  setSelectedScriptId,
  setSelectedBundleDetailId,
  setConfirmDialog,
  persistCurrentState,
  showToast,
  showNotice,
  t,
}: UseBackupManagerParams) {
  const handleExportBackup = useCallback(async () => {
    const payload = {
      schemaVersion: 1,
      appVersion: appVersion.versionName,
      exportedAt: new Date().toISOString(),
      configs: configsRef.current,
      scripts: scriptsRef.current.filter(sc => !sc.id.startsWith('default-')),
      librariesMeta: dynamicLibrariesRef.current,
    };
    const safeVersion = String(appVersion.versionName || 'backup').replace(/[^a-zA-Z0-9._-]/g, '_');
    const fileName = `xhermes-backup-v${safeVersion}.json`;
    const jsonStr = JSON.stringify(payload, null, 2);
    try {
      if (XHermesModule?.saveBackupJson) {
        const savedName = await XHermesModule.saveBackupJson(fileName, jsonStr);
        showToast(t('toast.backupExported', { file: savedName || fileName }));
        return;
      }
      await Share.share({
        message: jsonStr,
        title: fileName,
      });
    } catch (e: any) {
      if (e?.code === 'SAVE_CANCELLED') return;
      showNotice(t('notice.exportErrorTitle'), e?.message || t('notice.exportErrorMsg'), 'danger');
    }
  }, [appVersion.versionName, configsRef, dynamicLibrariesRef, scriptsRef, showNotice, showToast, t]);

  const handleImportBackup = useCallback(async () => {
    try {
      if (!XHermesModule?.pickBackupJson) {
        showNotice(t('common.error'), t('notice.filePickerUnsupported'), 'danger');
        return;
      }
      const raw = await XHermesModule.pickBackupJson();
      if (typeof raw !== 'string' || !raw.trim() || raw.includes('\u0000')) {
        showNotice(t('notice.invalidBackupTitle'), t('notice.corruptedBackupMsg'), 'danger');
        return;
      }
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object' || (!Array.isArray(parsed.configs) && !Array.isArray(parsed.scripts))) {
        showNotice(t('notice.invalidBackupTitle'), t('notice.invalidBackupMsg'), 'warning');
        return;
      }
      const incomingConfigs = Array.isArray(parsed.configs) ? (parsed.configs as any[]) : [];
      const incomingScripts = Array.isArray(parsed.scripts) ? (parsed.scripts as any[]) : [];

      if (scriptSaveTimerRef.current) {
        clearTimeout(scriptSaveTimerRef.current);
        scriptSaveTimerRef.current = null;
      }

      // Read refs AFTER await so remote mutations arriving while picker was open are preserved
      const mergedScripts = [...DEFAULT_SCRIPTS];
      for (const sc of scriptsRef.current) {
        if (!sc.id.startsWith('default-') && !mergedScripts.some(x => x.id === sc.id)) {
          mergedScripts.push(sc);
        }
      }
      let importedScripts = 0;
      for (const sc of incomingScripts) {
        if (typeof sc?.id !== 'string' || !sc.id.trim() || sc.id.startsWith('default-')) continue;
        if (typeof sc.name !== 'string' || typeof sc.code !== 'string') continue;
        const cleanScript: SavedScript = {
          id: sc.id.trim(),
          name: sc.name,
          code: sc.code,
          type: sc.type === 'post' ? 'post' : 'pre',
        };
        const idx = mergedScripts.findIndex(x => x.id === cleanScript.id);
        if (idx >= 0) mergedScripts[idx] = cleanScript;
        else mergedScripts.push(cleanScript);
        importedScripts++;
      }

      const mergedConfigs = [...configsRef.current];
      let importedConfigs = 0;
      for (let i = 0; i < incomingConfigs.length; i++) {
        const rawCfg = incomingConfigs[i];
        if (typeof rawCfg?.targetPackage !== 'string') continue;
        const targetPkg = rawCfg.targetPackage.trim();
        if (!targetPkg || targetPkg === '__xhermes_metadata__') continue;
        const pkgLower = targetPkg.toLowerCase();
        let safeId =
          typeof rawCfg.id === 'string' && rawCfg.id.trim() && rawCfg.id.trim() !== '__metadata__'
            ? rawCfg.id.trim()
            : `cfg-imp-${Date.now()}-${i}`;
        const idxByPkg = mergedConfigs.findIndex(
          c => c.targetPackage.trim().toLowerCase() === pkgLower,
        );
        if (idxByPkg >= 0) {
          mergedConfigs[idxByPkg] = { ...rawCfg, id: safeId, targetPackage: targetPkg };
        } else {
          if (mergedConfigs.some(c => c.id === safeId)) {
            safeId = `cfg-imp-${Date.now()}-${i}`;
          }
          mergedConfigs.push({ ...rawCfg, id: safeId, targetPackage: targetPkg });
        }
        importedConfigs++;
      }

      scriptsRef.current = mergedScripts;
      configsRef.current = mergedConfigs;
      setScripts(mergedScripts);
      setConfigs(mergedConfigs);
      await persistCurrentState({ configs: mergedConfigs, scripts: mergedScripts, fromRemote: true });
      showToast(t('toast.backupImported', { apps: importedConfigs, scripts: importedScripts }));
    } catch (e: any) {
      if (e?.code === 'PICK_CANCELLED') return;
      showNotice(t('notice.restoreErrorTitle'), e?.message || t('notice.restoreErrorMsg'), 'danger');
    }
  }, [configsRef, persistCurrentState, scriptSaveTimerRef, scriptsRef, setConfigs, setScripts, showNotice, showToast, t]);

  const resetAllData = useCallback(() => {
    setConfirmDialog({
      visible: true,
      title: t('dialog.factoryResetTitle'),
      subtitle: t('dialog.factoryResetSub'),
      message: t('dialog.factoryResetMsg'),
      confirmLabel: t('dialog.factoryResetConfirm'),
      cancelLabel: t('common.cancel'),
      tone: 'danger',
      onConfirm: async () => {
        if (scriptSaveTimerRef.current) {
          clearTimeout(scriptSaveTimerRef.current);
          scriptSaveTimerRef.current = null;
        }
        if (remoteSaveTimerRef.current) {
          clearTimeout(remoteSaveTimerRef.current);
          remoteSaveTimerRef.current = null;
        }
        if (configSaveTimerRef.current) {
          clearTimeout(configSaveTimerRef.current);
          configSaveTimerRef.current = null;
        }
        if (bundleOptSaveTimerRef.current) {
          clearTimeout(bundleOptSaveTimerRef.current);
          bundleOptSaveTimerRef.current = null;
        }

        for (const b of bundlesRef.current) {
          try {
            await XHermesModule?.deleteBundleFiles?.(b.id);
          } catch {}
        }
        for (const l of dynamicLibrariesRef.current) {
          try {
            await XHermesModule?.deleteDynamicLibraryFile?.(l.fileName);
          } catch {}
        }

        xhmpClientRef.current?.disconnect();
        try {
          await XHermesModule?.setDaemonRemoteEnabled?.(false);
        } catch {}

        const freshRemote = createDefaultRemoteSettings();
        configsRef.current = [];
        scriptsRef.current = DEFAULT_SCRIPTS;
        dynamicLibrariesRef.current = [];
        bundlesRef.current = [];
        remoteSettingsRef.current = freshRemote;

        setConfigs([]);
        setScripts(DEFAULT_SCRIPTS);
        setDynamicLibraries([]);
        setBundles([]);
        setRemoteSettings(freshRemote);
        setSelectedConfigId(null);
        setSelectedScriptId(null);
        setSelectedBundleDetailId(null);
        await persistCurrentState({
          configs: [],
          scripts: DEFAULT_SCRIPTS,
          remote: freshRemote,
          fromRemote: true,
          libraries: [],
          bundles: [],
        });
        showToast(t('toast.allDataReset'));
      },
    });
  }, [
    bundleOptSaveTimerRef,
    bundlesRef,
    configSaveTimerRef,
    configsRef,
    dynamicLibrariesRef,
    persistCurrentState,
    remoteSaveTimerRef,
    remoteSettingsRef,
    scriptSaveTimerRef,
    scriptsRef,
    setBundles,
    setConfigs,
    setConfirmDialog,
    setDynamicLibraries,
    setRemoteSettings,
    setSelectedBundleDetailId,
    setSelectedConfigId,
    setSelectedScriptId,
    setScripts,
    showToast,
    t,
    xhmpClientRef,
  ]);

  return {
    handleExportBackup,
    handleImportBackup,
    resetAllData,
  };
}
