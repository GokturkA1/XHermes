import { useEffect, useState } from 'react';
import { Keyboard, KeyboardAvoidingViewProps, KeyboardEvent, Platform } from 'react-native';

export interface KeyboardState {
  isKeyboardVisible: boolean;
  keyboardHeight: number;
}

/**
 * Android 15+ (API 35+, targetSdk 36) enforces edge-to-edge where windowSoftInputMode
 * adjustResize no longer resizes the window automatically. On Android < 35, adjustResize
 * already handles IME insets, so keeping behavior undefined prevents double padding.
 */
export const isAndroidEdgeToEdgeIme =
  Platform.OS === 'android' && Number(Platform.Version) >= 35;

export const KEYBOARD_AVOIDING_BEHAVIOR: KeyboardAvoidingViewProps['behavior'] =
  Platform.OS === 'ios' || isAndroidEdgeToEdgeIme ? 'padding' : undefined;

/**
 * Tracks soft keyboard visibility and height with automatic listener cleanup on unmount.
 */
export function useKeyboardState(): KeyboardState {
  const [state, setState] = useState<KeyboardState>({
    isKeyboardVisible: false,
    keyboardHeight: 0,
  });

  useEffect(() => {
    const showEvent = Platform.OS === 'ios' ? 'keyboardWillShow' : 'keyboardDidShow';
    const hideEvent = Platform.OS === 'ios' ? 'keyboardWillHide' : 'keyboardDidHide';

    const onShow = (e: KeyboardEvent) => {
      const height = e?.endCoordinates?.height ?? 0;
      setState({ isKeyboardVisible: true, keyboardHeight: height });
    };
    const onHide = () => {
      setState({ isKeyboardVisible: false, keyboardHeight: 0 });
    };

    const showSub = Keyboard.addListener(showEvent, onShow);
    const hideSub = Keyboard.addListener(hideEvent, onHide);

    return () => {
      showSub.remove();
      hideSub.remove();
    };
  }, []);

  return state;
}
