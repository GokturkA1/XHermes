import React, { useContext } from 'react';
import { Platform, ScrollView, Switch, Text, TouchableOpacity, View } from 'react-native';
import { ICONS } from '../constants/defaults';
import { ThemeCtx } from '../theme/theme';
import { InstalledBundle } from '../types/xhermes';

interface ModulesScreenProps {
  bundles: InstalledBundle[];
  shizukuReady: boolean;
  onPickAndInstallBundle: () => void;
  onOpenBundleDetail: (bundle: InstalledBundle) => void;
  onToggleBundle: (id: string, enabled: boolean) => void;
  onRestartPackage: (pkg: string) => void;
  onDeleteBundle: (bundle: InstalledBundle) => void;
}

export const ModulesScreen: React.FC<ModulesScreenProps> = ({
  bundles,
  shizukuReady,
  onPickAndInstallBundle,
  onOpenBundleDetail,
  onToggleBundle,
  onRestartPackage,
  onDeleteBundle,
}) => {
  const { C, s } = useContext(ThemeCtx);

  return (
    <ScrollView contentContainerStyle={s.scroll} showsVerticalScrollIndicator={false}>
      <View style={s.card}>
        <Text style={s.cardTitle}>Modüller ({bundles.length})</Text>
        <Text style={s.cardDesc}>
          ZIP / .xhermes paketleri yükleyin. Her paket kendi manifest.json, hedef kapsam, Pre/Post betik ve .so kütüphanelerini mevcut manuel ayarlarınızla çakışmadan birleştirir.
        </Text>
        <TouchableOpacity
          style={[s.btnPrimary, { marginTop: 10, alignSelf: 'stretch' }]}
          onPress={onPickAndInstallBundle}
        >
          <Text style={s.btnPrimaryText}>Paket Yükle (.zip / .xhermes)</Text>
        </TouchableOpacity>
      </View>

      {bundles.length === 0 ? (
        <View style={s.card}>
          <Text style={[s.cardDesc, { textAlign: 'center', marginBottom: 0 }]}>
            Henüz kurulu modül paketi yok. Cihazdan dosya seçebilir veya XHermes-VSCode / Web Studio üzerinden uzaktan kurabilirsiniz.
          </Text>
        </View>
      ) : (
        bundles.map(b => (
          <TouchableOpacity
            key={b.id}
            activeOpacity={0.85}
            onPress={() => onOpenBundleDetail(b)}
            style={[s.card, b.enabled && { borderColor: C.primaryDim }]}
          >
            <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' }}>
              <View style={{ flex: 1, marginRight: 12 }}>
                <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
                  <View style={[s.pkgDot, { marginRight: 0, backgroundColor: b.enabled ? C.success : C.outlineVar }]} />
                  <Text style={[s.cardTitle, { marginBottom: 0, flexShrink: 1 }]} numberOfLines={1}>{b.name}</Text>
                </View>
                <Text style={{ color: C.primary, fontSize: 11, fontWeight: '600', marginTop: 4 }} numberOfLines={1}>
                  v{b.version}{b.author ? ` · ${b.author}` : ''}
                </Text>
                <Text
                  style={{
                    color: C.onSurfaceVar,
                    fontSize: 11,
                    fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace',
                    marginTop: 2,
                  }}
                  numberOfLines={1}
                  ellipsizeMode="middle"
                >
                  {b.targetPackage}
                </Text>
              </View>
              <Switch
                value={b.enabled}
                onValueChange={val => onToggleBundle(b.id, val)}
                trackColor={{ false: C.outlineVar, true: C.primaryContainer }}
                thumbColor={b.enabled ? C.primary : C.outline}
              />
            </View>
            {!!b.description && (
              <Text style={[s.cardDesc, { marginTop: 10, marginBottom: 6 }]}>{b.description}</Text>
            )}
            <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6, marginTop: 8 }}>
              {!!b.preScript && (
                <View style={[s.metaChip, { backgroundColor: C.primaryContainer }]}>
                  <Text style={[s.metaChipText, { color: C.onPrimaryContainer }]}>Pre-Script</Text>
                </View>
              )}
              {!!b.postScript && (
                <View style={[s.metaChip, { backgroundColor: C.primaryContainer }]}>
                  <Text style={[s.metaChipText, { color: C.onPrimaryContainer }]}>Post-Script</Text>
                </View>
              )}
              {b.libraries.length > 0 && (
                <View style={[s.metaChip, { backgroundColor: C.successContainer }]}>
                  <Text style={[s.metaChipText, { color: C.success }]}>{b.libraries.length} .so</Text>
                </View>
              )}
              {b.settings?.blockOriginalBundle && (
                <View style={[s.metaChip, { backgroundColor: C.warningContainer }]}>
                  <Text style={[s.metaChipText, { color: C.warning }]}>Block</Text>
                </View>
              )}
              {b.settings?.injectWebView && (
                <View style={[s.metaChip, { backgroundColor: C.surfaceHigh }]}>
                  <Text style={[s.metaChipText, { color: C.onSurface }]}>WebView</Text>
                </View>
              )}
              {b.settings?.hollowProcess && (
                <View style={[s.metaChip, { backgroundColor: C.tertiaryContainer }]}>
                  <Text style={[s.metaChipText, { color: C.tertiary }]}>Hollow</Text>
                </View>
              )}
            </View>
            <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8, marginTop: 12 }}>
              <TouchableOpacity
                style={[s.refreshBtn, { flex: 1, alignItems: 'center', paddingVertical: 9 }]}
                onPress={() => onOpenBundleDetail(b)}
                activeOpacity={0.75}
              >
                <Text style={s.refreshBtnText}>Detaylar ›</Text>
              </TouchableOpacity>
              <TouchableOpacity
                style={[s.pkgIconBtn, { backgroundColor: C.surfaceHigh }, !shizukuReady && { opacity: 0.35 }]}
                disabled={!shizukuReady}
                onPress={() => onRestartPackage(b.targetPackage)}
                activeOpacity={0.75}
              >
                <Text style={[s.pkgDelText, { color: C.primary, fontSize: 15 }]}>↻</Text>
              </TouchableOpacity>
              <TouchableOpacity
                style={[s.pkgIconBtn, { backgroundColor: C.errorContainer }]}
                onPress={() => onDeleteBundle(b)}
                activeOpacity={0.75}
              >
                <Text style={[s.pkgDelText, { fontSize: 13 }]}>{ICONS.remove}</Text>
              </TouchableOpacity>
            </View>
          </TouchableOpacity>
        ))
      )}
    </ScrollView>
  );
};
