import React, { useContext } from 'react';
import { Modal, Platform, ScrollView, Text, TouchableOpacity, View } from 'react-native';
import { AnimatedModalCard } from './AnimatedViews';
import { useI18n } from '../i18n';
import { ThemeCtx } from '../theme/theme';

export type DialogTone = 'danger' | 'primary' | 'warning' | 'success';

export interface ConfirmDialogState {
  visible: boolean;
  title: string;
  subtitle?: string;
  highlightTag?: string;
  message: string;
  confirmLabel?: string;
  cancelLabel?: string;
  destructive?: boolean;
  singleAction?: boolean;
  tone?: DialogTone;
  onConfirm?: () => void;
}

interface ConfirmDialogProps {
  dialog: ConfirmDialogState | null;
  onClose: () => void;
}

export const ConfirmDialog: React.FC<ConfirmDialogProps> = ({ dialog, onClose }) => {
  const { C } = useContext(ThemeCtx);
  const { t } = useI18n();
  if (!dialog || !dialog.visible) return null;

  const tone: DialogTone = dialog.tone || (dialog.destructive === false ? 'primary' : 'danger');
  const accentBg =
    tone === 'danger'
      ? C.errorContainer
      : tone === 'warning'
        ? C.warningContainer
        : tone === 'success'
          ? C.successContainer
          : C.primaryContainer;
  const accentFg =
    tone === 'danger'
      ? C.error
      : tone === 'warning'
        ? C.warning
        : tone === 'success'
          ? C.success
          : C.primary;
  const iconGlyph = tone === 'danger' ? '✕' : tone === 'success' ? '✓' : tone === 'warning' ? '!' : 'i';
  const confirmBg =
    tone === 'danger'
      ? C.error
      : tone === 'warning'
        ? C.warning
        : tone === 'success'
          ? C.success
          : C.primary;
  const confirmFg =
    tone === 'danger'
      ? C.onError
      : tone === 'warning'
        ? C.onWarning
        : tone === 'success'
          ? C.onSuccess
          : C.onPrimary;

  return (
    <Modal visible transparent statusBarTranslucent animationType="fade" onRequestClose={onClose}>
      <View
        style={{
          flex: 1,
          backgroundColor: 'rgba(0, 0, 0, 0.62)',
          justifyContent: 'center',
          alignItems: 'center',
          padding: 24,
        }}
      >
        <AnimatedModalCard
          visible={dialog.visible}
          style={{
            width: '100%',
            maxWidth: 380,
            backgroundColor: C.surface,
            borderRadius: 24,
            borderWidth: 1,
            borderColor: tone === 'danger' ? C.errorContainer : C.outlineVar,
            padding: 22,
            elevation: 12,
          }}
        >
          {/* Icon + Header */}
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 12, marginBottom: 12 }}>
            <View
              style={{
                width: 42,
                height: 42,
                borderRadius: 14,
                backgroundColor: accentBg,
                justifyContent: 'center',
                alignItems: 'center',
              }}
            >
              <Text style={{ fontSize: 18, fontWeight: '800', color: accentFg }}>
                {iconGlyph}
              </Text>
            </View>
            <View style={{ flex: 1 }}>
              <Text style={{ fontSize: 17, fontWeight: '800', color: C.onSurface }}>
                {dialog.title}
              </Text>
              {dialog.subtitle ? (
                <Text style={{ fontSize: 12, color: C.outline, marginTop: 2 }}>
                  {dialog.subtitle}
                </Text>
              ) : null}
            </View>
          </View>

          {/* Highlighted package / target chip */}
          {dialog.highlightTag ? (
            <View
              style={{
                backgroundColor: C.surfaceHigh,
                borderRadius: 12,
                paddingHorizontal: 12,
                paddingVertical: 8,
                marginBottom: 12,
                borderWidth: 1,
                borderColor: C.outlineVar,
              }}
            >
              <Text
                style={{
                  fontFamily: Platform.select({ android: 'monospace', ios: 'Menlo', default: 'monospace' }),
                  fontSize: 12.5,
                  fontWeight: '700',
                  color: C.primary,
                }}
                numberOfLines={1}
                ellipsizeMode="middle"
              >
                {dialog.highlightTag}
              </Text>
            </View>
          ) : null}

          <ScrollView style={{ maxHeight: 280, marginBottom: 20 }} bounces={false}>
            <Text style={{ fontSize: 13.5, lineHeight: 20, color: C.onSurfaceVar }}>
              {dialog.message}
            </Text>
          </ScrollView>

          {/* Action buttons */}
          <View style={{ flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'flex-end', gap: 10 }}>
            {!dialog.singleAction && (
              <TouchableOpacity
                onPress={onClose}
                activeOpacity={0.75}
                style={{
                  paddingVertical: 10,
                  paddingHorizontal: 18,
                  borderRadius: 14,
                  backgroundColor: C.surfaceHigh,
                }}
              >
                <Text style={{ fontSize: 13.5, fontWeight: '700', color: C.onSurface }}>
                  {dialog.cancelLabel || t('common.cancel')}
                </Text>
              </TouchableOpacity>
            )}
            <TouchableOpacity
              onPress={() => {
                const cb = dialog.onConfirm;
                onClose();
                if (cb) cb();
              }}
              activeOpacity={0.8}
              style={{
                paddingVertical: 10,
                paddingHorizontal: 18,
                borderRadius: 14,
                backgroundColor: confirmBg,
              }}
            >
              <Text style={{ fontSize: 13.5, fontWeight: '800', color: confirmFg }}>
                {dialog.confirmLabel || (dialog.singleAction ? t('common.ok') : t('common.delete'))}
              </Text>
            </TouchableOpacity>
          </View>
        </AnimatedModalCard>
      </View>
    </Modal>
  );
};
