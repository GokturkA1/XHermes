<p align="center">
  🌐 <b>Dil / Language:</b> <a href="README.md">English</a> | <b>Türkçe</b>
</p>

# XHermes

**XHermes**, Android ortamında React Native (Hermes ve JSC) tabanlı uygulamalarda JavaScript bundle yüklemesine müdahale etmek, harici betikler çalıştırmak, native `.so` kütüphaneleri enjekte edip Hermes üzerinden çağırmak, orijinal JS paketini engellemek, ekrana alternatif WebView yerleştirmek ve süreç içi boşaltma (Hollow Process) denemeleri yapmak için geliştirilmiş bir **Xposed / LSPosed / [Vector](https://github.com/JingMatrix/Vector) / [NPatch](https://github.com/7723mod/NPatch)** modülüdür.

---

## 📌 Modül Özellikleri

- **JavaScript Betik Enjeksiyonu**:
  - **Pre-Script**: Orijinal JS paketi yüklenmeden önce belirtilen betiği çalıştırır.
  - **Post-Script**: Orijinal JS paketi yüklendikten sonra betiği çalıştırır.
  - Legacy (`CatalystInstanceImpl`) ve Bridgeless (`ReactInstance`) React Native mimarilerini destekler.
- **Gelişmiş Uygulama İçi Kod Editörü**:
  - Yüksek kontrastlı JavaScript sözdizimi renklendirmesi, senkronize satır numaraları, hızlı ekleme çubuğu (`Tab`, `{}`, `()`, `[]`, `=>`, `""`, `;`, `console.log()`), Geri Al / İleri Al ve tam ekran düzenleme modu.
  - **Büyük Dosya Hızlı Modu (`>18 KB`)**: Büyük betiklerde donmayı önlemek için otomatik olarak hafif düz editöre geçer; küçük dosyalarda üst çubuktan tek dokunuşla **Renk / Düz** geçişi yapılabilir.
- **Dynamic Library Injection (`.so`), Doğrudan `JNI_OnLoad` ve Hermes FFI Köprüsü**:
  - Cihazdan **Dosya Seç (SAF)** ile veya uzak sunucu / VS Code üzerinden `.so` kütüphaneleri eklenebilir; kütüphaneler Binder IPC (`SettingsProvider`) üzerinden hedef sürecin özel deposuna aktarılıp ABI uyumluluğuna göre `System.load()` ile yüklenir.
  - **Yükleme Aşamaları**: `early` (`Application.attach` sonrası), `before_bundle` (bundle & Pre-Script öncesi) ve `after_bundle` (bundle sonrası).
  - **Doğrudan `JNI_OnLoad` (HTTP'siz, Sıfır Overhead Native Köprü)**: Enjekte edilen her `.so` hedef süreçte doğrudan `System.load()` ile yüklendiği için kütüphanenizdeki `JNI_OnLoad(JavaVM *vm, void *reserved)` fonksiyonu **herhangi bir HTTP/loopback katmanı olmadan** anında tetiklenir. Native C/C++ hook'ları (Dobby, ShadowHook, PLT/GOT vb.), JNI metot kayıtları veya doğrudan JSI bağlamaları bu yolla sıfır gecikmeyle kurulabilir.
  - **Rust + `libffi` Tabanlı `dlopen`/`dlsym` FFI Köprüsü (`libxhermes_ffi.so` — Çoklu-ABI JSI `HostFunction` + Otomatik Fallback)**: Bellek güvenli **Rust (`xhermes_ffi_core`)** + **`libffi`** çekirdeği, `node_modules` bağımlılığı olmayan vendored JSI kaynakları (`android/xhermes-ffi/third_party/jsi/` + Meta MIT `LICENSE`) ile derlenen **5 namespace-izole C++20 ABI adaptörü** (`pre79`: RN `0.75–0.77`, `79_80`: `0.79–0.80`, `81`: `0.81`, `82_85`: `0.82–0.85`, `86_89`: `0.86–0.89`) ve linker sembol gizleme (`--version-script`) sayesinde `JNI_OnLoad` yazmadan saf `extern "C"` fonksiyonlarını Hermes JS'ten doğrudan çağırabilirsiniz. Panic korumalı (`catch_unwind`), `dlopen` handle önbellekli, RFC 8259 JSON uyumlu ve **karışık `int`/`ptr`/`str`/`bool`/`f32`/`f64` dahil 32 argümana kadar** tam ABI uyumludur. Çalışma zamanında `dl_iterate_phdr` sembol yoklamasıyla uyumlu adaptör seçilir ve **HTTP olmadan doğrudan JSI `HostFunction` (`ffiMode: "jsi"`)** üzerinden mikrosaniye gecikmeyle senkron çalışır; eşleşmeyen/eski (`<=0.74`, `0.78` vb.) veya bilinmeyen gelecek RN sürümlerinde güvenle yerel loopback HTTP köprüsüne düşer:
    ```js
    // Senkron JSI çağrısı (HTTP yok, sıfır ağ overhead'i)
    if (globalThis.__XHermes.jsiReady) {
      const sumSync = globalThis.__XHermes.bindSync("libsum.so", "sum", "i32", ["i32", "i32"]);
      const result = sumSync(3, 5); // 8
    }
    // Geriye dönük uyumlu async API (JSI aktifse arka planda HTTP açmadan JSI kullanır)
    const sum = globalThis.__XHermes.bind("libsum.so", "sum", "i32", ["i32", "i32"]);
    const asyncResult = await sum(3, 5); // 8
    ```
  - **Kütüphane İnceleme & Pointer Araç Seti (`__XHermes`):** Yüklü kütüphaneleri ve çalışma zamanını doğrudan JS içinden incelemek için `getSymbols`, `getPtr`, `getBaseAddress`, `isLoaded`, `isJNI`, `isFrida` ile ARM64 TBI güvenli `wrapPtr` / `unwrapPtr` / `isNullPtr` / `alloc` / `free` / `convertPtr` (string, `TypedArray`/`ArrayBuffer`, tipli dizi, ABI hizalı C `struct`) ve `*Sync` karşılıkları.
  - **Native → JS Olay / Callback Kuyruğu (`xhermes_emit_event` / `onEvent`)**: Enjekte edilen native `.so` kütüphaneleri kendi thread'lerinden `xhermes_emit_event(topic, jsonPayload)` çağırabilir; Hermes JS tarafı `globalThis.__XHermes.onEvent(topic, fn)` ile asenkron olayları dinleyebilir.
  - **Canlı Hermes REPL (`repl.eval`)**: Web Studio, VS Code (`XHermes: Evaluate JS in Target App`) ve MCP (`xhermes_eval`) üzerinden çalışan hedef uygulamanın Hermes motorunda anlık JS ifadeleri çalıştırıp sonuçları inceleyebilirsiniz.
  - **ELF Exported Sembol Görüntüleyici**: Eklenen her `.so` dosyasının `.dynsym` tablosundaki fonksiyon ve nesne sembollerini uygulama içinden arayarak listeler.
  - Detaylı `JNI_OnLoad`, `extern "C"` FFI, JSI ve `globalThis.__XHermes` API rehberi için bkz: **[Wiki — FFI & Native (TR)](https://github.com/GokturkA1/XHermes/wiki/FFI-and-Native-TR)** ([docs/FFI_AND_NATIVE.tr.md](docs/FFI_AND_NATIVE.tr.md)).
- **Frida Gadget Enjeksiyonu (Resmi GitHub İndirme & Custom Mod)**:
  - Hedef uygulama kartından tek dokunuşla **Frida Gadget** etkinleştirilebilir (`libfrida-gadget.so` + otomatik üretilen `libfrida-gadget.config.so`).
  - **GitHub (Resmi Otomatik)**: `frida/frida` sürümlerini doğrudan listeler, cihaz ABI'sine uygun `.so.xz` paketini indirip yerel `.xz` çözücüyle açar ve sürüm geçişini yönetir.
  - **Custom Frida (`.so`)**: Kullanıcının kendi eklediği özel `libfrida-gadget.so` ikilileriyle de çalışır.
  - **Listen (Resume)**, **Wait-on-Load** ve **Script** modları arasında kolay geçiş, adres/port/aşama yapılandırması ve canlı config önizlemesi (Android + Web Studio senkronize).
- **Uzak Bağlantı, QR Kod Eşleştirme ve Senkronizasyon (XHMP v1)**:
  - JSON-RPC 2.0 over WebSocket tabanlı **XHMP v1** protokolü ile [XHermes-Remote-Server](https://github.com/GokturkA1/XHermes-Remote-Server) ve [XHermes-VSCode](https://github.com/GokturkA1/XHermes-VSCode) uzantısına bağlanarak betik, hedef ayarları, `.so` kütüphaneleri ve `.zip`/`.xhermes` modül paketlerini çift yönlü senkronize eder.
  - **Tek Dokunuşta QR Eşleştirme (`xhermes://pair`)**: Web Studio ayarlar penceresinde üretilen QR kodu uygulama içindeki **QR Tara** butonuyla veya telefon kamerasıyla okutarak sunucu adresi ve Auth Token'ı otomatik doldurup anında bağlanın.
- **Bundle Paket (Modül) Desteği (`.xhermes` / `.zip`)**:
  - `manifest.json` + Pre/Post script + opsiyonel `.so` kütüphanelerini tek bir ZIP arşivinde toplayarak **Modüller** sekmesinden yükleme, aktif/pasif yapma ve kaldırma (mevcut manuel ayarlarla çakışmadan birleştirilir).
  - Detaylı paket ve manifest şeması için bkz: **[Wiki — Bundle Manifest (TR)](https://github.com/GokturkA1/XHermes/wiki/Bundle-Manifest-TR)** ([docs/BUNDLE_MANIFEST.tr.md](docs/BUNDLE_MANIFEST.tr.md)).
- **Vector Self-Scope Aktiflik Algılama**:
  - Modül kendi kapsamına (`net.gokturka.xhermes`) alındığında **LibXposed API 102** (minApiVersion `101`, targetApiVersion `102`, Vector / modern LSPosed / NPatch) üzerinden doğrudan self-hook ile aktiflik durumunu ve framework sürümünü doğrular; hedef olmayan veya pasif süreçlerde API 102 `detach()` ile gereksiz callback yükünü sıfırlar.
- **Shizuku / Sui Entegrasyonu (UserService API)**:
  - Doğrudan `su` çağrıları yerine modern **Shizuku / Sui (`v13.1.5`) AIDL UserService** mimarisi kullanılır.
  - Ana Sayfa'daki aktif modül kartının altında canlı **Shizuku / Sui İndikatörü** (Sui/Shizuku modu, UID, API sürümü ve tek dokunuşla **İzin İste**) bulunur; izin verilmemişse izin gerektiren özellikler otomatik olarak pasif görünür.
- **Hedef Uygulamayı Yeniden Başlatma (`apps.restart`)**:
  - Shizuku / Sui izni ile hedef uygulamayı Android arayüzünden, Web Studio'dan, VS Code'dan veya MCP üzerinden tek tıkla kapatıp (`am force-stop`) yeniden başlatma.
- **Canlı Log Akışı (`logs.entry`) & Arkaplan Daemon Servisi**:
  - Shizuku / Sui UserService üzerinden `XHermes`, `XHermesFFI`, `ReactNativeJS`, `Vector` ve `LSPosed-Bridge` logcat çıktılarını özel **Loglar** sekmesinde canlı izleme, kategoriye göre filtreleme, paylaşma ve eşzamanlı olarak Web Studio / VS Code / MCP istemcilerine aktarma.
  - **Arkaplan Daemon (`XHermesDaemonService`)**: Android Foreground Service desteğiyle başka bir uygulamaya geçtiğinizde veya ekran kapandığında uzak sunucu bağlantısı ve canlı log toplama akışı kesintisiz çalışmaya devam eder.
- **İlk Açılış Ekranı & Özelleştirilebilir MD3 Arayüz**:
  - **İlk Kurulum (`OnboardingScreen`)**: Uygulama ilk kez açıldığında kontrollü ve isteğe bağlı Bildirim (Android 13+) ve Shizuku / Sui / Nightzuku izin adımlarıyla sade karşılama akışı.
  - **Görünüm & Stil**: Ayarlar sekmesinden **Koyu / Açık Tema** ve **Yüzen Alt Çubuk (kayan hap) / Kenar Çubuğu (Sidebar)** arasında anlık geçiş.
  - **Modül Detay Ekranı**: Kurulu `.xhermes` modüllerinin metadata, hedef ayarlar, gömülü `.so` listesi ve Pre/Post betik önizlemelerini uygulama içinden inceleme ve hedef uygulamayı tek dokunuşla yeniden başlatma.
- **Hibrit `.zip` / `.json` Yedekleme & Otomatik Güncelleme Kontrolü**:
  - Özel `.so` kütüphaneleri veya kurulu `.xhermes` modülleri varsa bunları tek bir streaming `.zip` arşivine (büyük resmi `frida-gadget-*.so` dosyaları hariç tutularak), yoksa hafif `.json` dosyasına dışa aktarır; SAF `fsync()` + geri okuma bütünlük doğrulaması ve otomatik `.zip`/`.json` algılamalı içe aktarma sunar.
  - Uygulama açılışında GitHub Releases API üzerinden sessiz otomatik sürüm kontrolü ve yeni sürüm varsa üst bildirim çubuğu (**İndir ↗**); ayrıca Ayarlar sekmesinden manuel kontrol.
- **Orijinal Paketi Engelleme (Block Original Bundle)**: Hedef uygulamanın kendi JavaScript bundle'ının yüklenmesini kancalar üzerinden iptal eder.
- **Optimize WebView Enjeksiyonu & `ReactActivityDelegate` İzolasyonu**: React Native Activity açılışında `ReactActivityDelegate` / `ReactDelegate` bağımlılıklarını ve telemetri/üçüncü parti kütüphane istisnalarını izole ederek ekrana tam yaşam döngüsü destekli (`onResume`, `onPause`, `onDestroy`, `onBackPressed`, üçüncü parti çerez, `WebChromeClient` ve Chrome DevTools debugging) `android.webkit.WebView` yerleştirir.
- **Hollow Process (İçi Boş Süreç) Modu**:
  - Uygulamanın `Application.onCreate` çağrısını ve tanımlı `ContentProvider` yapılarını atlamayı amaçlar.
  - Activity yaşam döngüsü çağrılarındaki (`onCreate`, `onResume`, `onWindowFocusChanged` vb.) unhandled istisnaları bastırmaya çalışır.
- **React Native Uygulama Tespiti**: Cihazda yüklü paketleri LibChecker kurallarına göre tarayarak React Native kullanan uygulamaları listede işaretler.
- **XLog**: Logcat üzerinde log takibini `TAG = "XHermes"` etiketi altında toplar.

---

## ⚠️ Mevcut Kararsızlıklar ve Bilinen Kısıtlar

XHermes hedef sürecin çalışma zamanına müdahale eden bir Xposed modülüdür; aşağıdaki durumlar hedef uygulamanın yapısına bağlı olarak yaşanabilir:

1. **Hollow Process Yan Etkileri**:
   - `Application.onCreate` ve `ContentProvider` adımları baypas edildiğinde uygulamanın C++ veya Java tarafındaki yerel bağımlılıkları ilklendirilmez. Bu durumda enjekte edilen JS betiğinin çağırdığı Native Module'ler `undefined` dönebilir veya hedef uygulama beklenmedik şekilde kapanabilir.
   - Standart WebView modunda (`Hollow Process` ve `Block Original Bundle` kapalıyken) bazı uygulamalar arka planda orijinal JS bundle'ını yüklemeye devam edebilir.

2. **React Native Sürüm & Obfuscation Farklılıkları**:
   - Ağır karartma (R8 / ProGuard / DexGuard) uygulanmış veya özel çatallanmış React Native uygulamalarında kancalanan dahili Java sınıf/metot adları farklı olabileceğinden tüm kancalar her uygulamada eşleşmeyebilir.
   - **Senkron JSI (`bindSync`) Çoklu-ABI Kapsamı**: XHermes, çalışma zamanında dinamik olarak seçilen 5 namespace-izole vendored JSI ABI adaptörü (`pre79`: RN `0.75–0.77`, `79_80`: `0.79–0.80`, `81`: `0.81`, `82_85`: `0.82–0.85`, `86_89`: `0.86–0.89`) ile doğrudan senkron JSI (`ffiMode: "jsi"`) sunar. Eşleşmeyen/eski (`<=0.74`, `0.78` vb.) veya bilinmeyen gelecek RN ABI'lerinde vtable çakışmasını önlemek için otomatik olarak yerel `127.0.0.1` loopback HTTP köprüsüne (`ffiMode: "loopback"`) düşülür (`bind()`, `callSymbol()` ve `onEvent()` sorunsuz çalışmaya devam eder, yalnızca `*Sync` JSI metotları devre dışı kalır).

---

## 📱 Çalışabildiği Uygulamalar

React Native mimarisi (Hermes veya JSC motoru) kullanan uygulamalarda çalışması hedeflenmiştir. Teoride tüm React Native uygulamalarında çalışabilir.

---

## 📋 Gereksinimler ve Çalışma Şartları

- **Android Sürümü**: Android 7.0 (API 24) ve üzeri.
- **Xposed Çerçevesi**:
  - **[Vector](https://github.com/JingMatrix/Vector) / LSPosed** (Rootlu cihazlar — self-scope aktiflik tespiti için `net.gokturka.xhermes` kapsamda tutulabilir)
  - **[NPatch](https://github.com/7723mod/NPatch)** (Rootsuz cihazlar için LibXposed API 101/102 destekli APK yamalama)
- **Kapsam (Scope)**: Hedef uygulamanın Xposed yöneticisi üzerinde modül kapsamına eklenmesi gereklidir.
- **Shizuku / Sui (Opsiyonel)**: Hedef uygulamayı tek tıkla yeniden başlatma ve canlı logcat akışı özellikleri için Shizuku veya Sui izni gereklidir (izin verilmezse temel enjeksiyon özellikleri sorunsuz çalışır, yalnızca bu iki özellik pasif kalır).
- **Önemli**: `android` sistem paketi **asla** modül kapsamına eklenmemelidir (System Server çökmesini önlemek için).

---

## 🛠️ Kurulum ve Kullanım

1. **APK Kurulumu**: [Releases](https://github.com/GokturkA1/XHermes/releases) sayfasından güncel `XHermes-v*-release.apk` (veya `debug.apk`) dosyasını indirip kurun.
2. **Modülü Aktifleştirin**: **[Vector](https://github.com/JingMatrix/Vector)** / LSPosed (rootlu) üzerinden XHermes modülünü aktifleştirip hedef uygulamayı kapsama ekleyin veya rootsuz kurulum için hedef APK'yı **[NPatch](https://github.com/7723mod/NPatch)** ile yamalayın.
3. **Ayarları Yapılandırın**: XHermes uygulamasını açın:
   - **Uygulamalar** sekmesinden hedef uygulamayı ekleyin; Pre/Post script, Dynamic Library (`.so`), WebView veya Hollow Process seçeneklerini yapılandırın.
   - **Scriptler** sekmesinden sözdizimi renklendirmeli editörle betiklerinizi yazın ve `.so` kütüphanelerinizi **Dosya Seç** ile ekleyip sembollerini inceleyin.
   - **Ayarlar** sekmesinden isteğe bağlı olarak **Uzak Bağlantı (XHMP v1)** bilgilerini girip VS Code veya Web Dashboard ile bağlanın.
4. **Hedef Uygulamayı Yeniden Başlatın** (Force Stop + yeniden açılış).

---

## 🔗 Ekosistem Depoları & Dokümantasyon

- **📦 Xposed Modules Repo:** [Xposed-Modules-Repo/net.gokturka.xhermes](https://github.com/Xposed-Modules-Repo/net.gokturka.xhermes)
- **📚 Dokümantasyon (GitHub Wiki):** [XHermes Wiki (TR)](https://github.com/GokturkA1/XHermes/wiki/Home-TR) | [English](https://github.com/GokturkA1/XHermes/wiki)
- **🔒 Güvenlik Politikası:** [SECURITY.tr.md](SECURITY.tr.md) | [SECURITY.md](SECURITY.md)
- **Uzak Yönetim Sunucusu & Web Dashboard:** [XHermes-Remote-Server](https://github.com/GokturkA1/XHermes-Remote-Server)
- **VS Code Uzantısı (`.vsix`):** [XHermes-VSCode](https://github.com/GokturkA1/XHermes-VSCode)

---

## 💻 Kaynak Koddan Derleme & CI/CD

Proje GitHub Actions ([android-build.yml](.github/workflows/android-build.yml)) ile otomatik olarak Debug ve Release APK derler ve `v*` etiketlerinde GitHub Release oluşturur.

### Sabit Release Keystore İmzası (GitHub Secrets)
Release APK'larının uygulama verilerini kaybetmeden üzerine güncellenebilmesi için aşağıdaki 4 GitHub Repository Secret'ını tanımlayabilirsiniz (tanımlı değilse CI otomatik olarak `debug.keystore` ile imzalamaya devam eder):
- `RELEASE_KEYSTORE_BASE64`: `base64 -w 0 release.keystore` çıktısı
- `RELEASE_KEYSTORE_PASSWORD`: Keystore parolası
- `RELEASE_KEY_ALIAS`: Key alias adı
- `RELEASE_KEY_PASSWORD`: Key parolası

### Yerel Derleme Gereksinimleri
- Node.js `v22+`
- JDK `17+`
- Rust (`stable` + `aarch64-linux-android`, `armv7-linux-androideabi`, `i686-linux-android`, `x86_64-linux-android` hedefleri) ve `autoconf` / `automake` / `libtool` (`libffi` için)
- Android SDK (API `36`), Build Tools `36.0.0`, CMake `3.22.1` & NDK `27.1.12297006`

### Komutlar
```bash
npm install

# Rust + libffi FFI çekirdeğini 4 Android ABI için derle
./android/xhermes-ffi/build-rust.sh

cd android
./gradlew assembleDebug assembleRelease

# F-Droid uyumlu derleme (GitHub Frida otomatik indirme ve güncelleme kontrolünü devre dışı bırakır)
./gradlew assembleRelease -PIS_FDROID=true
```
*Derlenen APK konumları: `android/app/build/outputs/apk/debug/app-debug.apk` ve `android/app/build/outputs/apk/release/app-release.apk`*

---

## 📄 Lisans

- **Ana Uygulama ve Xposed Modülü:** [GPL-3.0-only](LICENSE)
- **Native Rust FFI Çekirdeği (`android/xhermes-ffi/rust/`):** Apache-2.0
- **Vendored React Native JSI Başlıkları (`android/xhermes-ffi/third_party/jsi/`):** MIT (Meta Platforms, Inc.)
