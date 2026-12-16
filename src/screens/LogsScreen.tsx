import React, { useContext, useMemo } from 'react';
import { FlatList, Platform, ScrollView, Text, TouchableOpacity, View } from 'react-native';
import { Pill } from '../components/UiPrimitives';
import { useI18n } from '../i18n';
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
  const { t } = useI18n();
  const monoFont = Platform.select({ android: 'monospace', ios: 'Menlo', default: 'monospace' });

  const filtered = useMemo(
    () =>
      liveLogs
        .filter(l => {
          if (logFilterCat === 'all') return true;
          if (logFilterCat === 'error') return l.level === 'error' || l.level === 'warn';
          return l.category === logFilterCat;
        })
        .slice(-200)
        .reverse(),
    [liveLogs, logFilterCat],
  );

  const hasLogs = liveLogs.length > 0;

  return (
    <View style={{ flex: 1 }}>
      <View style={[s.card, { marginHorizontal: 16, marginTop: 12, marginBottom: 8 }]}>
        <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, marginBottom: 8 }}>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8, flex: 1, minWidth: 0 }}>
            <Text style={[s.cardTitle, { marginBottom: 0, flexShrink: 1 }]} numberOfLines={1}>
              {t('logs.title')}
            </Text>
            <View style={s.versionChip}>
              <Text style={s.versionChipText}>{liveLogs.length}</Text>
            </View>
          </View>
          <View style={[s.metaChip, { backgroundColor: logStreaming ? C.successContainer : C.surfaceHigh, flexShrink: 0 }]}>
            <Text style={[s.metaChipText, { color: logStreaming ? C.success : C.outline }]}>
              {logStreaming ? t('logs.streaming') : t('logs.stopped')}
            </Text>
          </View>
        </View>

        {!shizukuReady && (
          <Text style={[s.hintText, { color: C.warning, marginTop: 0, marginBottom: 8 }]}>
            {t('logs.shizukuRequired')}
          </Text>
        )}

        <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          <TouchableOpacity
            style={[s.btnPrimary, { paddingVertical: 8, paddingHorizontal: 14 }, !shizukuReady && { opacity: 0.4 }]}
            disabled={!shizukuReady}
            onPress={onToggleLogStream}
          >
            <Text style={s.btnPrimaryText}>{logStreaming ? t('logs.stop') : t('logs.start')}</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.refreshBtn, !shizukuReady && { opacity: 0.4 }]}
            disabled={!shizukuReady}
            onPress={onRefreshLogs}
          >
            <Text style={s.refreshBtnText}>{t('logs.refresh')}</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.refreshBtn, !hasLogs && { opacity: 0.4 }]}
            disabled={!hasLogs}
            onPress={onClearLogs}
          >
            <Text style={s.refreshBtnText}>{t('common.clear')}</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[s.refreshBtn, !hasLogs && { opacity: 0.4 }]}
            disabled={!hasLogs}
            onPress={onExportLogs}
          >
            <Text style={s.refreshBtnText}>{t('common.share')}</Text>
          </TouchableOpacity>
        </View>

        <ScrollView horizontal showsHorizontalScrollIndicator={false} style={{ marginTop: 10 }}>
          {([
            { k: 'all', label: t('logs.filterAll') },
            { k: 'xhermes', label: 'XHermes' },
            { k: 'js', label: 'JS' },
            { k: 'ffi', label: 'FFI' },
            { k: 'error', label: t('logs.filterErrors') },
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

      <FlatList
        data={filtered}
        keyExtractor={(l, idx) => l._uid || `${l.ts}-${l.tag}-${idx}`}
        style={{ flex: 1, paddingHorizontal: 16 }}
        contentContainerStyle={{ paddingBottom: 24 }}
        initialNumToRender={20}
        maxToRenderPerBatch={20}
        windowSize={7}
        ListEmptyComponent={
          <View style={s.card}>
            <Text style={[s.emptyText, { paddingVertical: 12 }]}>
              {liveLogs.length === 0 ? t('logs.empty') : t('logs.emptyFiltered')}
            </Text>
          </View>
        }
        renderItem={({ item: l }) => (
          <View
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
            <Text style={{ fontSize: 10, color: C.onSurfaceVar, fontFamily: monoFont }}>
              {l.timestamp} · [{l.tag}] ({String(l.category || 'xhermes').toUpperCase()})
            </Text>
            <Text
              style={{ fontSize: 12, color: C.onSurface, fontFamily: monoFont, marginTop: 2 }}
              selectable
            >
              {l.message}
            </Text>
          </View>
        )}
      />
    </View>
  );
};
