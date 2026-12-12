import React, { useContext } from 'react';
import { Animated, ScrollView, Text, TouchableOpacity, View } from 'react-native';
import { NavTabKey } from '../components/NavIcons';
import { ThemeCtx } from '../theme/theme';
import {
  InstalledBundle,
  ModuleStatusDetail,
  PackageConfig,
  SavedScript,
  ShizukuStatus,
} from '../types/xhermes';

interface HomeScreenProps {
  isActive: boolean;
  pulseAnim: Animated.Value;
  moduleStatus: ModuleStatusDetail;
  deviceAbi: string;
  shizukuStatus: ShizukuStatus;
  shizukuReady: boolean;
  logStreaming: boolean;
  configs: PackageConfig[];
  bundles: InstalledBundle[];
  scripts: SavedScript[];
  activeHookCount: number;
  activeBundleCount: number;
  onResetHookStatus: () => void;
  onOpenLogs: () => void;
  onRequestShizukuPermission: () => void;
  onRefreshShizukuStatus: () => void;
  onNavigateTab: (tab: NavTabKey) => void;
}

export const HomeScreen: React.FC<HomeScreenProps> = ({
  isActive,
  pulseAnim,
  moduleStatus,
  deviceAbi,
  shizukuStatus,
  shizukuReady,
  logStreaming,
  configs,
  bundles,
  scripts,
  activeHookCount,
  activeBundleCount,
  onResetHookStatus,
  onOpenLogs,
  onRequestShizukuPermission,
  onRefreshShizukuStatus,
  onNavigateTab,
}) => {
  const { C, s } = useContext(ThemeCtx);

  return (
    <ScrollView contentContainerStyle={s.scroll} showsVerticalScrollIndicator={false}>
      {/* Hero status card */}
      <View
        style={[
          s.heroCard,
          { borderColor: isActive ? 'rgba(168,218,181,0.32)' : 'rgba(242,184,181,0.28)' },
        ]}
      >
        <View style={s.heroTop}>
          <View style={s.heroIconWrap}>
            <Animated.View
              style={[
                s.heroPulse,
                { backgroundColor: isActive ? C.success : C.error, opacity: pulseAnim },
              ]}
            />
            <View style={[s.heroDot, { backgroundColor: isActive ? C.success : C.error }]} />
          </View>
          <View style={s.heroTextWrap}>
            <Text style={s.heroTitle}>{isActive ? 'Modül Çalışıyor' : 'Modül Pasif'}</Text>
            <Text style={s.heroVersion} numberOfLines={1}>
              {moduleStatus.frameworkInfo || 'libxposed API 101'} · {deviceAbi}
            </Text>
          </View>
        </View>
        <View style={s.heroActionsRow}>
          <View style={[s.statusBadge, { backgroundColor: isActive ? C.successContainer : C.errorContainer }]}>
            <Text style={[s.statusBadgeText, { color: isActive ? C.success : C.error }]}>
              {isActive
                ? moduleStatus.method === 'self-scope'
                  ? 'Self-Scope Doğrulandı'
                  : 'Fallback Aktif'
                : 'Framework Pasif'}
            </Text>
          </View>
          <TouchableOpacity style={s.refreshBtn} onPress={onResetHookStatus} activeOpacity={0.7}>
            <Text style={s.refreshBtnText}>↻ Kancaları Temizle</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[
              s.refreshBtn,
              logStreaming && { backgroundColor: C.primaryContainer, borderColor: C.primary },
            ]}
            onPress={onOpenLogs}
            activeOpacity={0.7}
          >
            <Text style={[s.refreshBtnText, logStreaming && { color: C.onPrimaryContainer }]}>
              {logStreaming ? '● Canlı Loglar' : 'Canlı Loglar ›'}
            </Text>
          </TouchableOpacity>
        </View>
        {!isActive && (
          <Text style={s.heroHint}>
            Modülün çalışması için Vector / LSPosed / LSPatch yöneticisinde XHermes etkinleştirilmelidir.
          </Text>
        )}
      </View>

      {/* Shizuku / Sui Indicator Card */}
      <View
        style={[
          s.card,
          {
            borderColor: shizukuReady
              ? C.successContainer
              : shizukuStatus.available
                ? C.warningContainer
                : C.outlineVar,
          },
        ]}
      >
        <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 10, flex: 1 }}>
            <View
              style={[
                s.heroDot,
                {
                  width: 10,
                  height: 10,
                  borderRadius: 5,
                  backgroundColor: shizukuReady
                    ? C.success
                    : shizukuStatus.available
                      ? C.warning
                      : C.outline,
                },
              ]}
            />
            <View style={{ flex: 1 }}>
              <Text style={{ fontSize: 14, fontWeight: '700', color: C.onSurface }}>
                {shizukuReady
                  ? shizukuStatus.isSui
                    ? 'Sui Aktif'
                    : 'Shizuku Aktif'
                  : shizukuStatus.available
                    ? 'Shizuku / Sui İzni Gerekli'
                    : 'Shizuku / Sui Bağlı Değil'}
              </Text>
              <Text style={{ fontSize: 11.5, color: C.onSurfaceVar, marginTop: 2 }} numberOfLines={2}>
                {shizukuReady
                  ? `${shizukuStatus.uid === 0 ? 'Root (UID 0)' : `Shell (UID ${shizukuStatus.uid})`} · API v${shizukuStatus.version} · Yeniden başlatma & canlı log hazır`
                  : shizukuStatus.available
                    ? 'Uygulama yeniden başlatma ve canlı log akışı için izin verin.'
                    : 'İzin gerektiren özellikler (yeniden başlatma, canlı logcat) pasiftir.'}
              </Text>
            </View>
          </View>
          {shizukuReady ? (
            <View style={[s.statusBadge, { backgroundColor: C.successContainer }]}>
              <Text style={[s.statusBadgeText, { color: C.success }]}>
                {shizukuStatus.isSui ? 'Sui ✓' : 'Shizuku ✓'}
              </Text>
            </View>
          ) : shizukuStatus.available ? (
            <TouchableOpacity
              style={[s.btnPrimary, { paddingVertical: 7, paddingHorizontal: 12 }]}
              onPress={onRequestShizukuPermission}
              activeOpacity={0.75}
            >
              <Text style={[s.btnPrimaryText, { fontSize: 12 }]}>İzin İste</Text>
            </TouchableOpacity>
          ) : (
            <TouchableOpacity style={s.refreshBtn} onPress={onRefreshShizukuStatus} activeOpacity={0.75}>
              <Text style={s.refreshBtnText}>↻ Kontrol Et</Text>
            </TouchableOpacity>
          )}
        </View>
      </View>

      {/* Stats row */}
      <View style={s.statsRow}>
        <TouchableOpacity style={s.statCard} onPress={() => onNavigateTab('apps')} activeOpacity={0.75}>
          <Text style={s.statValue}>{configs.length}</Text>
          <Text style={s.statLabel} numberOfLines={1}>Uygulama</Text>
        </TouchableOpacity>
        <TouchableOpacity style={s.statCard} onPress={() => onNavigateTab('apps')} activeOpacity={0.75}>
          <Text style={[s.statValue, { color: C.success }]}>{activeHookCount}</Text>
          <Text style={s.statLabel} numberOfLines={1}>Aktif</Text>
        </TouchableOpacity>
        <TouchableOpacity style={s.statCard} onPress={() => onNavigateTab('modules')} activeOpacity={0.75}>
          <Text style={[s.statValue, { color: C.tertiary }]}>{bundles.length}</Text>
          <Text style={s.statLabel} numberOfLines={1}>Modül</Text>
        </TouchableOpacity>
        <TouchableOpacity style={s.statCard} onPress={() => onNavigateTab('scripts')} activeOpacity={0.75}>
          <Text style={s.statValue}>{scripts.length}</Text>
          <Text style={s.statLabel} numberOfLines={1}>Script</Text>
        </TouchableOpacity>
      </View>

      {/* Quick guide */}
      <View style={s.card}>
        <Text style={s.cardTitle}>Başlarken</Text>
        <View style={s.guideStep}>
          <View style={s.guideNum}><Text style={s.guideNumText}>1</Text></View>
          <Text style={s.guideText}>
            <Text style={s.bold}>Uygulamalar</Text> sekmesinden hedef uygulamayı seçin veya <Text style={s.bold}>Modüller</Text> sekmesinden hazır <Text style={s.bold}>.xhermes</Text> paketi kurun.
          </Text>
        </View>
        <View style={s.guideStep}>
          <View style={s.guideNum}><Text style={s.guideNumText}>2</Text></View>
          <Text style={s.guideText}>
            <Text style={s.bold}>Scriptler</Text> sekmesinde JS betiklerini ve <Text style={s.bold}>.so</Text> kütüphanelerini yönetin.
          </Text>
        </View>
        <View style={[s.guideStep, { marginBottom: 0 }]}>
          <View style={s.guideNum}><Text style={s.guideNumText}>3</Text></View>
          <Text style={s.guideText}>
            Vector / LSPosed yöneticisinde hedef uygulamayı XHermes kapsamına ekleyip yeniden başlatın.
          </Text>
        </View>
      </View>

      {/* Active hooks & modules list */}
      {(activeHookCount > 0 || activeBundleCount > 0) && (
        <View style={s.card}>
          <Text style={s.cardTitle}>Aktif Hedefler & Modüller</Text>
          {configs
            .filter(c => c.enabled)
            .map((c, idx, arr) => (
              <View
                key={c.id}
                style={[
                  s.hookItem,
                  idx === arr.length - 1 && activeBundleCount === 0 && { borderBottomWidth: 0, paddingBottom: 2 },
                ]}
              >
                <View style={s.hookDot} />
                <Text style={s.hookText} numberOfLines={1} ellipsizeMode="middle">{c.targetPackage}</Text>
                {c.injectWebView && (
                  <View style={s.hookBadge}><Text style={s.hookBadgeText}>WebView</Text></View>
                )}
              </View>
            ))}
          {bundles
            .filter(b => b.enabled)
            .map((b, idx, arr) => (
              <View
                key={b.id}
                style={[
                  s.hookItem,
                  idx === arr.length - 1 && { borderBottomWidth: 0, paddingBottom: 2 },
                ]}
              >
                <View style={[s.hookDot, { backgroundColor: C.tertiary }]} />
                <Text style={s.hookText} numberOfLines={1} ellipsizeMode="middle">{b.name} ({b.targetPackage})</Text>
                <View style={[s.hookBadge, { backgroundColor: C.primaryContainer }]}>
                  <Text style={[s.hookBadgeText, { color: C.onPrimaryContainer }]}>Modül</Text>
                </View>
              </View>
            ))}
        </View>
      )}
    </ScrollView>
  );
};
