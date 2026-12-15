import { MutableRefObject, useEffect, useRef } from 'react';
import { NativeModules } from 'react-native';
import { DEFAULT_SCRIPTS } from '../constants/defaults';
import { XhmpDeviceClient } from '../remote/xhmpClient';
import {
  AppVersionInfo,
  DynamicLibrary,
  InstalledApp,
  InstalledBundle,
  ModuleStatusDetail,
  PackageConfig,
  RemoteConnectionState,
  RemoteSettings,
  SavedScript,
  ShizukuStatus,
} from '../types/xhermes';

const { XHermesModule } = NativeModules;

export interface UseXhmpRemoteOptions {
  clientRef: MutableRefObject<XhmpDeviceClient | null>;
  configsRef: MutableRefObject<PackageConfig[]>;
  scriptsRef: MutableRefObject<SavedScript[]>;
  remoteSettingsRef: MutableRefObject<RemoteSettings>;
  dynamicLibrariesRef: MutableRefObject<DynamicLibrary[]>;
  bundlesRef: MutableRefObject<InstalledBundle[]>;
  isActiveRef: MutableRefObject<boolean>;
  moduleStatusRef: MutableRefObject<ModuleStatusDetail>;
  appVersionRef: MutableRefObject<AppVersionInfo>;
  deviceAbiRef: MutableRefObject<string>;
  installedAppsRef: MutableRefObject<InstalledApp[]>;
  hookedPackagesRef: MutableRefObject<string[]>;
  shizukuStatusRef: MutableRefObject<ShizukuStatus>;
  setConfigs: (next: PackageConfig[]) => void;
  setScripts: (next: SavedScript[]) => void;
  setDynamicLibraries: (next: DynamicLibrary[]) => void;
  setBundles: (next: InstalledBundle[]) => void;
  setLogStreaming: (streaming: boolean) => void;
  setRemoteState: (state: RemoteConnectionState) => void;
  setRemoteError: (err: string | null) => void;
  saveStateToNative: (
    configs: PackageConfig[],
    scripts: SavedScript[],
    remote?: RemoteSettings,
    fromRemote?: boolean,
    libraries?: DynamicLibrary[],
    bundles?: InstalledBundle[],
  ) => Promise<void>;
  showToast: (msg: string) => void;
  t: (key: string, params?: Record<string, string | number>) => string;
}

