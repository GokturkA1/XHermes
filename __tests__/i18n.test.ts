jest.mock('react-native', () => ({
  Platform: { OS: 'android' },
  NativeModules: {},
}));

import { translate } from '../src/i18n';
import en from '../src/i18n/locales/en.json';
import tr from '../src/i18n/locales/tr.json';

describe('i18n locales', () => {
  test('en.json and tr.json have identical key sets and non-empty values', () => {
    const enKeys = Object.keys(en).sort();
    const trKeys = Object.keys(tr).sort();
    expect(trKeys).toEqual(enKeys);

    for (const key of enKeys) {
      expect((en as Record<string, string>)[key].trim().length).toBeGreaterThan(0);
      expect((tr as Record<string, string>)[key].trim().length).toBeGreaterThan(0);
    }
  });

  test('translate is immune to Object.prototype keys and performs single-pass interpolation', () => {
    expect(translate('en', 'toString')).toBe('toString');
    expect(translate('en', 'constructor')).toBe('constructor');
    expect(translate('en', '__proto__')).toBe('__proto__');

    // Param value containing another placeholder token must NOT be re-interpolated
    const rendered = translate('en', 'toast.appRestarted', {
      pkg: '{backend}',
      backend: 'shizuku',
    });
    expect(rendered).toBe('{backend} restarted (shizuku)');
  });
});
