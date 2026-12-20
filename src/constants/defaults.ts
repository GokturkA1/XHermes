import { RemoteSettings, SavedScript } from '../types/xhermes';

export const createDefaultRemoteSettings = (): RemoteSettings => ({
  enabled: false,
  serverUrl: 'ws://192.168.1.100:8787',
  token: '',
  deviceId: `android-${Math.random().toString(36).substring(2, 10)}`,
  deviceName: 'Android Device',
});

export const DEFAULT_SCRIPTS: SavedScript[] = [
  {
    id: 'default-pre-empty',
    name: 'Boş Öncül Şablon',
    code: '// Buraya orijinal bundle yüklenmeden önce çalışacak kodları yazın\n',
    type: 'pre',
  },
  {
    id: 'default-post-empty',
    name: 'Boş Ardıl Şablon',
    code: '// Buraya orijinal bundle yüklendikten sonra çalışacak kodları yazın\n',
    type: 'post',
  },
  {
    id: 'default-pre-logger',
    name: 'Konsol Log Yakala',
    code: `// console.log, info ve error çağrılarını yakalayıp özelleştirme şablonu
(function() {
  const originalLog = console.log;
  console.log = function(...args) {
    originalLog("[XHermes-Pre][Log]", ...args);
  };
  
  const originalError = console.error;
  console.error = function(...args) {
    originalError("[XHermes-Pre][Error]", ...args);
  };
  
  originalLog("[+] XHermes: Konsol logları dinleniyor.");
})();
`,
    type: 'pre',
  },
  {
    id: 'default-pre-fetch',
    name: 'Fetch Spy (API İzleyici)',
    code: `// Ağ isteklerini (fetch) konsola yazdıran şablon
(function() {
  const originalFetch = globalThis.fetch;
  if (originalFetch) {
    globalThis.fetch = function(input, init) {
      const url = typeof input === 'string' ? input : (input && input.url) ? input.url : 'Bilinmeyen URL';
      const method = (init && init.method) ? init.method : 'GET';
      console.log(\`[XHermes-Pre][Fetch] İstek: [\${method}] \${url}\`);
      
      return originalFetch.apply(this, arguments)
        .then(response => {
          console.log(\`[XHermes-Pre][Fetch] Yanıt: [\${response.status}] \${url}\`);
          return response;
        })
        .catch(err => {
          console.error(\`[XHermes-Pre][Fetch] Hata: \${url} - \${err.message}\`);
          throw err;
        });
    };
    console.log("[+] XHermes: Fetch API dinleniyor.");
  }
})();
`,
    type: 'pre',
  },
  {
    id: 'default-post-vars',
    name: 'Global Bayrak Tanımla',
    code: `// Orijinal kod çalıştıktan sonra global değişkenler atama şablonu
(function() {
  globalThis.__XHERMES_INJECTED__ = true;
  globalThis.__XHERMES_VERSION__ = (globalThis.__XHermes && globalThis.__XHermes.version) || "2.x";
  console.log("[+] XHermes: Post-script loaded and global flags defined.");
})();
`,
    type: 'post',
  },
  {
    id: 'default-pre-dynlib',
    name: 'Dynamic Library (.so) FFI Köprüsü',
    code: `// Enjekte edilen .so kütüphanelerinden düz C fonksiyonlarını Hermes üstünden çağırma şablonu
(async function() {
  if (typeof globalThis.__XHermes === 'undefined') {
    console.log("[-] __XHermes köprüsü bulunamadı.");
    return;
  }
  console.log("[+] XHermes v" + globalThis.__XHermes.version + " | ABI: " + globalThis.__XHermes.abi + " | FFI: " + globalThis.__XHermes.ffiReady);
  console.log("[+] Enjekte edilen kütüphaneler:", JSON.stringify(globalThis.__XHermes.libs));

  // Örnek: Kütüphane inceleme ve pointer araç seti
  // console.log("[+] libc yüklü mü?", await globalThis.__XHermes.isLoaded("libc.so"));
  // console.log("[+] Frida aktif mi?", await globalThis.__XHermes.isFrida());
  // const buf = await globalThis.__XHermes.convertPtr("Merhaba XHermes");
  // console.log("[+] Buffer:", buf.toHex(), "->", await buf.readUtf8());
  // await buf.free();

  // Örnek: libsum.so içindeki extern "C" int sum(int a, int b) fonksiyonunu bağla ve çağır
  // if (globalThis.__XHermes.hasLib("libsum.so")) {
  //   const sum = globalThis.__XHermes.bind("libsum.so", "sum", "i32", ["i32", "i32"]);
  //   const res = await sum(3, 5);
  //   console.log("[+] sum(3, 5) =", res);
  // }
})();
`,
    type: 'pre',
  },
];

export const ICONS = {
  home: '⌂',
  apps: '◈',
  scripts: '❮❯',
  settings: '⚙',
  active: '●',
  add: '+',
  remove: '✕',
  chevron: '›',
  check: '✓',
  warning: '⚠',
  code: '</>',
  modules: '◫',
  webview: '⊞',
  shield: '◆',
};

export function compareSemver(a: string, b: string): number {
  const coreA = a.replace(/^v/i, '').split(/[+-]/)[0] || '0';
  const coreB = b.replace(/^v/i, '').split(/[+-]/)[0] || '0';
  const pa = coreA.split('.').map(n => parseInt(n, 10) || 0);
  const pb = coreB.split('.').map(n => parseInt(n, 10) || 0);
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const da = pa[i] || 0;
    const db = pb[i] || 0;
    if (da !== db) return da > db ? 1 : -1;
  }
  return 0;
}
