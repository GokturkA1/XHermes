import React, { useContext } from 'react';
import { Modal, Text, TouchableOpacity, View } from 'react-native';
import { ThemeCtx } from '../theme/theme';

export interface ConfirmDialogState {
  visible: boolean;
  title: string;
  subtitle?: string;
  highlightTag?: string;
  message: string;
  confirmLabel?: string;
  cancelLabel?: string;
  destructive?: boolean;
  onConfirm: () => void;
}

interface ConfirmDialogProps {
  dialog: ConfirmDialogState | null;
  onClose: () => void;
}

export const ConfirmDialog: React.FC<ConfirmDialogProps> = ({ dialog, onClose }) => {
  const { C } = useContext(ThemeCtx);
  if (!dialog || !dialog.visible) return null;

  const isDanger = dialog.destructive !== false;
  const accentBg = isDanger ? C.errorContainer : C.primaryContainer;
  const accentFg = isDanger ? C.error : C.primary;

  return (
    <Modal visible transparent animationType="fade" onRequestClose={onClose}>
      <View
        style={{
          flex: 1,
          backgroundColor: 'rgba(0, 0, 0, 0.62)',
          justifyContent: 'center',
          alignItems: 'center',
          padding: 24,
        }}
      >
        <View
          style={{
            width: '100%',
            maxWidth: 380,
            backgroundColor: C.surface,
            borderRadius: 24,
            borderWidth: 1,
            borderColor: isDanger ? C.errorContainer : C.outlineVar,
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
                {isDanger ? '✕' : '!'}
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
                  fontFamily: 'monospace',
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

          <Text style={{ fontSize: 13.5, lineHeight: 20, color: C.onSurfaceVar, marginBottom: 20 }}>
            {dialog.message}
          </Text>

          {/* Action buttons */}
          <View style={{ flexDirection: 'row', justifyContent: 'flex-end', gap: 10 }}>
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
                {dialog.cancelLabel || 'Vazgeç'}
              </Text>
            </TouchableOpacity>
            <TouchableOpacity
              onPress={() => {
                const cb = dialog.onConfirm;
                onClose();
                cb();
              }}
              activeOpacity={0.8}
              style={{
                paddingVertical: 10,
                paddingHorizontal: 18,
                borderRadius: 14,
                backgroundColor: isDanger ? C.error : C.primary,
              }}
            >
              <Text style={{ fontSize: 13.5, fontWeight: '800', color: isDanger ? '#1F0005' : C.onPrimary }}>
                {dialog.confirmLabel || 'Kaldır'}
              </Text>
            </TouchableOpacity>
          </View>
        </View>
      </View>
    </Modal>
  );
};
