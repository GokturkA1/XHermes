import { tokenizeJavaScript } from '../src/utils/jsHighlighter';

describe('tokenizeJavaScript', () => {
  test('tokenizes regex literals with apostrophes without corrupting subsequent code', () => {
    const tokens = tokenizeJavaScript("const r = /don't/gi;\nconst ok = 42;");
    const regexTok = tokens.find(t => t.value === "/don't/gi");
    expect(regexTok?.type).toBe('string');
    const numTok = tokens.find(t => t.value === '42');
    expect(numTok?.type).toBe('number');
  });

  test('keeps division operator distinct from regex literals', () => {
    const tokens = tokenizeJavaScript('const x = a / b / c;');
    expect(tokens.some(t => t.type === 'operator' && t.value.includes('/'))).toBe(true);
    expect(tokens.some(t => t.type === 'string')).toBe(false);
  });

  test('tokenizes scientific notation with signed exponents as single number tokens', () => {
    const tokens = tokenizeJavaScript('const a = 1e-5; const b = 2.5E+10; const h = 0xDEAD_BEEF;');
    expect(tokens.find(t => t.value === '1e-5')?.type).toBe('number');
    expect(tokens.find(t => t.value === '2.5E+10')?.type).toBe('number');
    expect(tokens.find(t => t.value === '0xDEAD_BEEF')?.type).toBe('number');
  });
});
