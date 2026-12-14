import React, { useContext } from 'react';
import {
  ActivityIndicator,
  Modal,
  ScrollView,
  Text,
  TextInput,
  TouchableOpacity,
  View,
} from 'react-native';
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

  const q = search.trim().toLowerCase();
  const fns = data ? data.functions.filter(n => !q || n.toLowerCase().includes(q)) : [];
  const objs = data ? [...data.objects, ...data.other].filter(n => !q || n.toLowerCase().includes(q)) : [];

  return (
    <Modal visible={lib !== null} animationType="slide" transparent onRequestClose={onClose}>
      <View style={{ flex: 1, backgroundColor: 'rgba(0,0,0,0.72)', justifyContent: 'flex-end' }}>
        <View
          style={{
            backgroundColor: C.surface,
            borderTopLeftRadius: 28,
            borderTopRightRadius: 28,
            paddingHorizontal: 16,
            paddingTop: 10,
            paddingBottom: 18,
            maxHeight: '82%',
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
                  {t('symbols.counts', { fns: data.functions.length, objs: data.objects.length, total: data.total })}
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

          {error && (
            <Text style={{ color: C.error, fontSize: 13, paddingVertical: 12 }}>{error}</Text>
          )}

          {data && !loading && (
            <ScrollView style={{ maxHeight: 380 }} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator>
              {fns.length === 0 && objs.length === 0 ? (
                <Text style={{ color: C.outline, fontSize: 12, paddingVertical: 12 }}>{t('symbols.empty')}</Text>
              ) : (
                <View style={{ gap: 6 }}>
                  {fns.length > 0 && (
                    <Text style={[s.miniLabel, { color: C.primary, marginTop: 4 }]}>{t('symbols.functionsHeader', { count: fns.length })}</Text>
                  )}
                  {fns.slice(0, 300).map((sym, idx) => (
                    <View
                      key={`fn-${idx}`}
                      style={{
                        paddingHorizontal: 10,
                        paddingVertical: 8,
                        borderRadius: 8,
                        backgroundColor: C.surfaceHigh,
                      }}
                    >
                      <Text style={{ color: C.success, fontFamily: 'monospace', fontSize: 12 }}>{sym}</Text>
                    </View>
                  ))}
                  {objs.length > 0 && (
                    <Text style={[s.miniLabel, { color: C.tertiary, marginTop: 10 }]}>{t('symbols.objectsHeader', { count: objs.length })}</Text>
                  )}
                  {objs.slice(0, 150).map((sym, idx) => (
                    <View
                      key={`obj-${idx}`}
                      style={{
                        paddingHorizontal: 10,
                        paddingVertical: 7,
                        borderRadius: 8,
                        backgroundColor: C.bg,
                      }}
                    >
                      <Text style={{ color: C.onSurfaceVar, fontFamily: 'monospace', fontSize: 12 }}>{sym}</Text>
                    </View>
                  ))}
                </View>
              )}
            </ScrollView>
          )}
        </View>
      </View>
    </Modal>
  );
};
