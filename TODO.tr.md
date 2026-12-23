<p align="center">
  🌐 <b>Dil / Language:</b> <a href="TODO.md">English</a> | <b>Türkçe</b>
</p>

# XHermes - Gelecek Yol Haritası & TODO Listesi

Bu doküman, XHermes ekosistemi (`XHermes`, `XHermes-Remote-Server`, `XHermes-VSCode`) için tamamlanan temel kilometre taşlarını, planlanan geliştirmeleri ve ekstrem deneysel modülleri takip etmek amacıyla oluşturulmuştur.

---

## 🚀 Planlanan Geliştirmeler & TODO

### ~~1. 🪵 Canlı Log Akışı (In-App + Web Studio + VS Code + MCP)~~ *(Tamamlandı — v1.4.0)*
- ~~Hedef uygulamadaki `console.log`/`warn`/`error` ve `XHermes` (`XLog`) çıktılarını canlı logcat akışı üzerinden toplama.~~
- ~~`XHMP v1` `logs.entry` olayını aktif ederek logları eşzamanlı olarak Android arayüzüne, Web Studio'ya, VS Code `XHermes Device Logs` kanalına ve MCP istemcilerine (`xhermes_get_logs`) akıtma.~~
- ~~Filtrelenebilir log kategorileri (XHermes, JS, FFI, Hata/Uyarı) ve logları dosyaya aktarma (Export) özelliği.~~

### ~~2. 🔄 Hedef Uygulamayı Uzaktan Yeniden Başlatma (`apps.restart`)~~ *(Tamamlandı — v1.4.0)*
- ~~VS Code, Web Studio (`Kaydet & ↻`), MCP (`xhermes_restart_app`) ve Android arayüzünden hedef uygulamayı tek tıkla kapatıp yeniden başlatma.~~
- ~~Root / LSPosed ortamında `am force-stop` + paket başlatma entegrasyonu.~~

### ~~3. 💬 Canlı Hermes REPL (Etkileşimli JS Konsolu)~~ *(Tamamlandı — v1.9.0)*
- ~~Hedef süreçte çalışan yerel loopback köprüsüne (`/eval` veya WebSocket REPL kanalı) canlı JS değerlendirme desteği ekleme.~~
- ~~Web Studio, VS Code ve MCP (`xhermes_eval`) üzerinden çalışan uygulamanın Hermes çalışma zamanında anlık ifade çalıştırıp sonuç/nesne inceleyebilme.~~

### ~~4. ⚡ Native FFI & Bundle (`.xhermes`) Sistemi İyileştirmeleri~~ *(Tamamlandı — v2.0.0)*
- ~~**Synchronous FFI (JSI `HostFunction`)**: Mevcut async loopback (`fetch` / `Promise`) FFI köprüsüne ek olarak gerçek JSI `HostFunction` bağlama (`bindSync`, `callSymbolSync`, `hasSymbolSync` + otomatik fallback) ile HTTP'siz, mikrosaniye gecikmeli senkron native çağrı desteği.~~ *(Tamamlandı — v2.0.0)*
- ~~**Native → JS Olay / Callback Kuyruğu**: Vivox vb. native SDK'lardan gelen asenkron olayları JS tarafına iletmek için standart `globalThis.__XHermes.onEvent(topic, fn)` mekanizması.~~ *(Tamamlandı — v1.9.0)*
- ~~**Bundle `.so` Dizin İzolasyonu (`SONAME` / `DT_NEEDED` Uyumu)**: Bundle içinden çıkan `.so` dosyalarını `xhermes_libs/bundles/<bundleId>/libxxx.so` alt klasörüne çıkararak orijinal dosya adlarını ve `DT_NEEDED` bağımlılıklarını tam koruma.~~ *(Tamamlandı — v1.6.0)*
- ~~**Bundle Ayarları UI (`manifest.json` `options` Şeması)**: Modüllerin kendi kullanıcı ayarlarını (boolean, string, number, select) tanımlayabilmesi, Android / Web Studio / VS Code'da otomatik ayar penceresi üretilmesi ve `globalThis.__XHermes.getBundleOptions(id)` erişimi.~~ *(Tamamlandı — v1.6.0)*
- ~~**`.xhermes` Paketleyici CLI & VS Code Komutu**: `xhermes-server pack <folder>` CLI alt komutu ve VS Code `XHermes: Pack & Install Bundle from Folder` komutu.~~ *(Tamamlandı — v1.6.0 / v1.7.0 / v1.5.0)*

