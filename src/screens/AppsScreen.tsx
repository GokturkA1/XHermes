import React, { useContext } from 'react';
import { ActivityIndicator, ScrollView, Switch, Text, TextInput, TouchableOpacity, View } from 'react-native';
import { Divider, Pill, SettingRow } from '../components/UiPrimitives';
import { ICONS } from '../constants/defaults';
import { ThemeCtx } from '../theme/theme';
import {
  DynamicLibrary,
  FridaGadgetConfig,
  FridaGadgetMode,
  FridaGadgetSource,
  FridaReleaseInfo,
  InstalledApp,
  LibraryLoadStage,
  PackageConfig,
  SavedScript,
} from '../types/xhermes';

interface AppsScreenProps {
  installedApps: InstalledApp[];
  searchQuery: string;
  onChangeSearchQuery: (q: string) => void;
  filterRNOnly: boolean;
  onToggleFilterRNOnly: (v: boolean) => void;
  newPackageInput: string;
  onChangeNewPackageInput: (v: string) => void;
  onAddPackage: (pkg?: string) => void;
  configs: PackageConfig[];
  selectedConfigId: string | null;
  onSelectConfig: (id: string) => void;
  selectedConfig?: PackageConfig;
  hookedPackages: string[];
  shizukuReady: boolean;
  onRestartPackage: (pkg: string) => void;
  onDeletePackage: (id: string) => void;
  onUpdateConfigField: (field: keyof PackageConfig, value: any) => void;
  scripts: SavedScript[];
  dynamicLibraries: DynamicLibrary[];
  deviceAbi: string;
  onTogglePackageLibrary: (libId: string) => void;
  fridaReleases: FridaReleaseInfo[];
  fridaReleasesLoading: boolean;
  fridaDownloadingVersion: string | null;
  onFetchFridaReleases: () => void;
  onDownloadFridaGadget: (version: string, downloadUrl?: string) => void;
}

