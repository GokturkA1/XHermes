<p align="center">
  🌐 <b>Dil / Language:</b> <a href="FFI_AND_NATIVE.md">English</a> | <b>Türkçe</b>
</p>

# XHermes Native `.so` Enjeksiyonu, `JNI_OnLoad` & FFI Referans Dokümantasyonu

Bu doküman, **XHermes** üzerinde hedef React Native süreçlerine native C/C++ `.so` kütüphaneleri enjekte etmenin iki temel yolunu (**`JNI_OnLoad`** ve **`extern "C"` FFI**), **Senkron JSI `HostFunction`** katmanını, **Native → JS Olay Kuyruğunu** ve **`globalThis.__XHermes`** API'sinin tüm özellik ve metotlarını eksiksiz olarak açıklar.

> **Not:** React Native / Hermes ortamında global nesne `global` yerine **`globalThis`** olarak erişilmelidir (`globalThis.__XHermes`).

---

## 1. İki Temel Native Entegrasyon Yöntemi

XHermes, yapılandırılan (manuel veya `.xhermes` bundle içindeki) tüm `.so` kütüphanelerini Binder IPC (`SettingsProvider`) üzerinden hedef uygulamanın kendi özel dizinine (`/data/user/0/<targetPkg>/files/xhermes_libs/...`) kopyalar, ABI uyumluluğunu kontrol eder ve seçilen aşamada (`early`, `before_bundle`, `after_bundle`) doğrudan Android'in **`System.load(path)`** çağrısıyla hedef sürece yükler.

### Yöntem A: Doğrudan `JNI_OnLoad` (HTTP'siz, Sıfır Overhead, Tam Native Kontrol)

Bir `.so` dosyası `System.load()` ile yüklendiği anda Android ART çalışma zamanı, kütüphane içinde tanımlıysa **`JNI_OnLoad(JavaVM* vm, void* reserved)`** fonksiyonunu otomatik olarak çağırır.

- **Ne zaman kullanılmalı?**
  - Kendi C/C++ kancalarınızı (Dobby, ShadowHook, PLT/GOT, inline hook vb.) kurmak istiyorsanız.
  - Hedef uygulamanın Java/Kotlin sınıflarıyla doğrudan JNI üzerinden etkileşime girecekseniz.
  - Arka plan native thread'leri veya C++ SDK'ları (ör. ses/ağ motorları) başlatıp olayları JS tarafına gönderecekseniz.
  - Hiçbir HTTP/loopback katmanı kullanmadan sıfır gecikmeyle çalışmak istiyorsanız.

#### Örnek C++ (`JNI_OnLoad` + Native → JS Olay Yayını)
```cpp
#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "MyNativeMod", __VA_ARGS__)

// XHermes'in yerleşik libxhermes_ffi.so olay kuyruğuna (opsiyonel) erişim
using EmitEventFn = void (*)(const char* topic, const char* payload);

static void emitToJs(const char* topic, const char* jsonPayload) {
    auto fn = reinterpret_cast<EmitEventFn>(dlsym(RTLD_DEFAULT, "xhermes_emit_event"));
    if (fn) {
        fn(topic, jsonPayload);
    }
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }

    LOGI("MyNativeMod hedef süreçte JNI_OnLoad ile yüklendi!");

    // Burada kendi native hook'larınızı, JNI RegisterNatives çağrılarınızı
    // veya arka plan SDK thread'lerinizi başlatabilirsiniz.
    emitToJs("mymod.ready", "{\"status\":\"initialized\"}");

    return JNI_VERSION_1_6;
}
```

---

### Yöntem B: Saf `extern "C"` Fonksiyonları & Yerleşik FFI Köprüsü (`libxhermes_ffi.so`)

