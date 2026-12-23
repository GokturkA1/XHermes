declare const __dirname: string;
declare const Buffer: {
  from(input: any, encoding?: string): any;
  concat(list: any[]): any;
};

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const MODULE_DIR = path.resolve(
  __dirname,
  '../android/app/src/main/java/net/gokturka/xhermes/module',
);
const PRELUDE_KT_PATH = path.join(MODULE_DIR, 'HermesPreludeBuilder.kt');
const TRANSPORT_JS_KT_PATH = path.join(MODULE_DIR, 'HermesPreludeTransportJs.kt');
const FFI_JS_KT_PATH = path.join(MODULE_DIR, 'HermesPreludeFfiJs.kt');

function extractKotlinRawBlock(filePath: string, marker: string): string {
  const kt = fs.readFileSync(filePath, 'utf8');
  const startIdx = kt.indexOf(marker);
  if (startIdx === -1) {
    throw new Error(`Could not locate "${marker}" in ${path.basename(filePath)}`);
  }
  const bodyStart = startIdx + marker.length;
  const endIdx = kt.indexOf('"""', bodyStart);
  if (endIdx === -1) {
    throw new Error(`Could not locate closing triple-quote for "${marker}" in ${path.basename(filePath)}`);
  }
  return kt.slice(bodyStart, endIdx);
}

function extractPreludeTemplate(): string {
  const mainTemplate = extractKotlinRawBlock(PRELUDE_KT_PATH, 'val preludeJs = """');
  const coreTransport = extractKotlinRawBlock(TRANSPORT_JS_KT_PATH, 'const val CORE_TRANSPORT_JS: String = """');
  const eventsAndRepl = extractKotlinRawBlock(TRANSPORT_JS_KT_PATH, 'const val EVENTS_AND_REPL_JS: String = """');
  const ffiCore = extractKotlinRawBlock(FFI_JS_KT_PATH, 'const val FFI_CORE_JS: String = """');
  return mainTemplate
    .replace('${HermesPreludeTransportJs.CORE_TRANSPORT_JS}', coreTransport)
    .replace('${HermesPreludeFfiJs.FFI_CORE_JS}', ffiCore)
    .replace('${HermesPreludeTransportJs.EVENTS_AND_REPL_JS}', eventsAndRepl);
}

interface HarnessOptions {
  abi?: string;
  jsi?: boolean;
  libs?: Array<Record<string, unknown>>;
  fridaGadget?: Record<string, unknown> | null;
  onCtl?: (op: string, payload: Record<string, unknown>) => unknown;
}

function createPreludeHarness(opts: HarnessOptions = {}) {
  const abi = opts.abi ?? 'arm64-v8a';
  const libs = opts.libs ?? [
    {
      id: 'lib-1',
      name: 'libdemo.so',
      fileName: 'libdemo.so',
      abi,
      loadStage: 'before_bundle',
      path: '/data/user/0/com.example/files/xhermes_libs/libdemo.so',
      loaded: true,
      error: null,
      hermesExportHint: '',
    },
  ];

  const ctlCalls: Array<{ op: string; payload: Record<string, unknown> }> = [];
  const defaultOnCtl = (op: string, payload: Record<string, unknown>) => {
    switch (op) {
      case 'get_symbols':
        return { functions: ['JNI_OnLoad', 'sum'], objects: ['g_val'], other: [], total: 3 };
      case 'get_ptr':
        return '0xb40000727a1f67d8';
      case 'get_base_addr':
        return '0x727a100000';
      case 'is_loaded':
        return true;
      case 'is_jni':
        return true;
      case 'is_frida':
        return false;
      case 'mem_alloc':
        return '0xb400007200001000';
      case 'mem_free':
        return true;
      case 'mem_read':
        return Buffer.from('XHermes').toString('base64');
      case 'mem_read_utf8':
        return 'Merhaba Dünya';
      case 'mem_write':
        return Buffer.from(String(payload.bytesB64 || ''), 'base64').length;
      default:
        throw new Error(`Unexpected op: ${op}`);
    }
  };
  const handler = opts.onCtl ?? defaultOnCtl;

  const jsCode = extractPreludeTemplate()
    .replace(/\$libsJsonEscaped/g, JSON.stringify(libs))
    .replace(/\$bundleOptsEscaped/g, '{}')
    .replace(/\$fridaMetaEscaped/g, JSON.stringify(opts.fridaGadget ?? null))
    .replace(/\$ffiPort/g, '18765')
    .replace(/\$ffiKeyQuoted/g, '"test-key"')
    .replace(/\$ffiReady/g, 'true')
    .replace(/\$versionQuoted/g, '"2.7.1"')
    .replace(/\$abiQuoted/g, JSON.stringify(abi));

  const sandbox: Record<string, any> = {
    Uint8Array,
    Int32Array,
    Float64Array,
    ArrayBuffer,
    DataView,
    BigInt,
    JSON,
    Promise,
    Error,
    Number,
    String,
    Boolean,
    Array,
    Object,
    Math,
    parseInt,
    isFinite,
  };
  sandbox.globalThis = sandbox;
  sandbox.global = sandbox;

  if (opts.jsi) {
    sandbox.__xhermesJsiCall = () => JSON.stringify({ ok: true, value: 0 });
    sandbox.__xhermesJsiHas = () => true;
    sandbox.__xhermesJsiEvents = () => JSON.stringify({ ok: true, lastId: 0, events: [] });
    sandbox.__xhermesJsiEmit = () => true;
    sandbox.__xhermesJsiCtl = (op: string, payloadJson: string) => {
      const payload = JSON.parse(payloadJson || '{}');
      ctlCalls.push({ op, payload });
      try {
        return JSON.stringify({ ok: true, value: handler(op, payload) });
      } catch (err: any) {
        return JSON.stringify({ ok: false, error: err?.message || String(err) });
      }
    };
  } else {
    sandbox.fetch = async (url: string, init: { body?: string }) => {
      if (url.endsWith('/ffi/ctl')) {
        const body = JSON.parse(init?.body || '{}');
        ctlCalls.push({ op: body.op, payload: body.payload });
        try {
          const val = handler(body.op, body.payload);
          return { json: async () => ({ ok: true, value: val }) };
        } catch (err: any) {
          return { json: async () => ({ ok: false, error: err?.message || String(err) }) };
        }
      }
      return { json: async () => ({ ok: true, commands: [] }) };
    };
  }

  vm.runInNewContext(jsCode, sandbox);
  return { xh: sandbox.__XHermes, ctlCalls };
}