export function useXhmpRemote(opts: UseXhmpRemoteOptions) {
  const optsRef = useRef(opts);
  optsRef.current = opts;

  useEffect(() => {
    const client = new XhmpDeviceClient(
      {
        getScripts: () => optsRef.current.scriptsRef.current,
        upsertScript: async (script: SavedScript) => {
          const o = optsRef.current;
          const current = o.scriptsRef.current;
          const exists = current.some(sc => sc.id === script.id);
          const updated = exists
            ? current.map(sc => (sc.id === script.id ? { ...sc, ...script } : sc))
            : [...current, script];
          o.setScripts(updated);
          await o.saveStateToNative(o.configsRef.current, updated, o.remoteSettingsRef.current, true);
          o.showToast(o.t('toast.remoteScriptSynced', { name: script.name }));
          return script;
        },
        deleteScript: async (id: string) => {
          if (id.startsWith('default-')) return false;
          const o = optsRef.current;
          const filteredScripts = o.scriptsRef.current.filter(sc => sc.id !== id);
          const updatedConfigs = o.configsRef.current.map(c => ({
            ...c,
            preScriptId: c.preScriptId === id ? null : c.preScriptId,
            postScriptId: c.postScriptId === id ? null : c.postScriptId,
          }));
          o.setScripts(filteredScripts);
          o.setConfigs(updatedConfigs);
          await o.saveStateToNative(updatedConfigs, filteredScripts, o.remoteSettingsRef.current, true);
          return true;
        },
        getConfigs: () => optsRef.current.configsRef.current,
        upsertConfig: async (config: PackageConfig) => {
          const o = optsRef.current;
          const current = o.configsRef.current;
          const exists = current.some(c => c.id === config.id);
          const updated = exists
            ? current.map(c => (c.id === config.id ? { ...c, ...config } : c))
            : [...current, config];
          o.setConfigs(updated);
          await o.saveStateToNative(updated, o.scriptsRef.current, o.remoteSettingsRef.current, true);
          o.showToast(o.t('toast.remoteConfigUpdated', { pkg: config.targetPackage }));
          return config;
        },
        deleteConfig: async (id: string) => {
          const o = optsRef.current;
          const filtered = o.configsRef.current.filter(c => c.id !== id);
          o.setConfigs(filtered);
          await o.saveStateToNative(filtered, o.scriptsRef.current, o.remoteSettingsRef.current, true);
          return true;
        },
        toggleConfig: async (id: string, field: keyof PackageConfig, value: boolean) => {
          const o = optsRef.current;
          let matched: PackageConfig | null = null;
          const updated = o.configsRef.current.map(c => {
            if (c.id === id) {
              matched = { ...c, [field]: value };
              return matched;
            }
            return c;
          });
          if (!matched) return null;
          o.setConfigs(updated);
          await o.saveStateToNative(updated, o.scriptsRef.current, o.remoteSettingsRef.current, true);
          return matched;
        },
        getLibraries: () => optsRef.current.dynamicLibrariesRef.current,
        getLibrarySymbols: async (fileName: string) => {
          if (!XHermesModule?.listLibrarySymbols) {
            throw new Error('Native listLibrarySymbols unsupported');
          }
          const resJson = await XHermesModule.listLibrarySymbols(fileName);
          return JSON.parse(resJson);
        },
        uploadLibrary: async (lib: DynamicLibrary, base64Data: string) => {
          if (!XHermesModule?.saveDynamicLibrary) {
            throw new Error('Native saveDynamicLibrary unsupported');
          }
          const o = optsRef.current;
          const fileName = lib.fileName || `${lib.id}.so`;
          const resJson = await XHermesModule.saveDynamicLibrary(fileName, base64Data);
          const meta = JSON.parse(resJson);
          const storedLib: DynamicLibrary = {
            ...lib,
            fileName: meta.fileName,
            sizeBytes: meta.sizeBytes,
            sha256: meta.sha256,
          };
          const current = o.dynamicLibrariesRef.current;
          const exists = current.some(l => l.id === storedLib.id);
          const updated = exists
            ? current.map(l => (l.id === storedLib.id ? storedLib : l))
            : [...current, storedLib];
          o.setDynamicLibraries(updated);
          await o.saveStateToNative(
            o.configsRef.current,
            o.scriptsRef.current,
            o.remoteSettingsRef.current,
            true,
            updated,
          );
          o.showToast(o.t('toast.remoteLibUploaded', { name: storedLib.name }));
          return storedLib;
        },
        upsertLibrary: async (lib: DynamicLibrary) => {
          const o = optsRef.current;
          const current = o.dynamicLibrariesRef.current;
          const exists = current.some(l => l.id === lib.id);
          const updated = exists
            ? current.map(l => (l.id === lib.id ? { ...l, ...lib } : l))
            : [...current, lib];
          o.setDynamicLibraries(updated);
          await o.saveStateToNative(
            o.configsRef.current,
            o.scriptsRef.current,
            o.remoteSettingsRef.current,
            true,
            updated,
          );
          return lib;
        },
        deleteLibrary: async (id: string) => {
          const o = optsRef.current;
          const target = o.dynamicLibrariesRef.current.find(l => l.id === id);
          if (target?.fileName && XHermesModule?.deleteDynamicLibraryFile) {
            try {
              await XHermesModule.deleteDynamicLibraryFile(target.fileName);
            } catch {}
          }
          const filteredLibs = o.dynamicLibrariesRef.current.filter(l => l.id !== id);
          const updatedConfigs = o.configsRef.current.map(c => ({
            ...c,
            dynamicLibraryIds: (c.dynamicLibraryIds || []).filter(lid => lid !== id),
          }));
          o.setDynamicLibraries(filteredLibs);
          o.setConfigs(updatedConfigs);
          await o.saveStateToNative(
            updatedConfigs,
            o.scriptsRef.current,
            o.remoteSettingsRef.current,
            true,
            filteredLibs,
            o.bundlesRef.current,
          );
          return true;
        },
        getBundles: () => optsRef.current.bundlesRef.current,
        installBundle: async (base64Data: string) => {
          if (!XHermesModule?.installBundleFromBase64) {
            throw new Error('Native bundle installer unsupported');
          }
          const o = optsRef.current;
          const resJson = await XHermesModule.installBundleFromBase64(base64Data);
          const installedRaw: InstalledBundle = JSON.parse(resJson);
          const current = o.bundlesRef.current;
          const prevBundle = current.find(b => b.id === installedRaw.id);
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
            ? current.map(b => (b.id === installed.id ? installed : b))
            : [...current, installed];
          o.setBundles(updated);
          await o.saveStateToNative(
            o.configsRef.current,
            o.scriptsRef.current,
            o.remoteSettingsRef.current,
            true,
            o.dynamicLibrariesRef.current,
            updated,
          );
          o.showToast(o.t('toast.remoteBundleInstalled', { name: installed.name }));
          return installed;
        },
        toggleBundle: async (id: string, enabled: boolean) => {
          const o = optsRef.current;
          let matched: InstalledBundle | null = null;
          const updated = o.bundlesRef.current.map(b => {
            if (b.id === id) {
              matched = { ...b, enabled };
              return matched;
            }
            return b;
          });
          if (!matched) return null;
          o.setBundles(updated);
          await o.saveStateToNative(
            o.configsRef.current,
            o.scriptsRef.current,
            o.remoteSettingsRef.current,
            true,
            o.dynamicLibrariesRef.current,
            updated,
          );
          return matched;
        },
        setBundleOptions: async (id: string, optionValues: Record<string, any>) => {
          const o = optsRef.current;
          let matched: InstalledBundle | null = null;
          const updated = o.bundlesRef.current.map(b => {
            if (b.id === id) {
              matched = { ...b, optionValues: { ...(b.optionValues || {}), ...optionValues } };
              return matched;
            }
            return b;
          });
          if (!matched) return null;
          o.setBundles(updated);
          await o.saveStateToNative(
            o.configsRef.current,
            o.scriptsRef.current,
            o.remoteSettingsRef.current,
            true,
            o.dynamicLibrariesRef.current,
            updated,
          );
          return matched;
        },
        deleteBundle: async (id: string) => {
          const o = optsRef.current;
          if (XHermesModule?.deleteBundleFiles) {
            try {
              await XHermesModule.deleteBundleFiles(id);
            } catch {}
          }
          const filtered = o.bundlesRef.current.filter(b => b.id !== id);
          o.setBundles(filtered);
          await o.saveStateToNative(
            o.configsRef.current,
            o.scriptsRef.current,
            o.remoteSettingsRef.current,
            true,
            o.dynamicLibrariesRef.current,
            filtered,
          );
          return true;
        },
        getDeviceAbi: () => optsRef.current.deviceAbiRef.current,
        getInstalledApps: async () => optsRef.current.installedAppsRef.current,
        getHookedPackages: async () => optsRef.current.hookedPackagesRef.current,
        restartApp: async (packageName: string) => {
          if (!XHermesModule?.restartPackage) {
            throw new Error('Native restartPackage unsupported');
          }
          const raw = await XHermesModule.restartPackage(packageName);
          return JSON.parse(raw);
        },
        forceStopApp: async (packageName: string) => {
          if (!XHermesModule?.forceStopPackage) {
            throw new Error('Native forceStopPackage unsupported');
          }
          const raw = await XHermesModule.forceStopPackage(packageName);
          return JSON.parse(raw);
        },
        getFridaStatus: async () => {
          const o = optsRef.current;
          const gadgetLib = o.dynamicLibrariesRef.current.find(
            l => l.fileName.toLowerCase().includes('frida') || l.name.toLowerCase().includes('frida'),
          );
          const configuredPackages = o.configsRef.current
            .filter(c => Boolean(c.fridaGadget))
            .map(c => ({
              packageName: c.targetPackage,
              enabled: Boolean(c.fridaGadget?.enabled),
              mode: c.fridaGadget?.mode ?? 'listen',
              host: (c.fridaGadget as any)?.host ?? (c.fridaGadget as any)?.address ?? '127.0.0.1',
              port: c.fridaGadget?.port ?? 27042,
            }));
          return {
            installed: Boolean(gadgetLib),
            abi: o.deviceAbiRef.current,
            libraryId: gadgetLib?.id ?? null,
            fileName: gadgetLib?.fileName ?? null,
            sizeBytes: gadgetLib?.sizeBytes ?? 0,
            configuredPackages,
          };
        },
        configureFrida: async (packageName: string, fridaCfg: Record<string, unknown>) => {
          const o = optsRef.current;
          const existing = o.configsRef.current.find(c => c.targetPackage === packageName);
          let nextConfigs: PackageConfig[];
          let target: PackageConfig;
          if (existing) {
            target = { ...existing, fridaGadget: fridaCfg as any };
            nextConfigs = o.configsRef.current.map(c => (c.id === existing.id ? target : c));
          } else {
            target = {
              id: `cfg-${Date.now()}`,
              targetPackage: packageName,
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
              fridaGadget: fridaCfg as any,
            };
            nextConfigs = [...o.configsRef.current, target];
          }
          o.setConfigs(nextConfigs);
          await o.saveStateToNative(
            nextConfigs,
            o.scriptsRef.current,
            o.remoteSettingsRef.current,
            true,
            o.dynamicLibrariesRef.current,
            o.bundlesRef.current,
          );
          return { ok: true, config: target };
        },
        evalInTargetApp: async (packageName: string, code: string, timeoutMs = 10000) => {
          if (!XHermesModule?.evalInTargetApp) {
            throw new Error('Native evalInTargetApp unsupported');
          }
          const raw = await XHermesModule.evalInTargetApp(packageName, code, timeoutMs);
          return JSON.parse(raw);
        },
        startLogStream: async (packageFilter?: string) => {
          if (!XHermesModule?.startLogStream) {
            throw new Error('Native startLogStream unsupported');
          }
          const ok = await XHermesModule.startLogStream(packageFilter ?? null);
          optsRef.current.setLogStreaming(Boolean(ok));
          return Boolean(ok);
        },
        stopLogStream: async () => {
          if (XHermesModule?.stopLogStream) {
            await XHermesModule.stopLogStream();
          }
          optsRef.current.setLogStreaming(false);
          return true;
        },
        getRecentLogs: async (limit = 100) => {
          if (!XHermesModule?.getRecentLogs) return [];
          const raw = await XHermesModule.getRecentLogs(limit);
          return JSON.parse(raw);
        },
        exportBackup: async () => ({
          schemaVersion: 1,
          appVersion: optsRef.current.appVersionRef.current.versionName,
          exportedAt: new Date().toISOString(),
          configs: optsRef.current.configsRef.current,
          scripts: optsRef.current.scriptsRef.current.filter(sc => !sc.id.startsWith('default-')),
          librariesMeta: optsRef.current.dynamicLibrariesRef.current,
        }),
        importBackup: async (payload: Record<string, unknown>) => {
          const o = optsRef.current;
          const incomingConfigs = Array.isArray(payload.configs)
            ? (payload.configs as PackageConfig[])
            : [];
          const incomingScripts = Array.isArray(payload.scripts)
            ? (payload.scripts as SavedScript[])
            : [];

          const mergedScripts = [...DEFAULT_SCRIPTS];
          for (const sc of o.scriptsRef.current) {
            if (!sc.id.startsWith('default-') && !mergedScripts.some(x => x.id === sc.id)) {
              mergedScripts.push(sc);
            }
          }
          for (const sc of incomingScripts) {
            if (!sc?.id || sc.id.startsWith('default-')) continue;
            const idx = mergedScripts.findIndex(x => x.id === sc.id);
            if (idx >= 0) mergedScripts[idx] = sc;
            else mergedScripts.push(sc);
          }

          const mergedConfigs = [...o.configsRef.current];
          for (const cfg of incomingConfigs) {
            if (!cfg?.targetPackage) continue;
            const idx = mergedConfigs.findIndex(
              c => c.id === cfg.id || c.targetPackage === cfg.targetPackage,
            );
            if (idx >= 0) mergedConfigs[idx] = cfg;
            else mergedConfigs.push(cfg);
          }

          o.setScripts(mergedScripts);
          o.setConfigs(mergedConfigs);
          await o.saveStateToNative(
            mergedConfigs,
            mergedScripts,
            o.remoteSettingsRef.current,
            true,
            o.dynamicLibrariesRef.current,
            o.bundlesRef.current,
          );
          o.showToast(
            o.t('toast.backupImported', {
              apps: incomingConfigs.length,
              scripts: incomingScripts.length,
            }),
          );
          return {
            ok: true,
            configsCount: incomingConfigs.length,
            scriptsCount: incomingScripts.length,
          };
        },
        getModuleStatus: () => ({
          moduleActive: optsRef.current.isActiveRef.current,
          appVersion: optsRef.current.appVersionRef.current.versionName,
          activationMethod: optsRef.current.moduleStatusRef.current.method,
          frameworkInfo: optsRef.current.moduleStatusRef.current.frameworkInfo,
          shizukuAvailable: optsRef.current.shizukuStatusRef.current.available,
          shizukuGranted: optsRef.current.shizukuStatusRef.current.granted,
          shizukuMode: optsRef.current.shizukuStatusRef.current.mode,
        }),
      },
      (state, err) => {
        optsRef.current.setRemoteState(state);
        optsRef.current.setRemoteError(err ?? null);
      },
    );
    opts.clientRef.current = client;
    return () => {
      client.disconnect();
      opts.clientRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
}