`JNI_OnLoad` veya JNI boilerplate yazmadan düz C/C++/Rust fonksiyonlarını doğrudan Hermes JavaScript içinden çağırmak için XHermes'in **Rust + `libffi` çekirdekli (`xhermes_ffi_core`)** yerleşik **`libxhermes_ffi.so`** köprüsünü kullanabilirsiniz. FFI çağrı motoru (`libffi` `ffi_call`, karışık tip + 32 argüman desteği), `dlopen` handle önbelleği, panic koruması (`catch_unwind`), `serde_json` marshalling ve olay kuyruğu tamamen bellek güvenli **Rust** ile yazılmıştır; Hermes JSI vtable erişimi için `node_modules` bağımlılığı olmayan vendored çoklu-ABI C++20 adaptör katmanını (`android/xhermes-ffi/third_party/jsi/` + Meta MIT `LICENSE`) kullanır ve `--version-script` ile yalnızca public JNI/`xhermes_emit_event` sembollerini dışa aktarır.

#### Çalışma Katmanı (`ffiMode`)
1. **Senkron Çoklu-ABI JSI `HostFunction` (`ffiMode === "jsi"`, Birincil)**:
   - XHermes, hedef React Native uygulamasının `facebook::jsi::Runtime*` işaretçisini yakalar ve yüklü `libjsi.so` / `libreactnative.so` ELF `PT_DYNAMIC` → `DT_STRTAB` tablosunu `dl_iterate_phdr` ile doğrudan yoklayarak (Android linker namespace / `RTLD_LOCAL` izolasyonunu aşarak) ABI'yi tespit eder.
   - `libxhermes_ffi.so`, çalışma zamanında dinamik olarak seçilen **5 namespace-izole vendored JSI ABI adaptörü** içerir:
     - `pre79` (RN `0.75–0.77`, pozitif anchor sembolüyle doğrulanır)
     - `79_80` (RN `0.79–0.80`)
     - `81` (RN `0.81`)
     - `82_85` (RN `0.82–0.85`)
     - `86_89` (RN `0.86–0.89`)
   - Uyumlu adaptör eşleştiğinde doğrudan Hermes `globalThis` üzerine C++ `HostFunction`'lar kurulur (`__xhermesJsiCall`, `__xhermesJsiHas`, `__xhermesJsiCtl`, `__xhermesJsiEvents`, `__xhermesJsiEmit`).
   - **HTTP sunucusu, port veya `fetch` kullanılmaz** — çağrılar doğrudan bellek içi C++ üzerinden mikrosaniye gecikmeyle **senkron** çalışır (`bindSync`, `callSymbolSync`, `hasSymbolSync`, `*Sync` yardımcıları).
   - Evrensel async metotlar (`bind`, `callSymbol`, `hasSymbol`, inceleme & bellek yardımcıları) da JSI aktifken HTTP açmadan doğrudan JSI üzerinden çalışır.
2. **Loopback HTTP Köprüsü (`ffiMode === "loopback"`, Otomatik Fallback)**:
   - Eşleşmeyen/eski (`<=0.74`, `0.78` vb.) veya vtable kırılması içeren bilinmeyen gelecek RN sürümlerinde XHermes çökmeden JSI kurulumunu atlar ve otomatik olarak yerel `127.0.0.1:<rastgele_port>` loopback HTTP köprüsüne (`Promise` tabanlı async API) düşer.

#### Örnek C/C++ Kütüphanesi (`libdemo.so`)
```cpp
#include <cstdint>
#include <cstdio>

extern "C" {

// Dışa aktarılan sembollerin görünür olması için visibility("default") önerilir
__attribute__((visibility("default")))
int32_t sum(int32_t a, int32_t b) {
    return a + b;
}

__attribute__((visibility("default")))
double multiply_f64(double a, double b) {
    return a * b;
}

// DİKKAT: "str" (const char*) dönüşünde XHermes string'i kopyalar ve free() ÇAĞIRMAZ!
// Bu nedenle static veya thread_local bir buffer döndürün.
__attribute__((visibility("default")))
const char* greet(const char* name) {
    static thread_local char buf[256];
    std::snprintf(buf, sizeof(buf), "Merhaba, %s!", name ? name : "dunya");
    return buf;
}

} // extern "C"
```

