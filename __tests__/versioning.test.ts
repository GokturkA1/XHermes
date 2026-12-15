import { compareSemver } from '../src/constants/defaults';

describe('compareSemver', () => {
  test('compares standard major.minor.patch versions', () => {
    expect(compareSemver('2.7.0', '2.7.0')).toBe(0);
    expect(compareSemver('v2.7.1', '2.7.0')).toBe(1);
    expect(compareSemver('2.7.0', 'v2.8.0')).toBe(-1);
    expect(compareSemver('3.0.0', '2.9.9')).toBe(1);
  });

  test('handles CI/PR/local SemVer 2.0 suffixes without false positives', () => {
    expect(compareSemver('v2.7.0', '2.7.0-ci.42+2aab20e')).toBe(0);
    expect(compareSemver('v2.7.0', '2.7.0-pr.12+abc1234')).toBe(0);
    expect(compareSemver('v2.7.0', '2.7.0-local+deadbee')).toBe(0);
    expect(compareSemver('v2.7.1', '2.7.0-ci.42+2aab20e')).toBe(1);
    expect(compareSemver('2.7.0-ci.42+2aab20e', '2.7.1')).toBe(-1);
  });
});
