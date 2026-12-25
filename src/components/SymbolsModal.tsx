import React, { useContext, useMemo } from 'react';
import {
  ActivityIndicator,
  FlatList,
  KeyboardAvoidingView,
  Modal,
  Platform,
  Text,
  TextInput,
  TouchableOpacity,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { AnimatedModalCard } from './AnimatedViews';
import { KEYBOARD_AVOIDING_BEHAVIOR } from '../hooks/useKeyboardState';
import { useI18n } from '../i18n';
import { ThemeCtx } from '../theme/theme';
import { DynamicLibrary, LibrarySymbolsData } from '../types/xhermes';

interface SymbolsModalProps {
  lib: DynamicLibrary | null;
  loading: boolean;
  data: LibrarySymbolsData | null;
  error: string | null;
  search: string;
  onChangeSearch: (q: string) => void;
  onClose: () => void;
}

type SymbolListRow =
  | { key: string; kind: 'header'; title: string; color: string; topMargin: number }
  | { key: string; kind: 'fn'; name: string }
  | { key: string; kind: 'obj'; name: string }
  | { key: string; kind: 'note'; text: string };

const MAX_FUNCTIONS_SHOWN = 300;
const MAX_OBJECTS_SHOWN = 150;

export const SymbolsModal: React.FC<SymbolsModalProps> = ({
  lib,
  loading,
  data,
  error,
  search,
  onChangeSearch,
  onClose,
}) => {
  const { C, s } = useContext(ThemeCtx);
  const { t } = useI18n();
  const insets = useSafeAreaInsets();
  const monoFont = Platform.select({ android: 'monospace', ios: 'Menlo', default: 'monospace' });

  const { rows, totalObjectsCount } = useMemo(() => {
    if (!data) return { rows: [] as SymbolListRow[], totalObjectsCount: 0 };
    const q = search.trim().toLowerCase();
    const allObjs = [...data.objects, ...data.other];
    const fns = data.functions.filter(n => !q || n.toLowerCase().includes(q));
    const objs = allObjs.filter(n => !q || n.toLowerCase().includes(q));

    const out: SymbolListRow[] = [];
    if (fns.length > 0) {
      out.push({
        key: 'hdr-fns',
        kind: 'header',
        title: t('symbols.functionsHeader', { count: fns.length }),
        color: C.primary,
        topMargin: 4,
      });
      const shownFns = fns.slice(0, MAX_FUNCTIONS_SHOWN);
      shownFns.forEach((name, idx) => {
        out.push({ key: `fn-${idx}-${name}`, kind: 'fn', name });
      });
      if (fns.length > MAX_FUNCTIONS_SHOWN) {
        out.push({
          key: 'note-fns',
          kind: 'note',
          text: t('symbols.truncated', { shown: MAX_FUNCTIONS_SHOWN, total: fns.length }),
        });
      }
    }
    if (objs.length > 0) {
      out.push({
        key: 'hdr-objs',
        kind: 'header',
        title: t('symbols.objectsHeader', { count: objs.length }),
        color: C.tertiary,
        topMargin: 10,
      });
      const shownObjs = objs.slice(0, MAX_OBJECTS_SHOWN);
      shownObjs.forEach((name, idx) => {
        out.push({ key: `obj-${idx}-${name}`, kind: 'obj', name });
      });
      if (objs.length > MAX_OBJECTS_SHOWN) {
        out.push({
          key: 'note-objs',
          kind: 'note',
          text: t('symbols.truncated', { shown: MAX_OBJECTS_SHOWN, total: objs.length }),
        });
      }
    }
    return { rows: out, totalObjectsCount: allObjs.length };
  }, [data, search, t, C.primary, C.tertiary]);

  return (
    <Modal
      visible={lib !== null}
      animationType="slide"
      transparent
      statusBarTranslucent
      onRequestClose={onClose}
    >
      <KeyboardAvoidingView
        behavior={KEYBOARD_AVOIDING_BEHAVIOR}
        style={{ flex: 1, backgroundColor: 'rgba(0,0,0,0.72)', justifyContent: 'flex-end' }}
      >
        <AnimatedModalCard
          visible={lib !== null}
          style={{
            backgroundColor: C.surface,
            borderTopLeftRadius: 28,
            borderTopRightRadius: 28,
            paddingHorizontal: 16,
            paddingTop: 10,
            paddingBottom: Math.max(18, insets.bottom + 12),
            maxHeight: '84%',
            borderTopWidth: 1,
            borderColor: C.outlineVar,
          }}
        >
          <View style={s.sheetHandle} />
          <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
            <View style={{ flex: 1, minWidth: 0, marginRight: 8 }}>
              <Text style={{ color: C.primary, fontSize: 16, fontWeight: '700' }} numberOfLines={1}>
                {lib?.name} — {t('symbols.title')}
              </Text>
              {data && (
                <Text style={{ color: C.onSurfaceVar, fontSize: 11, marginTop: 2 }}>
                  {t('symbols.counts', { fns: data.functions.length, objs: totalObjectsCount, total: data.total })}
                </Text>
              )}
            </View>
            <TouchableOpacity
              onPress={onClose}
              style={{ paddingHorizontal: 12, paddingVertical: 6, borderRadius: 8, backgroundColor: C.surfaceHigh, flexShrink: 0 }}
            >
              <Text style={{ color: C.onSurface, fontWeight: '700', fontSize: 12 }}>{t('common.close')}</Text>
            </TouchableOpacity>
          </View>

          <TextInput
            style={[s.input, { marginBottom: 10 }]}
            placeholder={t('symbols.searchPlaceholder')}
            placeholderTextColor={C.outline}
            value={search}
            onChangeText={onChangeSearch}
            autoCapitalize="none"
            autoCorrect={false}
          />

          {loading && (
            <View style={{ paddingVertical: 28, alignItems: 'center' }}>
              <ActivityIndicator color={C.primary} />
              <Text style={{ color: C.onSurfaceVar, marginTop: 8, fontSize: 12 }}>{t('symbols.loading')}</Text>
            </View>
          )}

          {Boolean(error) && (
            <Text style={{ color: C.error, fontSize: 13, paddingVertical: 12 }}>{error}</Text>
          )}

          {data && !loading && (
            <FlatList
              data={rows}
              keyExtractor={item => item.key}
              style={{ maxHeight: 380 }}
              contentContainerStyle={{ gap: 6, paddingBottom: 8 }}
              keyboardShouldPersistTaps="handled"
              showsVerticalScrollIndicator
              initialNumToRender={24}
              maxToRenderPerBatch={24}
              ListEmptyComponent={
                <Text style={{ color: C.outline, fontSize: 12, paddingVertical: 12 }}>{t('symbols.empty')}</Text>
              }
              renderItem={({ item }) => {
                if (item.kind === 'header') {
                  return (
                    <Text style={[s.miniLabel, { color: item.color, marginTop: item.topMargin, marginBottom: 2 }]}>
                      {item.title}
                    </Text>
                  );
                }
                if (item.kind === 'note') {
                  return (
                    <Text style={{ color: C.onSurfaceVar, fontSize: 11, fontStyle: 'italic', paddingVertical: 4 }}>
                      {item.text}
                    </Text>
                  );
                }
                if (item.kind === 'fn') {
                  return (
                    <View
                      style={{
                        paddingHorizontal: 10,
                        paddingVertical: 8,
                        borderRadius: 8,
                        backgroundColor: C.surfaceHigh,
                      }}
                    >
                      <Text style={{ color: C.success, fontFamily: monoFont, fontSize: 12 }} selectable>
                        {item.name}
                      </Text>
                    </View>
                  );
                }
                return (
                  <View
                    style={{
                      paddingHorizontal: 10,
                      paddingVertical: 7,
                      borderRadius: 8,
                      backgroundColor: C.bg,
                    }}
                  >
                    <Text style={{ color: C.onSurfaceVar, fontFamily: monoFont, fontSize: 12 }} selectable>
                      {item.name}
                    </Text>
                  </View>
                );
              }}
            />
          )}
        </AnimatedModalCard>
      </KeyboardAvoidingView>
    </Modal>
  );
};