### ~~5. 🌐 WebView Mimarisinin Tam Optimizasyonu~~ *(Tamamlandı — v1.9.0)*
- ~~**Tüm RN ve Yerel Uygulama Uyumluluğu**:~~
  - ~~`ReactActivityDelegate` bağımlılıklarını izole eden akıllı mock/proxy katmanı.~~
  - ~~Yaşam döngüsü (`onPause`, `onResume`, `onDestroy`, `onBackPressed`) metotlarının uygulama çökmelerine yol açmadan WebView context'ine aktarılması.~~
  - ~~Donanım geri tuşu (`onBackPressed`) navigasyonunun WebView geçmişi (`canGoBack()`) ile tam entegrasyonu.~~ *(Tamamlandı)*

### 6. 📦 Gelişmiş Betik Yönetimi & Yedekleme
- **Yerel JS Paketleme/Küçültme & Hedef Sürümle Eşleşen Opsiyonel Hermes Bytecode (`.hbc`)**:
  - Varsayılan olarak düz `.js` veya çok dosyalı betikleri enjekte edilmeden önce motor sürümünden bağımsız `pre.android.bundle` / `post.android.bundle` çıktısına paketleme ve minify etme.
  - *`hermesc` / `.hbc` notu*: `.hbc` bytecode format sürümü hedef uygulamanın gömülü Hermes motor sürümüne kökten bağımlıdır; bu nedenle tek bir sabit `hermesc` ikilisi farklı uygulamalarda güvenle kullanılamaz. `.hbc` derlemesi yalnızca hedef uygulamanın Hermes sürümüyle eşleşen opsiyonel bir derleme akışı olarak sunulacaktır.
- **Canlı Metro / Expo Dev-Server Entegrasyonu**:
  - Geliştirme esnasında yerel geliştirme sunucusundan (`http://127.0.0.1:8081` / Expo dev-server) canlı JS paketi çekebilme ve HMR / Live Reload desteği.
- ~~**Ayar, Betik & Modül Yedekleme / Dışa Aktarma (Backup & Restore)**: Tüm hedef uygulama yapılandırmalarını, özel betikleri ve kütüphane metadatalarını tek bir JSON dosyasına yedekleyip tek dokunuşla geri yükleme.~~ *(Tamamlandı — v1.4.0)*
  - ~~Uygulamalara özel betik kütüphanesi ve aktif betikleri dinamik açıp kapama anahtarları.~~ *(Tamamlandı — ayrıca `.xhermes` Bundle sistemiyle çakışmasız çoklu modül birleştirme eklendi)*

### ~~7. 💉 Frida Gadget Hazır Modu~~ *(Tamamlandı — v1.7.0 / v1.8.0)*
- ~~Mimari otomatik tespiti (`arm64-v8a`, `armeabi-v7a` vb.) ve uygun `.so` kütüphanesini uygulama dizinine yerleştirip `System.load` ile yükleme.~~ *(Tamamlandı — Dynamic Library Injection, ELF sembol tarayıcı ve yerleşik C++ FFI köprüsü)*
- ~~Modül ayarlarından hedef uygulama için tek dokunuşla hazır **Frida Gadget** aktifleştirme, `frida/frida` GitHub Releases üzerinden resmi `.so.xz` otomatik indirme / sürüm yönetimi + **Custom Frida (`.so`)** modu.~~ *(Tamamlandı — v1.7.0 / v1.8.0)*
- ~~`libfrida-gadget.config.so` üretici ve yöneticisi (Listen / Script / Wait-on-load modları arası kolay geçiş).~~ *(Tamamlandı — v1.7.0)*

