import React, { useContext } from 'react';
import { Animated, ScrollView, Text, TouchableOpacity, View } from 'react-native';
import { NavTabKey } from '../components/NavIcons';
import { useI18n } from '../i18n';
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
  const { t } = useI18n();

  const shizukuIdentity =
    shizukuStatus.uid === 0
      ? t('home.identityRoot')
      : shizukuStatus.uid >= 0
        ? t('home.identityShell', { uid: shizukuStatus.uid })
        : t('home.identityUnknown');

  return (
    <ScrollView contentContainerStyle={s.scroll} showsVerticalScrollIndicator={false}>
      {/* Hero status card */}
      <View
        style={[
          s.heroCard,
          { borderColor: isActive ? C.successContainer : C.errorContainer },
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
            <Text style={s.heroTitle}>
              {isActive ? t('home.moduleRunning') : t('home.moduleInactive')}
            </Text>
            <Text style={s.heroVersion} numberOfLines={1}>
              {moduleStatus.frameworkInfo || 'libxposed API 102'} · {deviceAbi}
            </Text>
          </View>
        </View>
        <View style={s.heroActionsRow}>
          <View
            style={[
              s.statusBadge,
              { backgroundColor: isActive ? C.successContainer : C.errorContainer },
            ]}
          >
            <Text style={[s.statusBadgeText, { color: isActive ? C.success : C.error }]}>
              {isActive
                ? moduleStatus.method === 'self-scope'
                  ? t('home.selfScopeVerified')
                  : t('home.fallbackActive')
                : t('home.frameworkInactive')}
            </Text>
          </View>
          <TouchableOpacity style={s.refreshBtn} onPress={onResetHookStatus} activeOpacity={0.7}>
            <Text style={s.refreshBtnText}>{t('home.resetHooks')}</Text>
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
              {logStreaming ? t('home.liveLogsActive') : t('home.liveLogs')}
            </Text>
          </TouchableOpacity>
        </View>
        {!isActive && <Text style={s.heroHint}>{t('home.inactiveHint')}</Text>}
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
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 10, flex: 1, minWidth: 0 }}>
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
            <View style={{ flex: 1, minWidth: 0 }}>
              <Text style={{ fontSize: 14, fontWeight: '700', color: C.onSurface }}>
                {shizukuReady
                  ? shizukuStatus.isSui
                    ? t('home.suiActive')
                    : t('home.shizukuActive')
                  : shizukuStatus.available
                    ? t('home.shizukuPermissionNeeded')
                    : t('home.shizukuNotConnected')}
              </Text>
              <Text style={{ fontSize: 11.5, color: C.onSurfaceVar, marginTop: 2 }} numberOfLines={2}>
                {shizukuReady
                  ? t('home.shizukuReadyDesc', {
                      identity: shizukuIdentity,
                      version: shizukuStatus.version,
                    })
                  : shizukuStatus.available
                    ? t('home.shizukuGrantDesc')
                    : t('home.shizukuUnavailableDesc')}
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
              <Text style={[s.btnPrimaryText, { fontSize: 12 }]}>{t('home.requestPermission')}</Text>
            </TouchableOpacity>
          ) : (
            <TouchableOpacity style={s.refreshBtn} onPress={onRefreshShizukuStatus} activeOpacity={0.75}>
              <Text style={s.refreshBtnText}>{t('home.checkAgain')}</Text>
            </TouchableOpacity>
          )}
        </View>
      </View>

      {/* Stats row */}
      <View style={s.statsRow}>
        <TouchableOpacity style={s.statCard} onPress={() => onNavigateTab('apps')} activeOpacity={0.75}>
          <Text style={s.statValue}>{configs.length}</Text>
          <Text style={s.statLabel} numberOfLines={1} adjustsFontSizeToFit minimumFontScale={0.78}>{t('home.statApps')}</Text>
        </TouchableOpacity>
        <TouchableOpacity style={s.statCard} onPress={() => onNavigateTab('apps')} activeOpacity={0.75}>
          <Text style={[s.statValue, { color: C.success }]}>{activeHookCount}</Text>
          <Text style={s.statLabel} numberOfLines={1} adjustsFontSizeToFit minimumFontScale={0.78}>{t('home.statActive')}</Text>
        </TouchableOpacity>
        <TouchableOpacity style={s.statCard} onPress={() => onNavigateTab('modules')} activeOpacity={0.75}>
          <Text style={[s.statValue, { color: C.tertiary }]}>{bundles.length}</Text>
          <Text style={s.statLabel} numberOfLines={1} adjustsFontSizeToFit minimumFontScale={0.78}>{t('home.statModules')}</Text>
        </TouchableOpacity>
        <TouchableOpacity style={s.statCard} onPress={() => onNavigateTab('scripts')} activeOpacity={0.75}>
          <Text style={s.statValue}>{scripts.length}</Text>
          <Text style={s.statLabel} numberOfLines={1} adjustsFontSizeToFit minimumFontScale={0.78}>{t('home.statScripts')}</Text>
        </TouchableOpacity>
      </View>

      {/* Quick guide */}
      <View style={s.card}>
        <Text style={s.cardTitle}>{t('home.gettingStarted')}</Text>
        <View style={s.guideStep}>
          <View style={s.guideNum}><Text style={s.guideNumText}>1</Text></View>
          <Text style={s.guideText}>{t('home.guideStep1')}</Text>
        </View>
        <View style={s.guideStep}>
          <View style={s.guideNum}><Text style={s.guideNumText}>2</Text></View>
          <Text style={s.guideText}>{t('home.guideStep2')}</Text>
        </View>
        <View style={[s.guideStep, { marginBottom: 0 }]}>
          <View style={s.guideNum}><Text style={s.guideNumText}>3</Text></View>
          <Text style={s.guideText}>{t('home.guideStep3')}</Text>
        </View>
      </View>

      {/* Active hooks & modules list */}
      {(activeHookCount > 0 || activeBundleCount > 0) && (
        <View style={s.card}>
          <Text style={s.cardTitle}>{t('home.activeTargetsTitle')}</Text>
          {configs
            .filter(c => c.enabled)
            .map((c, idx, arr) => (
              <View
                key={`cfg-${c.id}`}
                style={[
                  s.hookItem,
                  idx === arr.length - 1 && activeBundleCount === 0 && { borderBottomWidth: 0, paddingBottom: 2 },
                ]}
              >
                <View style={s.hookDot} />
                <Text style={s.hookText} numberOfLines={1} ellipsizeMode="middle">{c.targetPackage}</Text>
                {c.injectWebView && (
                  <View style={s.hookBadge}><Text style={s.hookBadgeText}>{t('modules.badgeWebView')}</Text></View>
                )}
              </View>
            ))}
          {bundles
            .filter(b => b.enabled)
            .map((b, idx, arr) => (
              <View
                key={`bnd-${b.id}`}
                style={[
                  s.hookItem,
                  idx === arr.length - 1 && { borderBottomWidth: 0, paddingBottom: 2 },
                ]}
              >
                <View style={[s.hookDot, { backgroundColor: C.tertiary }]} />
                <Text style={s.hookText} numberOfLines={1} ellipsizeMode="middle">{b.name} ({b.targetPackage})</Text>
                <View style={[s.hookBadge, { backgroundColor: C.primaryContainer }]}>
                  <Text style={[s.hookBadgeText, { color: C.onPrimaryContainer }]}>{t('home.moduleBadge')}</Text>
                </View>
              </View>
            ))}
        </View>
      )}
    </ScrollView>
  );
};
