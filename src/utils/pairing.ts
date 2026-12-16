export interface ParsedPairingPayload {
  serverUrl: string;
  token?: string;
}

function safeDecode(raw: string): string | null {
  try {
    return decodeURIComponent(raw);
  } catch {
    return null;
  }
}

export function parsePairingPayload(raw: string): ParsedPairingPayload | null {
  const trimmed = (raw || '').trim();
  if (!trimmed) return null;

  // 1. Deep-link URI: xhermes://pair?url=...&token=...
  if (trimmed.toLowerCase().startsWith('xhermes://')) {
    const qIdx = trimmed.indexOf('?');
    if (qIdx === -1) return null;
    const hashIdx = trimmed.indexOf('#', qIdx + 1);
    const query = hashIdx === -1 ? trimmed.slice(qIdx + 1) : trimmed.slice(qIdx + 1, hashIdx);
    const params: Record<string, string> = Object.create(null);
    for (const pair of query.split('&')) {
      const eq = pair.indexOf('=');
      if (eq > 0) {
        const k = safeDecode(pair.slice(0, eq));
        const v = safeDecode(pair.slice(eq + 1).replace(/\+/g, ' '));
        if (k === null || v === null) return null;
        params[k.trim()] = v.trim();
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