### ~~8. 🔗 Dağıtım, Güvenlik & Bağlantı Kolaylıkları~~ *(Tamamlandı — v1.7.0 / v1.8.0)*
- ~~**QR Kod ile Tek Dokunuşta Uzak Bağlantı**: Web Studio / `XHermes-Remote-Server` bağlantı URL'si (yerel IP veya ngrok) + Auth Token içeren QR kod üretimi ve Android uygulamasından tarayarak tek seferde bağlanma.~~ *(Tamamlandı — v1.7.0)*
- ~~**Sabit Release Keystore İmzası**: GitHub Actions Release APK'larının `debug.keystore` yerine GitHub Secrets üzerinden sabit bir release keystore ile imzalanması (veri kaybetmeden üzerine güncelleme için).~~ *(Tamamlandı — v1.7.0)*
- ~~**Uygulama İçi Güncelleme Kontrolü**: GitHub Releases API üzerinden açılışta otomatik sessiz sürüm kontrolü + üst bildirim çubuğu ve manuel kontrol.~~ *(Tamamlandı — v1.4.0 / v1.8.0)*

### ~~9. 🧩 LibXposed API 102 Güncellemesi~~ *(Tamamlandı — v2.1.0)*
- ~~`io.github.libxposed:api` (`102.0.0`) bağımlılığını, `META-INF/xposed/module.prop` (`minApiVersion=101`, `targetApiVersion=102`, `autoHotReload=false`), ProGuard kurallarını ve `ModuleEntry.kt` (`detach()`) entegrasyonunu **LibXposed API 102** ile tam uyumlu hale getirme.~~ *(Tamamlandı — v2.1.0)*

### ~~10. 🦀 FFI Kütüphanesini (`libxhermes_ffi.so`) Rust ile Yeniden Yazma~~ *(Tamamlandı — v2.2.0)*
- ~~Mevcut C++ `xhermes_ffi` native kütüphanesini (`dlopen`/`dlsym` handle önbelleği, panic-safe FFI çağrı motoru, `serde_json` marshalling, native olay kuyruğu ve JNI katmanı) bellek güvenliği ve dayanıklılık için **Rust** (`xhermes_ffi_core` staticlib + ince C++20 JSI shim + `--version-script` sembol izolasyonu) ile yeniden yazma ve GitHub Actions CI'ya Rust test + 4-ABI Android çapraz derleme adımlarını ekleme.~~ *(Tamamlandı — v2.2.0)*

### ~~11. 🌍 Çoklu Dil Desteği (i18n) & Weblate Entegrasyonu~~ *(Tamamlandı — v2.3.0)*
- ~~Android uygulaması için Weblate uyumlu düz JSON çeviri dosyaları (`src/i18n/locales/en.json`, `tr.json`), Android `values/strings.xml` + `values-tr/strings.xml`, `I18nProvider` (`useI18n`), Ayarlar'da kalıcı Sistem / English / Türkçe dil seçici eklendi ve `App.tsx` modülerleştirildi.~~ *(Tamamlandı — v2.3.0)*

### ~~12. 🧹 3 Repo Toplu Refaktör & Mimari Temizlik Planı~~ *(Tamamlandı)*
- ~~**`XHermes` (Android / React Native / Kotlin / Rust):** Ölü dosya/kodlar temizlendi; Rust/JNI/C++ JSI UB ve Kotlin güvenlik/concurrency hataları (`SettingsProvider` metadata izolasyonu, `apps.forceStop`, `frida.*`) giderildi; `docs/XHMP_PROTOCOL.md`, Jest ve Cargo testleri eklendi.~~
- ~~**`XHermes-Remote-Server` (Node.js / TypeScript / Web Studio):** Backend kanonik `xhermes-remote-server/protocol` tiplemesiyle Hexagonal (Ports & Adapters) mimariye geçirildi; Web Studio React + TypeScript + Vite ile yeniden yazıldı; 27 Zod doğrulamalı MCP aracı, güvenlik/sızıntı düzeltmeleri ve testler eklendi.~~
- ~~**`XHermes-VSCode` (VS Code Eklentisi):** Komutlar modülerleştirildi, `DeviceSessionStore` sequence guard, CSP/nonce korumalı WebView'lar, tam XHMP v1 paritesi (`status.read`, `logs.recent`, `apps.forceStop`, `frida.*`, uygulama bazlı `.so` & WebView ayarları) ve birim testleri eklendi.~~

