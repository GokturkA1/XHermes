import React, { useContext, useState } from 'react';
import { Linking, ScrollView, Text, TextInput, TouchableOpacity, View } from 'react-native';
import { Pill, SettingRow } from '../components/UiPrimitives';
import { IS_FDROID } from '../constants/buildFlags';
import { LanguageMode, useI18n } from '../i18n';
import { NavLayoutMode, ThemeCtx, ThemeMode } from '../theme/theme';
import {
  AppVersionInfo,
  ModuleStatusDetail,
  RemoteConnectionState,
  RemoteSettings,
  UpdateCheckState,
} from '../types/xhermes';

interface SettingsScreenProps {
  uiOffset: number;
  onChangeUiOffset: (updater: (prev: number) => number) => void;
  remoteSettings: RemoteSettings;
  remoteState: RemoteConnectionState;
  remoteError: string | null;
  onUpdateRemoteSetting: (field: keyof RemoteSettings, value: any) => void;
  onConnectRemoteNow: () => void;
  onScanQrPair: () => void;
  languageMode: LanguageMode;
  onChangeLanguageMode: (mode: LanguageMode) => void;
  themeMode: ThemeMode;
  onChangeThemeMode: (mode: ThemeMode) => void;
  navLayout: NavLayoutMode;
  onChangeNavLayout: (layout: NavLayoutMode) => void;
  daemonRunning: boolean;
  daemonMode: 'auto' | 'privileged' | 'foreground';
  daemonBackend: 'privileged' | 'foreground' | 'stopped';
  onToggleDaemon: (enable: boolean) => void;
  onChangeDaemonMode: (mode: 'auto' | 'privileged' | 'foreground') => void;
  onExportBackup: () => void;
  onImportBackup: () => void;
  appVersion: AppVersionInfo;
  updateCheck: UpdateCheckState;
  onCheckForUpdates: () => void;
  deviceAbi: string;
  moduleStatus: ModuleStatusDetail;
  isActive: boolean;
  onResetAllData: () => void;
}