#### Örnek Hermes JS Kullanımı
```js
const xh = globalThis.__XHermes;

// 1. Senkron JSI çağrısı (ffiMode === "jsi" ise)
if (xh.jsiReady) {
  const sumSync = xh.bindSync("libdemo.so", "sum", "i32", ["i32", "i32"]);
  const greetSync = xh.bindSync("libdemo.so", "greet", "str", ["str"]);
  console.log("sumSync:", sumSync(7, 5));       // 12
  console.log("greetSync:", greetSync("Hermes")); // "Merhaba, Hermes!"
}

// 2. Evrensel Async API (Hem JSI hem Loopback fallback ile her zaman çalışır)
const mul = xh.bind("libdemo.so", "multiply_f64", "f64", ["f64", "f64"]);
mul(3.5, 2.0).then(res => console.log("mul:", res)); // 7
```

---

## 2. Desteklenen FFI Tipleri, Argüman Sınırları ve Dönüş Değerleri

### Tip Tablosu
| Tip Adı | C / C++ Karşılığı | Parametre Olarak | Dönüş Tipi Olarak | JS Karşılığı |
| :--- | :--- | :---: | :---: | :--- |
| `"void"` | `void` | — | ✓ | `null` |
| `"i32"` | `int32_t` | ✓ | ✓ | `number` |
| `"i64"` | `int64_t` | ✓ | ✓ | `number` *(±2⁵³ hassasiyet)* |
| `"u64"` | `uint64_t` | ✓ | ✓ | `number` *(hex string `"0x..."` kabul eder)* |
| `"ptr"` | `void*` / `uintptr_t` | ✓ *(ARM64 TBI tagged ptr uyumlu)* | ✓ | `number` *(veya argümanda `"0x..."` string)* |
| `"bool"` | `bool` / `int32_t` | ✓ (`true`/`1` → `1`, aksi `0`) | ✓ | `boolean` |
| `"str"` | `const char*` (UTF-8) | ✓ *(çağrı süresince geçerli kopya)* | ✓ *(kopyalanır, `free()` çağrılmaz)* | `string \| null` |
| `"f32"` | `float` | ✓ *(karışık listeler dahil)* | ✓ | `number` |
| `"f64"` | `double` | ✓ *(karışık listeler dahil)* | ✓ | `number` |

### Argüman Sayısı ve `libffi` Dinamik Çağrı Desteği
- **Maksimum Argüman Sayısı:** **0 ile 32 arası argüman** desteklenir (`argTypes.length <= 32`).
- **Karışık Tipler Serbesttir:** `libffi` (`ffi_call`) sayesinde aynı fonksiyonda `str`, `f64`, `i32`, `f32`, `u64`, `ptr`, `bool`, `i8`–`u32` argümanları herhangi bir sırada serbestçe karıştırılabilir (ör. `fn(const char*, double, int32_t, float, uint64_t)`).
- **32-bit & 64-bit Tam ABI Uyumu:** `arm64-v8a`, `armeabi-v7a`, `x86` ve `x86_64` üzerinde 64-bit `i64`/`u64`/`f64` kayıt çiftleri ve yığın hizalamaları `libffi` tarafından otomatik yönetilir (`NaN`/`Infinity` dönüşleri güvenli biçimde `null` olur).
- **ExecMem / W^X Güvenliği:** Yalnızca `ffi_call` kullanılır (`ffi_closure` / JIT trampoline açılmaz).
- **Bellek Yönetimi (`"str"` dönüşü)**:
  - XHermes, C fonksiyonunun döndürdüğü `const char*` işaretçisini okuyup JS string'ine kopyalar; işaretçi üzerinde **`free()` çağırmaz**. `NULL` dönerse JS tarafına `null` gelir.

---

## 3. Yükleme Aşamaları (`loadStage`) ve `DT_NEEDED` Bağımlılıkları

