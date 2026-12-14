export interface ParsedPairingPayload {
  serverUrl: string;
  token?: string;
}

export function parsePairingPayload(raw: string): ParsedPairingPayload | null {
  const trimmed = (raw || '').trim();
  if (!trimmed) return null;

  // 1. Deep-link URI: xhermes://pair?url=...&token=...
  if (trimmed.toLowerCase().startsWith('xhermes://')) {
    const qIdx = trimmed.indexOf('?');
    if (qIdx === -1) return null;
    const query = trimmed.slice(qIdx + 1);
    const params: Record<string, string> = {};
    for (const pair of query.split('&')) {
      const eq = pair.indexOf('=');
      if (eq > 0) {
        const k = decodeURIComponent(pair.slice(0, eq)).trim();
        const v = decodeURIComponent(pair.slice(eq + 1).replace(/\+/g, ' ')).trim();
        params[k] = v;
      }
    }
    if (!params.url) return null;
    return { serverUrl: params.url, token: params.token || undefined };
  }

  // 2. JSON payload: {"url":"wss://...","token":"..."}
  if (trimmed.startsWith('{') && trimmed.endsWith('}')) {
    try {
      const obj = JSON.parse(trimmed);
      const url =
        typeof obj.url === 'string'
          ? obj.url.trim()
          : typeof obj.serverUrl === 'string'
            ? obj.serverUrl.trim()
            : '';
      if (url) {
        return {
          serverUrl: url,
          token: typeof obj.token === 'string' ? obj.token.trim() : undefined,
        };
      }
    } catch {}
  }

  // 3. Direct ws:// or wss:// or http(s):// URL
  if (/^(wss?|https?):\/\//i.test(trimmed)) {
    const normalized = trimmed.replace(/^http:\/\//i, 'ws://').replace(/^https:\/\//i, 'wss://');
    return { serverUrl: normalized };
  }

  return null;
}