export const SettingsScreen: React.FC<SettingsScreenProps> = ({
  uiOffset,
  onChangeUiOffset,
  remoteSettings,
  remoteState,
  remoteError,
  onUpdateRemoteSetting,
  onConnectRemoteNow,
  onScanQrPair,
  languageMode,
  onChangeLanguageMode,
  themeMode,
  onChangeThemeMode,
  navLayout,
  onChangeNavLayout,
  daemonRunning,
  daemonMode,
  daemonBackend,
  onToggleDaemon,
  onChangeDaemonMode,
  onExportBackup,
  onImportBackup,
  appVersion,
  updateCheck,
  onCheckForUpdates,
  deviceAbi,
  moduleStatus,
  isActive,
  onResetAllData,
}) => {
  const { C, s } = useContext(ThemeCtx);
  const { t } = useI18n();
  const [showToken, setShowToken] = useState(false);

  const detectionLabel =
    moduleStatus.method === 'self-scope'
      ? t('settings.aboutSelfScopePrimary')
      : moduleStatus.method === 'inactive' || moduleStatus.method === 'error' || !moduleStatus.method
        ? t('settings.aboutDetectionNone')
        : t('settings.aboutDetectionFallback', { method: moduleStatus.method });

  return (
    <ScrollView contentContainerStyle={s.scroll} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false}>
      {/* Accessibility offset */}
      <View style={s.card}>
        <Text style={s.cardTitle}>{t('settings.screenOffsetTitle')}</Text>
        <Text style={s.cardDesc}>{t('settings.screenOffsetDesc')}</Text>
        <View style={s.offsetRow}>
          <TouchableOpacity
            style={[s.offsetBtn, uiOffset <= 0 && { opacity: 0.4 }]}
            disabled={uiOffset <= 0}
            onPress={() => onChangeUiOffset(prev => Math.max(0, prev - 30))}
          >
            <Text style={s.offsetBtnText} numberOfLines={1}>{t('settings.offsetUp')}</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.offsetBtn, { backgroundColor: C.surfaceBright }, uiOffset === 0 && { opacity: 0.4 }]}
            disabled={uiOffset === 0}
            onPress={() => onChangeUiOffset(() => 0)}
          >
            <Text style={s.offsetBtnText} numberOfLines={1}>{t('common.reset')}</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.offsetBtn, uiOffset >= 300 && { opacity: 0.4 }]}
            disabled={uiOffset >= 300}
            onPress={() => onChangeUiOffset(prev => Math.min(300, prev + 30))}
          >
            <Text style={s.offsetBtnText} numberOfLines={1}>{t('settings.offsetDown')}</Text>
          </TouchableOpacity>
        </View>
        {uiOffset > 0 && (
          <Text style={[s.hintText, { textAlign: 'center', marginTop: 10, color: C.primary }]}>
            {t('settings.offsetValue', { px: uiOffset })}
          </Text>
        )}
      </View>

      {/* Remote Server (XHMP v1) */}
      <View style={s.card}>
        <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: 8, marginBottom: 10 }}>
          <Text style={[s.cardTitle, { marginBottom: 0, flex: 1, minWidth: 0 }]} numberOfLines={1}>
            {t('settings.remoteTitle')}
          </Text>
          <View
            style={[
              s.metaChip,
              {
                flexShrink: 0,
                backgroundColor:
                  remoteState === 'connected'
                    ? C.successContainer
                    : remoteState === 'connecting'
                      ? C.warningContainer
                      : remoteState === 'error'
                        ? C.errorContainer
                        : C.surfaceHigh,
              },
            ]}
          >
            <Text
              style={[
                s.metaChipText,
                {
                  color:
                    remoteState === 'connected'
                      ? C.success
                      : remoteState === 'connecting'
                        ? C.warning
                        : remoteState === 'error'
                          ? C.error
                          : C.outline,
                },
              ]}
            >
              {remoteState === 'connected'
                ? t('status.connected')
                : remoteState === 'connecting'
                  ? t('status.connecting')
                  : remoteState === 'error'
                    ? t('status.error')
                    : t('status.disconnected')}
            </Text>
          </View>
        </View>
        <Text style={s.cardDesc}>{t('settings.remoteDesc')}</Text>
        <SettingRow
          title={t('settings.remoteEnable')}
          description={t('settings.remoteEnableDesc')}
          value={remoteSettings.enabled}
          onToggle={val => onUpdateRemoteSetting('enabled', val)}
        />
        <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 4 }]}>{t('settings.serverUrl')}</Text>
        <TextInput
          style={s.input}
          placeholder="ws://192.168.1.100:8787"
          placeholderTextColor={C.outline}
          value={remoteSettings.serverUrl}
          onChangeText={val => onUpdateRemoteSetting('serverUrl', val)}
          autoCapitalize="none"
          autoCorrect={false}
          keyboardType="url"
        />
        <Text style={[s.miniLabel, { marginTop: 2, marginBottom: 4 }]}>{t('settings.authToken')}</Text>
        <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8, marginBottom: 12 }}>
          <TextInput
            style={[s.input, { flex: 1, marginBottom: 0 }]}
            placeholder={t('settings.authTokenPlaceholder')}
            placeholderTextColor={C.outline}
            value={remoteSettings.token}
            onChangeText={val => onUpdateRemoteSetting('token', val)}
            autoCapitalize="none"
            autoCorrect={false}
            secureTextEntry={!showToken}
          />
          <TouchableOpacity
            style={[s.refreshBtn, { paddingVertical: 11, paddingHorizontal: 12 }]}
            onPress={() => setShowToken(prev => !prev)}
            activeOpacity={0.75}
          >
            <Text style={s.refreshBtnText}>{showToken ? t('settings.tokenHide') : t('settings.tokenShow')}</Text>
          </TouchableOpacity>
        </View>
        <Text style={[s.miniLabel, { marginTop: 2, marginBottom: 4 }]}>{t('settings.deviceName')}</Text>
        <TextInput
          style={s.input}
          placeholder={t('settings.deviceNamePlaceholder')}
          placeholderTextColor={C.outline}
          value={remoteSettings.deviceName}
          onChangeText={val => onUpdateRemoteSetting('deviceName', val)}
        />
        {Boolean(remoteError) && (
          <Text style={[s.hintText, { color: C.error, marginTop: 4 }]}>
            {t('common.error')}: {remoteError}
          </Text>
        )}
        <View style={{ flexDirection: 'row', gap: 8, marginTop: 12 }}>
          <TouchableOpacity
            style={[s.btnPrimary, { flex: 1 }, remoteState === 'connecting' && { opacity: 0.5 }]}
            disabled={remoteState === 'connecting'}
            onPress={onConnectRemoteNow}
          >
            <Text style={s.btnPrimaryText} numberOfLines={1}>
              {remoteState === 'connected' ? t('settings.connectReconnect') : t('settings.connectNow')}
            </Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.refreshBtn, { paddingHorizontal: 14, justifyContent: 'center', alignItems: 'center' }]}
            onPress={onScanQrPair}
          >
            <Text style={s.refreshBtnText}>{t('settings.scanQr')}</Text>
          </TouchableOpacity>
        </View>
        <Text style={[s.hintText, { marginTop: 8 }]}>
          {t('settings.deviceId', { id: remoteSettings.deviceId })}
        </Text>
      </View>

      {/* Appearance & Language */}
      <View style={s.card}>
        <Text style={s.cardTitle}>{t('settings.appearanceTitle')}</Text>
        <Text style={s.miniLabel}>{t('settings.language')}</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', marginBottom: 10 }}>
          <Pill
            label={t('settings.langSystem')}
            selected={languageMode === 'system'}
            onPress={() => onChangeLanguageMode('system')}
          />
          <Pill
            label={t('settings.langEn')}
            selected={languageMode === 'en'}
            onPress={() => onChangeLanguageMode('en')}
          />
          <Pill
            label={t('settings.langTr')}
            selected={languageMode === 'tr'}
            onPress={() => onChangeLanguageMode('tr')}
          />
        </View>
        <Text style={s.miniLabel}>{t('settings.theme')}</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', marginBottom: 10 }}>
          <Pill label={t('settings.themeDark')} selected={themeMode === 'dark'} onPress={() => onChangeThemeMode('dark')} />
          <Pill label={t('settings.themeLight')} selected={themeMode === 'light'} onPress={() => onChangeThemeMode('light')} />
        </View>
        <Text style={s.miniLabel}>{t('settings.navStyle')}</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>
          <Pill label={t('settings.navFloating')} selected={navLayout === 'floating'} onPress={() => onChangeNavLayout('floating')} />
          <Pill label={t('settings.navSidebar')} selected={navLayout === 'sidebar'} onPress={() => onChangeNavLayout('sidebar')} />
        </View>
      </View>

      {/* Background Daemon */}
      <View style={s.card}>
        <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, marginBottom: 10 }}>
          <Text style={[s.cardTitle, { marginBottom: 0, flex: 1, minWidth: 0 }]} numberOfLines={1}>
            {t('settings.daemonTitle')}
          </Text>
          <View style={[s.metaChip, { flexShrink: 0, backgroundColor: daemonRunning ? C.successContainer : C.surfaceHigh }]}>
            <Text style={[s.metaChipText, { color: daemonRunning ? C.success : C.outline }]}>
              {!daemonRunning
                ? t('status.stopped')
                : daemonBackend === 'privileged'
                  ? t('settings.daemonBackendPrivileged')
                  : t('settings.daemonBackendForeground')}
            </Text>
          </View>
        </View>
        <Text style={s.cardDesc}>{t('settings.daemonDesc')}</Text>
        <SettingRow
          title={t('settings.daemonEnable')}
          description={t('settings.daemonEnableDesc')}
          value={daemonRunning}
          onToggle={onToggleDaemon}
        />
        <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 4 }]}>{t('settings.daemonModeLabel')}</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>
          <Pill
            label={t('settings.daemonModeAuto')}
            selected={daemonMode === 'auto'}
            onPress={() => onChangeDaemonMode('auto')}
          />
          <Pill
            label={t('settings.daemonModePrivileged')}
            selected={daemonMode === 'privileged'}
            onPress={() => onChangeDaemonMode('privileged')}
          />
          <Pill
            label={t('settings.daemonModeForeground')}
            selected={daemonMode === 'foreground'}
            onPress={() => onChangeDaemonMode('foreground')}
          />
        </View>
        <Text style={[s.hintText, { marginTop: 6 }]}>{t('settings.daemonModeHint')}</Text>
      </View>

      {/* Backup & Restore */}
      <View style={s.card}>
        <Text style={s.cardTitle}>{t('settings.backupTitle')}</Text>
        <Text style={s.cardDesc}>{t('settings.backupDesc')}</Text>
        <View style={{ flexDirection: 'row', gap: 8, marginTop: 8 }}>
          <TouchableOpacity style={[s.btnPrimary, { flex: 1 }]} onPress={onExportBackup}>
            <Text style={s.btnPrimaryText}>{t('settings.exportBackup')}</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.refreshBtn, { flex: 1, alignItems: 'center', justifyContent: 'center', paddingVertical: 11 }]}
            onPress={onImportBackup}
          >
            <Text style={s.refreshBtnText}>{t('settings.importBackup')}</Text>
          </TouchableOpacity>
        </View>
      </View>

      {/* Update Checker (disabled in F-Droid builds) */}
      {!IS_FDROID && (
        <View style={s.card}>
          <Text style={s.cardTitle}>{t('settings.updateTitle')}</Text>
          <Text style={s.cardDesc}>
            {t('settings.currentVersion', { version: appVersion.versionName, code: appVersion.versionCode })}
          </Text>
          {Boolean(updateCheck.error) && (
            <Text style={[s.hintText, { color: C.error, marginBottom: 8 }]}>
              {t('common.error')}: {updateCheck.error}
            </Text>
          )}
          {Boolean(updateCheck.latestVersion && !updateCheck.error) && (
            <Text style={[s.hintText, { color: updateCheck.hasUpdate ? C.warning : C.success, marginBottom: 8 }]}>
              {updateCheck.hasUpdate
                ? t('settings.newVersionAvailable', { version: updateCheck.latestVersion || '' })
                : t('settings.upToDate', { version: updateCheck.latestVersion || '' })}
            </Text>
          )}
          <View style={{ flexDirection: 'row', gap: 8 }}>
            <TouchableOpacity
              style={[s.btnPrimary, { flex: 1 }, updateCheck.checking && { opacity: 0.5 }]}
              disabled={updateCheck.checking}
              onPress={onCheckForUpdates}
            >
              <Text style={s.btnPrimaryText} numberOfLines={1}>
                {updateCheck.checking ? t('settings.checkingUpdates') : t('settings.checkUpdates')}
              </Text>
            </TouchableOpacity>
            {Boolean(updateCheck.hasUpdate && updateCheck.releaseUrl) && (
              <TouchableOpacity
                style={[s.refreshBtn, { flex: 1, alignItems: 'center', justifyContent: 'center', paddingVertical: 11 }]}
                onPress={() => {
                  if (updateCheck.releaseUrl) {
                    Linking.openURL(updateCheck.releaseUrl).catch(() => {});
                  }
                }}
              >
                <Text style={s.refreshBtnText} numberOfLines={1}>{t('settings.githubRelease')}</Text>
              </TouchableOpacity>
            )}
          </View>
        </View>
      )}

      {/* About */}
      <View style={s.card}>
        <Text style={s.cardTitle}>{t('settings.aboutTitle')}</Text>
        <View style={s.aboutRow}>
          <Text style={s.aboutLabel}>{t('settings.aboutVersion')}</Text>
          <Text style={s.aboutValue}>
            {t('settings.aboutVersionValue', { version: appVersion.versionName, code: appVersion.versionCode })}
          </Text>
        </View>
        {Boolean(appVersion.channel) && (
          <View style={s.aboutRow}>
            <Text style={s.aboutLabel}>{t('settings.aboutChannel')}</Text>
            <Text style={[s.aboutValue, { color: appVersion.channel === 'stable' || appVersion.channel === 'fdroid' ? C.success : C.warning }]}>
              {(appVersion.channel || '').toUpperCase()}{appVersion.branch && appVersion.branch !== 'unknown' ? ` (${appVersion.branch})` : ''}
            </Text>
          </View>
        )}
        {Boolean(appVersion.commitSha && appVersion.commitSha !== 'unknown') && (
          <View style={s.aboutRow}>
            <Text style={s.aboutLabel}>{t('settings.aboutCommit')}</Text>
            <Text style={s.aboutValue}>{appVersion.commitSha}{appVersion.buildTime && appVersion.buildTime !== 'unknown' ? ` • ${appVersion.buildTime.slice(0, 10)}` : ''}</Text>
          </View>
        )}
        <View style={s.aboutRow}><Text style={s.aboutLabel}>{t('settings.aboutDeveloper')}</Text><Text style={s.aboutValue}>GokturkA</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>{t('settings.aboutAbi')}</Text><Text style={s.aboutValue}>{deviceAbi}{appVersion.builtAbis ? ` (${appVersion.builtAbis})` : ''}</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>{t('settings.aboutFramework')}</Text><Text style={s.aboutValue}>{moduleStatus.frameworkInfo || 'libxposed (API 102)'}</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>{t('settings.aboutDetection')}</Text><Text style={s.aboutValue}>{detectionLabel}</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>{t('settings.aboutProtocol')}</Text><Text style={s.aboutValue}>XHMP v1.0 (JSON-RPC / WS)</Text></View>
        <View style={[s.aboutRow, { borderBottomWidth: 0, paddingBottom: 2 }]}>
          <Text style={s.aboutLabel}>{t('settings.aboutModuleStatus')}</Text>
          <Text style={[s.aboutValue, { color: isActive ? C.success : C.error }]}>{isActive ? t('status.active') : t('status.inactive')}</Text>
        </View>
      </View>

      {/* Danger zone */}
      <View style={[s.card, { borderColor: C.errorContainer }]}>
        <Text style={[s.cardTitle, { color: C.error }]}>{t('settings.dangerTitle')}</Text>
        <Text style={s.cardDesc}>{t('settings.dangerDesc')}</Text>
        <TouchableOpacity style={s.btnDanger} onPress={onResetAllData}>
          <Text style={s.btnDangerText}>{t('settings.resetAllData')}</Text>
        </TouchableOpacity>
      </View>
    </ScrollView>
  );
};
