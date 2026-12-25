import React, { useContext, useEffect, useRef, useState } from 'react';
import { Animated, LayoutChangeEvent, Text, TouchableOpacity, View } from 'react-native';
import { EdgeInsets } from 'react-native-safe-area-context';
import { ThemeCtx } from '../theme/theme';
import { NavIcon, NavTabKey } from './NavIcons';

export interface NavTabItem {
  key: NavTabKey;
  label: string;
  shortLabel: string;
}

interface FloatingNavBarProps {
  tabs: NavTabItem[];
  currentTab: NavTabKey;
  onSelectTab: (tab: NavTabKey) => void;
  insets: EdgeInsets;
}

const INDICATOR_HEIGHT = 30;
const NAV_HORIZONTAL_PADDING = 6;
const NAV_VERTICAL_PADDING = 8;

export const FloatingNavBar: React.FC<FloatingNavBarProps> = ({
  tabs,
  currentTab,
  onSelectTab,
  insets,
}) => {
  const { C, s } = useContext(ThemeCtx);
  const [barInnerWidth, setBarInnerWidth] = useState(0);
  const activeIdx = Math.max(0, tabs.findIndex(t => t.key === currentTab));

  const pillX = useRef(new Animated.Value(0)).current;
  const pillScale = useRef(new Animated.Value(1)).current;
  const hasSnappedInitial = useRef(false);
  const prevWidthRef = useRef(0);
  const animRef = useRef<Animated.CompositeAnimation | null>(null);

  const slotWidth = barInnerWidth > 0 && tabs.length > 0 ? barInnerWidth / tabs.length : 0;
  const pillWidth = slotWidth > 0 ? Math.min(54, Math.max(38, slotWidth - 8)) : 46;
  const targetX =
    slotWidth > 0 ? NAV_HORIZONTAL_PADDING + activeIdx * slotWidth + (slotWidth - pillWidth) / 2 : 0;

  useEffect(() => {
    if (barInnerWidth <= 0) return;

    const widthChanged = prevWidthRef.current !== barInnerWidth;
    prevWidthRef.current = barInnerWidth;

    if (!hasSnappedInitial.current || widthChanged) {
      hasSnappedInitial.current = true;
      animRef.current?.stop();
      pillX.setValue(targetX);
      pillScale.setValue(1);
      return;
    }

    animRef.current?.stop();
    const anim = Animated.parallel([
      Animated.spring(pillX, {
        toValue: targetX,
        stiffness: 280,
        damping: 26,
        mass: 0.85,
        useNativeDriver: true,
      }),
      Animated.sequence([
        Animated.timing(pillScale, {
          toValue: 0.92,
          duration: 70,
          useNativeDriver: true,
        }),
        Animated.spring(pillScale, {
          toValue: 1,
          stiffness: 320,
          damping: 20,
          useNativeDriver: true,
        }),
      ]),
    ]);
    animRef.current = anim;
    anim.start();
    return () => {
      anim.stop();
    };
  }, [activeIdx, barInnerWidth, targetX, pillX, pillScale]);

  const handleNavLayout = (e: LayoutChangeEvent) => {
    const measured = e.nativeEvent.layout.width - NAV_HORIZONTAL_PADDING * 2;
    if (measured > 0 && Math.abs(measured - barInnerWidth) > 0.5) {
      setBarInnerWidth(measured);
    }
  };

  return (
    <View
      style={[
        s.floatingNavWrap,
        {
          paddingBottom: Math.max(14, insets.bottom + 8),
          paddingLeft: 12 + insets.left,
          paddingRight: 12 + insets.right,
        },
      ]}
    >
      <View style={s.floatingNav} onLayout={handleNavLayout}>
        {/* Smooth sliding rounded-pill active indicator */}
        {barInnerWidth > 0 && (
          <Animated.View
            pointerEvents="none"
            style={{
              position: 'absolute',
              top: NAV_VERTICAL_PADDING + 1,
              left: 0,
              width: pillWidth,
              height: INDICATOR_HEIGHT,
              borderRadius: 999,
              backgroundColor: C.primaryContainer,
              transform: [{ translateX: pillX }, { scaleX: pillScale }],
            }}
          />
        )}

        {tabs.map(tab => {
          const active = currentTab === tab.key;
          return (
            <TouchableOpacity
              key={tab.key}
              style={s.navItem}
              onPress={() => onSelectTab(tab.key)}
              activeOpacity={0.75}
            >
              <View
                style={[
                  s.navIndicator,
                  {
                    height: INDICATOR_HEIGHT,
                    borderRadius: 999,
                    backgroundColor:
                      barInnerWidth <= 0 && active ? C.primaryContainer : 'transparent',
                  },
                ]}
              >
                <NavIcon
                  name={tab.key}
                  active={active}
                  color={active ? C.onPrimaryContainer : C.onSurfaceVar}
                  bgColor={active ? C.primaryContainer : C.surfaceContainer}
                />
              </View>
              <Text
                style={[s.navLabel, active && s.navLabelActive]}
                numberOfLines={1}
                adjustsFontSizeToFit
                minimumFontScale={0.78}
                allowFontScaling={false}
              >
                {tab.shortLabel}
              </Text>
            </TouchableOpacity>
          );
        })}
      </View>
    </View>
  );
};
