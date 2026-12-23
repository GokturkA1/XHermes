package net.gokturka.xhermes.module

/**
 * Embedded JS FFI toolkit: 64-bit pointer math, UTF-8/UTF-16LE/Base64 codecs,
 * C struct packing, unified JSI/loopback control transport, introspection, and memory helpers.
 */
internal object HermesPreludeFfiJs {
    const val FFI_CORE_JS: String = """
  var IS_64BIT = ABI_NAME.indexOf('64') !== -1;
  var PTR_SIZE = IS_64BIT ? 8 : 4;
  var IS_X86_32 = ABI_NAME === 'x86';

  function resolveLibPath(libNameOrId) {
    if (!libNameOrId) return '';
    var s = String(libNameOrId).trim();
    if (!s) return '';
    if (s.charAt(0) === '/') return s;
    var l = findLib(s);
    if (l && l.path) return l.path;
    if (s.indexOf('..') === -1 && s.indexOf('/') === -1) return s;
    return '';
  }

  // ── 64-bit Exact Unsigned Pointer Math (Hermes & JSC safe, no BigInt required) ──
  function parseAddrWords(input) {
    if (input === null || input === undefined || input === 0 || input === false) {
      return { hi: 0, lo: 0 };
    }
    if (typeof input === 'object' && input.__xhermesPtr) {
      return { hi: IS_64BIT ? (input._hi >>> 0) : 0, lo: input._lo >>> 0 };
    }
    if (typeof input === 'bigint') {
      var zero = BigInt(0);
      var mask32 = BigInt(0xffffffff);
      var shift32 = BigInt(32);
      var v = input < zero ? (IS_64BIT ? ((BigInt(1) << BigInt(64)) + input) : ((BigInt(1) << shift32) + input)) : input;
      var loB = Number(v & mask32) >>> 0;
      var hiB = IS_64BIT ? (Number((v >> shift32) & mask32) >>> 0) : 0;
      return { hi: hiB, lo: loB };
    }
    if (typeof input === 'number') {
      if (!isFinite(input) || input === 0) return { hi: 0, lo: 0 };
      var neg = input < 0;
      var mag = Math.floor(Math.abs(input));
      var loN = mag % 4294967296;
      var hiN = IS_64BIT ? (Math.floor(mag / 4294967296) % 4294967296) : 0;
      if (neg) {
        return addAddrWords(0, 0, -mag);
      }
      return { hi: hiN >>> 0, lo: loN >>> 0 };
    }
    var str = String(input).trim();
    if (!str || str === '0' || str === '0x0' || str === '0X0') {
      return { hi: 0, lo: 0 };
    }
    if (str.slice(0, 2) === '0x' || str.slice(0, 2) === '0X') {
      var hex = str.slice(2).replace(/[^0-9a-fA-F]/g, '');
      if (!hex) return { hi: 0, lo: 0 };
      if (hex.length > 16) hex = hex.slice(hex.length - 16);
      var loHex = hex.length > 8 ? hex.slice(hex.length - 8) : hex;
      var hiHex = hex.length > 8 ? hex.slice(0, hex.length - 8) : '0';
      return {
        hi: IS_64BIT ? (parseInt(hiHex, 16) >>> 0) : 0,
        lo: parseInt(loHex, 16) >>> 0
      };
    }
    if (typeof BigInt === 'function' && /^-?\d+$/.test(str)) {
      return parseAddrWords(BigInt(str));
    }
    // Pure ES5 decimal -> (hi, lo)
    var hiD = 0;
    var loD = 0;
    for (var i = 0; i < str.length; i++) {
      var ch = str.charCodeAt(i) - 48;
      if (ch < 0 || ch > 9) break;
      var nextLo = loD * 10 + ch;
      var carry = Math.floor(nextLo / 4294967296);
      loD = nextLo % 4294967296;
      hiD = IS_64BIT ? ((hiD * 10 + carry) % 4294967296) : 0;
    }
    return { hi: hiD >>> 0, lo: loD >>> 0 };
  }

  function formatAddrWords(hi, lo) {
    var h = IS_64BIT ? (hi >>> 0) : 0;
    var l = lo >>> 0;
    if (h === 0) return '0x' + l.toString(16);
    return '0x' + h.toString(16) + ('00000000' + l.toString(16)).slice(-8);
  }

  function addAddrWords(hi, lo, offset) {
    var oHi = 0;
    var oLo = 0;
    if (typeof offset === 'number') {
      if (!isFinite(offset) || offset === 0) return { hi: IS_64BIT ? (hi >>> 0) : 0, lo: lo >>> 0 };
      if (offset < 0) {
        var mag = Math.floor(-offset);
        var subLo = mag % 4294967296;
        var subHi = Math.floor(mag / 4294967296) % 4294967296;
        var borrow = (lo >>> 0) < subLo ? 1 : 0;
        var resLoNeg = ((lo >>> 0) - subLo + (borrow ? 4294967296 : 0)) >>> 0;
        var resHiNeg = IS_64BIT ? (((hi >>> 0) - subHi - borrow) >>> 0) : 0;
        return { hi: resHiNeg, lo: resLoNeg };
      }
      oLo = Math.floor(offset) % 4294967296;
      oHi = Math.floor(offset / 4294967296) % 4294967296;
    } else if (typeof offset === 'string' && offset.trim().charAt(0) === '-') {
      var posW = parseAddrWords(offset.trim().slice(1));
      var borrowS = (lo >>> 0) < posW.lo ? 1 : 0;
      var resLoS = ((lo >>> 0) - posW.lo + (borrowS ? 4294967296 : 0)) >>> 0;
      var resHiS = IS_64BIT ? (((hi >>> 0) - posW.hi - borrowS) >>> 0) : 0;
      return { hi: resHiS, lo: resLoS };
    } else {
      var ow = parseAddrWords(offset);
      oHi = ow.hi;
      oLo = ow.lo;
    }
    var sumLo = (lo >>> 0) + (oLo >>> 0);
    var carry = sumLo >= 4294967296 ? 1 : 0;
    var resLo = (sumLo % 4294967296) >>> 0;
    var resHi = IS_64BIT ? (((hi >>> 0) + (oHi >>> 0) + carry) >>> 0) : 0;
    return { hi: resHi, lo: resLo };
  }

  // ── Pure JS UTF-8 / UTF-16LE / Base64 Codecs (Zero-dependency, Pre-Script Safe) ──
  var B64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';

  function utf8Encode(str) {
    var s = String(str);
    var out = [];
    for (var i = 0; i < s.length; i++) {
      var c = s.charCodeAt(i);
      if (c < 0x80) {
        out.push(c);
      } else if (c < 0x800) {
        out.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f));
      } else if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
        var next = s.charCodeAt(i + 1);
        if (next >= 0xdc00 && next <= 0xdfff) {
          i++;
          var cp = 0x10000 + (((c - 0xd800) << 10) | (next - 0xdc00));
          out.push(
            0xf0 | (cp >> 18),
            0x80 | ((cp >> 12) & 0x3f),
            0x80 | ((cp >> 6) & 0x3f),
            0x80 | (cp & 0x3f)
          );
        } else {
          out.push(0xef, 0xbf, 0xbd);
        }
      } else {
        out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
      }
    }
    return new Uint8Array(out);
  }

  function utf16leEncode(str) {
    var s = String(str);
    var out = new Uint8Array((s.length + 1) * 2);
    for (var i = 0; i < s.length; i++) {
      var c = s.charCodeAt(i);
      out[i * 2] = c & 0xff;
      out[i * 2 + 1] = (c >> 8) & 0xff;
    }
    return out;
  }

  function b64Encode(u8) {
    var len = u8.length;
    var out = '';
    var i = 0;
    while (i + 3 <= len) {
      var n = (u8[i] << 16) | (u8[i + 1] << 8) | u8[i + 2];
      out += B64_CHARS.charAt((n >> 18) & 63) +
        B64_CHARS.charAt((n >> 12) & 63) +
        B64_CHARS.charAt((n >> 6) & 63) +
        B64_CHARS.charAt(n & 63);
      i += 3;
    }
    var rem = len - i;
    if (rem === 1) {
      var n1 = u8[i] << 16;
      out += B64_CHARS.charAt((n1 >> 18) & 63) + B64_CHARS.charAt((n1 >> 12) & 63) + '==';
    } else if (rem === 2) {
      var n2 = (u8[i] << 16) | (u8[i + 1] << 8);
      out += B64_CHARS.charAt((n2 >> 18) & 63) + B64_CHARS.charAt((n2 >> 12) & 63) + B64_CHARS.charAt((n2 >> 6) & 63) + '=';
    }
    return out;
  }

  function b64Decode(b64) {
    var clean = String(b64 || '').replace(/[^A-Za-z0-9+/=]/g, '');
    var len = clean.length;
    if (!len) return new Uint8Array(0);
    var pad = 0;
    if (clean.charAt(len - 1) === '=') pad++;
    if (clean.charAt(len - 2) === '=') pad++;
    var outLen = (len >> 2) * 3 - pad;
    var out = new Uint8Array(outLen);
    var o = 0;
    for (var i = 0; i < len; i += 4) {
      var a = B64_CHARS.indexOf(clean.charAt(i));
      var b = B64_CHARS.indexOf(clean.charAt(i + 1));
      var c = clean.charAt(i + 2) === '=' ? 0 : B64_CHARS.indexOf(clean.charAt(i + 2));
      var d = clean.charAt(i + 3) === '=' ? 0 : B64_CHARS.indexOf(clean.charAt(i + 3));
      var n = (a << 18) | (b << 12) | (c << 6) | d;
      if (o < outLen) out[o++] = (n >> 16) & 0xff;
      if (o < outLen) out[o++] = (n >> 8) & 0xff;
      if (o < outLen) out[o++] = n & 0xff;
    }
    return out;
  }

  function toUint8Array(data) {
    if (data instanceof Uint8Array) return data;
    if (typeof ArrayBuffer !== 'undefined') {
      if (data instanceof ArrayBuffer) return new Uint8Array(data);
      if (ArrayBuffer.isView && ArrayBuffer.isView(data)) {
        return new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
      }
    }
    if (Array.isArray(data)) {
      var arr = new Uint8Array(data.length);
      for (var i = 0; i < data.length; i++) arr[i] = (Number(data[i]) || 0) & 0xff;
      return arr;
    }
    if (typeof data === 'string') return utf8Encode(data);
    throw new Error('[XHermes] Unsupported byte buffer input');
  }

  function scalarMeta(t) {
    switch (String(t || 'i32').toLowerCase()) {
      case 'i8': case 'u8': case 'bool': return { size: 1, align: 1 };
      case 'i16': case 'u16': return { size: 2, align: 2 };
      case 'i32': case 'u32': case 'f32': return { size: 4, align: 4 };
      case 'i64': case 'u64': case 'f64': return { size: 8, align: IS_X86_32 ? 4 : 8 };
      case 'ptr': return { size: PTR_SIZE, align: PTR_SIZE };
      default: return { size: 4, align: 4 };
    }
  }

  function writeScalarToView(view, offset, type, val) {
    var t = String(type || 'i32').toLowerCase();
    switch (t) {
      case 'i8': view.setInt8(offset, Number(val) || 0); break;
      case 'u8': view.setUint8(offset, (Number(val) || 0) & 0xff); break;
      case 'bool': view.setUint8(offset, val ? 1 : 0); break;
      case 'i16': view.setInt16(offset, Number(val) || 0, true); break;
      case 'u16': view.setUint16(offset, Number(val) || 0, true); break;
      case 'i32': view.setInt32(offset, Number(val) || 0, true); break;
      case 'u32': view.setUint32(offset, Number(val) || 0, true); break;
      case 'f32': view.setFloat32(offset, Number(val) || 0, true); break;
      case 'f64': view.setFloat64(offset, Number(val) || 0, true); break;
      case 'i64':
      case 'u64': {
        var w64 = parseAddrWords(val);
        view.setUint32(offset, w64.lo >>> 0, true);
        view.setUint32(offset + 4, w64.hi >>> 0, true);
        break;
      }
      case 'ptr': {
        var wp = parseAddrWords(val);
        view.setUint32(offset, wp.lo >>> 0, true);
        if (PTR_SIZE === 8) view.setUint32(offset + 4, wp.hi >>> 0, true);
        break;
      }
      default:
        view.setInt32(offset, Number(val) || 0, true);
    }
  }

  function encodeConvertPtrBytes(value, type) {
    if (typeof value === 'string') {
      if (type === 'utf16' || type === 'utf16le') return utf16leEncode(value);
      var strU8 = utf8Encode(value);
      var zStr = new Uint8Array(strU8.length + 1);
      zStr.set(strU8, 0);
      return zStr;
    }
    if (typeof ArrayBuffer !== 'undefined') {
      if (value instanceof ArrayBuffer) return new Uint8Array(value);
      if (ArrayBuffer.isView && ArrayBuffer.isView(value)) {
        return new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
      }
    }
    if (Array.isArray(value)) {
      var elemType = (typeof type === 'string' && type) ? type.replace(/\[\]$/, '') : 'u8';
      var em = scalarMeta(elemType);
      var ab = new ArrayBuffer(Math.max(1, value.length * em.size));
      var dv = new DataView(ab);
      for (var i = 0; i < value.length; i++) {
        writeScalarToView(dv, i * em.size, elemType, value[i]);
      }
      return new Uint8Array(ab);
    }
    if (typeof value === 'number' || typeof value === 'boolean' || typeof value === 'bigint') {
      var st = (typeof type === 'string' && type) ? type : (typeof value === 'boolean' ? 'bool' : 'i32');
      var sm = scalarMeta(st);
      var sab = new ArrayBuffer(sm.size);
      writeScalarToView(new DataView(sab), 0, st, value);
      return new Uint8Array(sab);
    }
    if (typeof value === 'object' && value !== null) {
      if (value.__xhermesPtr && type === 'ptr') {
        var pab = new ArrayBuffer(PTR_SIZE);
        writeScalarToView(new DataView(pab), 0, 'ptr', value);
        return new Uint8Array(pab);
      }
      // C struct packing when schema object or field descriptor array is provided
      if (type && typeof type === 'object') {
        var fields = [];
        if (Array.isArray(type)) {
          fields = type;
        } else {
          var keys = Object.keys(type);
          for (var k = 0; k < keys.length; k++) {
            fields.push({ name: keys[k], type: type[keys[k]] });
          }
        }
        var offsets = [];
        var cursor = 0;
        var maxAlign = 1;
        for (var f = 0; f < fields.length; f++) {
          var fm = scalarMeta(fields[f].type);
          if (fm.align > maxAlign) maxAlign = fm.align;
          var rem = cursor % fm.align;
          if (rem !== 0) cursor += (fm.align - rem);
          offsets.push(cursor);
          cursor += fm.size;
        }
        var tailRem = cursor % maxAlign;
        var totalSize = tailRem === 0 ? cursor : (cursor + maxAlign - tailRem);
        var structAb = new ArrayBuffer(Math.max(1, totalSize));
        var structDv = new DataView(structAb);
        for (var f2 = 0; f2 < fields.length; f2++) {
          writeScalarToView(structDv, offsets[f2], fields[f2].type, value[fields[f2].name]);
        }
        return new Uint8Array(structAb);
      }
      // Default plain object -> NUL-terminated UTF-8 JSON buffer
      var jsonU8 = utf8Encode(JSON.stringify(value));
      var zJson = new Uint8Array(jsonU8.length + 1);
      zJson.set(jsonU8, 0);
      return zJson;
    }
    throw new Error('[XHermes] convertPtr: unsupported value type');
  }

  // ── Unified FFI Control Transport (JSI Sync + Loopback Async) ──
  function ffiCtlSync(op, payload) {
    if (typeof root.__xhermesJsiCtl !== 'function') {
      throw new Error('[XHermes] Synchronous JSI bridge is not active on this runtime; use async method instead');
    }
    var raw = root.__xhermesJsiCtl(String(op || ''), JSON.stringify(payload || {}));
    var parsed = JSON.parse(raw);
    if (!parsed || !parsed.ok) {
      throw new Error((parsed && parsed.error) ? parsed.error : ('JSI FFI control failed: ' + op));
    }
    return parsed.value;
  }

  function ffiCtl(op, payload) {
    if (typeof root.__xhermesJsiCtl === 'function') {
      try {
        return Promise.resolve(ffiCtlSync(op, payload));
      } catch (e) {
        return Promise.reject(e);
      }
    }
    return ffiPost('/ffi/ctl', { op: String(op || ''), payload: payload || {} });
  }

  function unwrapPtr(ptr) {
    var w = parseAddrWords(ptr);
    return formatAddrWords(w.hi, w.lo);
  }

  function isNullPtr(ptr) {
    var w = parseAddrWords(ptr);
    return w.hi === 0 && w.lo === 0;
  }

  function wrapPtr(addr) {
    var w = parseAddrWords(addr);
    var hex = formatAddrWords(w.hi, w.lo);
    return {
      __xhermesPtr: true,
      _hi: w.hi,
      _lo: w.lo,
      address: hex,
      isNull: function() {
        return w.hi === 0 && w.lo === 0;
      },
      add: function(offset) {
        var next = addAddrWords(w.hi, w.lo, offset);
        return wrapPtr(formatAddrWords(next.hi, next.lo));
      },
      sub: function(offset) {
        if (typeof offset === 'number') {
          return this.add(-offset);
        }
        var s = String(offset || '0').trim();
        return this.add(s.charAt(0) === '-' ? s.slice(1) : ('-' + s));
      },
      equals: function(other) {
        return hex === unwrapPtr(other);
      },
      toHex: function() {
        return hex;
      },
      toString: function() {
        return hex;
      },
      toJSON: function() {
        return hex;
      },
      readUtf8: function(maxLen) {
        return ffiCtl('mem_read_utf8', { ptr: hex, maxLen: maxLen || 65536 });
      },
      readUtf8Sync: function(maxLen) {
        return ffiCtlSync('mem_read_utf8', { ptr: hex, maxLen: maxLen || 65536 });
      },
      readBytes: function(len) {
        return ffiCtl('mem_read', { ptr: hex, len: Number(len) || 0 }).then(function(b64) {
          return b64Decode(b64);
        });
      },
      readBytesSync: function(len) {
        return b64Decode(ffiCtlSync('mem_read', { ptr: hex, len: Number(len) || 0 }));
      },
      writeBytes: function(buf) {
        var u8 = toUint8Array(buf);
        return ffiCtl('mem_write', { ptr: hex, bytesB64: b64Encode(u8) });
      },
      writeBytesSync: function(buf) {
        var u8 = toUint8Array(buf);
        return ffiCtlSync('mem_write', { ptr: hex, bytesB64: b64Encode(u8) });
      },
      writeUtf8: function(str) {
        var sU8 = utf8Encode(str);
        var zU8 = new Uint8Array(sU8.length + 1);
        zU8.set(sU8, 0);
        return ffiCtl('mem_write', { ptr: hex, bytesB64: b64Encode(zU8) });
      },
      writeUtf8Sync: function(str) {
        var sU8 = utf8Encode(str);
        var zU8 = new Uint8Array(sU8.length + 1);
        zU8.set(sU8, 0);
        return ffiCtlSync('mem_write', { ptr: hex, bytesB64: b64Encode(zU8) });
      },
      free: function() {
        return free(hex);
      },
      freeSync: function() {
        return freeSync(hex);
      }
    };
  }

  // ── Introspection Helpers (Async Universal + Sync JSI) ──
  function getSymbolsSync(libNameOrId) {
    var p = resolveLibPath(libNameOrId);
    if (!p) throw new Error('[XHermes] Library not found: ' + libNameOrId);
    return ffiCtlSync('get_symbols', { lib: p });
  }

  function getSymbols(libNameOrId) {
    var p = resolveLibPath(libNameOrId);
    if (!p) return Promise.reject(new Error('[XHermes] Library not found: ' + libNameOrId));
    return ffiCtl('get_symbols', { lib: p });
  }

  function getPtrSync(libNameOrId, symbolName) {
    var p = (libNameOrId === null || libNameOrId === undefined || libNameOrId === '' || libNameOrId === '*')
      ? ''
      : resolveLibPath(libNameOrId);
    var hex = ffiCtlSync('get_ptr', { lib: p, symbol: String(symbolName || '') });
    return wrapPtr(hex);
  }

  function getPtr(libNameOrId, symbolName) {
    var p = (libNameOrId === null || libNameOrId === undefined || libNameOrId === '' || libNameOrId === '*')
      ? ''
      : resolveLibPath(libNameOrId);
    return ffiCtl('get_ptr', { lib: p, symbol: String(symbolName || '') }).then(wrapPtr);
  }

  function getBaseAddressSync(libNameOrId) {
    var p = resolveLibPath(libNameOrId);
    if (!p) return wrapPtr(0);
    return wrapPtr(ffiCtlSync('get_base_addr', { lib: p }));
  }

  function getBaseAddress(libNameOrId) {
    var p = resolveLibPath(libNameOrId);
    if (!p) return Promise.resolve(wrapPtr(0));
    return ffiCtl('get_base_addr', { lib: p }).then(wrapPtr);
  }

  function isLoadedSync(libNameOrId) {
    var p = resolveLibPath(libNameOrId);
    if (!p) return false;
    return !!ffiCtlSync('is_loaded', { lib: p });
  }

  function isLoaded(libNameOrId) {
    var p = resolveLibPath(libNameOrId);
    if (!p) return Promise.resolve(false);
    return ffiCtl('is_loaded', { lib: p }).then(function(v) { return !!v; });
  }

  function isJNISync(libNameOrId) {
    var p = resolveLibPath(libNameOrId);
    if (!p) return false;
    return !!ffiCtlSync('is_jni', { lib: p });
  }

  function isJNI(libNameOrId) {
    var p = resolveLibPath(libNameOrId);
    if (!p) return Promise.resolve(false);
    return ffiCtl('is_jni', { lib: p }).then(function(v) { return !!v; });
  }

  function isFridaSync() {
    if (fridaGadget && fridaGadget.enabled) {
      var fg = findLib('__frida_gadget__');
      if (fg && fg.loaded) return true;
    }
    return !!ffiCtlSync('is_frida', {});
  }

  function isFrida() {
    if (fridaGadget && fridaGadget.enabled) {
      var fg = findLib('__frida_gadget__');
      if (fg && fg.loaded) return Promise.resolve(true);
    }
    return ffiCtl('is_frida', {}).then(function(v) { return !!v; });
  }

  // ── Memory Allocation & Marshalling Helpers (Async Universal + Sync JSI) ──
  function allocSync(size) {
    return wrapPtr(ffiCtlSync('mem_alloc', { size: Number(size) || 0 }));
  }

  function alloc(size) {
    return ffiCtl('mem_alloc', { size: Number(size) || 0 }).then(wrapPtr);
  }

  function freeSync(ptr) {
    return !!ffiCtlSync('mem_free', { ptr: unwrapPtr(ptr) });
  }

  function free(ptr) {
    return ffiCtl('mem_free', { ptr: unwrapPtr(ptr) }).then(function(v) { return !!v; });
  }

  function convertPtrSync(value, type) {
    if ((value === null || value === undefined) && !type) return wrapPtr(0);
    if (value && typeof value === 'object' && value.__xhermesPtr && !type) return value;
    var u8 = encodeConvertPtrBytes(value, type);
    var hex = ffiCtlSync('mem_alloc', { size: Math.max(1, u8.length), bytesB64: b64Encode(u8) });
    return wrapPtr(hex);
  }

  function convertPtr(value, type) {
    if ((value === null || value === undefined) && !type) return Promise.resolve(wrapPtr(0));
    if (value && typeof value === 'object' && value.__xhermesPtr && !type) return Promise.resolve(value);
    try {
      var u8 = encodeConvertPtrBytes(value, type);
      return ffiCtl('mem_alloc', { size: Math.max(1, u8.length), bytesB64: b64Encode(u8) }).then(wrapPtr);
    } catch (err) {
      return Promise.reject(err);
    }
  }

  function hasSymbolSync(libNameOrId, symbolName) {
    if (typeof root.__xhermesJsiHas !== 'function') {
      throw new Error('[XHermes] Synchronous JSI bridge is not active on this runtime; use async hasSymbol()');
    }
    var p = resolveLibPath(libNameOrId);
    if (!p) return false;
    return !!root.__xhermesJsiHas(p, String(symbolName || ''));
  }

  function callSymbolSync(libNameOrId, symbolName, retType, argTypes, args) {
    if (typeof root.__xhermesJsiCall !== 'function') {
      throw new Error('[XHermes] Synchronous JSI bridge is not active on this runtime; use async callSymbol()');
    }
    var p = resolveLibPath(libNameOrId);
    if (!p) throw new Error('[XHermes] Library not found: ' + libNameOrId);
    var raw = root.__xhermesJsiCall(
      p,
      String(symbolName || ''),
      String(retType || 'i32'),
      JSON.stringify(argTypes || []),
      JSON.stringify((args || []).map(function(v) { return (v === null || v === undefined) ? '0' : String(v); }))
    );
    var parsed = JSON.parse(raw);
    if (!parsed || !parsed.ok) {
      throw new Error((parsed && parsed.error) ? parsed.error : 'JSI FFI call failed');
    }
    return parsed.value;
  }

  function bindSync(libNameOrId, symbolName, retType, argTypes) {
    return function() {
      var callArgs = Array.prototype.slice.call(arguments);
      return callSymbolSync(libNameOrId, symbolName, retType || 'i32', argTypes || [], callArgs);
    };
  }

  function callSymbol(libNameOrId, symbolName, retType, argTypes, args) {
    if (typeof root.__xhermesJsiCall === 'function') {
      try {
        return Promise.resolve(callSymbolSync(libNameOrId, symbolName, retType, argTypes, args));
      } catch (e) {
        return Promise.reject(e);
      }
    }
    return ffiPost('/ffi/call', {
      lib: libNameOrId,
      symbol: symbolName,
      retType: retType || 'i32',
      argTypes: argTypes || [],
      args: args || []
    });
  }

  function hasSymbol(libNameOrId, symbolName) {
    if (typeof root.__xhermesJsiHas === 'function') {
      try {
        return Promise.resolve(hasSymbolSync(libNameOrId, symbolName));
      } catch (e) {
        return Promise.reject(e);
      }
    }
    return ffiPost('/ffi/has', {
      lib: libNameOrId,
      symbol: symbolName
    });
  }

  function bind(libNameOrId, symbolName, retType, argTypes) {
    return function() {
      var callArgs = Array.prototype.slice.call(arguments);
      return callSymbol(libNameOrId, symbolName, retType || 'i32', argTypes || [], callArgs);
    };
  }
"""
}