describe('__XHermes FFI Helper Utilities & Pointer Toolkit', () => {
  test('wrapPtr, unwrapPtr, isNullPtr and 64-bit ARM64 TBI arithmetic preserve full precision', () => {
    const { xh } = createPreludeHarness({ abi: 'arm64-v8a', jsi: true });

    expect(xh.isNullPtr(null)).toBe(true);
    expect(xh.isNullPtr(undefined)).toBe(true);
    expect(xh.isNullPtr(0)).toBe(true);
    expect(xh.isNullPtr('0x0')).toBe(true);
    expect(xh.isNullPtr(xh.wrapPtr(0))).toBe(true);

    // ARM64 TBI tagged pointer > Number.MAX_SAFE_INTEGER
    const tbi = xh.wrapPtr('0xb40000727a1f67d8');
    expect(tbi.isNull()).toBe(false);
    expect(xh.isNullPtr(tbi)).toBe(false);
    expect(tbi.toHex()).toBe('0xb40000727a1f67d8');
    expect(xh.unwrapPtr(tbi)).toBe('0xb40000727a1f67d8');
    expect(String(tbi)).toBe('0xb40000727a1f67d8');
    expect(JSON.stringify({ p: tbi })).toBe('{"p":"0xb40000727a1f67d8"}');

    // Exact 64-bit addition & subtraction across 32-bit word boundary
    const boundary = xh.wrapPtr('0xb4000072fffffff0');
    const added = boundary.add(0x20);
    expect(added.toHex()).toBe('0xb400007300000010');
    expect(added.sub(0x20).equals(boundary)).toBe(true);
    expect(added.add(-0x20).equals(boundary)).toBe(true);
  });

  test('32-bit ABI masks upper 32 bits cleanly', () => {
    const { xh } = createPreludeHarness({ abi: 'armeabi-v7a', jsi: true });
    const p = xh.wrapPtr('0x123456789abcdef0');
    expect(p.toHex()).toBe('0x9abcdef0');
  });

  test('synchronous JSI introspection and memory operations work without HTTP', () => {
    const { xh, ctlCalls } = createPreludeHarness({ abi: 'arm64-v8a', jsi: true });
    expect(xh.ffiMode).toBe('jsi');

    const syms = xh.getSymbolsSync('libdemo.so');
    expect(syms.functions).toEqual(['JNI_OnLoad', 'sum']);
    expect(ctlCalls[0]).toEqual({
      op: 'get_symbols',
      payload: { lib: '/data/user/0/com.example/files/xhermes_libs/libdemo.so' },
    });

    // Bare system SONAME passes through cleanly
    expect(xh.isLoadedSync('libc.so')).toBe(true);
    expect(ctlCalls[1]).toEqual({ op: 'is_loaded', payload: { lib: 'libc.so' } });

    const fnPtr = xh.getPtrSync('libdemo.so', 'sum');
    expect(fnPtr.__xhermesPtr).toBe(true);
    expect(fnPtr.toHex()).toBe('0xb40000727a1f67d8');

    const base = xh.getBaseAddressSync('libc.so');
    expect(base.toHex()).toBe('0x727a100000');

    expect(xh.isJNISync('libdemo.so')).toBe(true);
    expect(xh.isFridaSync()).toBe(false);

    const buf = xh.allocSync(64);
    expect(buf.toHex()).toBe('0xb400007200001000');
    expect(buf.readUtf8Sync()).toBe('Merhaba Dünya');
    expect(Array.from(buf.readBytesSync(7))).toEqual(Array.from(Buffer.from('XHermes')));
    expect(buf.writeBytesSync(new Uint8Array([1, 2, 3, 4]))).toBe(4);
    expect(buf.freeSync()).toBe(true);
  });

  test('universal async API works over loopback fallback without JSI', async () => {
    const { xh, ctlCalls } = createPreludeHarness({ abi: 'arm64-v8a', jsi: false });
    expect(xh.ffiMode).toBe('loopback');

    const loaded = await xh.isLoaded('libreactnative.so');
    expect(loaded).toBe(true);

    const base = await xh.getBaseAddress('libreactnative.so');
    expect(base.toHex()).toBe('0x727a100000');

    const buf = await xh.alloc(16);
    const bytes = await buf.readBytes(7);
    expect(Buffer.from(bytes).toString('utf8')).toBe('XHermes');
    expect(await xh.free(buf)).toBe(true);
    expect(ctlCalls.map((c) => c.op)).toEqual([
      'is_loaded',
      'get_base_addr',
      'mem_alloc',
      'mem_read',
      'mem_free',
    ]);
  });

  test('convertPtr packs UTF-8 strings, TypedArrays, typed arrays, and aligned C structs', () => {
    const captured: any[] = [];
    const { xh } = createPreludeHarness({
      abi: 'arm64-v8a',
      jsi: true,
      onCtl: (op, payload) => {
        if (op === 'mem_alloc') {
          captured.push(Buffer.from(String(payload.bytesB64 || ''), 'base64'));
          return '0x70001000';
        }
        return true;
      },
    });

    // 1. UTF-8 string with NUL terminator
    const sPtr = xh.convertPtrSync('Türkçe');
    expect(sPtr.toHex()).toBe('0x70001000');
    expect(captured[0]).toEqual(Buffer.concat([Buffer.from('Türkçe', 'utf8'), Buffer.from([0])]));

    // 2. TypedArray
    xh.convertPtrSync(new Uint8Array([0xde, 0xad, 0xbe, 0xef]));
    expect(captured[1]).toEqual(Buffer.from([0xde, 0xad, 0xbe, 0xef]));

    // 3. Typed numeric array (i32[])
    xh.convertPtrSync([1, -2], 'i32');
    expect(captured[2].length).toBe(8);
    expect(captured[2].readInt32LE(0)).toBe(1);
    expect(captured[2].readInt32LE(4)).toBe(-2);

    // 4. Aligned C struct: { tag: u8 (off 0), pad 7 bytes, val: f64 (off 8), ptr: ptr (off 16) } = 24 bytes
    xh.convertPtrSync(
      { tag: 7, val: 3.5, ptr: xh.wrapPtr('0xb400007200001234') },
      { tag: 'u8', val: 'f64', ptr: 'ptr' },
    );
    expect(captured[3].length).toBe(24);
    expect(captured[3].readUInt8(0)).toBe(7);
    expect(captured[3].readDoubleLE(8)).toBe(3.5);
    expect(captured[3].readUInt32LE(16)).toBe(0x00001234);
    expect(captured[3].readUInt32LE(20)).toBe(0xb4000072);
  });

  test('isFrida detects XHermes Frida Gadget ready state', async () => {
    const { xh } = createPreludeHarness({
      abi: 'arm64-v8a',
      jsi: true,
      libs: [
        {
          id: '__frida_gadget__',
          name: 'Frida Gadget (listen)',
          fileName: 'libfrida-gadget.so',
          abi: 'arm64-v8a',
          loadStage: 'early',
          path: '/data/user/0/com.example/files/xhermes_libs/libfrida-gadget.so',
          loaded: true,
          error: null,
          hermesExportHint: '',
        },
      ],
      fridaGadget: { enabled: true, mode: 'listen', port: 27042 },
    });

    expect(xh.isFridaSync()).toBe(true);
    expect(await xh.isFrida()).toBe(true);
  });
});
