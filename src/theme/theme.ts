import React from 'react';
import { Platform, StyleSheet } from 'react-native';

export const DARK_PALETTE = {
  bg: '#110F15',
  surfaceLowest: '#15131A',
  surface: '#1B1921',
  surfaceContainer: '#1D1A24',
  surfaceHigh: '#26232F',
  surfaceBright: '#332F3D',
  primary: '#D0BCFF',
  primaryDim: '#B69DF8',
  onPrimary: '#381E72',
  primaryContainer: '#4F378B',
  onPrimaryContainer: '#EADDFF',
  secondary: '#CCC2DC',
  secondaryContainer: '#4A4458',
  onSecondaryContainer: '#E8DEF8',
  tertiary: '#EFB8C8',
  tertiaryContainer: '#633B48',
  onBg: '#E6E0E9',
  onSurface: '#ECE6F0',
  onSurfaceVar: '#B8B2C2',
  outline: '#8E8899',
  outlineVar: '#363240',
  success: '#A8DAB5',
  successContainer: '#174A24',
  onSuccess: '#062610',
  error: '#F2B8B5',
  errorContainer: '#6E1915',
  onError: '#601410',
  warning: '#FFD599',
  warningContainer: '#4A3615',
  onWarning: '#241900',
  scrim: '#000000',
};

export const LIGHT_PALETTE: typeof DARK_PALETTE = {
  bg: '#F6F4FA',
  surfaceLowest: '#FFFFFF',
  surface: '#FFFFFF',
  surfaceContainer: '#EFEBF7',
  surfaceHigh: '#E7E1F2',
  surfaceBright: '#DDD5EC',
  primary: '#6750A4',
  primaryDim: '#7E67BE',
  onPrimary: '#FFFFFF',
  primaryContainer: '#EADDFF',
  onPrimaryContainer: '#21005D',
  secondary: '#625B71',
  secondaryContainer: '#E8DEF8',
  onSecondaryContainer: '#1D192B',
  tertiary: '#7D5260',
  tertiaryContainer: '#FFD8E4',
  onBg: '#1C1B1F',
  onSurface: '#1D1B20',
  onSurfaceVar: '#49454F',
  outline: '#79747E',
  outlineVar: '#D6CFE3',
  success: '#1B6E33',
  successContainer: '#D7F3DF',
  onSuccess: '#FFFFFF',
  error: '#B3261E',
  errorContainer: '#F9DEDC',
  onError: '#FFFFFF',
  warning: '#8A5200',
  warningContainer: '#FFE8C2',
  onWarning: '#FFFFFF',
  scrim: '#000000',
};

export type ThemePalette = typeof DARK_PALETTE;
export type ThemeMode = 'dark' | 'light';
export type NavLayoutMode = 'floating' | 'sidebar';

