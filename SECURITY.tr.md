<p align="center">
  🌐 <b>Dil / Language:</b> <a href="SECURITY.md">English</a> | <b>Türkçe</b>
</p>

# Güvenlik Politikası (Security Policy)

## Desteklenen Sürümler

Yalnızca en güncel minor sürüm serisi aktif güvenlik yamaları ve hata düzeltmeleri alır:

| Sürüm | Destek Durumu |
| :--- | :---: |
| En güncel sürüm ([Releases](https://github.com/GokturkA1/XHermes/releases/latest)) | ✅ |
| Eski sürümler | ❌ |

---

## Güvenlik Açığı Bildirme

**XHermes**, **XHermes-Remote-Server** veya **XHermes-VSCode** projelerinde bir güvenlik açığı keşfederseniz lütfen **herkese açık GitHub Issue açmayın**.

Bunun yerine **GitHub Security Advisories** üzerinden özel olarak bildirin:
- https://github.com/GokturkA1/XHermes/security/advisories/new

Bildiriminizde lütfen şu bilgileri ekleyin:
1. Etkilenen bileşen ve kurulu sürüm (örn. `XHermes`, `libxhermes_ffi.so`, `XHermes-Remote-Server`).
2. Açık yeniden üretim adımları veya PoC.
3. Olası etki (örn. yetkisiz IPC erişimi, XHMP v1 üzerinden uzaktan kod çalıştırma, Zip-Slip aşımı).

Bildirimleri **72 saat** içinde yanıtlamayı ve düzeltme yayınlandıktan sonra koordineli açıklama yapmayı hedefliyoruz.

---

## Güvenlik Mimarisi ve Güven Sınırları

XHermes, rootlu / Xposed / NPatch cihazlarda React Native uygulamalarını incelemek ve enstrümante etmek için geliştirilmiş bir araçtır. Şu güvenlik sınırlarını dikkate alın:

1. **Xposed Kapsam İzolasyonu:**
   - Yalnızca [Vector](https://github.com/JingMatrix/Vector) / LSPosed / [NPatch](https://github.com/7723mod/NPatch) üzerinde XHermes kapsamına eklenen uygulamalar kancalanır.
   - `android` sistem süreci hem manifest doğrulamasında hem de çalışma zamanı kancalarında (`LibXposed API 102` `detach()`) açıkça reddedilir.
2. **Bundle (`.xhermes`) Doğrulaması:**
   - Yüklenen her `.xhermes`/`.zip` paketi geçerli ZIP başlığı, **Zip-Slip** yol geçişi (`..` veya `/` başlangıcı), geçerli `manifest_version: 1`, geçerli `targetPackage` ve `.so` dosyaları için ELF başlığı (`0x7F 'E' 'L' 'F'`) kontrollerinden geçirilir.
   - Yalnızca güvendiğiniz kaynaklardan gelen `.xhermes` paketlerini ve `.so` kütüphanelerini yükleyin; enjekte edilen betikler ve native kod hedef uygulamanın tüm yetkileriyle çalışır.
3. **Native FFI & Bellek Güvenliği (`libxhermes_ffi.so`):**
   - Çekirdek FFI marshalling, `dlopen` handle önbelleği, JSON ayrıştırma ve olay kuyruğu `catch_unwind` panic korumasıyla **Rust** dilinde yazılmıştır.
   - Yalnızca `libffi` `ffi_call` kullanılır (çalıştırılabilir JIT/closure trampoline açılmaz) ve tüm dahili semboller `--version-script` ile gizlenir.
   - Eski RN (`< 0.84`) ABI'leri için devreye giren loopback fallback yalnızca `127.0.0.1` üzerinde rastgele bir portta dinler ve süreç başına üretilen 128-bit rastgele `X-XHermes-Key` başlığı gerektirir.
4. **Uzak Sunucu (`XHMP v1`) Güvenliği:**
   - `XHermes-Remote-Server` `localhost` dışına veya tünel (ngrok vb.) üzerinden açıldığında mutlaka güçlü bir sabit **Auth Token** (`--token`) ve **HTTPS / WSS** kullanın.
5. **Shizuku / Sui Yetkileri:**
   - Ayrıcalıklı işlemler (`apps.restart`, canlı `logcat`) ham `su` çağrıları yerine kullanıcının onayladığı Shizuku / Sui AIDL UserService üzerinden yürütülür.

---

## Kullanım Amacı

XHermes yalnızca sahibi olduğunuz veya test etmek için açık yetkiniz bulunan cihaz ve uygulamalarda **güvenlik araştırması, hata ayıklama, enstrümantasyon ve eğitim amaçlı** geliştirilmiştir.
