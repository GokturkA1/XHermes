import React, { useContext } from 'react';
import { ScrollView, Switch, Text, TextInput, TouchableOpacity, View } from 'react-native';
import { Divider, Pill, SettingRow } from '../components/UiPrimitives';
import { ICONS } from '../constants/defaults';
import { ThemeCtx } from '../theme/theme';
import {
  DynamicLibrary,
  InstalledApp,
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
        </View>
      )}
    </ScrollView>
  );
};