export const createStyles = (C: ThemePalette) =>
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

    // ─ Hero Card ─
    heroCard: {
      backgroundColor: C.surfaceContainer,
      borderRadius: 24,
      padding: 20,
      marginBottom: 16,
      borderWidth: 1,
    },
    heroTop: {
      flexDirection: 'row',
      alignItems: 'center',
      marginBottom: 14,
    },
    heroIconWrap: {
      width: 48,
      height: 48,
      justifyContent: 'center',
      alignItems: 'center',
      marginRight: 14,
    },
    heroPulse: {
      position: 'absolute',
      width: 48,
      height: 48,
      borderRadius: 24,
    },
    heroDot: {
      width: 16,
      height: 16,
      borderRadius: 8,
    },
    heroTextWrap: {
      flex: 1,
    },
    heroTitle: {
      fontSize: 21,
      fontWeight: '700',
      color: C.onSurface,
      letterSpacing: -0.3,
    },
    heroVersion: {
      fontSize: 12,
      color: C.onSurfaceVar,
      marginTop: 2,
    },
    heroActionsRow: {
      flexDirection: 'row',
      justifyContent: 'space-between',
      alignItems: 'center',
      flexWrap: 'wrap',
      gap: 8,
    },
    statusBadge: {
      alignSelf: 'flex-start',
      paddingHorizontal: 12,
      paddingVertical: 6,
      borderRadius: 999,
    },
    statusBadgeText: {
      fontSize: 12,
      fontWeight: '700',
      letterSpacing: 0.2,
    },
    heroHint: {
      fontSize: 12,
      color: C.onSurfaceVar,
      marginTop: 10,
      lineHeight: 17,
    },

    // ─ Stats ─
    statsRow: {
      flexDirection: 'row',
      gap: 8,
      marginBottom: 16,
    },
    statCard: {
      flex: 1,
      backgroundColor: C.surfaceContainer,
      borderRadius: 18,
      paddingVertical: 14,
      paddingHorizontal: 6,
      alignItems: 'center',
      borderWidth: 1,
      borderColor: C.outlineVar,
    },
    statValue: {
      fontSize: 22,
      fontWeight: '700',
      color: C.primary,
    },
    statLabel: {
      fontSize: 11,
      color: C.onSurfaceVar,
      marginTop: 3,
      fontWeight: '600',
    },

    // ─ Card ─
    card: {
      backgroundColor: C.surfaceContainer,
      borderRadius: 20,
      padding: 18,
      marginBottom: 14,
      borderWidth: 1,
      borderColor: C.outlineVar,
    },
    cardTitle: {
      fontSize: 17,
      fontWeight: '700',
      color: C.onSurface,
      marginBottom: 14,
      letterSpacing: -0.2,
    },
    cardDesc: {
      fontSize: 13,
      color: C.onSurfaceVar,
      lineHeight: 19,
      marginBottom: 8,
    },

    // ─ Guide Steps ─
    guideStep: {
      flexDirection: 'row',
      alignItems: 'flex-start',
      marginBottom: 12,
    },
    guideNum: {
      width: 24,
      height: 24,
      borderRadius: 12,
      backgroundColor: C.primaryContainer,
      justifyContent: 'center',
      alignItems: 'center',
      marginRight: 12,
      marginTop: 1,
    },
    guideNumText: {
      color: C.onPrimaryContainer,
      fontSize: 12,
      fontWeight: '700',
    },
    guideText: {
      flex: 1,
      fontSize: 13,
      color: C.onSurfaceVar,
      lineHeight: 19,
    },
    bold: {
      fontWeight: '700',
      color: C.primary,
    },

    // ─ Hook List ─
    hookItem: {
      flexDirection: 'row',
      alignItems: 'center',
      paddingVertical: 10,
      borderBottomWidth: 1,
      borderBottomColor: C.outlineVar,
    },
    hookDot: {
      width: 8,
      height: 8,
      borderRadius: 4,
      backgroundColor: C.success,
      marginRight: 12,
    },
    hookText: {
      flex: 1,
      color: C.onSurface,
      fontSize: 13,
      fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace',
    },
    hookBadge: {
      backgroundColor: C.tertiaryContainer,
      paddingHorizontal: 8,
      paddingVertical: 3,
      borderRadius: 8,
      marginLeft: 8,
    },
    hookBadgeText: {
      color: C.tertiary,
      fontSize: 10,
      fontWeight: '700',
    },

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
    pkgDel: {
      paddingHorizontal: 14,
      paddingVertical: 14,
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

    // ─ Divider ─
    divider: {
      height: 1,
      backgroundColor: C.outlineVar,
      marginVertical: 12,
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

    // ─ About ─
    aboutRow: {
      flexDirection: 'row',
      justifyContent: 'space-between',
      alignItems: 'center',
      paddingVertical: 10,
      borderBottomWidth: 1,
      borderBottomColor: C.outlineVar,
    },
    aboutLabel: {
      fontSize: 13,
      color: C.onSurfaceVar,
      marginRight: 12,
    },
    aboutValue: {
      fontSize: 13,
      color: C.onSurface,
      fontWeight: '600',
      flexShrink: 1,
      textAlign: 'right',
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

    // ─ Floating Pill Navigation Bar ─
    floatingNavWrap: {
      paddingHorizontal: 12,
      paddingTop: 4,
      paddingBottom: Platform.OS === 'ios' ? 20 : 14,
      backgroundColor: 'transparent',
    },
    floatingNav: {
      flexDirection: 'row',
      backgroundColor: C.surfaceContainer,
      borderRadius: 28,
      borderWidth: 1,
      borderColor: C.outlineVar,
      paddingVertical: 8,
      paddingHorizontal: 6,
      elevation: 10,
      shadowColor: '#000',
      shadowOpacity: 0.28,
      shadowRadius: 12,
      shadowOffset: { width: 0, height: 6 },
    },

    // ─ Sidebar Navigation Rail ─
    sidebarRail: {
      width: 68,
      backgroundColor: C.surfaceContainer,
      borderRightWidth: 1,
      borderRightColor: C.outlineVar,
      alignItems: 'center',
      paddingBottom: 16,
      gap: 8,
    },
    sidebarItem: {
      width: 56,
      alignItems: 'center',
      justifyContent: 'center',
      paddingVertical: 4,
    },
    sidebarIndicator: {
      width: 44,
      height: 32,
      borderRadius: 999,
      justifyContent: 'center',
      alignItems: 'center',
      marginBottom: 3,
    },
    navItem: {
      flex: 1,
      alignItems: 'center',
      justifyContent: 'center',
      paddingVertical: 2,
      paddingHorizontal: 2,
    },
    navIndicator: {
      width: 44,
      height: 28,
      borderRadius: 999,
      justifyContent: 'center',
      alignItems: 'center',
      marginBottom: 3,
    },
    navIndicatorActive: {
      backgroundColor: C.primaryContainer,
      borderWidth: 1,
      borderColor: C.outlineVar,
    },
    navLabel: {
      fontSize: 11,
      fontWeight: '500',
      color: C.onSurfaceVar,
      letterSpacing: -0.1,
      textAlign: 'center',
    },
    navLabelActive: {
      color: C.primary,
      fontWeight: '700',
    },

    // ─ Framework Hooked Badges ─
    hookedBadge: {
      backgroundColor: C.successContainer,
      borderRadius: 6,
      paddingHorizontal: 7,
      paddingVertical: 2,
    },
    hookedBadgeText: {
      color: C.success,
      fontSize: 10,
      fontWeight: '700',
    },
    notHookedBadge: {
      backgroundColor: C.errorContainer,
      borderRadius: 6,
      paddingHorizontal: 7,
      paddingVertical: 2,
    },
    notHookedBadgeText: {
      color: C.error,
      fontSize: 10,
      fontWeight: '700',
    },
  });

export type AppStyles = ReturnType<typeof createStyles>;

export const ThemeCtx = React.createContext<{ C: ThemePalette; s: AppStyles }>({
  C: DARK_PALETTE,
  s: createStyles(DARK_PALETTE),
});