export const AppsScreen: React.FC<AppsScreenProps> = ({
  installedApps,
  searchQuery,
  onChangeSearchQuery,
  filterRNOnly,
  onToggleFilterRNOnly,
  newPackageInput,
  onChangeNewPackageInput,
  onAddPackage,
  configs,
  selectedConfigId,
  onSelectConfig,
  selectedConfig,
  hookedPackages,
  shizukuReady,
  onRestartPackage,
  onDeletePackage,
  onUpdateConfigField,
  scripts,
  dynamicLibraries,
  deviceAbi,
  onTogglePackageLibrary,
  fridaReleases,
  fridaReleasesLoading,
  fridaDownloadingVersion,
  onFetchFridaReleases,
  onDownloadFridaGadget,
}) => {
  const { C, s } = useContext(ThemeCtx);

  return (
    <ScrollView contentContainerStyle={s.scroll} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false}>
      {/* Search & Add */}
      <View style={s.card}>
        <Text style={s.cardTitle}>Uygulama Ekle</Text>
        <View style={s.searchBarWrap}>
          <TextInput
            style={s.searchBarInput}
            placeholder="Uygulama veya paket adı ara…"
            placeholderTextColor={C.outline}
            value={searchQuery}
            onChangeText={onChangeSearchQuery}
            autoCapitalize="none"
            autoCorrect={false}
          />
          {searchQuery.length > 0 && (
            <TouchableOpacity onPress={() => onChangeSearchQuery('')} style={s.searchClearBtn}>
              <Text style={s.searchClearText}>✕</Text>
            </TouchableOpacity>
          )}
        </View>

        <TouchableOpacity style={s.filterRow} onPress={() => onToggleFilterRNOnly(!filterRNOnly)} activeOpacity={0.7}>
          <Text style={s.filterText}>Sadece React Native uygulamalar</Text>
          <Switch
            value={filterRNOnly}
            onValueChange={onToggleFilterRNOnly}
            trackColor={{ false: C.outlineVar, true: C.primaryContainer }}
            thumbColor={filterRNOnly ? C.primary : C.outline}
          />
        </TouchableOpacity>

        <View style={s.appListContainer}>
          <ScrollView style={s.appListScroll} nestedScrollEnabled keyboardShouldPersistTaps="handled">
            {installedApps
              .filter(app => {
                const q = searchQuery.toLowerCase();
                const matchesSearch = app.label.toLowerCase().includes(q) || app.packageName.toLowerCase().includes(q);
                const matchesRN = filterRNOnly ? app.isReactNative : true;
                return matchesSearch && matchesRN;
              })
              .map(app => (
                <TouchableOpacity
                  key={app.packageName}
                  style={s.appItem}
                  activeOpacity={0.65}
                  onPress={() => onAddPackage(app.packageName)}
                >
                  <View style={{ flex: 1, marginRight: 10 }}>
                    <Text style={s.appLabel} numberOfLines={1}>{app.label}</Text>
                    <Text style={s.appPkg} numberOfLines={1}>{app.packageName}</Text>
                  </View>
                  {app.isReactNative && (
                    <View style={s.rnBadge}><Text style={s.rnBadgeText}>RN</Text></View>
                  )}
                </TouchableOpacity>
              ))}
          </ScrollView>
        </View>

        {/* Manual input */}
        <View style={s.addRow}>
          <TextInput
            style={[s.input, { flex: 1, marginBottom: 0, marginRight: 8 }]}
            placeholder="com.ornek.uygulama"
            placeholderTextColor={C.outline}
            value={newPackageInput}
            onChangeText={onChangeNewPackageInput}
            autoCapitalize="none"
            autoCorrect={false}
          />
          <TouchableOpacity style={s.btnPrimary} onPress={() => onAddPackage()} activeOpacity={0.75}>
            <Text style={s.btnPrimaryText}>Ekle</Text>
          </TouchableOpacity>
        </View>
      </View>

      {/* Configured packages */}
      <View style={s.card}>
        <Text style={s.cardTitle}>Kayıtlı Uygulamalar ({configs.length})</Text>
        {configs.length === 0 ? (
          <Text style={s.emptyText}>Henüz uygulama eklenmedi.</Text>
        ) : (
          configs.map(config => {
            const isHooked = hookedPackages.includes(config.targetPackage);
            return (
              <View key={config.id} style={[s.pkgItem, selectedConfigId === config.id && s.pkgItemActive]}>
                <TouchableOpacity style={s.pkgTouch} onPress={() => onSelectConfig(config.id)}>
                  <View style={[s.pkgDot, { backgroundColor: config.enabled ? C.success : C.outlineVar }]} />
                  <View style={{ flex: 1, marginRight: 8 }}>
                    <Text style={[s.pkgName, selectedConfigId === config.id && { color: C.primary }]} numberOfLines={1} ellipsizeMode="middle">
                      {config.targetPackage}
                    </Text>
                    <View style={{ flexDirection: 'row', marginTop: 4 }}>
                      {isHooked ? (
                        <View style={s.hookedBadge}><Text style={s.hookedBadgeText}>LSP ✓</Text></View>
                      ) : (
                        <View style={s.notHookedBadge}><Text style={s.notHookedBadgeText}>Kapsam Dışı</Text></View>
                      )}
                    </View>
                  </View>
                </TouchableOpacity>
                <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6, paddingRight: 10 }}>
                  <TouchableOpacity
                    style={[s.pkgIconBtn, { backgroundColor: C.surfaceHigh }, !shizukuReady && { opacity: 0.35 }]}
                    disabled={!shizukuReady}
                    onPress={() => onRestartPackage(config.targetPackage)}
                  >
                    <Text style={[s.pkgDelText, { color: C.primary, fontSize: 15 }]}>↻</Text>
                  </TouchableOpacity>
                  <TouchableOpacity
                    style={[s.pkgIconBtn, { backgroundColor: C.errorContainer }]}
                    onPress={() => onDeletePackage(config.id)}
                  >
                    <Text style={[s.pkgDelText, { fontSize: 13 }]}>{ICONS.remove}</Text>
                  </TouchableOpacity>
                </View>
              </View>
            );
          })
        )}
      </View>

      {/* Selected config detail */}
      {selectedConfig && (
        <View style={s.card}>
          <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, marginBottom: 4 }}>
            <Text style={[s.cardTitle, { flex: 1, marginBottom: 0 }]} numberOfLines={1} ellipsizeMode="middle">
              {selectedConfig.targetPackage}
            </Text>
            <TouchableOpacity
              style={[s.refreshBtn, { paddingVertical: 6, paddingHorizontal: 10 }, !shizukuReady && { opacity: 0.4 }]}
              disabled={!shizukuReady}
              onPress={() => onRestartPackage(selectedConfig.targetPackage)}
              activeOpacity={0.7}
            >
              <Text style={s.refreshBtnText}>↻ Yeniden Başlat</Text>
            </TouchableOpacity>
          </View>

          <SettingRow
            title="Enjeksiyonu Etkinleştir"
            description="Bu uygulama için tüm kancalamaları etkinleştirir."
            value={selectedConfig.enabled}
            onToggle={val => onUpdateConfigField('enabled', val)}
          />
          <Divider />
          <SettingRow
            title="Orijinal Bundle'ı Engelle"
            description="Uygulamanın kendi JS kodunun yüklenmesini engeller."
            value={selectedConfig.blockOriginalBundle}
            onToggle={val => onUpdateConfigField('blockOriginalBundle', val)}
          />
          <Divider />
          <SettingRow
            title="WebView Enjekte Et"
            description="React Native yerine tam ekran WebView yükler."
            value={selectedConfig.injectWebView && selectedConfig.blockOriginalBundle}
            onToggle={val => onUpdateConfigField('injectWebView', val)}
            disabled={!selectedConfig.blockOriginalBundle}
          />
          <Divider />
          <SettingRow
            title="Hollow Process (Agresif İçi Boş Süreç)"
            description="Uygulamanın TTI/Analitik sınıflarını ve ContentProvider'larını en ilk kapıda durdurarak tamamen içi boş bir kabuk yaratır."
            value={selectedConfig.hollowProcess || false}
            onToggle={val => onUpdateConfigField('hollowProcess', val)}
          />

          {selectedConfig.injectWebView && selectedConfig.blockOriginalBundle && (
            <>
              <View style={{ paddingHorizontal: 4, marginTop: 12 }}>
                <Text style={s.miniLabel}>WebView URL</Text>
                <TextInput
                  style={[s.input, { marginBottom: 0 }]}
                  placeholder="https://example.com"
                  placeholderTextColor={C.outline}
                  value={selectedConfig.webViewUrl}
                  onChangeText={val => onUpdateConfigField('webViewUrl', val)}
                  autoCapitalize="none"
                  autoCorrect={false}
                  keyboardType="url"
                />
              </View>
              <Divider />
              <SettingRow
                title="WebView Debugging"
                description="Chrome DevTools ile uzaktan hata ayıklamayı açar."
                value={selectedConfig.enableWebViewDebugging && selectedConfig.injectWebView}
                onToggle={val => onUpdateConfigField('enableWebViewDebugging', val)}
                disabled={!selectedConfig.injectWebView}
              />
            </>
          )}

          <Divider />

          {/* Pre Script assignment */}
          <View style={[selectedConfig.injectWebView && { opacity: 0.4 }]}>
            <SettingRow
              title="Öncül Script (Pre)"
              value={selectedConfig.preScriptEnabled && !selectedConfig.injectWebView}
              onToggle={val => onUpdateConfigField('preScriptEnabled', val)}
              disabled={selectedConfig.injectWebView}
            />
            <Text style={s.miniLabel}>Bağlı script seçin:</Text>
            <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
              {scripts.filter(sc => sc.type === 'pre').map(sc => (
                <Pill
                  key={sc.id}
                  label={sc.name}
                  selected={selectedConfig.preScriptId === sc.id}
                  onPress={() => onUpdateConfigField('preScriptId', sc.id)}
                  disabled={selectedConfig.injectWebView}
                />
              ))}
            </ScrollView>
          </View>

          <Divider />

          {/* Post Script assignment */}
          <View style={[selectedConfig.injectWebView && { opacity: 0.4 }]}>
            <SettingRow
              title="Ardıl Script (Post)"
              value={selectedConfig.postScriptEnabled && !selectedConfig.injectWebView}
              onToggle={val => onUpdateConfigField('postScriptEnabled', val)}
              disabled={selectedConfig.injectWebView}
            />
            <Text style={s.miniLabel}>Bağlı script seçin:</Text>
            <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
              {scripts.filter(sc => sc.type === 'post').map(sc => (
                <Pill
                  key={sc.id}
                  label={sc.name}
                  selected={selectedConfig.postScriptId === sc.id}
                  onPress={() => onUpdateConfigField('postScriptId', sc.id)}
                  disabled={selectedConfig.injectWebView}
                />
              ))}
            </ScrollView>
          </View>

          <Divider />

          {/* Dynamic Library Injection (.so) assignment */}
          <View>
            <SettingRow
              title="Dynamic Library Injection (.so)"
              description="Seçili native .so kütüphanelerini hedef sürece yükler ve Hermes globalThis.__XHermes köprüsüne bağlar."
              value={selectedConfig.dynamicLibrariesEnabled || false}
              onToggle={val => onUpdateConfigField('dynamicLibrariesEnabled', val)}
            />
            {selectedConfig.dynamicLibrariesEnabled && (
              <>
                <Text style={s.miniLabel}>
                  Enjekte edilecek .so kütüphaneleri ({(selectedConfig.dynamicLibraryIds || []).length} seçili • Cihaz ABI: {deviceAbi}):
                </Text>
                {dynamicLibraries.length === 0 ? (
                  <Text style={s.hintText}>
                    Henüz .so kütüphanesi eklenmedi. Scriptler sekmesinden veya VSCode uzantısından .so yükleyebilirsiniz.
                  </Text>
                ) : (
                  <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
                    {dynamicLibraries.map(lib => (
                      <Pill
                        key={lib.id}
                        label={`${lib.name} (${lib.loadStage})`}
                        selected={(selectedConfig.dynamicLibraryIds || []).includes(lib.id)}
                        onPress={() => onTogglePackageLibrary(lib.id)}
                      />
                    ))}
                  </ScrollView>
                )}
              </>
            )}
          </View>

          <Divider />

          {/* Frida Gadget Ready Mode */}
          {(() => {
            const autoGadgetLib = dynamicLibraries.find(
              l =>
                l.name.toLowerCase().includes('frida') ||
                l.fileName.toLowerCase().includes('frida') ||
                l.name.toLowerCase().includes('gadget'),
            );
            const fg: FridaGadgetConfig = {
              enabled: false,
              source: 'official',
              officialVersion: undefined,
              libraryId: autoGadgetLib?.id || null,
              mode: 'listen',
              address: '127.0.0.1',
              port: 27042,
              scriptCode: "console.log('[XHermes] Frida Gadget script active');",
              loadStage: 'early',
              ...(selectedConfig.fridaGadget || {}),
            };
            const activeSource: FridaGadgetSource = fg.source === 'custom' ? 'custom' : 'official';
            const updateFg = (patch: Partial<FridaGadgetConfig>) => {
              onUpdateConfigField('fridaGadget', { ...fg, ...patch });
            };
            const boundLib = dynamicLibraries.find(l => l.id === fg.libraryId);
            const previewConfig =
              fg.mode === 'script'
                ? { interaction: { type: 'script', path: '.../xhermes_libs/frida-gadget-script.js' } }
                : {
                    interaction: {
                      type: 'listen',
                      address: fg.address || '127.0.0.1',
                      port: Number(fg.port) || 27042,
                      on_port_conflict: 'fail',
                      on_load: fg.mode === 'wait' ? 'wait' : 'resume',
                    },
                  };

            return (
              <View>
                <SettingRow
                  title="Frida Gadget Hazır Modu"
                  description="Resmi Frida GitHub sürümünü otomatik indirir veya özel .so seçer; libfrida-gadget.config.so dosyasını otomatik üretip hedef sürece enjekte eder."
                  value={fg.enabled}
                  onToggle={val => {
                    updateFg({ enabled: val });
                    if (val && activeSource === 'official' && fridaReleases.length === 0 && !fridaReleasesLoading) {
                      onFetchFridaReleases();
                    }
                  }}
                />
                {fg.enabled && (
                  <View style={{ marginTop: 8 }}>
                    <Text style={s.miniLabel}>Frida Gadget Kaynağı</Text>
                    <View style={{ flexDirection: 'row', flexWrap: 'wrap', marginBottom: 8 }}>
                      <Pill
                        label="GitHub (Resmi Otomatik)"
                        selected={activeSource === 'official'}
                        onPress={() => {
                          updateFg({ source: 'official' });
                          if (fridaReleases.length === 0 && !fridaReleasesLoading) {
                            onFetchFridaReleases();
                          }
                        }}
                      />
                      <Pill
                        label="Custom Frida (.so)"
                        selected={activeSource === 'custom'}
                        onPress={() => updateFg({ source: 'custom' })}
                      />
                    </View>

                    {activeSource === 'official' ? (
                      <View style={{ marginBottom: 8 }}>
                        <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginBottom: 6 }}>
                          <Text style={[s.miniLabel, { marginBottom: 0 }]}>
                            Resmi Frida Sürümü ({deviceAbi})
                          </Text>
                          <TouchableOpacity
                            style={[s.refreshBtn, { paddingVertical: 4, paddingHorizontal: 10 }]}
                            disabled={fridaReleasesLoading}
                            onPress={onFetchFridaReleases}
                          >
                            <Text style={[s.refreshBtnText, { fontSize: 11 }]}>
                              {fridaReleasesLoading ? 'Yükleniyor…' : '↻ Sürümleri Getir'}
                            </Text>
                          </TouchableOpacity>
                        </View>

                        {boundLib ? (
                          <Text style={[s.hintText, { color: C.success, marginBottom: 6 }]}>
                            ✓ Seçili: {boundLib.name} ({boundLib.sizeBytes ? `${(boundLib.sizeBytes / (1024 * 1024)).toFixed(1)} MB` : 'hazır'})
                          </Text>
                        ) : (
                          <Text style={[s.hintText, { color: C.warning, marginBottom: 6 }]}>
                            Henüz resmi Frida Gadget indirilmedi. Aşağıdan bir sürüm seçip indirin.
                          </Text>
                        )}

                        {fridaDownloadingVersion && (
                          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8, marginBottom: 8, padding: 8, borderRadius: 10, backgroundColor: C.surfaceHigh }}>
                            <ActivityIndicator size="small" color={C.primary} />
                            <Text style={{ fontSize: 12, color: C.onSurface }}>
                              Frida Gadget v{fridaDownloadingVersion} ({deviceAbi}) indiriliyor ve .xz açılıyor…
                            </Text>
                          </View>
                        )}

                        {fridaReleases.length > 0 ? (
                          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
                            {fridaReleases.map(rel => {
                              const expectedId = `frida-official-${rel.version}-${deviceAbi}`;
                              const existingLib = dynamicLibraries.find(l => l.id === expectedId);
                              const isSelected = fg.libraryId === expectedId;
                              return (
                                <Pill
                                  key={rel.version}
                                  label={existingLib ? `✓ v${rel.version}` : `↓ v${rel.version}`}
                                  selected={isSelected}
                                  disabled={Boolean(fridaDownloadingVersion)}
                                  onPress={() => {
                                    if (existingLib) {
                                      updateFg({ source: 'official', officialVersion: rel.version, libraryId: existingLib.id });
                                    } else {
                                      onDownloadFridaGadget(rel.version, rel.downloadUrl);
                                    }
                                  }}
                                />
                              );
                            })}
                          </ScrollView>
                        ) : (
                          !fridaReleasesLoading && (
                            <Text style={s.hintText}>
                              frida/frida GitHub sürümlerini listelemek için "Sürümleri Getir" butonuna dokunun.
                            </Text>
                          )
                        )}
                      </View>
                    ) : (
                      <View style={{ marginBottom: 8 }}>
                        <Text style={s.miniLabel}>Custom Frida .so Kütüphanesi</Text>
                        {dynamicLibraries.length === 0 ? (
                          <Text style={[s.hintText, { color: C.warning, marginBottom: 8 }]}>
                            Henüz .so kütüphanesi yok. Önce Scriptler sekmesinden {deviceAbi} için özel libfrida-gadget.so dosyasını ekleyin.
                          </Text>
                        ) : (
                          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
                            {dynamicLibraries.map(lib => (
                              <Pill
                                key={lib.id}
                                label={lib.name}
                                selected={fg.libraryId === lib.id}
                                onPress={() => updateFg({ source: 'custom', libraryId: lib.id })}
                              />
                            ))}
                          </ScrollView>
                        )}
                      </View>
                    )}

                    <Text style={[s.miniLabel, { marginTop: 8 }]}>Etkileşim Modu (libfrida-gadget.config.so)</Text>
                    <View style={{ flexDirection: 'row', flexWrap: 'wrap', marginBottom: 8 }}>
                      {(
                        [
                          { id: 'listen', label: 'Listen (Resume)' },
                          { id: 'wait', label: 'Wait-on-Load' },
                          { id: 'script', label: 'Script Modu' },
                        ] as { id: FridaGadgetMode; label: string }[]
                      ).map(m => (
                        <Pill
                          key={m.id}
                          label={m.label}
                          selected={fg.mode === m.id}
                          onPress={() => updateFg({ mode: m.id })}
                        />
                      ))}
                    </View>

                    {fg.mode !== 'script' ? (
                      <View style={{ flexDirection: 'row', gap: 8, marginBottom: 8 }}>
                        <View style={{ flex: 2 }}>
                          <Text style={s.miniLabel}>Adres</Text>
                          <TextInput
                            style={[s.input, { marginBottom: 0 }]}
                            placeholder="127.0.0.1"
                            placeholderTextColor={C.outline}
                            value={fg.address}
                            onChangeText={val => updateFg({ address: val })}
                            autoCapitalize="none"
                            autoCorrect={false}
                          />
                        </View>
                        <View style={{ flex: 1 }}>
                          <Text style={s.miniLabel}>Port</Text>
                          <TextInput
                            style={[s.input, { marginBottom: 0 }]}
                            placeholder="27042"
                            placeholderTextColor={C.outline}
                            value={String(fg.port || 27042)}
                            onChangeText={val => {
                              const n = parseInt(val.replace(/[^0-9]/g, ''), 10);
                              updateFg({ port: Number.isFinite(n) ? n : 27042 });
                            }}
                            keyboardType="numeric"
                          />
                        </View>
                      </View>
                    ) : (
                      <View style={{ marginBottom: 8 }}>
                        <Text style={s.miniLabel}>Frida Gadget Script (JS)</Text>
                        <TextInput
                          style={[s.input, { minHeight: 84, textAlignVertical: 'top', fontFamily: 'monospace', fontSize: 12 }]}
                          multiline
                          placeholder="console.log('[Frida] Ready');"
                          placeholderTextColor={C.outline}
                          value={fg.scriptCode}
                          onChangeText={val => updateFg({ scriptCode: val })}
                          autoCapitalize="none"
                          autoCorrect={false}
                        />
                      </View>
                    )}

                    <Text style={s.miniLabel}>Yükleme Aşaması</Text>
                    <View style={{ flexDirection: 'row', flexWrap: 'wrap', marginBottom: 8 }}>
                      {(['early', 'before_bundle', 'after_bundle'] as LibraryLoadStage[]).map(st => (
                        <Pill
                          key={st}
                          label={st}
                          selected={fg.loadStage === st}
                          onPress={() => updateFg({ loadStage: st })}
                        />
                      ))}
                    </View>

                    <Text style={[s.miniLabel, { marginBottom: 4 }]}>Üretilecek Config Önizleme</Text>
                    <View style={{ backgroundColor: C.surfaceHigh, borderRadius: 10, padding: 10 }}>
                      <Text style={{ fontFamily: 'monospace', fontSize: 11, color: C.onSurfaceVar }}>
                        {JSON.stringify(previewConfig, null, 2)}
                      </Text>
                    </View>
                  </View>
                )}
              </View>
            );
          })()}
        </View>
      )}
    </ScrollView>
  );
};
