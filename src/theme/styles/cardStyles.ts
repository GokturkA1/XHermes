import { Platform, StyleSheet } from 'react-native';
import type { ThemePalette } from '../palettes';

export const createCardStyles = (C: ThemePalette) =>
  StyleSheet.create({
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
