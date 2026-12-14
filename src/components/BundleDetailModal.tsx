import React, { useContext } from 'react';
import {
  Modal,
  Platform,
  SafeAreaView,
  ScrollView,
  StatusBar,
  Text,
  TextInput,
  TouchableOpacity,
  View,
} from 'react-native';
import { Pill, SettingRow } from './UiPrimitives';
import { useI18n } from '../i18n';
import { ThemeCtx } from '../theme/theme';
import { DynamicLibrary, InstalledBundle } from '../types/xhermes';

interface BundleDetailModalProps {
  bundle: InstalledBundle | null;
  shizukuReady: boolean;
  onClose: () => void;
  onToggleEnabled: (bundle: InstalledBundle, enabled: boolean) => void;
  onUpdateOptions: (bundle: InstalledBundle, nextValues: Record<string, any>) => void;
  onRestartPackage: (pkg: string) => void;
  onDeleteBundle: (bundle: InstalledBundle) => void;
  onInspectLibrarySymbols: (lib: DynamicLibrary) => void;
}

export const BundleDetailModal: React.FC<BundleDetailModalProps> = ({
  bundle,
  shizukuReady,
  onClose,
  onToggleEnabled,
  onUpdateOptions,
  onRestartPackage,
  onDeleteBundle,
  onInspectLibrarySymbols,
}) => {
  const { C, s } = useContext(ThemeCtx);
  const { t } = useI18n();

  return (
    <Modal visible={Boolean(bundle)} animationType="slide" onRequestClose={onClose}>
      {bundle && (
        <SafeAreaView style={s.root}>
          <View
            style={[
              s.topBar,
              {
                paddingTop: Math.max(
                  12,
                  (Platform.OS === 'android' ? StatusBar.currentHeight || 0 : 8) + 8,
                ),
                alignItems: 'center',
              },
            ]}
          >
            <View style={{ flex: 1, minWidth: 0, marginRight: 12 }}>
              <Text style={[s.topBarTitle, { fontSize: 19 }]} numberOfLines={1} ellipsizeMode="tail">
                {bundle.name}
              </Text>
              <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6, marginTop: 4 }}>
                <View style={s.versionChip}>
                  <Text style={s.versionChipText}>v{bundle.version}</Text>
                </View>
                <Text
                  style={{ fontSize: 11, color: C.onSurfaceVar, flexShrink: 1 }}
                  numberOfLines={1}
                  ellipsizeMode="middle"
                >
                  {bundle.targetPackage}
                </Text>
              </View>
            </View>
            <TouchableOpacity style={s.refreshBtn} onPress={onClose} activeOpacity={0.75}>
              <Text style={s.refreshBtnText}>{t('bundle.closeBtn')}</Text>
            </TouchableOpacity>
          </View>

          <ScrollView contentContainerStyle={s.scroll} showsVerticalScrollIndicator={false}>
            {/* Action bar */}
            <View style={[s.card, { flexDirection: 'row', gap: 8, flexWrap: 'wrap', alignItems: 'center' }]}>
              <TouchableOpacity
                style={[s.btnPrimary, { flex: 1 }]}
                onPress={() => onToggleEnabled(bundle, !bundle.enabled)}
              >
                <Text style={s.btnPrimaryText}>
                  {bundle.enabled ? t('bundle.activeDisable') : t('bundle.inactiveEnable')}
                </Text>
              </TouchableOpacity>
              <TouchableOpacity
                style={[s.refreshBtn, { paddingVertical: 11, paddingHorizontal: 14 }, !shizukuReady && { opacity: 0.4 }]}
                disabled={!shizukuReady}
                onPress={() => onRestartPackage(bundle.targetPackage)}
              >
                <Text style={s.refreshBtnText}>{t('apps.restart')}</Text>
              </TouchableOpacity>
              <TouchableOpacity
                style={[s.btnDangerCompact, { paddingVertical: 11 }]}
                onPress={() => {
                  onClose();
                  onDeleteBundle(bundle);
                }}
              >
                <Text style={s.btnDangerText}>{t('bundle.remove')}</Text>
              </TouchableOpacity>
            </View>

            {/* Bundle User Options (manifest.options) */}
            {bundle.optionsSchema && bundle.optionsSchema.length > 0 && (
              <View style={s.card}>
                <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
                  <Text style={[s.cardTitle, { marginBottom: 0 }]}>{t('bundle.optionsTitle', { count: bundle.optionsSchema.length })}</Text>
                  <TouchableOpacity
                    style={s.refreshBtn}
                    onPress={() => {
                      const defaults: Record<string, any> = {};
                      bundle.optionsSchema?.forEach(opt => {
                        defaults[opt.key] = opt.default ?? (opt.type === 'boolean' ? false : opt.type === 'number' ? 0 : '');
                      });
                      onUpdateOptions(bundle, defaults);
                    }}
                  >
                    <Text style={s.refreshBtnText}>{t('common.reset')}</Text>
                  </TouchableOpacity>
                </View>
                {bundle.optionsSchema.map(opt => {
                  const curVal =
                    bundle.optionValues && opt.key in bundle.optionValues
                      ? bundle.optionValues[opt.key]
                      : opt.default;
                  const setOpt = (val: any) =>
                    onUpdateOptions(bundle, { ...(bundle.optionValues || {}), [opt.key]: val });

                  if (opt.type === 'boolean') {
                    return (
                      <SettingRow
                        key={opt.key}
                        title={opt.label}
                        description={opt.description}
                        value={Boolean(curVal)}
                        onToggle={val => setOpt(val)}
                      />
                    );
                  }
                  if (opt.type === 'select') {
                    return (
                      <View key={opt.key} style={{ marginTop: 10 }}>
                        <Text style={s.miniLabel}>{opt.label}</Text>
                        {!!opt.description && <Text style={[s.cardDesc, { marginBottom: 6 }]}>{opt.description}</Text>}
                        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6 }}>
                          {(opt.choices || []).map(ch => (
                            <Pill
                              key={ch}
                              label={ch}
                              selected={String(curVal ?? '') === ch}
                              onPress={() => setOpt(ch)}
                            />
                          ))}
                        </View>
                      </View>
                    );
                  }
                  return (
                    <View key={opt.key} style={{ marginTop: 10 }}>
                      <Text style={s.miniLabel}>{opt.label}</Text>
                      {!!opt.description && <Text style={[s.cardDesc, { marginBottom: 6 }]}>{opt.description}</Text>}
                      <TextInput
                        style={s.input}
                        value={String(curVal ?? '')}
                        keyboardType={opt.type === 'number' ? 'numeric' : 'default'}
                        placeholderTextColor={C.outline}
                        onChangeText={txt => setOpt(opt.type === 'number' ? Number(txt) || 0 : txt)}
                        autoCapitalize="none"
                        autoCorrect={false}
                      />
                    </View>
                  );
                })}
              </View>
            )}

            {/* Metadata */}
            <View style={s.card}>
              <Text style={s.cardTitle}>{t('bundle.infoTitle')}</Text>
              <View style={s.aboutRow}><Text style={s.aboutLabel}>ID</Text><Text style={s.aboutValue}>{bundle.id}</Text></View>
              <View style={s.aboutRow}><Text style={s.aboutLabel}>{t('bundle.targetPackage')}</Text><Text style={s.aboutValue}>{bundle.targetPackage}</Text></View>
              <View style={s.aboutRow}><Text style={s.aboutLabel}>{t('bundle.author')}</Text><Text style={s.aboutValue}>{bundle.author || '—'}</Text></View>
              <View style={s.aboutRow}>
                <Text style={s.aboutLabel}>{t('bundle.installedAt')}</Text>
                <Text style={s.aboutValue}>
                  {bundle.installedAt ? new Date(bundle.installedAt).toLocaleString() : '—'}
                </Text>
              </View>
              {!!bundle.description && (
                <Text style={[s.cardDesc, { marginTop: 10, marginBottom: 0 }]}>{bundle.description}</Text>
              )}
            </View>

            {/* Target Settings */}
            <View style={s.card}>
              <Text style={s.cardTitle}>{t('bundle.targetSettingsTitle')}</Text>
              {[
                [t('apps.blockOriginalBundle'), Boolean(bundle.settings?.blockOriginalBundle)],
                [t('apps.injectWebView'), Boolean(bundle.settings?.injectWebView)],
                ['WebView Debugging', Boolean(bundle.settings?.enableWebViewDebugging)],
                ['Hollow Process', Boolean(bundle.settings?.hollowProcess)],
              ].map(([label, on], idx, arr) => (
                <View
                  key={String(label)}
                  style={[
                    s.aboutRow,
                    idx === arr.length - 1 && !bundle.settings?.webViewUrl && { borderBottomWidth: 0 },
                  ]}
                >
                  <Text style={s.aboutLabel}>{String(label)}</Text>
                  <Text style={[s.aboutValue, { color: on ? C.success : C.outline }]}>
                    {on ? t('common.enabled') : t('common.disabled')}
                  </Text>
                </View>
              ))}
              {!!bundle.settings?.webViewUrl && (
                <View style={[s.aboutRow, { borderBottomWidth: 0 }]}>
                  <Text style={s.aboutLabel}>WebView URL</Text>
                  <Text style={s.aboutValue}>{bundle.settings.webViewUrl}</Text>
                </View>
              )}
            </View>

            {/* Embedded Libraries */}
            <View style={s.card}>
              <Text style={s.cardTitle}>{t('bundle.embeddedLibsTitle', { count: bundle.libraries.length })}</Text>
              {bundle.libraries.length === 0 ? (
                <Text style={s.cardDesc}>{t('bundle.noEmbeddedLibs')}</Text>
              ) : (
                bundle.libraries.map((bl, idx) => (
                  <View
                    key={`${bl.fileName}-${idx}`}
                    style={[s.aboutRow, { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 10 }]}
                  >
                    <View style={{ flex: 1, minWidth: 0, gap: 3 }}>
                      <Text style={{ color: C.onSurface, fontWeight: '700', fontSize: 13 }} numberOfLines={1}>
                        {bl.name}
                      </Text>
                      <Text style={{ color: C.primary, fontSize: 11 }}>
                        {bl.loadStage} · ABI: {bl.abi}
                        {bl.sizeBytes ? ` · ${(bl.sizeBytes / 1024).toFixed(1)} KB` : ''}
                      </Text>
                      {!!bl.sha256 && (
                        <Text
                          style={{ color: C.onSurfaceVar, fontSize: 10, fontFamily: 'monospace' }}
                          numberOfLines={1}
                          ellipsizeMode="middle"
                        >
                          SHA256: {bl.sha256}
                        </Text>
                      )}
                    </View>
                    <TouchableOpacity
                      style={[s.refreshBtn, { paddingVertical: 6, paddingHorizontal: 10 }]}
                      onPress={() => onInspectLibrarySymbols(bl)}
                      activeOpacity={0.75}
                    >
                      <Text style={[s.refreshBtnText, { fontSize: 11.5 }]}>{t('scripts.symbols')}</Text>
                    </TouchableOpacity>
                  </View>
                ))
              )}
            </View>

            {/* Pre-Script Preview */}
            {!!bundle.preScript && (
              <View style={s.card}>
                <Text style={s.cardTitle}>{t('bundle.prePreview')}</Text>
                <ScrollView
                  horizontal
                  style={{ backgroundColor: C.surfaceLowest, borderRadius: 10, padding: 10, maxHeight: 220 }}
                >
                  <Text style={{ fontFamily: 'monospace', fontSize: 11, color: C.onSurface }}>
                    {bundle.preScript}
                  </Text>
                </ScrollView>
              </View>
            )}

            {/* Post-Script Preview */}
            {!!bundle.postScript && (
              <View style={s.card}>
                <Text style={s.cardTitle}>{t('bundle.postPreview')}</Text>
                <ScrollView
                  horizontal
                  style={{ backgroundColor: C.surfaceLowest, borderRadius: 10, padding: 10, maxHeight: 220 }}
                >
                  <Text style={{ fontFamily: 'monospace', fontSize: 11, color: C.onSurface }}>
                    {bundle.postScript}
                  </Text>
                </ScrollView>
              </View>
            )}
          </ScrollView>
        </SafeAreaView>
      )}
    </Modal>
  );
};
