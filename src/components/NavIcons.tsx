import React from 'react';
import { StyleSheet, View } from 'react-native';

export type NavTabKey = 'home' | 'apps' | 'modules' | 'scripts' | 'settings';

interface NavIconProps {
  name: NavTabKey;
  color: string;
  active?: boolean;
}

/**
 * Pure React Native geometric icons inside a uniform 20x20dp optical box.
 * Avoids mismatched Unicode glyph sizes/baselines across Android system fonts.
 */
export const NavIcon: React.FC<NavIconProps> = ({ name, color, active = false }) => {
  switch (name) {
    case 'home':
      return (
        <View style={styles.box}>
          {/* Roof (rotated chevron) */}
          <View
            style={[
              styles.homeRoof,
              { borderTopColor: color, borderLeftColor: color },
            ]}
          />
          {/* House body */}
          <View
            style={[
              styles.homeBody,
              {
                borderColor: color,
                backgroundColor: active ? color : 'transparent',
              },
            ]}
          />
        </View>
      );

    case 'apps':
      return (
        <View style={[styles.box, styles.gridWrap]}>
          {[0, 1, 2, 3].map((idx) => (
            <View
              key={idx}
              style={[
                styles.gridCell,
                {
                  borderColor: color,
                  backgroundColor: active ? color : 'transparent',
                },
              ]}
            />
          ))}
        </View>
      );

    case 'modules':
      return (
        <View style={styles.box}>
          {/* Top stacked layer */}
          <View
            style={[
              styles.modTop,
              {
                borderColor: color,
                backgroundColor: active ? color : 'transparent',
              },
            ]}
          />
          {/* Bottom stacked layers */}
          <View style={[styles.modLine, { backgroundColor: color, width: 15, marginTop: 2.5 }]} />
          <View style={[styles.modLine, { backgroundColor: color, width: 12, marginTop: 2.5, opacity: active ? 0.9 : 0.7 }]} />
        </View>
      );

    case 'scripts':
      return (
        <View style={[styles.box, styles.codeWrap]}>
          {/* Left chevron < */}
          <View
            style={[
              styles.chevronLeft,
              { borderLeftColor: color, borderBottomColor: color },
            ]}
          />
          {/* Center slash / */}
          <View style={[styles.codeSlash, { backgroundColor: color }]} />
          {/* Right chevron > */}
          <View
            style={[
              styles.chevronRight,
              { borderRightColor: color, borderTopColor: color },
            ]}
          />
        </View>
      );

    case 'settings':
      return (
        <View style={[styles.box, styles.slidersWrap]}>
          <View style={styles.sliderRow}>
            <View style={[styles.sliderTrack, { backgroundColor: color }]} />
            <View
              style={[
                styles.sliderKnob,
                {
                  left: 3,
                  borderColor: color,
                  backgroundColor: active ? color : '#1B1921',
                },
              ]}
            />
          </View>
          <View style={styles.sliderRow}>
            <View style={[styles.sliderTrack, { backgroundColor: color }]} />
            <View
              style={[
                styles.sliderKnob,
                {
                  right: 3,
                  borderColor: color,
                  backgroundColor: active ? color : '#1B1921',
                },
              ]}
            />
          </View>
          <View style={styles.sliderRow}>
            <View style={[styles.sliderTrack, { backgroundColor: color }]} />
            <View
              style={[
                styles.sliderKnob,
                {
                  left: 6,
                  borderColor: color,
                  backgroundColor: active ? color : '#1B1921',
                },
              ]}
            />
          </View>
        </View>
      );
  }
};

const styles = StyleSheet.create({
  box: {
    width: 20,
    height: 20,
    alignItems: 'center',
    justifyContent: 'center',
  },
  // Home
  homeRoof: {
    width: 11,
    height: 11,
    borderTopWidth: 2,
    borderLeftWidth: 2,
    borderTopLeftRadius: 2,
    transform: [{ rotate: '45deg' }],
    marginBottom: -5,
  },
  homeBody: {
    width: 12,
    height: 9,
    borderWidth: 1.8,
    borderTopWidth: 0,
    borderBottomLeftRadius: 2.5,
    borderBottomRightRadius: 2.5,
  },
  // Apps (2x2 grid)
  gridWrap: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    width: 17,
    height: 17,
    gap: 3,
    alignContent: 'center',
    justifyContent: 'center',
  },
  gridCell: {
    width: 6.5,
    height: 6.5,
    borderRadius: 2,
    borderWidth: 1.7,
  },
  // Modules (stacked package)
  modTop: {
    width: 16,
    height: 7,
    borderRadius: 2.5,
    borderWidth: 1.8,
  },
  modLine: {
    height: 2,
    borderRadius: 1,
  },
  // Scripts (< / >)
  codeWrap: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
  },
  chevronLeft: {
    width: 6.5,
    height: 6.5,
    borderLeftWidth: 2,
    borderBottomWidth: 2,
    borderBottomLeftRadius: 1,
    transform: [{ rotate: '45deg' }],
    marginRight: 1,
  },
  codeSlash: {
    width: 1.8,
    height: 13,
    borderRadius: 1,
    transform: [{ rotate: '16deg' }],
    marginHorizontal: 1.5,
  },
  chevronRight: {
    width: 6.5,
    height: 6.5,
    borderRightWidth: 2,
    borderTopWidth: 2,
    borderTopRightRadius: 1,
    transform: [{ rotate: '45deg' }],
    marginLeft: 1,
  },
  // Settings (MD3 sliders)
  slidersWrap: {
    justifyContent: 'space-between',
    paddingVertical: 2.5,
    width: 18,
    height: 18,
  },
  sliderRow: {
    width: '100%',
    height: 4,
    justifyContent: 'center',
    position: 'relative',
  },
  sliderTrack: {
    height: 1.7,
    width: '100%',
    borderRadius: 1,
    opacity: 0.75,
  },
  sliderKnob: {
    position: 'absolute',
    width: 5.5,
    height: 5.5,
    borderRadius: 3,
    borderWidth: 1.6,
  },
});
