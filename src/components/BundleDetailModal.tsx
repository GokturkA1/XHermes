import React, { useContext, useEffect, useState } from 'react';
import {
  KeyboardAvoidingView,
  Modal,
  Platform,
  ScrollView,
  Text,
  TextInput,
  TouchableOpacity,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { FadeSlideView } from './AnimatedViews';
import { Pill, SettingRow } from './UiPrimitives';
import { KEYBOARD_AVOIDING_BEHAVIOR } from '../hooks/useKeyboardState';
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
  const insets = useSafeAreaInsets();
  const [numDrafts, setNumDrafts] = useState<Record<string, string>>({});

  useEffect(() => {
    setNumDrafts({});
  }, [bundle?.id]);

  const monoFont = Platform.select({ android: 'monospace', ios: 'Menlo', default: 'monospace' });

  return (
    <Modal visible={Boolean(bundle)} statusBarTranslucent animationType="slide" onRequestClose={onClose}>
      {bundle && (
        <FadeSlideView transitionKey={bundle.id} direction="up" distance={10} duration={180} style={s.root}>
          <View
            style={[
              s.topBar,
              {
                paddingTop: Math.max(12, insets.top + 8),
                paddingLeft: 18 + insets.left,
                paddingRight: 18 + insets.right,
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

          <KeyboardAvoidingView
            behavior={KEYBOARD_AVOIDING_BEHAVIOR}
            style={{ flex: 1 }}
          >
            <ScrollView
              contentContainerStyle={[s.scroll, { paddingBottom: Math.max(24, insets.bottom + 16) }]}
              keyboardShouldPersistTaps="handled"
              showsVerticalScrollIndicator={false}
            >
              {/* Action bar */}
              <View style={[s.card, { gap: 8 }]}>
                <TouchableOpacity
                  style={[s.btnPrimary, { alignSelf: 'stretch' }]}
                  onPress={() => onToggleEnabled(bundle, !bundle.enabled)}
                >
                  <Text style={s.btnPrimaryText} numberOfLines={1}>
                    {bundle.enabled ? t('bundle.activeDisable') : t('bundle.inactiveEnable')}
                  </Text>
                </TouchableOpacity>
                <View style={{ flexDirection: 'row', gap: 8 }}>
                  <TouchableOpacity
                    style={[
                      s.refreshBtn,
                      { flex: 1, paddingVertical: 11, paddingHorizontal: 14, alignItems: 'center' },
                      !shizukuReady && { opacity: 0.4 },
                    ]}
                    disabled={!shizukuReady}
                    onPress={() => onRestartPackage(bundle.targetPackage)}
                  >
                    <Text style={s.refreshBtnText} numberOfLines={1}>{t('apps.restart')}</Text>
                  </TouchableOpacity>
                  <TouchableOpacity
                    style={[s.btnDangerCompact, { flex: 1, paddingVertical: 11 }]}
                    onPress={() => {
                      onClose();
                      onDeleteBundle(bundle);
                    }}
                  >
                    <Text style={s.btnDangerText} numberOfLines={1}>{t('bundle.remove')}</Text>
                  </TouchableOpacity>
                </View>
              </View>

            {/* Bundle User Options (manifest.options) */}
            {bundle.optionsSchema && bundle.optionsSchema.length > 0 && (
              <View style={s.card}>
                <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
                  <Text style={[s.cardTitle, { marginBottom: 0, flex: 1, marginRight: 8 }]}>{t('bundle.optionsTitle', { count: bundle.optionsSchema.length })}</Text>
                  <TouchableOpacity
                    style={s.refreshBtn}
                    onPress={() => {
                      const defaults: Record<string, any> = {};
                      bundle.optionsSchema?.forEach(opt => {
                        defaults[opt.key] = opt.default ?? (opt.type === 'boolean' ? false : opt.type === 'number' ? 0 : '');
                      });
                      setNumDrafts({});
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
                        {Boolean(opt.description) && <Text style={[s.cardDesc, { marginBottom: 6 }]}>{opt.description}</Text>}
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
                  const isNum = opt.type === 'number';
                  const displayVal = isNum && opt.key in numDrafts ? numDrafts[opt.key] : String(curVal ?? '');
                  return (
                    <View key={opt.key} style={{ marginTop: 10 }}>
                      <Text style={s.miniLabel}>{opt.label}</Text>
                      {Boolean(opt.description) && <Text style={[s.cardDesc, { marginBottom: 6 }]}>{opt.description}</Text>}
                      <TextInput
                        style={s.input}
                        value={displayVal}
                        keyboardType={isNum ? 'numbers-and-punctuation' : 'default'}
                        placeholderTextColor={C.outline}
                        onChangeText={txt => {
                          if (!isNum) {
                            setOpt(txt);
                            return;
                          }
                          setNumDrafts(prev => ({ ...prev, [opt.key]: txt }));
                          const trimmed = txt.trim();
                          if (trimmed !== '' && trimmed !== '-' && trimmed !== '.' && trimmed !== '-.') {
                            const parsed = Number(trimmed);
                            if (Number.isFinite(parsed)) {
                              setOpt(parsed);
                            }
                          }
                        }}
                        onBlur={() => {
                          if (!isNum || !(opt.key in numDrafts)) return;
                          const trimmed = numDrafts[opt.key].trim();
                          const parsed = trimmed === '' ? Number(opt.default ?? 0) : Number(trimmed);
                          const finalNum = Number.isFinite(parsed) ? parsed : Number(opt.default ?? 0);
                          setOpt(finalNum);
                          setNumDrafts(prev => {
                            const next = { ...prev };
                            delete next[opt.key];
                            return next;
                          });
                        }}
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
              <View style={[s.aboutRow, !bundle.description && { borderBottomWidth: 0 }]}>
                <Text style={s.aboutLabel}>{t('bundle.installedAt')}</Text>
                <Text style={s.aboutValue}>
                  {bundle.installedAt ? new Date(bundle.installedAt).toLocaleString() : '—'}
                </Text>
              </View>
              {Boolean(bundle.description) && (
                <Text style={[s.cardDesc, { marginTop: 10, marginBottom: 0 }]}>{bundle.description}</Text>
              )}
            </View>

            {/* Target Settings */}
            <View style={s.card}>
              <Text style={s.cardTitle}>{t('bundle.targetSettingsTitle')}</Text>
              {[
                [t('apps.blockOriginalBundle'), Boolean(bundle.settings?.blockOriginalBundle)],
                [t('apps.injectWebView'), Boolean(bundle.settings?.injectWebView)],
                [t('apps.webviewDebugging'), Boolean(bundle.settings?.enableWebViewDebugging)],
                [t('apps.hollowProcess'), Boolean(bundle.settings?.hollowProcess)],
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
              {Boolean(bundle.settings?.webViewUrl) && (
                <View style={[s.aboutRow, { borderBottomWidth: 0 }]}>
                  <Text style={s.aboutLabel}>{t('apps.webviewUrl')}</Text>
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
                    style={[
                      s.aboutRow,
                      { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 10 },
                      idx === bundle.libraries.length - 1 && { borderBottomWidth: 0 },
                    ]}
                  >
                    <View style={{ flex: 1, minWidth: 0, gap: 3 }}>
                      <Text style={{ color: C.onSurface, fontWeight: '700', fontSize: 13 }} numberOfLines={1}>
                        {bl.name}
                      </Text>
                      <Text style={{ color: C.primary, fontSize: 11 }}>
                        {bl.loadStage} · ABI: {bl.abi}
                        {bl.sizeBytes ? ` · ${(bl.sizeBytes / 1024).toFixed(1)} KB` : ''}
                      </Text>
                      {Boolean(bl.sha256) && (
                        <Text
                          style={{ color: C.onSurfaceVar, fontSize: 10, fontFamily: monoFont }}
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
            {Boolean(bundle.preScript) && (
              <View style={s.card}>
                <Text style={s.cardTitle}>{t('bundle.prePreview')}</Text>
                <ScrollView
                  nestedScrollEnabled
                  style={{ backgroundColor: C.surfaceLowest, borderRadius: 10, maxHeight: 220 }}
                >
                  <ScrollView horizontal nestedScrollEnabled contentContainerStyle={{ padding: 10 }}>
                    <Text style={{ fontFamily: monoFont, fontSize: 11, color: C.onSurface }}>
                      {bundle.preScript}
                    </Text>
                  </ScrollView>
                </ScrollView>
              </View>
            )}

            {/* Post-Script Preview */}
            {Boolean(bundle.postScript) && (
              <View style={s.card}>
                <Text style={s.cardTitle}>{t('bundle.postPreview')}</Text>
                <ScrollView
                  nestedScrollEnabled
                  style={{ backgroundColor: C.surfaceLowest, borderRadius: 10, maxHeight: 220 }}
                >
                  <ScrollView horizontal nestedScrollEnabled contentContainerStyle={{ padding: 10 }}>
                    <Text style={{ fontFamily: monoFont, fontSize: 11, color: C.onSurface }}>
                      {bundle.postScript}
                    </Text>
                  </ScrollView>
                </ScrollView>
              </View>
            )}
            </ScrollView>
          </KeyboardAvoidingView>
        </FadeSlideView>
      )}
    </Modal>
  );
};
