import { Platform, StyleSheet } from 'react-native';
import type { ThemePalette } from '../palettes';

export const createControlStyles = (C: ThemePalette) =>
  StyleSheet.create({
    // ─ Input & MD3 Search Bar ─
    input: {
      backgroundColor: C.surfaceLowest,
      borderColor: C.outlineVar,
      borderWidth: 1,
      borderRadius: 14,
      color: C.onSurface,
      paddingHorizontal: 14,
      paddingVertical: 11,
      fontSize: 14,
      marginBottom: 12,
    },
    searchBarWrap: {
      flexDirection: 'row',
      alignItems: 'center',
      backgroundColor: C.surfaceHigh,
      borderRadius: 999,
      borderWidth: 1,
      borderColor: C.outlineVar,
      paddingLeft: 16,
      paddingRight: 8,
      marginBottom: 12,
    },
    searchBarInput: {
      flex: 1,
      color: C.onSurface,
      fontSize: 14,
      paddingVertical: 10,
    },
    searchClearBtn: {
      width: 28,
      height: 28,
      borderRadius: 14,
      backgroundColor: C.surfaceBright,
      alignItems: 'center',
      justifyContent: 'center',
    },
    searchClearText: {
      color: C.onSurfaceVar,
      fontSize: 12,
      fontWeight: '700',
    },
    metaChip: {
      paddingHorizontal: 10,
      paddingVertical: 4,
      borderRadius: 999,
    },
    metaChipText: {
      fontSize: 11,
      fontWeight: '700',
    },
    sheetHandle: {
      width: 36,
      height: 4,
      borderRadius: 2,
      backgroundColor: C.outline,
      opacity: 0.45,
      alignSelf: 'center',
      marginBottom: 12,
    },

    // ─ Filter ─
    filterRow: {
      flexDirection: 'row',
      justifyContent: 'space-between',
      alignItems: 'center',
      marginBottom: 12,
      paddingHorizontal: 4,
    },
    filterText: {
      color: C.onSurface,
      fontSize: 14,
      fontWeight: '500',
    },

    // ─ App List ─
    appListContainer: {
      height: 220,
      borderRadius: 14,
      borderColor: C.outlineVar,
      borderWidth: 1,
      backgroundColor: C.surfaceLowest,
      overflow: 'hidden',
      marginBottom: 12,
    },
    appListScroll: {
      flex: 1,
    },
    appItem: {
      flexDirection: 'row',
      alignItems: 'center',
      paddingVertical: 14,
      paddingHorizontal: 16,
      borderBottomWidth: 1,
      borderBottomColor: C.outlineVar,
    },
    appLabel: {
      color: C.onSurface,
      fontSize: 14,
      fontWeight: '600',
    },
    appPkg: {
      color: C.onSurfaceVar,
      fontSize: 11,
      fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace',
      marginTop: 2,
    },
    rnBadge: {
      backgroundColor: C.primaryContainer,
      borderRadius: 8,
      paddingHorizontal: 8,
      paddingVertical: 4,
    },
    rnBadgeText: {
      color: C.onPrimaryContainer,
      fontSize: 10,
      fontWeight: '700',
    },

    // ─ Add Row ─
    addRow: {
      flexDirection: 'row',
      alignItems: 'center',
    },

    // ─ MD3 Stadium Buttons ─
    btnPrimary: {
      backgroundColor: C.primaryContainer,
      borderRadius: 999,
      paddingHorizontal: 22,
      paddingVertical: 13,
      alignItems: 'center',
      justifyContent: 'center',
    },
    btnPrimaryText: {
      color: C.onPrimaryContainer,
      fontSize: 14,
      fontWeight: '700',
      letterSpacing: 0.1,
    },
    btnDanger: {
      backgroundColor: C.errorContainer,
      borderRadius: 999,
      paddingVertical: 13,
      paddingHorizontal: 20,
      alignItems: 'center',
      marginTop: 14,
    },
    btnDangerCompact: {
      backgroundColor: C.errorContainer,
      borderRadius: 999,
      paddingVertical: 10,
      paddingHorizontal: 16,
      alignItems: 'center',
    },
    btnDangerText: {
      color: C.error,
      fontSize: 13,
      fontWeight: '700',
    },

    // ─ Package List ─
    pkgItem: {
      flexDirection: 'row',
      alignItems: 'center',
      backgroundColor: C.surfaceLowest,
      borderRadius: 14,
      marginBottom: 8,
      borderWidth: 1,
      borderColor: C.outlineVar,
      overflow: 'hidden',
    },
    pkgItemActive: {
      borderColor: C.primary,
      backgroundColor: C.secondaryContainer,
    },
    pkgTouch: {
      flex: 1,
      flexDirection: 'row',
      alignItems: 'center',
      paddingVertical: 16,
      paddingHorizontal: 16,
    },
    pkgDot: {
      width: 8,
      height: 8,
      borderRadius: 4,
      marginRight: 12,
    },
    pkgName: {
      flex: 1,
      color: C.onSurface,
      fontSize: 14,
      fontWeight: '600',
    },
    pkgIconBtn: {
      width: 34,
      height: 34,
      borderRadius: 17,
      alignItems: 'center',
      justifyContent: 'center',
      borderWidth: 1,
      borderColor: C.outlineVar,
    },
    pkgDelText: {
      color: C.error,
      fontSize: 16,
      fontWeight: '700',
    },

    // ─ Setting Row ─
    settingRow: {
      flexDirection: 'row',
      justifyContent: 'space-between',
      alignItems: 'center',
      paddingVertical: 14,
      paddingHorizontal: 4,
    },
    settingTextWrap: {
      flex: 1,
      marginRight: 14,
    },
    settingTitle: {
      fontSize: 15,
      fontWeight: '600',
      color: C.onSurface,
    },
    settingDesc: {
      fontSize: 12,
      color: C.onSurfaceVar,
      lineHeight: 17,
      marginTop: 3,
    },

    // ─ Pill (MD3 Filter Chip) ─
    pill: {
      borderColor: C.outlineVar,
      borderWidth: 1,
      borderRadius: 10,
      backgroundColor: C.surfaceLowest,
      paddingHorizontal: 14,
      paddingVertical: 8,
      marginRight: 8,
      marginBottom: 4,
    },
    pillSelected: {
      borderColor: C.primary,
      backgroundColor: C.primaryContainer,
    },
    pillText: {
      color: C.onSurfaceVar,
      fontSize: 12,
      fontWeight: '600',
    },
    pillTextSelected: {
      color: C.onPrimaryContainer,
      fontWeight: '700',
    },

    // ─ Labels / Hints ─
    miniLabel: {
      color: C.onSurfaceVar,
      fontSize: 12,
      fontWeight: '600',
      marginBottom: 8,
    },
    emptyText: {
      color: C.onSurfaceVar,
      fontSize: 13,
      textAlign: 'center',
      paddingVertical: 20,
    },
    hintText: {
      fontSize: 12,
      color: C.onSurfaceVar,
      marginTop: 10,
      lineHeight: 16,
    },

    // ─ Type Row ─
    typeRow: {
      flexDirection: 'row',
      alignItems: 'center',
      flexWrap: 'wrap',
      rowGap: 6,
      marginBottom: 12,
    },
  });
