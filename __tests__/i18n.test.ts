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
});
