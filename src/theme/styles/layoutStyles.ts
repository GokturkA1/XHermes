import { StyleSheet } from 'react-native';
import type { ThemePalette } from '../palettes';

export const createLayoutStyles = (C: ThemePalette) =>
  StyleSheet.create({
    root: {
      flex: 1,
      backgroundColor: C.bg,
    },
    loadingWrap: {
      flex: 1,
      backgroundColor: C.bg,
      justifyContent: 'center',
      alignItems: 'center',
    },
    loadingText: {
      color: C.primary,
      marginTop: 16,
      fontSize: 15,
      fontWeight: '600',
    },
    scroll: {
      paddingHorizontal: 16,
      paddingTop: 12,
      paddingBottom: 24,
    },

    // ─ MD3 Top App Bar ─
    topBar: {
      flexDirection: 'row',
      alignItems: 'center',
      justifyContent: 'space-between',
      paddingHorizontal: 18,
      paddingBottom: 12,
      backgroundColor: C.bg,
      borderBottomWidth: 1,
      borderBottomColor: C.outlineVar,
    },
    topBarLeft: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 8,
      flex: 1,
      minWidth: 0,
      marginRight: 10,
    },
    topBarTitle: {
      fontSize: 22,
      fontWeight: '700',
      color: C.onSurface,
      letterSpacing: -0.3,
      flexShrink: 1,
    },
    versionChip: {
      backgroundColor: C.surfaceHigh,
      borderRadius: 999,
      paddingHorizontal: 9,
      paddingVertical: 3,
      borderWidth: 1,
      borderColor: C.outlineVar,
      flexShrink: 0,
    },
    versionChipText: {
      color: C.primary,
      fontSize: 11,
      fontWeight: '700',
    },
    topBarRight: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 6,
      flexShrink: 0,
    },
    topStatusPill: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 5,
      paddingHorizontal: 10,
      paddingVertical: 5,
      borderRadius: 999,
    },
    topStatusText: {
      fontSize: 11,
      fontWeight: '700',
    },
    topRemotePill: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 5,
      paddingHorizontal: 9,
      paddingVertical: 5,
      borderRadius: 999,
      backgroundColor: C.primaryContainer,
    },
    topRemoteText: {
      color: C.onPrimaryContainer,
      fontSize: 11,
      fontWeight: '700',
    },
    topDot: {
      width: 6,
      height: 6,
      borderRadius: 3,
    },

    // ─ Toast ─
    toast: {
      position: 'absolute',
      bottom: 100,
      left: 24,
      right: 24,
      backgroundColor: C.surfaceHigh,
      paddingVertical: 14,
      paddingHorizontal: 20,
      borderRadius: 16,
      alignItems: 'center',
      zIndex: 9999,
      elevation: 8,
      borderWidth: 1,
      borderColor: C.outlineVar,
    },
    toastText: {
      color: C.onSurface,
      fontSize: 14,
      fontWeight: '500',
      textAlign: 'center',
    },

    // ─ Divider ─
    divider: {
      height: 1,
      backgroundColor: C.outlineVar,
      marginVertical: 12,
    },

    // ─ Section Header ─
    sectionHeader: {
      marginBottom: 14,
    },
    sectionTitle: {
      fontSize: 20,
      fontWeight: '700',
      color: C.onSurface,
      letterSpacing: -0.3,
    },
    sectionSubtitle: {
      fontSize: 13,
      color: C.onSurfaceVar,
      marginTop: 2,
    },

    // ─ Offset ─
    offsetRow: {
      flexDirection: 'row',
      gap: 8,
      marginTop: 12,
    },
    offsetBtn: {
      flex: 1,
      backgroundColor: C.primaryContainer,
      borderRadius: 999,
      paddingVertical: 12,
      alignItems: 'center',
    },
    offsetBtnText: {
      color: C.onPrimaryContainer,
      fontSize: 13,
      fontWeight: '700',
    },

    refreshBtn: {
      backgroundColor: C.surfaceHigh,
      borderRadius: 999,
      paddingHorizontal: 12,
      paddingVertical: 6,
      borderWidth: 1,
      borderColor: C.outlineVar,
      flexShrink: 0,
    },
    refreshBtnText: {
      color: C.primary,
      fontSize: 12,
      fontWeight: '600',
    },
  });
