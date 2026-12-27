<p align="center">
  🌐 <b>Dil / Language:</b> <a href="README.md">English</a> | <b>Türkçe</b>
</p>

# XHermes

**XHermes**, Android'de React Native (**Hermes**, **Static Hermes** ve **JSC**) tabanlı uygulamalarda JavaScript bundle yüklemesine müdahale etmek, özel betikler ve native `.so` kütüphaneleri enjekte edip Hermes üzerinden **Rust + `libffi` + JSI** ile çağırmak, orijinal paketi engellemek, izole WebView yerleştirmek, **Frida Gadget** yönetmek ve tüm süreci **Web Studio**, **VS Code** veya **MCP** üzerinden uzaktan kontrol etmek için geliştirilmiş bir **Xposed / LSPosed / [Vector](https://github.com/JingMatrix/Vector) / [NPatch](https://github.com/7723mod/NPatch)** modülüdür.

---

## 📌 Özellikler

- **JavaScript Enjeksiyonu (`Pre` / `Post` Betikler)**: Hem Legacy (`CatalystInstanceImpl`) hem Bridgeless (`ReactInstance`) React Native mimarilerinde orijinal JS bundle yüklenmeden önce veya hemen sonra özel JS çalıştırır.
- **Uygulama İçi Kod Editörü**: JS sözdizimi renklendirme, satır numaraları, hızlı ekleme çubuğu, Geri Al / İleri Al, tam ekran modu ve büyük betikler (`>18 KB`) için otomatik düz metin Hızlı Modu.
- **Native `.so` Enjeksiyonu & Rust + `libffi` FFI Köprüsü (`__XHermes`)**:
  - SAF, uzak sunucu veya VS Code üzerinden eklenen `.so` kütüphanelerini `early`, `before_bundle` veya `after_bundle` aşamalarında yükler; `JNI_OnLoad` hedef süreçte sıfır HTTP yüküyle doğrudan çalışır.
  - Rust + `libffi` çekirdeği ve çoklu-ABI vendored JSI `HostFunction` köprüsü (`ffiMode: "jsi"`) ile saf `extern "C"` fonksiyonlarını Hermes JS'ten senkron çağırır; eski veya bilinmeyen React Native ABI'lerinde otomatik olarak loopback köprüsüne düşer:
    ```js
    // Senkron JSI çağrısı (süreç içi, sıfır HTTP yükü)
    if (globalThis.__XHermes.jsiReady) {
      const sumSync = globalThis.__XHermes.bindSync("libsum.so", "sum", "i32", ["i32", "i32"]);
      const result = sumSync(3, 5); // 8
    }
    // Evrensel async API (JSI aktifse doğrudan JSI, değilse loopback kullanır)
    const sum = globalThis.__XHermes.bind("libsum.so", "sum", "i32", ["i32", "i32"]);
    const asyncResult = await sum(3, 5); // 8
    ```
  - Pointer/bellek araçları (`alloc`, `free`, `convertPtr`), çalışma zamanı inceleme (`getSymbols`, `getPtr`, `getBaseAddress`, `isLoaded`, `isJNI`, `isFrida`), native → JS olay kuyruğu (`xhermes_emit_event` / `onEvent`), cihaz içi ELF sembol görüntüleyici ve **Canlı Hermes REPL (`repl.eval`)** içerir.
  - Tam API rehberi: **[Wiki — FFI & Native (TR)](https://github.com/GokturkA1/XHermes/wiki/FFI-and-Native-TR)** ([docs/FFI_AND_NATIVE.tr.md](docs/FFI_AND_NATIVE.tr.md)).
- **Frida Gadget Enjeksiyonu**: Hedef uygulama başına tek dokunuşla etkinleştirme; resmi GitHub otomatik indirme (ABI uyumlu) veya Custom `.so` modu ve **Listen (Resume)**, **Wait-on-Load**, **Script** yapılandırmaları.
- **Uzak Senkronizasyon & QR Eşleştirme (XHMP v1)**: [XHermes-Remote-Server](https://github.com/GokturkA1/XHermes-Remote-Server) ve [XHermes-VSCode](https://github.com/GokturkA1/XHermes-VSCode) ile çift yönlü WebSocket senkronizasyonu ve tek dokunuşla `xhermes://pair` QR eşleştirme.
- **Bundle Modülleri (`.xhermes` / `.zip`)**: `manifest.json`, Pre/Post betikler, yapılandırılabilir `options` ve izole `.so` kütüphanelerini tek arşivde paketler. Şema: **[Wiki — Bundle Manifest (TR)](https://github.com/GokturkA1/XHermes/wiki/Bundle-Manifest-TR)** ([docs/BUNDLE_MANIFEST.tr.md](docs/BUNDLE_MANIFEST.tr.md)).
- **LibXposed API 102 & Shizuku / Sui**: Self-scope aktiflik tespiti ve hedef dışı süreçler için `detach()`; opsiyonel **Shizuku / Sui** UserService ile tek tıkla hedef yeniden başlatma (`apps.restart`), canlı logcat akışı (`logs.entry`) ve arkaplan Foreground Daemon (`XHermesDaemonService`).
- **İlk Açılış, MD3 Arayüz & Hibrit Yedekleme**: Kontrollü ilk kurulum izin ekranı, Koyu/Açık tema, Yüzen Alt Çubuk / Kenar Çubuğu düzenleri, hibrit `.zip` / `.json` yedekleme ve geri yükleme (özel `.so` ve `.xhermes` modülleri dahil) ve isteğe bağlı GitHub Releases güncelleme kontrolü.
- **Paket Engelleme, İzole WebView & Hollow Process**: Orijinal JS paketini iptal etme, tam ekran izole `WebView` yerleştirme veya `Application.onCreate` / `ContentProvider` adımlarını atlama. Ayrıca React Native uygulamalarını otomatik etiketler ve `TAG = "XHermes"` altında loglar.

---

## ⚠️ Bilinen Kısıtlar

1. **Hollow Process Yan Etkileri**: `Application.onCreate` / `ContentProvider` baypas edildiğinde yerel/Java SDK'lar ilklendirilmez; bu Native Module'leri çağıran betikler `undefined` alabilir veya hedef süreç kapanabilir.
2. **React Native Çatalları & JSI Kapsamı**: Ağır karartılmış veya özelleştirilmiş RN çatallarında dahili kanca hedefleri değişebilir. Senkron JSI (`bindSync`), vendored ABI adaptörleriyle RN `0.75–0.77` ve `0.79–0.89` sürümlerini destekler; eski/eşleşmeyen sürümler otomatik olarak yerel loopback köprüsüne düşer (`bind()`, `callSymbol()` ve `onEvent()` normal çalışmaya devam eder).

---

## 📱 Desteklenen Uygulamalar & Gereksinimler

- **Hedefler & ABI'ler**: Tüm React Native (**Hermes**, **Static Hermes**, **JSC**) uygulamaları; `arm64-v8a`, `armeabi-v7a`, `x86_64` ve `x86`.
- **Android**: Android 7.0 (API 24) ve üzeri.
- **Xposed Çerçevesi**: **[Vector](https://github.com/JingMatrix/Vector) / LSPosed** (rootlu, LibXposed API 101/102) veya **[NPatch](https://github.com/7723mod/NPatch)** (rootsuz APK yamalama).
- **Shizuku / Sui (Opsiyonel)**: Yalnızca hedef uygulamayı yeniden başlatma ve canlı logcat akışı için gereklidir.
- **Önemli**: `android` sistem paketini **asla** modül kapsamına eklemeyin.

---

## 🛠️ Kurulum ve Kullanım

1. [Releases](https://github.com/GokturkA1/XHermes/releases) sayfasından (veya [Xposed Modules Repo](https://github.com/Xposed-Modules-Repo/net.gokturka.xhermes) üzerinden) güncel `XHermes-v*-release.apk` dosyasını indirip kurun.
2. **[Vector](https://github.com/JingMatrix/Vector)** / LSPosed üzerinden XHermes'i aktifleştirip hedef uygulamayı kapsama ekleyin (rootsuz kurulum için hedef APK'yı **[NPatch](https://github.com/7723mod/NPatch)** ile yamalayın).
3. XHermes içinden betik, `.so` kütüphanesi, Frida Gadget, `.xhermes` modülü veya Uzak Sunucu eşleştirmesini yapılandırın.
4. Hedef uygulamayı zorla durdurup yeniden başlatın.

---

## 🔗 Ekosistem & Dokümantasyon

- **📦 Xposed Modules Repo:** [Xposed-Modules-Repo/net.gokturka.xhermes](https://github.com/Xposed-Modules-Repo/net.gokturka.xhermes)
- **📚 Dokümantasyon (GitHub Wiki):** [XHermes Wiki (TR)](https://github.com/GokturkA1/XHermes/wiki/Home-TR) | [English](https://github.com/GokturkA1/XHermes/wiki)
- **🔒 Güvenlik Politikası:** [SECURITY.tr.md](SECURITY.tr.md) | [SECURITY.md](SECURITY.md)
- **🗺️ Yol Haritası / TODO:** [TODO.tr.md](TODO.tr.md) | [TODO.md](TODO.md)
- **Uzak Yönetim Sunucusu & Web Studio:** [XHermes-Remote-Server](https://github.com/GokturkA1/XHermes-Remote-Server)
- **VS Code Uzantısı (`.vsix`):** [XHermes-VSCode](https://github.com/GokturkA1/XHermes-VSCode)

---

## 💻 Kaynak Koddan Derleme & CI/CD

GitHub Actions ([android-build.yml](.github/workflows/android-build.yml)) birim testlerini çalıştırır, universal + tekli ABI Release APK'larını derler, native sembolleri ve APK smoke kontrollerini doğrular ve `v*` etiketlerinde **Reproducible F-Droid APK** (`XHermes-v*-fdroid-release.apk`) yayınlar ([distribution/fdroid/net.gokturka.xhermes.yml](distribution/fdroid/net.gokturka.xhermes.yml) ile uyumlu).

### Yerel Derleme Gereksinimleri
- Node.js `v22+`, JDK `17+` (F-Droid reproducible derlemeleri için JDK `21`)
- Rust (`aarch64-linux-android`, `armv7-linux-androideabi`, `i686-linux-android`, `x86_64-linux-android`) + `autoconf` / `automake` / `libtool`
- Android SDK `36`, Build Tools `36.0.0`, CMake `3.22.1`, NDK `27.1.12297006`

### Komutlar
```bash
npm install
./android/xhermes-ffi/build-rust.sh

cd android
./gradlew assembleDebug assembleRelease

# F-Droid uyumlu derleme (GitHub Frida otomatik indirme ve güncelleme kontrolünü devre dışı bırakır)
./gradlew assembleRelease -PIS_FDROID=true
```
*CI'da sabit keystore imzalama için `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS` ve `RELEASE_KEY_PASSWORD` GitHub Secrets olarak tanımlanır.*

---

## 📄 Lisans

- **Ana Uygulama ve Xposed Modülü:** [GPL-3.0-only](LICENSE)
- **Native Rust FFI Çekirdeği (`android/xhermes-ffi/rust/`):** [Apache-2.0](android/xhermes-ffi/rust/LICENSE)
- **Vendored React Native JSI Başlıkları (`android/xhermes-ffi/third_party/jsi/`):** [MIT](android/xhermes-ffi/third_party/jsi/LICENSE) (Meta Platforms, Inc.)
