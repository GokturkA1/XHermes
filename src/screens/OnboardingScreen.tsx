import React, { useCallback, useContext, useEffect, useRef, useState } from 'react';
import {
  Animated,
  AppState,
  Easing,
  PermissionsAndroid,
  Platform,
  ScrollView,
  StatusBar,
  Text,
  TouchableOpacity,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { FadeSlideView } from '../components/AnimatedViews';
import { useI18n } from '../i18n';
import { ThemeCtx, ThemeMode } from '../theme/theme';
import { ShizukuStatus } from '../types/xhermes';

interface OnboardingScreenProps {
  themeMode: ThemeMode;
  shizukuStatus: ShizukuStatus;
  onRequestShizukuPermission: () => Promise<void> | void;
  onRefreshShizukuStatus: () => Promise<void> | void;
  onComplete: () => void;
}

type NotifPermState = 'granted' | 'not_granted' | 'not_required';

export const OnboardingScreen: React.FC<OnboardingScreenProps> = ({
  themeMode,
  shizukuStatus,
  onRequestShizukuPermission,
  onRefreshShizukuStatus,
  onComplete,
}) => {
  const { C, s } = useContext(ThemeCtx);
  const { t } = useI18n();
  const insets = useSafeAreaInsets();

  const [step, setStep] = useState<0 | 1>(0);
  const [slideDir, setSlideDir] = useState<'left' | 'right'>('left');
  const [notifState, setNotifState] = useState<NotifPermState>(
    Platform.OS === 'android' && Number(Platform.Version) >= 33 ? 'not_granted' : 'not_required',
  );
  const [requestingNotif, setRequestingNotif] = useState(false);

  const exitOpacity = useRef(new Animated.Value(1)).current;
  const exitScale = useRef(new Animated.Value(1)).current;
  const exitingRef = useRef(false);
  const exitAnimRef = useRef<Animated.CompositeAnimation | null>(null);

  useEffect(() => {
    return () => {
      exitAnimRef.current?.stop();
    };
  }, []);

  const handleFinish = useCallback(() => {
    if (exitingRef.current) return;
    exitingRef.current = true;
    const anim = Animated.parallel([
      Animated.timing(exitOpacity, {
        toValue: 0,
        duration: 190,
        easing: Easing.in(Easing.cubic),
        useNativeDriver: true,
      }),
      Animated.timing(exitScale, {
        toValue: 0.96,
        duration: 190,
        easing: Easing.in(Easing.cubic),
        useNativeDriver: true,
      }),
    ]);
    exitAnimRef.current = anim;
    anim.start(() => {
      onComplete();
    });
  }, [exitOpacity, exitScale, onComplete]);

  const checkNotifPermission = useCallback(async () => {
    if (Platform.OS !== 'android' || Number(Platform.Version) < 33) {
      setNotifState('not_required');
      return;
    }
    try {
      const granted = await PermissionsAndroid.check(
        PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS,
      );
      setNotifState(granted ? 'granted' : 'not_granted');
    } catch {
      setNotifState('not_granted');
    }
  }, []);

  useEffect(() => {
    void checkNotifPermission();
    void onRefreshShizukuStatus();

    const sub = AppState.addEventListener('change', nextState => {
      if (nextState === 'active') {
        void checkNotifPermission();
        void onRefreshShizukuStatus();
      }
    });
    return () => {
      sub.remove();
    };
  }, [checkNotifPermission, onRefreshShizukuStatus]);

  const handleRequestNotif = async () => {
    if (Platform.OS !== 'android' || Number(Platform.Version) < 33 || requestingNotif) return;
    setRequestingNotif(true);
    try {
      const res = await PermissionsAndroid.request(
        PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS,
      );
      setNotifState(
        res === PermissionsAndroid.RESULTS.GRANTED ? 'granted' : 'not_granted',
      );
    } catch {
      void checkNotifPermission();
    } finally {
      setRequestingNotif(false);
    }
  };

  const goToStep = (next: 0 | 1) => {
    setSlideDir(next > step ? 'left' : 'right');
    setStep(next);
    if (next === 1) {
      void checkNotifPermission();
      void onRefreshShizukuStatus();
    }
  };

  const shizukuReady = shizukuStatus.available && shizukuStatus.granted;
  const shizukuLabel = shizukuStatus.isSui ? 'Sui' : 'Shizuku';

  const features = [
    {
      badge: 'JS',
      color: C.primaryContainer,
      fg: C.onPrimaryContainer,
      title: t('onboarding.featJsTitle'),
      desc: t('onboarding.featJsDesc'),
    },
    {
      badge: 'FFI',
      color: C.tertiaryContainer,
      fg: C.tertiary,
      title: t('onboarding.featFfiTitle'),
      desc: t('onboarding.featFfiDesc'),
    },
    {
      badge: 'REPL',
      color: C.secondaryContainer,
      fg: C.onSecondaryContainer,
      title: t('onboarding.featReplTitle'),
      desc: t('onboarding.featReplDesc'),
    },
  ];

  return (
    <Animated.View
      style={[
        s.root,
        {
          paddingTop: Math.max(18, insets.top + 12),
          opacity: exitOpacity,
          transform: [{ scale: exitScale }],
        },
      ]}
    >
      <StatusBar
        barStyle={themeMode === 'light' ? 'dark-content' : 'light-content'}
        backgroundColor={C.bg}
      />

      {/* Top Step Indicator & Skip */}
      <View
        style={{
          flexDirection: 'row',
          alignItems: 'center',
          justifyContent: 'space-between',
          paddingHorizontal: 20,
          marginBottom: 12,
        }}
      >
        <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6 }}>
          {[0, 1].map(idx => (
            <View
              key={idx}
              style={{
                height: 6,
                width: step === idx ? 26 : 8,
                borderRadius: 999,
                backgroundColor: step === idx ? C.primary : C.outlineVar,
              }}
            />
          ))}
        </View>
        <TouchableOpacity onPress={handleFinish} activeOpacity={0.7} hitSlop={{ top: 8, bottom: 8, left: 10, right: 10 }}>
          <Text style={{ color: C.onSurfaceVar, fontSize: 13, fontWeight: '600' }}>
            {t('onboarding.skip')}
          </Text>
        </TouchableOpacity>
      </View>

      <ScrollView
        contentContainerStyle={{
          paddingHorizontal: 20,
          paddingBottom: 24,
          flexGrow: 1,
          justifyContent: 'center',
        }}
        showsVerticalScrollIndicator={false}
      >
        <FadeSlideView transitionKey={step} direction={slideDir} distance={18} duration={200}>
          {step === 0 ? (
            <View>
              <View style={{ alignItems: 'center', marginBottom: 24 }}>
                <View
                  style={{
                    width: 68,
                    height: 68,
                    borderRadius: 22,
                    backgroundColor: C.primaryContainer,
                    borderWidth: 1,
                    borderColor: C.primary,
                    justifyContent: 'center',
                    alignItems: 'center',
                    marginBottom: 16,
                  }}
                >
                  <Text style={{ fontSize: 26, fontWeight: '800', color: C.onPrimaryContainer, letterSpacing: -0.5 }}>
                    XH
                  </Text>
                </View>
                <Text
                  style={{
                    fontSize: 26,
                    fontWeight: '800',
                    color: C.onSurface,
                    textAlign: 'center',
                    letterSpacing: -0.4,
                  }}
                >
                  {t('onboarding.welcomeTitle')}
                </Text>
                <Text
                  style={{
                    fontSize: 14,
                    color: C.onSurfaceVar,
                    textAlign: 'center',
                    lineHeight: 20,
                    marginTop: 8,
                    maxWidth: 340,
                  }}
                >
                  {t('onboarding.welcomeSubtitle')}
                </Text>
              </View>

              {features.map(item => (
                <View
                  key={item.badge}
                  style={[
                    s.card,
                    {
                      flexDirection: 'row',
                      alignItems: 'center',
                      padding: 15,
                      marginBottom: 10,
                    },
                  ]}
                >
                  <View
                    style={{
                      width: 44,
                      height: 44,
                      borderRadius: 14,
                      backgroundColor: item.color,
                      justifyContent: 'center',
                      alignItems: 'center',
                      marginRight: 14,
                    }}
                  >
                    <Text style={{ fontSize: 12, fontWeight: '800', color: item.fg }}>
                      {item.badge}
                    </Text>
                  </View>
                  <View style={{ flex: 1 }}>
                    <Text style={{ fontSize: 15, fontWeight: '700', color: C.onSurface }}>
                      {item.title}
                    </Text>
                    <Text style={{ fontSize: 12.5, color: C.onSurfaceVar, lineHeight: 18, marginTop: 2 }}>
                      {item.desc}
                    </Text>
                  </View>
                </View>
              ))}
            </View>
          ) : (
            <View>
              <Text
                style={{
                  fontSize: 23,
                  fontWeight: '800',
                  color: C.onSurface,
                  letterSpacing: -0.3,
                  marginBottom: 6,
                }}
              >
                {t('onboarding.permsTitle')}
              </Text>
              <Text
                style={{
                  fontSize: 13.5,
                  color: C.onSurfaceVar,
                  lineHeight: 20,
                  marginBottom: 18,
                }}
              >
                {t('onboarding.permsSubtitle')}
              </Text>

              {/* Notification Permission Card */}
              <View style={[s.card, { marginBottom: 12 }]}>
                <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, marginBottom: 8 }}>
                  <Text style={[s.cardTitle, { marginBottom: 0, fontSize: 15.5, flex: 1 }]}>
                    {t('onboarding.notifTitle')}
                  </Text>
                  <View
                    style={[
                      s.metaChip,
                      {
                        backgroundColor:
                          notifState === 'not_granted' ? C.warningContainer : C.successContainer,
                      },
                    ]}
                  >
                    <Text
                      style={[
                        s.metaChipText,
                        { color: notifState === 'not_granted' ? C.warning : C.success },
                      ]}
                    >
                      {notifState === 'granted'
                        ? t('onboarding.permGranted')
                        : notifState === 'not_required'
                          ? t('onboarding.permNotRequired')
                          : t('onboarding.permNotRequested')}
                    </Text>
                  </View>
                </View>
                <Text style={[s.cardDesc, { marginBottom: notifState === 'not_granted' ? 12 : 0 }]}>
                  {t('onboarding.notifDesc')}
                </Text>
                {notifState === 'not_granted' && (
                  <TouchableOpacity
                    style={[s.btnPrimary, { paddingVertical: 11 }, requestingNotif && { opacity: 0.6 }]}
                    disabled={requestingNotif}
                    onPress={handleRequestNotif}
                    activeOpacity={0.8}
                  >
                    <Text style={s.btnPrimaryText}>{t('onboarding.allowNotif')}</Text>
                  </TouchableOpacity>
                )}
              </View>

              {/* Shizuku / Sui / Nightzuku Card */}
              <View style={[s.card, { marginBottom: 12 }]}>
                <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, marginBottom: 8 }}>
                  <Text style={[s.cardTitle, { marginBottom: 0, fontSize: 15.5, flex: 1 }]}>
                    {t('onboarding.shizukuTitle')}
                  </Text>
                  <View
                    style={[
                      s.metaChip,
                      {
                        backgroundColor: shizukuReady
                          ? C.successContainer
                          : shizukuStatus.available
                            ? C.warningContainer
                            : C.surfaceHigh,
                      },
                    ]}
                  >
                    <Text
                      style={[
                        s.metaChipText,
                        {
                          color: shizukuReady
                            ? C.success
                            : shizukuStatus.available
                              ? C.warning
                              : C.onSurfaceVar,
                        },
                      ]}
                    >
                      {shizukuReady
                        ? t('onboarding.shizukuGranted', { name: shizukuLabel })
                        : shizukuStatus.available
                          ? t('onboarding.shizukuAvailable')
                          : t('onboarding.shizukuUnavailable')}
                    </Text>
                  </View>
                </View>
                <Text style={[s.cardDesc, { marginBottom: 12 }]}>
                  {shizukuReady
                    ? t('onboarding.shizukuReadyDesc', { name: shizukuLabel, uid: shizukuStatus.uid })
                    : shizukuStatus.available
                      ? t('onboarding.shizukuNeedPermDesc')
                      : t('onboarding.shizukuUnavailableDesc')}
                </Text>
                <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
                  {shizukuStatus.available && !shizukuStatus.granted && (
                    <TouchableOpacity
                      style={[s.btnPrimary, { flex: 1, paddingVertical: 11 }]}
                      onPress={() => void onRequestShizukuPermission()}
                      activeOpacity={0.8}
                    >
                      <Text style={s.btnPrimaryText}>{t('onboarding.grantShizuku')}</Text>
                    </TouchableOpacity>
                  )}
                  {!shizukuReady && (
                    <TouchableOpacity
                      style={[s.refreshBtn, { paddingVertical: 10, paddingHorizontal: 14 }]}
                      onPress={() => void onRefreshShizukuStatus()}
                      activeOpacity={0.8}
                    >
                      <Text style={s.refreshBtnText}>{t('common.refresh')}</Text>
                    </TouchableOpacity>
                  )}
                </View>
              </View>
            </View>
          )}
        </FadeSlideView>
      </ScrollView>

      {/* Bottom Action Footer */}
      <View
        style={{
          paddingHorizontal: 20,
          paddingTop: 10,
          paddingBottom: Math.max(18, insets.bottom + 12),
          borderTopWidth: 1,
          borderTopColor: C.outlineVar,
          backgroundColor: C.bg,
          flexDirection: 'row',
          alignItems: 'center',
          gap: 10,
        }}
      >
        {step === 1 && (
          <TouchableOpacity
            style={[s.refreshBtn, { paddingVertical: 13, paddingHorizontal: 18 }]}
            onPress={() => goToStep(0)}
            activeOpacity={0.8}
          >
            <Text style={s.refreshBtnText}>{t('onboarding.back')}</Text>
          </TouchableOpacity>
        )}
        <TouchableOpacity
          style={[s.btnPrimary, { flex: 1 }]}
          onPress={() => {
            if (step === 0) {
              goToStep(1);
            } else {
              handleFinish();
            }
          }}
          activeOpacity={0.85}
        >
          <Text style={s.btnPrimaryText}>
            {step === 0 ? t('onboarding.next') : t('onboarding.getStarted')}
          </Text>
        </TouchableOpacity>
      </View>
    </Animated.View>
  );
};
