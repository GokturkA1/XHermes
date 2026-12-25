import React, { useEffect, useRef } from 'react';
import { Animated, Easing, StyleProp, ViewStyle } from 'react-native';

interface FadeSlideViewProps {
  transitionKey: string | number;
  direction?: 'up' | 'left' | 'right';
  distance?: number;
  duration?: number;
  style?: StyleProp<ViewStyle>;
  children: React.ReactNode;
}

/**
 * Lightweight native-driver fade + subtle slide transition.
 * Automatically cancels any running animation on key change or unmount.
 */
export const FadeSlideView: React.FC<FadeSlideViewProps> = ({
  transitionKey,
  direction = 'up',
  distance = 6,
  duration = 170,
  style,
  children,
}) => {
  const opacity = useRef(new Animated.Value(1)).current;
  const translate = useRef(new Animated.Value(0)).current;
  const isFirstRender = useRef(true);
  const animRef = useRef<Animated.CompositeAnimation | null>(null);

  useEffect(() => {
    if (isFirstRender.current) {
      isFirstRender.current = false;
      return;
    }
    animRef.current?.stop();
    const initialOffset = direction === 'right' ? -distance : distance;
    opacity.setValue(0);
    translate.setValue(initialOffset);
    const anim = Animated.parallel([
      Animated.timing(opacity, {
        toValue: 1,
        duration,
        easing: Easing.out(Easing.cubic),
        useNativeDriver: true,
      }),
      Animated.timing(translate, {
        toValue: 0,
        duration,
        easing: Easing.out(Easing.cubic),
        useNativeDriver: true,
      }),
    ]);
    animRef.current = anim;
    anim.start();
    return () => {
      anim.stop();
    };
  }, [transitionKey, direction, distance, duration, opacity, translate]);

  const transformStyle =
    direction === 'up' ? [{ translateY: translate }] : [{ translateX: translate }];

  return (
    <Animated.View style={[style, { opacity, transform: transformStyle }]}>
      {children}
    </Animated.View>
  );
};

interface AnimatedModalCardProps {
  visible: boolean;
  style?: StyleProp<ViewStyle>;
  children: React.ReactNode;
}

/**
 * Smooth native-driver scale + fade entrance for modal cards and dialogs.
 */
export const AnimatedModalCard: React.FC<AnimatedModalCardProps> = ({
  visible,
  style,
  children,
}) => {
  const opacity = useRef(new Animated.Value(0)).current;
  const scale = useRef(new Animated.Value(0.95)).current;
  const translateY = useRef(new Animated.Value(8)).current;
  const animRef = useRef<Animated.CompositeAnimation | null>(null);

  useEffect(() => {
    if (!visible) return;
    animRef.current?.stop();
    opacity.setValue(0);
    scale.setValue(0.95);
    translateY.setValue(8);
    const anim = Animated.parallel([
      Animated.timing(opacity, {
        toValue: 1,
        duration: 180,
        easing: Easing.out(Easing.cubic),
        useNativeDriver: true,
      }),
      Animated.spring(scale, {
        toValue: 1,
        stiffness: 320,
        damping: 26,
        mass: 0.8,
        useNativeDriver: true,
      }),
      Animated.timing(translateY, {
        toValue: 0,
        duration: 180,
        easing: Easing.out(Easing.cubic),
        useNativeDriver: true,
      }),
    ]);
    animRef.current = anim;
    anim.start();
    return () => {
      anim.stop();
    };
  }, [visible, opacity, scale, translateY]);

  return (
    <Animated.View
      style={[
        style,
        {
          opacity,
          transform: [{ scale }, { translateY }],
        },
      ]}
    >
      {children}
    </Animated.View>
  );
};

interface AnimatedStatusBadgeProps {
  statusKey: string | boolean;
  style?: StyleProp<ViewStyle>;
  children: React.ReactNode;
}

/**
 * Subtle native-driver scale pop when a status pill changes state.
 */
export const AnimatedStatusBadge: React.FC<AnimatedStatusBadgeProps> = ({
  statusKey,
  style,
  children,
}) => {
  const scale = useRef(new Animated.Value(1)).current;
  const isFirst = useRef(true);
  const animRef = useRef<Animated.CompositeAnimation | null>(null);

  useEffect(() => {
    if (isFirst.current) {
      isFirst.current = false;
      return;
    }
    animRef.current?.stop();
    const anim = Animated.sequence([
      Animated.timing(scale, {
        toValue: 1.07,
        duration: 110,
        easing: Easing.out(Easing.quad),
        useNativeDriver: true,
      }),
      Animated.spring(scale, {
        toValue: 1,
        stiffness: 300,
        damping: 20,
        useNativeDriver: true,
      }),
    ]);
    animRef.current = anim;
    anim.start();
    return () => {
      anim.stop();
    };
  }, [statusKey, scale]);

  return <Animated.View style={[style, { transform: [{ scale }] }]}>{children}</Animated.View>;
};
