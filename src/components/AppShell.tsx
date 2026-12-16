import React, { useContext, useEffect, useState } from 'react';
import {
  Animated,
  Keyboard,
  KeyboardAvoidingView,
  Linking,
  Platform,
  ScrollView,
  StatusBar,
  Text,
  TouchableOpacity,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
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
  const insets = useSafeAreaInsets();
  const [keyboardVisible, setKeyboardVisible] = useState(false);

  useEffect(() => {
    const showSub = Keyboard.addListener('keyboardDidShow', () => setKeyboardVisible(true));
    const hideSub = Keyboard.addListener('keyboardDidHide', () => setKeyboardVisible(false));
    return () => {
      showSub.remove();
      hideSub.remove();
    };
  }, []);

  const navTabs: { key: NavTabKey; label: string; shortLabel: string }[] = [
    { key: 'home', label: t('nav.home'), shortLabel: t('nav.homeShort') },
    { key: 'apps', label: t('nav.apps'), shortLabel: t('nav.appsShort') },
    { key: 'modules', label: t('nav.modules'), shortLabel: t('nav.modulesShort') },
    { key: 'scripts', label: t('nav.scripts'), shortLabel: t('nav.scriptsShort') },
    { key: 'logs', label: t('nav.logs'), shortLabel: t('nav.logsShort') },
    { key: 'settings', label: t('nav.settings'), shortLabel: t('nav.settingsShort') },
  ];

  const topPad = Math.max(12, insets.top + 8 + uiOffset);
  const toastBottom = (navLayout === 'floating' && !keyboardVisible ? 96 : 24) + insets.bottom;

  return (
    <View style={s.root}>
      <StatusBar
        barStyle={themeMode === 'light' ? 'dark-content' : 'light-content'}
        backgroundColor={C.bg}
      />

      {/* ── Toast ──────────────────────────────────────────────────────── */}
      {Boolean(toastMessage) && (
        <Animated.View
          style={[s.toast, { opacity: toastOpacity, bottom: toastBottom }]}
          pointerEvents="none"
        >
          <Text style={s.toastText}>{toastMessage}</Text>
        </Animated.View>
      )}

      <KeyboardAvoidingView
        behavior={Platform.OS === 'ios' ? 'padding' : undefined}
        style={{ flex: 1 }}
      >
        <View style={{ flex: 1, flexDirection: navLayout === 'sidebar' ? 'row' : 'column' }}>
          {/* ── Sidebar Navigation Rail ──────────────────────────────── */}
          {navLayout === 'sidebar' && (
            <View
              style={[
                s.sidebarRail,
                {
                  paddingTop: Math.max(14, topPad),
                  paddingBottom: 0,
                  paddingLeft: insets.left,
                  width: 68 + insets.left,
                },
              ]}
            >
              <ScrollView
                showsVerticalScrollIndicator={false}
                contentContainerStyle={{
                  alignItems: 'center',
                  gap: 8,
                  paddingBottom: Math.max(16, insets.bottom + 8),
                }}
              >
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
                          bgColor={active ? C.primaryContainer : C.surfaceContainer}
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
              </ScrollView>
            </View>
          )}

          {/* ── Main Content ─────────────────────────────────────────── */}
          <View style={{ flex: 1, minWidth: 0 }}>
            {/* ── MD3 Top App Bar ────────────────────────────────────── */}
            <View
              style={[
                s.topBar,
                {
                  paddingTop: topPad,
                  paddingLeft: 18 + (navLayout === 'sidebar' ? 0 : insets.left),
                  paddingRight: 18 + insets.right,
                },
              ]}
            >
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
                  <Text
                    style={{
                      fontSize: 11,
                      color: C.onPrimaryContainer,
                      opacity: 0.82,
                      marginTop: 1,
                    }}
                  >
                    {t('update.bannerCurrent', { version: appVersion.versionName })}
                  </Text>
                </View>
                {Boolean(updateCheck.releaseUrl) && (
                  <TouchableOpacity
                    onPress={() => {
                      if (updateCheck.releaseUrl) {
                        Linking.openURL(updateCheck.releaseUrl).catch(() => {});
                      }
                    }}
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
          {navLayout === 'floating' && !keyboardVisible && (
            <View
              style={[
                s.floatingNavWrap,
                {
                  paddingBottom: Math.max(14, insets.bottom + 8),
                  paddingLeft: 12 + insets.left,
                  paddingRight: 12 + insets.right,
                },
              ]}
            >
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
                          bgColor={active ? C.primaryContainer : C.surfaceContainer}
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
    </View>
  );
};
