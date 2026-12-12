import React, { useContext } from 'react';
import { ScrollView, Text, TouchableOpacity, View } from 'react-native';
import { Pill } from '../components/UiPrimitives';
import { ThemeCtx } from '../theme/theme';
import { LiveLogItem } from '../types/xhermes';

export type LogFilterCategory = 'all' | 'xhermes' | 'js' | 'ffi' | 'error';

interface LogsScreenProps {
  liveLogs: LiveLogItem[];
  logStreaming: boolean;
  logFilterCat: LogFilterCategory;
  onChangeFilterCat: (cat: LogFilterCategory) => void;
  shizukuReady: boolean;
  onToggleLogStream: () => void;
  onRefreshLogs: () => void;
  onClearLogs: () => void;
  onExportLogs: () => void;
}

export const LogsScreen: React.FC<LogsScreenProps> = ({
  liveLogs,
  logStreaming,
  logFilterCat,
  onChangeFilterCat,
  shizukuReady,
  onToggleLogStream,
  onRefreshLogs,
  onClearLogs,
  onExportLogs,
}) => {
  const { C, s } = useContext(ThemeCtx);

  const filtered = liveLogs
    .filter(l => {
      if (logFilterCat === 'all') return true;
      if (logFilterCat === 'error') return l.level === 'error' || l.level === 'warn';
      return l.category === logFilterCat;
    })
    .slice(-200)
    .reverse();

  return (
    <View style={{ flex: 1 }}>
      <View style={[s.card, { marginHorizontal: 16, marginTop: 12, marginBottom: 8 }]}>
        <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginBottom: 8 }}>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
            <Text style={[s.cardTitle, { marginBottom: 0 }]}>Logcat Akışı</Text>
            <View style={s.versionChip}>
              <Text style={s.versionChipText}>{liveLogs.length}</Text>
            </View>
          </View>
          <View style={[s.metaChip, { backgroundColor: logStreaming ? C.successContainer : C.surfaceHigh }]}>
            <Text style={[s.metaChipText, { color: logStreaming ? C.success : C.outline }]}>
              {logStreaming ? '● Akıyor' : '○ Durduruldu'}
            </Text>
          </View>
        </View>

        {!shizukuReady && (
          <Text style={[s.hintText, { color: C.warning, marginTop: 0, marginBottom: 8 }]}>
            Canlı logcat akışı için Ana Sayfa üzerinden Shizuku / Sui izni verilmelidir.
          </Text>
        )}

        <View style={{ flexDirection: 'row', gap: 8, flexWrap: 'wrap' }}>
          <TouchableOpacity
            style={[s.btnPrimary, { paddingVertical: 8, paddingHorizontal: 14 }, !shizukuReady && { opacity: 0.4 }]}
            disabled={!shizukuReady}
            onPress={onToggleLogStream}
          >
            <Text style={s.btnPrimaryText}>{logStreaming ? '⏹ Durdur' : '▶ Başlat'}</Text>
          </TouchableOpacity>
          <TouchableOpacity style={s.refreshBtn} onPress={onRefreshLogs}>
            <Text style={s.refreshBtnText}>↻ Yenile</Text>
          </TouchableOpacity>
          <TouchableOpacity style={s.refreshBtn} onPress={onClearLogs}>
            <Text style={s.refreshBtnText}>Temizle</Text>
          </TouchableOpacity>
          <TouchableOpacity style={s.refreshBtn} onPress={onExportLogs}>
            <Text style={s.refreshBtnText}>Paylaş</Text>
          </TouchableOpacity>
        </View>

        <ScrollView horizontal showsHorizontalScrollIndicator={false} style={{ marginTop: 10 }}>
          {([
            { k: 'all', label: 'Tümü' },
            { k: 'xhermes', label: 'XHermes' },
            { k: 'js', label: 'JS' },
            { k: 'ffi', label: 'FFI' },
            { k: 'error', label: 'Hatalar' },
          ] as const).map(f => (
            <Pill
              key={f.k}
              label={f.label}
              selected={logFilterCat === f.k}
              onPress={() => onChangeFilterCat(f.k)}
            />
          ))}
        </ScrollView>
      </View>

      <ScrollView style={{ flex: 1, paddingHorizontal: 16 }} contentContainerStyle={{ paddingBottom: 24 }}>
        {filtered.map((l, idx) => (
          <View
            key={`${l.ts}-${idx}`}
            style={{
              backgroundColor: C.surfaceContainer,
              borderLeftWidth: 3,
              borderLeftColor:
                l.level === 'error'
                  ? C.error
                  : l.level === 'warn'
                    ? C.warning
                    : l.category === 'ffi'
                      ? C.tertiary
                      : C.primary,
              borderRadius: 10,
              padding: 9,
              marginBottom: 6,
              borderWidth: 1,
              borderColor: C.outlineVar,
            }}
          >
            <Text style={{ fontSize: 10, color: C.onSurfaceVar, fontFamily: 'monospace' }}>
              {l.timestamp} · [{l.tag}] ({String(l.category || 'xhermes').toUpperCase()})
            </Text>
            <Text style={{ fontSize: 12, color: C.onSurface, fontFamily: 'monospace', marginTop: 2 }}>
              {l.message}
            </Text>
          </View>
        ))}
        {liveLogs.length === 0 && (
          <View style={s.card}>
            <Text style={[s.emptyText, { paddingVertical: 12 }]}>
              Henüz log kaydı yok. Shizuku izni verdikten sonra ▶ Başlat butonuna dokunun; arkaplanda log toplamak için Ayarlar'dan Arkaplan Daemon'u açabilirsiniz.
            </Text>
          </View>
        )}
      </ScrollView>
    </View>
  );
};
