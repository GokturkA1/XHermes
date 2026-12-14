import React, { useContext } from 'react';
import { Linking, ScrollView, Text, TextInput, TouchableOpacity, View } from 'react-native';
import { Pill, SettingRow } from '../components/UiPrimitives';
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
  themeMode: ThemeMode;
  onChangeThemeMode: (mode: ThemeMode) => void;
  navLayout: NavLayoutMode;
  onChangeNavLayout: (layout: NavLayoutMode) => void;
  daemonRunning: boolean;
  onToggleDaemon: (enable: boolean) => void;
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
  themeMode,
  onChangeThemeMode,
  navLayout,
  onChangeNavLayout,
  daemonRunning,
  onToggleDaemon,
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

  return (
    <ScrollView contentContainerStyle={s.scroll} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false}>
      {/* Accessibility offset */}
      <View style={s.card}>
        <Text style={s.cardTitle}>Ekran Konumu Ayarla</Text>
        <Text style={s.cardDesc}>Dokunmatik ölü bölgeler varsa arayüzü kaydırın.</Text>
        <View style={s.offsetRow}>
          <TouchableOpacity style={s.offsetBtn} onPress={() => onChangeUiOffset(prev => Math.max(0, prev - 30))}>
            <Text style={s.offsetBtnText}>↑ Yukarı</Text>
          </TouchableOpacity>
          <TouchableOpacity style={[s.offsetBtn, { backgroundColor: C.surfaceBright }]} onPress={() => onChangeUiOffset(() => 0)}>
            <Text style={s.offsetBtnText}>Sıfırla</Text>
          </TouchableOpacity>
          <TouchableOpacity style={s.offsetBtn} onPress={() => onChangeUiOffset(prev => Math.min(300, prev + 30))}>
            <Text style={s.offsetBtnText}>↓ Aşağı</Text>
          </TouchableOpacity>
        </View>
        {uiOffset > 0 && (
          <Text style={[s.hintText, { textAlign: 'center', marginTop: 10, color: C.primary }]}>
            Ofset: {uiOffset}px
          </Text>
        )}
      </View>

      {/* Remote Server (XHMP v1) */}
      <View style={s.card}>
        <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
          <Text style={[s.cardTitle, { marginBottom: 0 }]}>Uzak Bağlantı</Text>
          <View
            style={[
              s.metaChip,
              {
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
                ? '● Bağlı'
                : remoteState === 'connecting'
                  ? '● Bağlanıyor…'
                  : remoteState === 'error'
                    ? '● Hata'
                    : '○ Bağlı Değil'}
            </Text>
          </View>
        </View>
        <Text style={s.cardDesc}>
          XHermes-Remote-Server ve XHermes-VSCode uzantısı ile çift yönlü betik ve ayar senkronizasyonu.
        </Text>
        <SettingRow
          title="Uzak Bağlantıyı Etkinleştir"
          description="Sunucuya otomatik WebSocket bağlantısı kur"
          value={remoteSettings.enabled}
          onToggle={val => onUpdateRemoteSetting('enabled', val)}
        />
        <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 4 }]}>Sunucu Adresi (WS / WSS)</Text>
        <TextInput
          style={s.input}
          placeholder="ws://192.168.1.100:8787"
          placeholderTextColor={C.outline}
          value={remoteSettings.serverUrl}
          onChangeText={val => onUpdateRemoteSetting('serverUrl', val)}
          autoCapitalize="none"
          autoCorrect={false}
        />
        <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 4 }]}>Erişim Tokenı</Text>
        <TextInput
          style={s.input}
          placeholder="Sunucu konsolundaki XHERMES_TOKEN"
          placeholderTextColor={C.outline}
          value={remoteSettings.token}
          onChangeText={val => onUpdateRemoteSetting('token', val)}
          autoCapitalize="none"
          autoCorrect={false}
          secureTextEntry
        />
        <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 4 }]}>Cihaz Adı</Text>
        <TextInput
          style={s.input}
          placeholder="Android Device"
          placeholderTextColor={C.outline}
          value={remoteSettings.deviceName}
          onChangeText={val => onUpdateRemoteSetting('deviceName', val)}
        />
        {remoteError && (
          <Text style={[s.hintText, { color: C.error, marginTop: 8 }]}>Hata: {remoteError}</Text>
        )}
        <View style={{ flexDirection: 'row', gap: 8, marginTop: 12 }}>
          <TouchableOpacity
            style={[s.btnPrimary, { flex: 1 }]}
            onPress={onConnectRemoteNow}
          >
            <Text style={s.btnPrimaryText}>
              {remoteState === 'connected' ? 'Bağlantıyı Yenile' : 'Şimdi Bağlan / Test Et'}
            </Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.refreshBtn, { paddingHorizontal: 14, justifyContent: 'center', alignItems: 'center' }]}
            onPress={onScanQrPair}
          >
            <Text style={s.refreshBtnText}>QR Tara</Text>
          </TouchableOpacity>
        </View>
        <Text style={[s.hintText, { marginTop: 8 }]}>Cihaz ID: {remoteSettings.deviceId}</Text>
      </View>

      {/* Appearance & Style */}
      <View style={s.card}>
        <Text style={s.cardTitle}>Görünüm & Stil</Text>
        <Text style={s.miniLabel}>Tema</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', marginBottom: 10 }}>
          <Pill label="Koyu Tema" selected={themeMode === 'dark'} onPress={() => onChangeThemeMode('dark')} />
          <Pill label="Açık Tema" selected={themeMode === 'light'} onPress={() => onChangeThemeMode('light')} />
        </View>
        <Text style={s.miniLabel}>Navigasyon Stili</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>
          <Pill label="Yüzen Alt Çubuk" selected={navLayout === 'floating'} onPress={() => onChangeNavLayout('floating')} />
          <Pill label="Kenar Çubuğu (Sidebar)" selected={navLayout === 'sidebar'} onPress={() => onChangeNavLayout('sidebar')} />
        </View>
      </View>

      {/* Background Daemon */}
      <View style={s.card}>
        <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' }}>
          <Text style={s.cardTitle}>Arkaplan Daemon Servisi</Text>
          <View style={[s.metaChip, { backgroundColor: daemonRunning ? C.successContainer : C.surfaceHigh }]}>
            <Text style={[s.metaChipText, { color: daemonRunning ? C.success : C.outline }]}>
              {daemonRunning ? '● Çalışıyor' : '○ Kapalı'}
            </Text>
          </View>
        </View>
        <Text style={s.cardDesc}>
          Başka bir uygulamaya geçtiğinizde veya ekran kapandığında uzak sunucu bağlantısını ve canlı logcat toplama akışını canlı tutar.
        </Text>
        <SettingRow
          title="Arkaplan Daemon'u Etkinleştir"
          description="Kalıcı düşük öncelikli bildirimle süreci uyanık tutar"
          value={daemonRunning}
          onToggle={onToggleDaemon}
        />
      </View>

      {/* Backup & Restore */}
      <View style={s.card}>
        <Text style={s.cardTitle}>Yedekleme & Geri Yükleme</Text>
        <Text style={s.cardDesc}>
          Tüm hedef uygulama yapılandırmalarını ve özel betikleri tek bir JSON dosyası olarak dışa aktarın veya geri yükleyin.
        </Text>
        <View style={{ flexDirection: 'row', gap: 8, marginTop: 8 }}>
          <TouchableOpacity style={[s.btnPrimary, { flex: 1 }]} onPress={onExportBackup}>
            <Text style={s.btnPrimaryText}>Yedeği Dışa Aktar</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.refreshBtn, { flex: 1, alignItems: 'center', justifyContent: 'center', paddingVertical: 11 }]}
            onPress={onImportBackup}
          >
            <Text style={s.refreshBtnText}>JSON Geri Yükle</Text>
          </TouchableOpacity>
        </View>
      </View>

      {/* Update Checker */}
      <View style={s.card}>
        <Text style={s.cardTitle}>Güncelleme Kontrolü</Text>
        <Text style={s.cardDesc}>
          Mevcut sürüm: v{appVersion.versionName} (build {appVersion.versionCode})
        </Text>
        {updateCheck.error && (
          <Text style={[s.hintText, { color: C.error, marginBottom: 8 }]}>Hata: {updateCheck.error}</Text>
        )}
        {updateCheck.latestVersion && !updateCheck.error && (
          <Text style={[s.hintText, { color: updateCheck.hasUpdate ? C.warning : C.success, marginBottom: 8 }]}>
            {updateCheck.hasUpdate
              ? `Yeni sürüm mevcut: v${updateCheck.latestVersion}`
              : `En güncel sürümü kullanıyorsunuz (v${updateCheck.latestVersion}).`}
          </Text>
        )}
        <View style={{ flexDirection: 'row', gap: 8 }}>
          <TouchableOpacity
            style={[s.btnPrimary, { flex: 1 }]}
            disabled={updateCheck.checking}
            onPress={onCheckForUpdates}
          >
            <Text style={s.btnPrimaryText}>
              {updateCheck.checking ? 'Kontrol ediliyor…' : 'Güncellemeleri Kontrol Et'}
            </Text>
          </TouchableOpacity>
          {updateCheck.hasUpdate && updateCheck.releaseUrl && (
            <TouchableOpacity
              style={[s.refreshBtn, { flex: 1, alignItems: 'center', justifyContent: 'center', paddingVertical: 11 }]}
              onPress={() => Linking.openURL(updateCheck.releaseUrl!)}
            >
              <Text style={s.refreshBtnText}>GitHub Release ↗</Text>
            </TouchableOpacity>
          )}
        </View>
      </View>

      {/* About */}
      <View style={s.card}>
        <Text style={s.cardTitle}>Hakkında</Text>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>Sürüm</Text><Text style={s.aboutValue}>{appVersion.versionName} (build {appVersion.versionCode})</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>Geliştirici</Text><Text style={s.aboutValue}>GokturkA</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>Cihaz ABI</Text><Text style={s.aboutValue}>{deviceAbi}</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>Framework</Text><Text style={s.aboutValue}>{moduleStatus.frameworkInfo || 'libxposed (API 102)'}</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>Algılama Yöntemi</Text><Text style={s.aboutValue}>{moduleStatus.method === 'self-scope' ? 'Vector Self-Scope (Birincil)' : moduleStatus.method}</Text></View>
        <View style={s.aboutRow}><Text style={s.aboutLabel}>Protokol</Text><Text style={s.aboutValue}>XHMP v1.0 (JSON-RPC / WS)</Text></View>
        <View style={[s.aboutRow, { borderBottomWidth: 0, paddingBottom: 2 }]}>
          <Text style={s.aboutLabel}>Modül Durumu</Text>
          <Text style={[s.aboutValue, { color: isActive ? C.success : C.error }]}>{isActive ? 'Aktif' : 'Pasif'}</Text>
        </View>
      </View>

      {/* Danger zone */}
      <View style={[s.card, { borderColor: C.errorContainer }]}>
        <Text style={[s.cardTitle, { color: C.error }]}>Tehlikeli Bölge</Text>
        <Text style={s.cardDesc}>
          Bu işlem tüm uygulama yapılandırmalarını ve özel scriptleri kalıcı olarak siler.
        </Text>
        <TouchableOpacity style={s.btnDanger} onPress={onResetAllData}>
          <Text style={s.btnDangerText}>Tüm Verileri Sıfırla</Text>
        </TouchableOpacity>
      </View>
    </ScrollView>
  );
};
