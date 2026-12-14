<p align="center">
  🌐 <b>Dil / Language:</b> <a href="BUNDLE_MANIFEST.md">English</a> | <b>Türkçe</b>
</p>

# XHermes Bundle Paket & Manifest Dokümantasyonu (v1)

**XHermes Bundle Paketleri** (`.xhermes` veya `.zip`), bir hedef Android React Native uygulaması için gereken tüm ayarları, Pre/Post JavaScript betiklerini ve isteğe bağlı native `.so` kütüphanelerini tek bir taşınabilir arşivde toplar.

Paket yapısı Chrome uzantılarından esinlenmiştir ancak XHermes'in mevcut manuel **Uygulamalar / Scriptler / Dynamic Libraries** yapılandırmalarıyla **çakışmadan** birlikte çalışır.

---

## 1. Arşiv Yapısı

Bir XHermes paketi standart bir **ZIP** dosyasıdır (uzantısı `.zip` veya `.xhermes` olabilir). `manifest.json` dosyasının arşivin kök dizininde bulunması zorunludur:

```text
my-awesome-module.xhermes
├── manifest.json
├── scripts/
│   ├── pre.js
│   └── post.js
└── libs/
    └── libsum.so
```

---

## 2. `manifest.json` Şeması (`manifest_version: 1`)

### Örnek Tam `manifest.json`

```json
{
  "manifest_version": 1,
  "id": "com.example.sum-module",
  "name": "Sum FFI & Logger Modülü",
  "version": "1.0.0",
  "author": "GokturkA",
  "description": "Hedef uygulamaya libsum.so ve örnek Hermes FFI betiği enjekte eder.",
  "targetPackage": "com.example.targetapp",
  "settings": {
    "blockOriginalBundle": false,
    "injectWebView": false,
    "enableWebViewDebugging": false,
    "webViewUrl": "",
    "hollowProcess": false
  },
  "scripts": {
    "pre": "scripts/pre.js",
    "post": "scripts/post.js"
  },
  "libraries": [
    {
      "name": "libsum.so",
      "file": "libs/libsum.so",
      "abi": "arm64-v8a",
      "loadStage": "before_bundle",
      "hermesExportHint": ""
    }
  ]
}
```

### Alan Referansı

| Alan | Tip | Zorunlu | Açıklama |
| :--- | :--- | :---: | :--- |
| `manifest_version` | `number` | Evet | Şema sürümü. Şu anda yalnızca `1` desteklenir. |
| `id` | `string` | Evet | Benzersiz modül kimliği (`^[a-z0-9][a-z0-9._-]{1,63}$`). Aynı `id` tekrar yüklenirse mevcut modül güncellenir. |
| `name` | `string` | Evet | Uygulama, Web Studio ve VS Code arayüzünde görünecek ad. |
| `version` | `string` | Evet | Modül sürümü (örn. `"1.0.0"`). |
| `author` | `string` | Hayır | Geliştirici adı. |
| `description` | `string` | Hayır | Modül hakkında kısa açıklama. |
| `targetPackage` | `string` | Evet | Hedef Android paket adı (örn. `"com.example.app"`). `android` sistem paketi güvenlik gereği reddedilir. |
| `settings` | `object` | Hayır | Hedef uygulama için açılacak modül ayarları. |
| `settings.blockOriginalBundle` | `boolean` | Hayır | Orijinal JS bundle yüklemesini engeller. |
| `settings.injectWebView` | `boolean` | Hayır | Activity içine tam ekran WebView yerleştirir (`blockOriginalBundle: true` ile birlikte kullanılır). |
| `settings.enableWebViewDebugging` | `boolean` | Hayır | WebView Chrome DevTools hata ayıklamasını açar. |
| `settings.webViewUrl` | `string` | Hayır | WebView'de yüklenecek URL. |
| `settings.hollowProcess` | `boolean` | Hayır | Agresif İçi Boş Süreç modunu aktifleştirir. |
| `scripts` | `object` | Hayır | Arşiv içindeki göreli JS dosya yolları (`pre`, `post`). |
| `scripts.pre` | `string` | Hayır | Orijinal bundle öncesinde çalışacak JS dosyası. |
| `scripts.post` | `string` | Hayır | Orijinal bundle sonrasında çalışacak JS dosyası. |
| `libraries` | `array` | Hayır | Enjekte edilecek `.so` kütüphanelerinin listesi. |
| `libraries[].file` | `string` | Evet* | Arşiv içindeki `.so` dosyasının göreli yolu (örn. `"libs/libsum.so"`). |
| `libraries[].name` | `string` | Hayır | Görünen ad (boşsa dosya adı kullanılır). |
| `libraries[].abi` | `string` | Hayır | `"any"` (varsayılan), `"arm64-v8a"`, `"armeabi-v7a"`, `"x86_64"` veya `"x86"`. |
| `libraries[].loadStage` | `string` | Hayır | `"early"`, `"before_bundle"` (varsayılan) veya `"after_bundle"`. |
| `libraries[].hermesExportHint` | `string` | Hayır | `JNI_OnLoad` / JSI ile açılan opsiyonel global export adı. |

---

## 3. Doğrulama ve Güvenlik Kuralları

XHermes bir paket yüklenirken aşağıdaki kontrolleri uygular; herhangi biri başarısız olursa kurulum iptal edilir ve açıklayıcı hata mesajı gösterilir:

