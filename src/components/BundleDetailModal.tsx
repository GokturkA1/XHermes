import React, { useContext } from 'react';
import {
  Modal,
  Platform,
  SafeAreaView,
  ScrollView,
  StatusBar,
  Text,
  TouchableOpacity,
  View,
} from 'react-native';
import { ThemeCtx } from '../theme/theme';
import { InstalledBundle } from '../types/xhermes';

interface BundleDetailModalProps {
  bundle: InstalledBundle | null;
  shizukuReady: boolean;
  onClose: () => void;
  onToggleEnabled: (bundle: InstalledBundle, enabled: boolean) => void;
  onRestartPackage: (pkg: string) => void;
  onDeleteBundle: (bundle: InstalledBundle) => void;
}

export const BundleDetailModal: React.FC<BundleDetailModalProps> = ({
  bundle,
  shizukuReady,
  onClose,
  onToggleEnabled,
  onRestartPackage,
  onDeleteBundle,
}) => {
  const { C, s } = useContext(ThemeCtx);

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
              <Text style={s.refreshBtnText}>✕ Kapat</Text>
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
                  {bundle.enabled ? '● Aktif (Kapat)' : '○ Pasif (Aç)'}
                </Text>
              </TouchableOpacity>
              <TouchableOpacity
                style={[s.refreshBtn, { paddingVertical: 11, paddingHorizontal: 14 }, !shizukuReady && { opacity: 0.4 }]}
                disabled={!shizukuReady}
                onPress={() => onRestartPackage(bundle.targetPackage)}
              >
                <Text style={s.refreshBtnText}>↻ Yeniden Başlat</Text>
              </TouchableOpacity>
              <TouchableOpacity
                style={[s.btnDangerCompact, { paddingVertical: 11 }]}
                onPress={() => {
                  onClose();
                  onDeleteBundle(bundle);
                }}
              >
                <Text style={s.btnDangerText}>Kaldır</Text>
              </TouchableOpacity>
            </View>

            {/* Metadata */}
            <View style={s.card}>
              <Text style={s.cardTitle}>Modül Bilgileri</Text>
              <View style={s.aboutRow}><Text style={s.aboutLabel}>ID</Text><Text style={s.aboutValue}>{bundle.id}</Text></View>
              <View style={s.aboutRow}><Text style={s.aboutLabel}>Hedef Paket</Text><Text style={s.aboutValue}>{bundle.targetPackage}</Text></View>
              <View style={s.aboutRow}><Text style={s.aboutLabel}>Yazar</Text><Text style={s.aboutValue}>{bundle.author || '—'}</Text></View>
              <View style={s.aboutRow}>
                <Text style={s.aboutLabel}>Kurulum</Text>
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
              <Text style={s.cardTitle}>Hedef Uygulama Ayarları</Text>
              {[
                ['Orijinal Bundle Engelle', Boolean(bundle.settings?.blockOriginalBundle)],
                ['WebView Enjekte Et', Boolean(bundle.settings?.injectWebView)],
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
                    {on ? 'Açık' : 'Kapalı'}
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
              <Text style={s.cardTitle}>Gömülü Kütüphaneler ({bundle.libraries.length})</Text>
              {bundle.libraries.length === 0 ? (
                <Text style={s.cardDesc}>Bu modül .so kütüphanesi içermiyor.</Text>
              ) : (
                bundle.libraries.map((bl, idx) => (
                  <View
                    key={`${bl.fileName}-${idx}`}
                    style={[s.aboutRow, { flexDirection: 'column', alignItems: 'flex-start', gap: 3 }]}
                  >
                    <Text style={{ color: C.onSurface, fontWeight: '700', fontSize: 13 }}>{bl.name}</Text>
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
                ))
              )}
            </View>

            {/* Pre-Script Preview */}
            {!!bundle.preScript && (
              <View style={s.card}>
                <Text style={s.cardTitle}>Pre-Script Önizleme</Text>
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
                <Text style={s.cardTitle}>Post-Script Önizleme</Text>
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