| Aşama | Tetiklenme Zamanı | Tipik Kullanım |
| :--- | :--- | :--- |
| `"early"` | `Application.attach` hemen sonrası (`Application.onCreate` ve `SoLoader` öncesi) | Frida Gadget, erken native/SSL/anti-tamper kancaları |
| `"before_bundle"` | Hermes JS bundle & Pre-Script yüklenmeden hemen önce *(varsayılan)* | Pre-Script'ten çağrılacak FFI kütüphaneleri, SDK köprüleri |
| `"after_bundle"` | Orijinal JS bundle yüklendikten sonra, Post-Script'ten önce | Uygulama JS'i hazır olduktan sonra çalışacak eklentiler |

- **Bundle Dizin İzolasyonu & `DT_NEEDED`**:
  - `.xhermes` paketlerinden çıkan kütüphaneler `xhermes_libs/bundles/<bundleId>/libxxx.so` altına orijinal adlarıyla çıkarılır ve `manifest.json` içindeki `libraries` sırasına göre `RTLD_NOW | RTLD_GLOBAL` ile yüklenir.
  - Bağımlı bir kütüphane (`libchild.so`) başka bir kütüphaneye (`libparent.so`) ihtiyaç duyuyorsa `manifest.json` içinde **`libparent.so` önce**, **`libchild.so` sonra** listelenmelidir.

---

## 4. `globalThis.__XHermes` Tam API Referansı

### 4.1. Özellikler (Properties)

