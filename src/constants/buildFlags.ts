import { NativeModules } from 'react-native';

const xhModule = NativeModules?.XHermesModule;
const nativeConstants = typeof xhModule?.getConstants === 'function' ? xhModule.getConstants() : xhModule;

/**
 * True when built with `-PIS_FDROID=true` for F-Droid distribution.
 * Disables GitHub Releases update checks and automatic Frida Gadget binary downloads.
 */
export const IS_FDROID: boolean = Boolean(nativeConstants?.IS_FDROID);