1. **Geçerli ZIP Arşivi:** Dosya geçerli bir ZIP başlığına (`PK\x03\x04`) sahip olmalıdır.
2. **Zip-Slip Koruması:** `..` veya kök yol (`/`) içeren güvensiz arşiv yolları reddedilir.
3. **Manifest Zorunluluğu:** Arşiv kökünde geçerli bir JSON olan `manifest.json` bulunmalıdır.
4. **Sürüm & Kimlik:** `manifest_version` mutlaka `1`, `id` geçerli bir tanımlayıcı, `targetPackage` geçerli bir Android paket adı olmalı ve `android` olmamalıdır.
5. **Dosya Bütünlüğü:** `scripts.pre`, `scripts.post` ve `libraries[].file` alanlarında belirtilen her dosya arşiv içinde gerçekten bulunmalıdır.
6. **ELF Doğrulaması:** `libraries` altındaki her `.so` dosyasının geçerli ELF başlığına (`0x7F 'E' 'L' 'F'`) sahip olması zorunludur.
7. **Aşama & ABI Kontrolü:** `loadStage` ve `abi` değerleri desteklenen sabitlerden biri olmalıdır.

---

## 4. Mevcut Ayarlarla Birleştirme (Çakışmasızlık)

XHermes, **Modüller** sekmesindeki aktif paketleri mevcut manuel ayarlarınızla şu şekilde birleştirir:

- Manuel olarak tanımladığınız hedef uygulama ayarları, scriptler ve `.so` kütüphaneleri **değiştirilmez**.
- Aynı `targetPackage` için birden fazla aktif modül veya manuel ayar varsa:
  - **Pre-Script'ler:** Aktif modüllerin Pre-Script'leri ve manuel Pre-Script sırayla çalıştırılır.
  - **Post-Script'ler:** Manuel Post-Script ve aktif modüllerin Post-Script'leri sırayla çalıştırılır.
  - **Dynamic Libraries:** Manuel seçili `.so` dosyaları ile aktif modüllerin `.so` dosyaları birlikte yüklenir (modül `.so` dosyaları `bundle_<id>_<dosya>` önekiyle izole saklanır).
  - **Boolean Ayarlar:** Herhangi bir aktif modül veya manuel ayar tarafından etkinleştirilen seçenekler açık olur.
- Bir modülü kapattığınızda veya kaldırdığınızda yalnızca o modülün eklediği betikler/kütüphaneler/ayarlar devreden çıkar.

---

## 5. Paket Oluşturma Örneği

```bash
# 1. Önerilen: XHermes-Remote-Server yerleşik CLI paketleyici ile (manifest + ELF doğrulamalı)
xhermes-server pack ./my-module-folder -o ./my-module.xhermes

# 2. Alternatif: Standart zip komutu
cd my-module-folder
zip -r ../my-module.xhermes manifest.json scripts/ libs/
```

Oluşturulan `.xhermes` veya `.zip` dosyasını şu yollarla kurabilirsiniz:
1. **XHermes Android Uygulaması:** `Modüller` sekmesi → **Paket Yükle (.zip / .xhermes)**
2. **XHermes-Remote-Server Web Studio:** `Modüller` sekmesi → `.zip / .xhermes` yükle
3. **XHermes-VSCode:** Kenar çubuğunda `Modules (Bundles)` → **Pack & Install Bundle from Folder (`$(file-zip)`)** veya **Install Bundle (.zip / .xhermes)**

---

## ⚙️ Modül Ayarları (`options` Şeması — v1.6.0+)

Modüller kullanıcı tarafından yapılandırılabilir ayarlar tanımlayabilir. XHermes Android, Web Studio ve VS Code bu şemadan otomatik ayar arayüzü üretir ve değerleri hedef uygulamada `globalThis.__XHermes.getBundleOptions(bundleId)` üzerinden erişilebilir kılar:

```json
"options": [
  {
    "key": "debugMode",
    "label": "Hata Ayıklama Modu",
    "description": "Detaylı log çıktısını açar",
    "type": "boolean",
    "default": false
  },
  {
    "key": "apiHost",
    "label": "API Sunucusu",
    "type": "string",
    "default": "https://api.example.com"
  },
  {
    "key": "retryCount",
    "label": "Yeniden Deneme",
    "type": "number",
    "default": 3
  },
  {
    "key": "region",
    "label": "Bölge",
    "type": "select",
    "choices": ["eu", "us", "asia"],
    "default": "eu"
  }
]
```

JS betiğinden okuma:
```js
const opts = globalThis.__XHermes.getBundleOptions("com.example.my_module");
if (opts.debugMode) console.log("[MyModule] Region:", opts.region);
```

---

## 🧩 `.so` Dizin İzolasyonu (`SONAME` / `DT_NEEDED` Uyumu — v1.6.0+)

Bundle içindeki `.so` kütüphaneleri artık önekli isim yerine izole `xhermes_libs/bundles/<bundleId>/<orijinalAd>.so` klasörüne çıkarılır ve hedef sürece de aynı izole alt klasörle aktarılır. Böylece çoklu `.so` bağımlılıklarında (`DT_NEEDED`, `SONAME`, `dlopen(..., RTLD_NOLOAD)`) orijinal dosya adları %100 korunur.
