import React, { useContext } from 'react';
import {
  Animated,
  KeyboardAvoidingView,
  Linking,
  Platform,
  SafeAreaView,
  StatusBar,
  Text,
  TouchableOpacity,
  View,
} from 'react-native';
import { useI18n } from '../i18n';
import { NavLayoutMode, ThemeCtx, ThemeMode } from '../theme/theme';
import { AppVersionInfo, RemoteConnectionState, UpdateCheckState } from '../types/xhermes';
import { NavIcon, NavTabKey } from './NavIcons';

export interface AppShellProps {
  themeMode: ThemeMode;
  navLayout: NavLayoutMode;
  uiOffset: number;
  currentTab: NavTabKey;
  onSelectTab: (tab: NavTabKey) => void;
  topBarTitle: string;
  appVersion: AppVersionInfo;
  isActive: boolean;
  daemonRunning: boolean;
  remoteState: RemoteConnectionState;
  updateCheck: UpdateCheckState;
  updateBannerDismissed: boolean;
  onDismissUpdateBanner: () => void;
  toastMessage: string;
  toastOpacity: Animated.Value;
  children: React.ReactNode;
  modals?: React.ReactNode;
}

export const AppShell: React.FC<AppShellProps> = ({
  themeMode,
  navLayout,
  uiOffset,
  currentTab,
  onSelectTab,
  topBarTitle,
  appVersion,
  isActive,
  daemonRunning,
  remoteState,
  updateCheck,
  updateBannerDismissed,
  onDismissUpdateBanner,
  toastMessage,
  toastOpacity,
  children,
  modals,
}) => {
  const { C, s } = useContext(ThemeCtx);
  const { t } = useI18n();

  const navTabs: { key: NavTabKey; label: string; shortLabel: string }[] = [
    { key: 'home', label: t('nav.home'), shortLabel: t('nav.homeShort') },
    { key: 'apps', label: t('nav.apps'), shortLabel: t('nav.appsShort') },
    { key: 'modules', label: t('nav.modules'), shortLabel: t('nav.modulesShort') },
    { key: 'scripts', label: t('nav.scripts'), shortLabel: t('nav.scriptsShort') },
    { key: 'logs', label: t('nav.logs'), shortLabel: t('nav.logsShort') },
    { key: 'settings', label: t('nav.settings'), shortLabel: t('nav.settingsShort') },
  ];

  const topPad = Math.max(
    12,
    (Platform.OS === 'android' ? StatusBar.currentHeight || 0 : 8) + 8 + uiOffset,
  );

  return (
    <SafeAreaView style={s.root}>
      <StatusBar
        barStyle={themeMode === 'light' ? 'dark-content' : 'light-content'}
        backgroundColor={C.bg}
      />

      {/* ── Toast ──────────────────────────────────────────────────────── */}
      <Animated.View style={[s.toast, { opacity: toastOpacity }]} pointerEvents="none">
        <Text style={s.toastText}>{toastMessage}</Text>
      </Animated.View>

      <KeyboardAvoidingView
        behavior={Platform.OS === 'ios' ? 'padding' : 'height'}
        style={{ flex: 1 }}
      >
        <View style={{ flex: 1, flexDirection: navLayout === 'sidebar' ? 'row' : 'column' }}>
          {/* ── Sidebar Navigation Rail ──────────────────────────────── */}
          {navLayout === 'sidebar' && (
            <View style={[s.sidebarRail, { paddingTop: Math.max(14, topPad) }]}>
              {navTabs.map(tab => {
                const active = currentTab === tab.key;
                return (
                  <TouchableOpacity
                    key={tab.key}
                    style={s.sidebarItem}
                    onPress={() => onSelectTab(tab.key)}
                    activeOpacity={0.75}
                  >
                    <View style={[s.sidebarIndicator, active && s.navIndicatorActive]}>
                      <NavIcon
                        name={tab.key}
                        active={active}
                        color={active ? C.onPrimaryContainer : C.onSurfaceVar}
                        bgColor={C.surfaceContainer}
                      />
                    </View>
                    <Text
                      style={[s.navLabel, { fontSize: 10 }, active && s.navLabelActive]}
                      numberOfLines={1}
                      allowFontScaling={false}
                    >
                      {tab.shortLabel}
                    </Text>
                  </TouchableOpacity>
                );
              })}
            </View>
          )}

          {/* ── Main Content ─────────────────────────────────────────── */}
          <View style={{ flex: 1 }}>
            {/* ── MD3 Top App Bar ────────────────────────────────────── */}
            <View style={[s.topBar, { paddingTop: topPad }]}>
              <View style={s.topBarLeft}>
                <Text style={s.topBarTitle} numberOfLines={1}>
                  {topBarTitle}
                </Text>
                {currentTab === 'home' && (
                  <View style={s.versionChip}>
                    <Text style={s.versionChipText} numberOfLines={1}>
                      v{appVersion.versionName.split('+')[0]}
                    </Text>
                  </View>
                )}
              </View>
              <View style={s.topBarRight}>
                {daemonRunning && (
                  <TouchableOpacity
                    style={[s.topRemotePill, { backgroundColor: C.tertiaryContainer }]}
                    onPress={() => onSelectTab('settings')}
                    activeOpacity={0.7}
                  >
                    <View style={[s.topDot, { backgroundColor: C.tertiary }]} />
                    <Text style={[s.topRemoteText, { color: C.tertiary }]}>BG</Text>
                  </TouchableOpacity>
                )}
                {remoteState === 'connected' && (
                  <TouchableOpacity
                    style={s.topRemotePill}
                    onPress={() => onSelectTab('settings')}
                    activeOpacity={0.7}
                  >
                    <View style={[s.topDot, { backgroundColor: C.primary }]} />
                    <Text style={s.topRemoteText}>WS</Text>
                  </TouchableOpacity>
                )}
                <View
                  style={[
                    s.topStatusPill,
                    { backgroundColor: isActive ? C.successContainer : C.errorContainer },
                  ]}
                >
                  <View style={[s.topDot, { backgroundColor: isActive ? C.success : C.error }]} />
                  <Text
                    style={[
                      s.topStatusText,
                      { color: isActive ? C.success : C.error },
                    ]}
                  >
                    {isActive ? t('status.active') : t('status.inactive')}
                  </Text>
                </View>
              </View>
            </View>

            {/* ── Subtle Auto-Update Notification Banner ─────────────── */}
            {updateCheck.hasUpdate && updateCheck.latestVersion && !updateBannerDismissed && (
              <View
                style={{
                  marginHorizontal: 14,
                  marginTop: 8,
                  marginBottom: 2,
                  paddingHorizontal: 12,
                  paddingVertical: 9,
                  borderRadius: 14,
                  backgroundColor: C.primaryContainer,
                  borderWidth: 1,
                  borderColor: C.primary,
                  flexDirection: 'row',
                  alignItems: 'center',
                  justifyContent: 'space-between',
                  gap: 8,
                }}
              >
                <View style={{ flex: 1 }}>
                  <Text style={{ fontSize: 12.5, fontWeight: '800', color: C.onPrimaryContainer }}>
                    {t('update.bannerTitle', { version: updateCheck.latestVersion })}
                  </Text>
                  <Text style={{ fontSize: 11, color: C.onSurfaceVar, marginTop: 1 }}>
                    {t('update.bannerCurrent', { version: appVersion.versionName })}
                  </Text>
                </View>
                {updateCheck.releaseUrl && (
                  <TouchableOpacity
                    onPress={() => Linking.openURL(updateCheck.releaseUrl!)}
                    activeOpacity={0.8}
                    style={{
                      paddingHorizontal: 11,
                      paddingVertical: 6,
                      borderRadius: 10,
                      backgroundColor: C.primary,
                    }}
                  >
                    <Text style={{ fontSize: 11.5, fontWeight: '800', color: C.onPrimary }}>
                      {t('update.download')}
                    </Text>
                  </TouchableOpacity>
                )}
                <TouchableOpacity
                  onPress={onDismissUpdateBanner}
                  hitSlop={{ top: 8, bottom: 8, left: 8, right: 8 }}
                  style={{ paddingHorizontal: 4 }}
                >
                  <Text style={{ fontSize: 14, fontWeight: '700', color: C.onPrimaryContainer }}>
                    ✕
                  </Text>
                </TouchableOpacity>
              </View>
            )}

            {children}
          </View>

          {/* ── Floating Rounded Bottom Navigation Bar ───────────────── */}
          {navLayout === 'floating' && (
            <View style={s.floatingNavWrap}>
              <View style={s.floatingNav}>
                {navTabs.map(tab => {
                  const active = currentTab === tab.key;
                  return (
                    <TouchableOpacity
                      key={tab.key}
                      style={s.navItem}
                      onPress={() => onSelectTab(tab.key)}
                      activeOpacity={0.75}
                    >
                      <View style={[s.navIndicator, active && s.navIndicatorActive]}>
                        <NavIcon
                          name={tab.key}
                          active={active}
                          color={active ? C.onPrimaryContainer : C.onSurfaceVar}
                          bgColor={C.surfaceContainer}
                        />
                      </View>
                      <Text
                        style={[s.navLabel, active && s.navLabelActive]}
                        numberOfLines={1}
                        adjustsFontSizeToFit
                        minimumFontScale={0.78}
                        allowFontScaling={false}
                      >
                        {tab.shortLabel}
                      </Text>
                    </TouchableOpacity>
                  );
                })}
              </View>
            </View>
          )}
        </View>
      </KeyboardAvoidingView>

      {modals}
    </SafeAreaView>
  );
};
