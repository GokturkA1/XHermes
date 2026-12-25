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
  logStreamingRef: MutableRefObject<boolean>;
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
  const mutationQueueRef = useRef<Promise<unknown>>(Promise.resolve());

  useEffect(() => {
    const enqueueMutation = <T,>(fn: () => Promise<T>): Promise<T> => {
      const next = mutationQueueRef.current.then(fn, fn);
      mutationQueueRef.current = next.catch(() => undefined);
      return next;
    };

    const client = new XhmpDeviceClient(
      {
        getScripts: () => optsRef.current.scriptsRef.current,
        upsertScript: async (script: SavedScript) => {
          const o = optsRef.current;
          const current = o.scriptsRef.current;
          const existing = current.find(sc => sc.id === script.id);
          const merged: SavedScript = existing ? { ...existing, ...script } : script;
          const updated = existing
            ? current.map(sc => (sc.id === script.id ? merged : sc))
            : [...current, merged];
          o.scriptsRef.current = updated;
          o.setScripts(updated);
          await o.saveStateToNative(o.configsRef.current, updated, o.remoteSettingsRef.current, true);
          o.showToast(o.t('toast.remoteScriptSynced', { name: merged.name }));
          return merged;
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
          o.scriptsRef.current = filteredScripts;
          o.configsRef.current = updatedConfigs;
          o.setScripts(filteredScripts);
          o.setConfigs(updatedConfigs);
          await o.saveStateToNative(updatedConfigs, filteredScripts, o.remoteSettingsRef.current, true);
          return true;
        },
        getConfigs: () => optsRef.current.configsRef.current,
        upsertConfig: async (config: PackageConfig) => {
          const o = optsRef.current;
          const current = o.configsRef.current;
          const existing = current.find(c => c.id === config.id);
          const merged: PackageConfig = existing ? { ...existing, ...config } : config;
          const updated = existing
            ? current.map(c => (c.id === config.id ? merged : c))
            : [...current, merged];
          o.configsRef.current = updated;
          o.setConfigs(updated);
          await o.saveStateToNative(updated, o.scriptsRef.current, o.remoteSettingsRef.current, true);
          o.showToast(o.t('toast.remoteConfigUpdated', { pkg: merged.targetPackage }));
          return merged;
        },
        deleteConfig: async (id: string) => {
          const o = optsRef.current;
          const filtered = o.configsRef.current.filter(c => c.id !== id);
          o.configsRef.current = filtered;
          o.setConfigs(filtered);
          await o.saveStateToNative(filtered, o.scriptsRef.current, o.remoteSettingsRef.current, true);
          return true;
        },
        toggleConfig: async (id: string, field: keyof PackageConfig, value: boolean) => {
          const o = optsRef.current;
          let matched: PackageConfig | null = null;
          const updated = o.configsRef.current.map(c => {
            if (c.id === id) {
              const next: PackageConfig = { ...c, [field]: value };
              if (field === 'injectWebView' && value) {
                next.blockOriginalBundle = true;
              } else if (field === 'blockOriginalBundle' && !value) {
                next.injectWebView = false;
              }
              matched = next;
              return next;
            }
            return c;
          });
          if (!matched) return null;
          o.configsRef.current = updated;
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
        uploadLibrary: (lib: DynamicLibrary, base64Data: string) =>
          enqueueMutation(async () => {
            if (!XHermesModule?.saveDynamicLibrary) {
              throw new Error('Native saveDynamicLibrary unsupported');
            }
            const o = optsRef.current;
            const requestedId = typeof lib.id === 'string' && lib.id.trim() ? lib.id.trim() : `lib_${Date.now()}`;
            const rawFileName = lib.fileName || `${requestedId}.so`;
            const resJson = await XHermesModule.saveDynamicLibrary(rawFileName, base64Data);
            const meta = JSON.parse(resJson);
            const storedFileName = String(meta.fileName || rawFileName);
            const fileNameLower = storedFileName.toLowerCase();

            const current = o.dynamicLibrariesRef.current;
            const matchedExisting = current.find(
              l => l.id === requestedId || String(l.fileName || '').toLowerCase() === fileNameLower,
            );
            const canonicalId = matchedExisting?.id || requestedId;

            const storedLib: DynamicLibrary = {
              ...(matchedExisting || {}),
              ...lib,
              id: canonicalId,
              fileName: storedFileName,
              sourcePath: meta.path || lib.sourcePath || '',
              sizeBytes: meta.sizeBytes,
              sha256: meta.sha256,
            };

            // Deduplicate by both id and fileName so repeated/double uploads never create duplicates
            let inserted = false;
            const updated: DynamicLibrary[] = [];
            for (const entry of current) {
              const isSame =
                entry.id === canonicalId ||
                entry.id === requestedId ||
                String(entry.fileName || '').toLowerCase() === fileNameLower;
              if (isSame) {
                if (!inserted) {
                  updated.push(storedLib);
                  inserted = true;
                }
              } else {
                updated.push(entry);
              }
            }
            if (!inserted) updated.push(storedLib);

            o.dynamicLibrariesRef.current = updated;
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
          }),
        upsertLibrary: (lib: DynamicLibrary) =>
          enqueueMutation(async () => {
            const o = optsRef.current;
            const current = o.dynamicLibrariesRef.current;
            const existing = current.find(l => l.id === lib.id);
            const merged: DynamicLibrary = existing ? { ...existing, ...lib } : lib;
            const updated = existing
              ? current.map(l => (l.id === lib.id ? merged : l))
              : [...current, merged];
            o.dynamicLibrariesRef.current = updated;
            o.setDynamicLibraries(updated);
            await o.saveStateToNative(
              o.configsRef.current,
              o.scriptsRef.current,
              o.remoteSettingsRef.current,
              true,
              updated,
            );
            return merged;
          }),
        deleteLibrary: (id: string) =>
          enqueueMutation(async () => {
            const o = optsRef.current;
            const current = o.dynamicLibrariesRef.current;
            const target = current.find(l => l.id === id);
            const filteredLibs = current.filter(l => l.id !== id);
            const targetFileLower = String(target?.fileName || '').toLowerCase();
            const stillReferenced =
              targetFileLower.length > 0 &&
              filteredLibs.some(l => String(l.fileName || '').toLowerCase() === targetFileLower);

            if (target?.fileName && !stillReferenced && XHermesModule?.deleteDynamicLibraryFile) {
              try {
                await XHermesModule.deleteDynamicLibraryFile(target.fileName);
              } catch {}
            }
            const updatedConfigs = o.configsRef.current.map(c => ({
              ...c,
              dynamicLibraryIds: (c.dynamicLibraryIds || []).filter(lid => lid !== id),
              fridaGadget:
                c.fridaGadget && c.fridaGadget.libraryId === id
                  ? { ...c.fridaGadget, libraryId: null }
                  : c.fridaGadget,
            }));
            o.dynamicLibrariesRef.current = filteredLibs;
            o.configsRef.current = updatedConfigs;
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
          }),
        getBundles: () => optsRef.current.bundlesRef.current,
        installBundle: (base64Data: string) =>
          enqueueMutation(async () => {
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
            // Replace first matching id and drop any historical duplicates with the same id
            let inserted = false;
            const updated: InstalledBundle[] = [];
            for (const b of current) {
              if (b.id === installed.id) {
                if (!inserted) {
                  updated.push(installed);
                  inserted = true;
                }
              } else {
                updated.push(b);
              }
            }
            if (!inserted) updated.push(installed);
            o.bundlesRef.current = updated;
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
          }),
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
          o.bundlesRef.current = updated;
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
          o.bundlesRef.current = updated;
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
        deleteBundle: (id: string) =>
          enqueueMutation(async () => {
            const o = optsRef.current;
            const filtered = o.bundlesRef.current.filter(b => b.id !== id);
            if (XHermesModule?.deleteBundleFiles) {
              try {
                await XHermesModule.deleteBundleFiles(id);
              } catch {}
            }
            o.bundlesRef.current = filtered;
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
          }),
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
            l =>
              l.enabled &&
              (l.fileName.toLowerCase().includes('frida') ||
                l.name.toLowerCase().includes('frida') ||
                l.name.toLowerCase().includes('gadget')),
          );
          const configuredPackages = o.configsRef.current
            .filter(c => Boolean(c.fridaGadget))
            .map(c => {
              const addr =
                (c.fridaGadget as any)?.address ??
                (c.fridaGadget as any)?.host ??
                '127.0.0.1';
              return {
                packageName: c.targetPackage,
                enabled: Boolean(c.fridaGadget?.enabled),
                mode: c.fridaGadget?.mode ?? 'listen',
                host: addr,
                address: addr,
                port: c.fridaGadget?.port ?? 27042,
              };
            });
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
          const pkgLower = packageName.trim().toLowerCase();
          if (!pkgLower || pkgLower === '__xhermes_metadata__') {
            throw new Error('Invalid packageName for frida.configure');
          }
          const existing = o.configsRef.current.find(
            c => c.targetPackage.trim().toLowerCase() === pkgLower,
          );
          const incomingAddr =
            (typeof fridaCfg.address === 'string' && fridaCfg.address.trim()) ||
            (typeof fridaCfg.host === 'string' && fridaCfg.host.trim()) ||
            undefined;
          const mergedFrida: any = {
            ...(existing?.fridaGadget || {}),
            ...fridaCfg,
          };
          const resolvedAddr =
            incomingAddr ||
            (typeof mergedFrida.address === 'string' && mergedFrida.address.trim()) ||
            (typeof mergedFrida.host === 'string' && mergedFrida.host.trim()) ||
            '127.0.0.1';
          mergedFrida.address = resolvedAddr;
          mergedFrida.host = resolvedAddr;

          let nextConfigs: PackageConfig[];
          let target: PackageConfig;
          if (existing) {
            target = { ...existing, fridaGadget: mergedFrida };
            nextConfigs = o.configsRef.current.map(c => (c.id === existing.id ? target : c));
          } else {
            target = {
              id: `cfg-${Date.now()}`,
              targetPackage: packageName.trim(),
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
              fridaGadget: mergedFrida,
            };
            nextConfigs = [...o.configsRef.current, target];
          }
          o.configsRef.current = nextConfigs;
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
          optsRef.current.clientRef.current?.notify('logs.status', { streaming: Boolean(ok) });
          return Boolean(ok);
        },
        stopLogStream: async () => {
          if (XHermesModule?.stopLogStream) {
            await XHermesModule.stopLogStream();
          }
          optsRef.current.setLogStreaming(false);
          optsRef.current.clientRef.current?.notify('logs.status', { streaming: false });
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
            ? (payload.configs as any[])
            : [];
          const incomingScripts = Array.isArray(payload.scripts)
            ? (payload.scripts as any[])
            : [];

          const mergedScripts = [...DEFAULT_SCRIPTS];
          for (const sc of o.scriptsRef.current) {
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

          const mergedConfigs = [...o.configsRef.current];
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

          o.scriptsRef.current = mergedScripts;
          o.configsRef.current = mergedConfigs;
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
              apps: importedConfigs,
              scripts: importedScripts,
            }),
          );
          return {
            ok: true,
            configsCount: importedConfigs,
            scriptsCount: importedScripts,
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
          logStreaming: optsRef.current.logStreamingRef.current,
        }),
      },
      (state, err) => {
        optsRef.current.setRemoteState(state);
        optsRef.current.setRemoteError(err ?? null);
      },
    );
    opts.clientRef.current = client;
    return () => {
      client.disconnect(true);
      // eslint-disable-next-line react-hooks/exhaustive-deps
      opts.clientRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
}
