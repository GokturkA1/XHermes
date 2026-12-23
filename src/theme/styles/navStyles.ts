import { Platform, StyleSheet } from 'react-native';
import type { ThemePalette } from '../palettes';

export const createNavStyles = (C: ThemePalette) =>
  StyleSheet.create({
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
  });