### ~~13. 🧰 `__XHermes` FFI Yardımcı Fonksiyonları & Pointer Araç Seti~~ *(Tamamlandı)*
- ~~**Kütüphane & Çalışma Zamanı İnceleme Yardımcıları:**~~
  - ~~`getSymbols(lib)` — yüklü bir `.so` kütüphanesinin dışa aktarılan ELF sembollerini (fonksiyon/nesne) doğrudan JS içinden listeleme.~~
  - ~~`getPtr(lib, symbol)` / `getBaseAddress(lib)` — hedef kütüphanedeki bir sembolün (`dlsym`) veya kütüphanenin taban adresinin native bellek adresini alma.~~
  - ~~`isLoaded(lib)` — belirtilen `.so` kütüphanesinin hedef süreçte yüklü olup olmadığını kontrol etme.~~
  - ~~`isJNI(lib)` — kütüphanenin `JNI_OnLoad` veya `Java_*` JNI giriş noktalarını dışa aktarıp aktarmadığını tespit etme.~~
  - ~~`isFrida()` — süreçte Frida Gadget / Frida çalışma zamanının aktif olup olmadığını kontrol etme.~~
- ~~**Pointer & Bellek Dönüştürme Yardımcıları:**~~
  - ~~`convertPtr(value, type?)` — JS veri tiplerini (string, `TypedArray`/`ArrayBuffer`, dizi veya nesne/struct) yönetilen native bellek bloğuna dönüştürüp pointer olarak döndürme.~~
  - ~~`wrapPtr(addr)` / `unwrapPtr(ptr)` — ham adresleri güvenli pointer nesnesine sarma (`isNull()`, `add(offset)`, `toHex()`, `readUtf8()`, `readBytes(len)`, `writeBytes(buf)`) ve tekrar ham adrese açma.~~
  - ~~`alloc(size)` / `free(ptr)` / `isNullPtr(ptr)` — JSI ve loopback FFI çağrıları için güvenli native tampon ayırma ve serbest bırakma yardımcıları.~~

### 14. 📱 F-Droid / IzzyOnDroid & LSPosed / Vector Deposu Dağıtımı
- `fastlane/metadata/android/` (uygulama açıklaması, ekran görüntüleri, sürüm notları) yapısını hazırlama.
- Tekrarlanabilir derleme (Reproducible Builds) uyumluluğunu sağlayıp **IzzyOnDroid** ve resmi **F-Droid** deposuna başvuru metadata'sını (`net.gokturka.xhermes.yml`) ekleme.
- XHermes'i **LSPosed / Vector Xposed Modül Deposuna** (`Xposed-Modules-Repo`) ekleme ve yayınlama.

---

## ✅ Tamamlanan Temel Kilometre Taşları

### ~~📝 Uygulama İçi Kod Editörü (In-App Code Editor)~~ *(Büyük Ölçüde Tamamlandı)*
- ~~Modül arayüzüne (`net.gokturka.xhermes`) entegre sözdizimi renklendirmeli JS kod editörü (`CodeEditor`), satır numaraları, hızlı ekleme çubuğu, Geri/İleri Al, tam ekran, >18 KB Hızlı Mod ve Pre/Post doğrudan düzenleme.~~ *(İleride otomatik tamamlama ve anlık JS lint eklenebilir)*

### ~~⚙️ Arayüz ve Ayar Menüsü İyileştirmeleri~~ *(Tamamlandı)*
- ~~MD3 (Material You Dark) arayüz yenilemesi, Top App Bar, geometrik `NavIcon` ve kapsül alt navigasyon çubuğu.~~
- ~~Hedef uygulama bazlı özel konfigürasyon profilleri.~~
- ~~Vector Self-Scope birincil aktiflik algılama + fallback, `LSP ✓` rozeti ve canlı WebSocket bağlantı göstergesi.~~

---

## ⚡ EKSTREM DÜZEY DENEYSEL MODÜLLER

### 15. 🛠️ Harici `libhermestooling.so` Enjeksiyonu / Metro Debugger Kilidini Açma
- **Metro Debugger Unlocking**:
  - Release derlenmiş (production) React Native uygulamalarında kapatılmış olan C++ Hermes Debugger / Inspector yeteneklerini açma.
  - `libhermestooling.so` veya özel derlenmiş Hermes runtime kütüphanesini hedef sürece yerleştirerek Chrome DevTools / Flipper / Metro hattını production uygulamada aktif hale getirme denemeleri.
