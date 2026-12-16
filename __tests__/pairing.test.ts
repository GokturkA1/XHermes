import { parsePairingPayload } from '../src/utils/pairing';

describe('parsePairingPayload', () => {
  test('parses valid xhermes:// deep link with url and token', () => {
    const res = parsePairingPayload('xhermes://pair?url=wss%3A%2F%2Fexample.com%3A8787&token=abc123');
    expect(res).toEqual({ serverUrl: 'wss://example.com:8787', token: 'abc123' });
  });

  test('strips #fragment from deep link query parameters', () => {
    const res = parsePairingPayload('xhermes://pair?url=ws://127.0.0.1:8787&token=tok1#section');
    expect(res).toEqual({ serverUrl: 'ws://127.0.0.1:8787', token: 'tok1' });
  });

  test('returns null cleanly on malformed percent-encoding instead of throwing URIError', () => {
    expect(() => parsePairingPayload('xhermes://pair?url=ws://127.0.0.1:8787&token=%E0%A4%A')).not.toThrow();
    expect(parsePairingPayload('xhermes://pair?url=ws://127.0.0.1:8787&token=%E0%A4%A')).toBeNull();
  });

  test('ignores prototype-polluting query keys safely', () => {
    const res = parsePairingPayload('xhermes://pair?__proto__=polluted&url=ws://127.0.0.1:8787');
    expect(res).toEqual({ serverUrl: 'ws://127.0.0.1:8787', token: undefined });
    expect(({} as any).polluted).toBeUndefined();
  });

  test('parses JSON payload with serverUrl or url', () => {
    expect(parsePairingPayload('{"url":"wss://studio.local","token":"t1"}')).toEqual({
      serverUrl: 'wss://studio.local',
      token: 't1',
    });
    expect(parsePairingPayload('{"serverUrl":"ws://10.0.0.2:8787"}')).toEqual({
      serverUrl: 'ws://10.0.0.2:8787',
      token: undefined,
    });
  });

  test('normalizes direct http/https URLs to ws/wss', () => {
    expect(parsePairingPayload('http://192.168.1.5:8787')).toEqual({ serverUrl: 'ws://192.168.1.5:8787' });
    expect(parsePairingPayload('https://remote.xhermes.dev')).toEqual({ serverUrl: 'wss://remote.xhermes.dev' });
  });
});