| Özellik | Tip | Açıklama |
| :--- | :--- | :--- |
| `version` | `string` | Yüklü XHermes runtime prelude sürüm dizgisi. |
| `abi` | `string` | Hedef Android sürecinin gerçek ABI'si (`"arm64-v8a"`, `"armeabi-v7a"`, `"x86_64"`, `"x86"`). |
| `ffiReady` | `boolean` | JSI veya Loopback FFI köprüsünün çağrıya hazır olup olmadığı. |
| `jsiReady` | `boolean` | Senkron C++ JSI `HostFunction` köprüsünün bu süreçte aktif olup olmadığı. |
| `ffiMode` | `"jsi" \| "loopback" \| "none"` | Aktif FFI taşıma modu (`"jsi"` → HTTP'siz senkron, `"loopback"` → yerel fallback). |
| `replReady` | `boolean` | Canlı Hermes REPL kanalının aktif olup olmadığı. |
| `libs` | `LibInfo[]` | Hedef sürece aktarılan tüm `.so` kütüphanelerinin listesi ve yüklenme durumları. |
| `bundleOptions` | `Record<string, Record<string, any>>` | Aktif `.xhermes` modüllerinin kullanıcı ayar değerleri (`bundleId` anahtarlı). |
| `fridaGadget` | `object \| null` | Frida Gadget Hazır Modu aktifse `{ enabled, mode, address, port, loadStage, configPath }`, aksi halde `null`. |

#### `LibInfo` Nesne Yapısı (`__XHermes.libs[i]`)
```ts
{
  id: string;               // Kütüphane benzersiz kimliği
  name: string;             // Görünen ad (ör. "libsum.so")
  fileName: string;         // Göreli dosya yolu (ör. "bundles/my-mod/libsum.so")
  abi: string;              // "any" | "arm64-v8a" | ...
  loadStage: string;        // "early" | "before_bundle" | "after_bundle"
  path: string;             // Hedef süreçteki tam mutlak dosya yolu
  loaded: boolean;          // System.load() başarıyla tamamlandı mı?
  error: string | null;     // Yükleme hatası varsa mesajı, yoksa null
  hermesExportHint: string; // Opsiyonel NativeModule/TurboModule ipucu adı
}
```

---

### 4.2. Kütüphane ve Modül Yardımcıları

| Metot | Parametreler | Dönüş | Açıklama |
| :--- | :--- | :--- | :--- |
| `getLib(nameOrId)` | `nameOrId: string` | `LibInfo \| null` | `id`, `name`, `fileName` veya dosya taban adına (`libfoo.so`) göre kütüphane bilgisini döndürür. |
| `hasLib(nameOrId)` | `nameOrId: string` | `boolean` | Kütüphanenin bulunup başarıyla yüklendiğini (`loaded === true`) kontrol eder. |
| `getBundleOptions(bundleId)` | `bundleId: string` | `Record<string, any>` | Belirtilen `.xhermes` modülünün kullanıcı ayarlarını (yoksa `{}`) döndürür. |

---

### 4.3. Senkron JSI FFI Metotları *(HTTP'siz — `jsiReady === true` gerektirir)*

| Metot | Parametreler | Dönüş | Açıklama |
| :--- | :--- | :--- | :--- |
| `hasSymbolSync(lib, sym)` | `lib: string`, `sym: string` | `boolean` | Verilen `.so` içinde `sym` sembolünün dışa aktarılıp aktarılmadığını anında kontrol eder. |
| `callSymbolSync(lib, sym, retType, argTypes, args)` | `lib: string`, `sym: string`, `retType?: string` *(varsayılan `"i32"`)*, `argTypes?: string[]`, `args?: any[]` | Dönüş tipine göre JS değeri | Sembolü doğrudan JSI `HostFunction` ile senkron çağırır. Hata durumunda JS `Error` fırlatır. |
| `bindSync(lib, sym, retType, argTypes)` | `lib: string`, `sym: string`, `retType?: string`, `argTypes?: string[]` | `(...args: any[]) => any` | Tekrarlı çağrılar için doğrudan senkron JS fonksiyonu sarmalayıcısı üretir. |

```js
const add = globalThis.__XHermes.bindSync("libsum.so", "sum", "i32", ["i32", "i32"]);
const total = add(10, 25); // 35 (senkron, Promise yok)
```

---

### 4.4. Evrensel Async FFI Metotları *(JSI varsa HTTP'siz, yoksa Loopback)*

| Metot | Parametreler | Dönüş | Açıklama |
| :--- | :--- | :--- | :--- |
| `hasSymbol(lib, sym)` | `lib: string`, `sym: string` | `Promise<boolean>` | Sembol varlığını kontrol eder. |
| `callSymbol(lib, sym, retType, argTypes, args)` | `lib: string`, `sym: string`, `retType?: string`, `argTypes?: string[]`, `args?: any[]` | `Promise<any>` | Sembolü çağırır; hata olursa rejected `Promise` döner. |
| `bind(lib, sym, retType, argTypes)` | `lib: string`, `sym: string`, `retType?: string`, `argTypes?: string[]` | `(...args: any[]) => Promise<any>` | Tekrarlı çağrılar için `Promise` dönen JS fonksiyonu üretir. |

```js
const addAsync = globalThis.__XHermes.bind("libsum.so", "sum", "i32", ["i32", "i32"]);
const total = await addAsync(10, 25); // 35
```

---

### 4.5. Native → JS Olay / Callback Kuyruğu

Native `.so` kütüphaneleri herhangi bir C++ thread'inden `xhermes_emit_event(topic, payload)` çağırdığında olaylar 256 kapasiteli thread-safe ring buffer'a yazılır ve JS tarafındaki dinleyicilere iletilir (dinleyici yoksa arka planda sıfır CPU harcar).

| Metot | Parametreler | Dönüş | Açıklama |
| :--- | :--- | :--- | :--- |
| `onEvent(topic, fn)` | `topic: string` *(tüm konular için `"*"`)*, `fn: (payload, rawEvent) => void` | `() => void` *(abonelikten çıkma fonksiyonu)* | Belirtilen konudaki olayları dinler. `payload` geçerli JSON ise otomatik parse edilir; `rawEvent` `{ id, ts, topic, payload }` içerir. |
| `offEvent(topic, fn?)` | `topic: string`, `fn?: Function` | `void` | Belirli bir dinleyiciyi (veya `fn` verilmezse o konudaki tüm dinleyicileri) kaldırır. |
| `emitEvent(topic, payload)` | `topic: string`, `payload: any` | `Promise<{ ok: boolean }>` | JS tarafından olay kuyruğuna test veya modüller arası olay gönderir. |

```js
const unsub = globalThis.__XHermes.onEvent("vivox.login", (data, ev) => {
  console.log("Vivox olayı:", ev.id, data);
});

// Dinlemeyi durdurmak için:
unsub();
```

---

### 4.6. Kütüphane İnceleme & Çalışma Zamanı Yardımcıları

Tüm inceleme metotları hem evrensel `Promise` (JSI aktifse HTTP'siz, yoksa Loopback) hem de `jsiReady === true` iken senkron `*Sync` karşılığıyla sunulur. `lib` parametresi XHermes tarafından enjekte edilen `.so` adlarını/kimliklerini **ve** süreçte yüklü sistem/uygulama kütüphanelerini (`"libc.so"`, `"libreactnative.so"`, `"libhermesvm.so"` vb.) kabul eder.

| Metot (Async / Sync) | Parametreler | Dönüş | Açıklama |
| :--- | :--- | :--- | :--- |
| `getSymbols(lib)` / `getSymbolsSync(lib)` | `lib: string` | `{ functions, objects, other, total }` | Yüklü bir `.so` kütüphanesinin dışa aktarılan ELF sembollerini (bellek içi `PT_DYNAMIC` + disk `.dynsym` yedeğiyle) listeler. |
| `getPtr(lib, symbol)` / `getPtrSync(lib, symbol)` | `lib: string \| "*"`, `symbol: string` | `NativePointer` | Sembolün çalışma zamanı native bellek adresini (`dlsym` + namespace-bağımsız `PT_DYNAMIC` yedeği) güvenli `NativePointer` olarak döndürür (yoksa `0x0`). |
| `getBaseAddress(lib)` / `getBaseAddressSync(lib)` | `lib: string` | `NativePointer` | Yüklü kütüphanenin bellekteki taban adresini (`dl_iterate_phdr` / `/proc/self/maps`) `NativePointer` olarak döndürür. |
| `isLoaded(lib)` / `isLoadedSync(lib)` | `lib: string` | `boolean` | Belirtilen `.so` kütüphanesinin hedef süreçte yüklü olup olmadığını (`dlopen` çağırmadan) kontrol eder. |
| `isJNI(lib)` / `isJNISync(lib)` | `lib: string` | `boolean` | Kütüphanenin `JNI_OnLoad`, `JNI_OnUnload` veya `Java_*` JNI giriş noktalarını dışa aktarıp aktarmadığını tespit eder. |
| `isFrida()` / `isFridaSync()` | — | `boolean` | Süreçte Frida Gadget veya Frida Agent çalışma zamanının aktif olup olmadığını ağ bağlantısı açmadan kontrol eder. |

---

### 4.7. Pointer & Bellek Dönüştürme Araç Seti (`NativePointer`)

| Metot (Async / Sync) | Parametreler | Dönüş | Açıklama |
| :--- | :--- | :--- | :--- |
| `wrapPtr(addr)` *(her zaman senkron)* | `addr: string \| number \| bigint \| NativePointer \| null` | `NativePointer` | Ham adresi 64-bit ARM64 TBI güvenli `NativePointer` nesnesine sarar. |
| `unwrapPtr(ptr)` *(her zaman senkron)* | `ptr: any` | `string` (`"0x..."`) | `NativePointer` veya ham adresi kanonik `"0x..."` hex adresine açar. |
| `isNullPtr(ptr)` *(her zaman senkron)* | `ptr: any` | `boolean` | Adresin `null` / `0x0` olup olmadığını kontrol eder. |
| `alloc(size)` / `allocSync(size)` | `size: number` | `NativePointer` | Yönetilen, sıfırlanmış native bellek bloğu ayırır (`free` ile güvenli serbest bırakılır). |
| `free(ptr)` / `freeSync(ptr)` | `ptr: NativePointer \| string \| number` | `boolean` | `alloc` / `convertPtr` ile ayrılan bloğu serbest bırakır (double-free ve geçersiz adreslerde çökmez, `false` döner). |
| `convertPtr(value, type?)` / `convertPtrSync(value, type?)` | `value: string \| TypedArray \| ArrayBuffer \| any[] \| object \| number`, `type?: string \| object` | `NativePointer` | JS değerini (UTF-8 / `"utf16"` string, `TypedArray`/`ArrayBuffer`, tipli dizi `"i32"`/`"f64"`, ABI hizalı C `struct` şeması veya JSON nesnesi) yönetilen native tampona yazıp `NativePointer` döndürür. |

#### `NativePointer` Nesne Metotları
- **Senkron (her modda):** `isNull()`, `add(offset)`, `sub(offset)`, `equals(other)`, `toHex()`, `toString()`, `toJSON()` (doğrudan `callSymbol` / `bind` `"ptr"` argümanı olarak geçilebilir).
- **Bellek Okuma / Yazma (Async + `*Sync`):** `readUtf8(maxLen?)`, `readBytes(len)` (`Uint8Array`), `writeBytes(buf)`, `writeUtf8(str)`, `free()`.

```js
const xh = globalThis.__XHermes;

// Kütüphane ve çalışma zamanı inceleme
const loaded = await xh.isLoaded("libreactnative.so");
const base = await xh.getBaseAddress("libc.so");
const getpidPtr = await xh.getPtr("libc.so", "getpid");
console.log("RN loaded:", loaded, "libc:", base.toHex(), "getpid:", getpidPtr.toHex(), "frida:", await xh.isFrida());

// Yönetilen bellek, C struct paketleme ve güvenli okuma/yazma
const strPtr = await xh.convertPtr("Merhaba Hermes!");
console.log("UTF-8:", await strPtr.readUtf8());
await strPtr.free();

const structPtr = await xh.convertPtr(
  { flags: 1, scale: 2.5, target: base },
  { flags: "u8", scale: "f64", target: "ptr" }
);
const rawBytes = await structPtr.readBytes(24);
await xh.free(structPtr);
```

---

### 4.8. React Native NativeModule / TurboModule Yardımcıları

| Metot | Parametreler | Dönüş | Açıklama |
| :--- | :--- | :--- | :--- |
| `getExport(nameOrId)` | `nameOrId: string` | `any \| null` | Kütüphanenin `hermesExportHint` alanını (veya doğrudan verilen adı) `globalThis[name]` ve `globalThis.__turboModuleProxy(name)` üzerinde arar. |
| `callNative(moduleName, methodName, ...args)` | `moduleName: string`, `methodName: string`, `...args: any[]` | Metodun dönüş değeri | `getExport(moduleName)` ile bulunan modülün `methodName` metodunu verilen argümanlarla çağırır; bulunamazsa `Error` fırlatır. |

---

## 5. Hata Ayıklama İpuçları

- **Aktif FFI modunu kontrol edin:** Canlı Hermes REPL veya Post-Script üzerinden `globalThis.__XHermes.ffiMode` ve `globalThis.__XHermes.libs` değerlerini yazdırın.
- **Sembol bulunamıyor (`Symbol not found`):**
  - C++ dosyalarında fonksiyonların `extern "C"` bloğu içinde olduğundan (C++ name mangling olmaması için) ve `__attribute__((visibility("default")))` taşıdığından emin olun.
  - XHermes içindeki **`ƒ Semboller`** (Android / Web Studio / VS Code) düğmesiyle `.so` dosyasının gerçek `.dynsym` tablosundaki dışa aktarılmış tam sembol adlarını doğrulayabilirsiniz.
- **Logcat filtreleri:** Native yükleme ve FFI/JSI çıktıları `XHermes` ve `XHermes-FFI` etiketleri altında loglanır.
