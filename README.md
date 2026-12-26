# LanCam

Telefon kamerasını yerel ağda (Wi-Fi) tarayıcıdan izlemek için basit Android uygulaması.

- Telefon WebRTC ile H.264 (gerektiğinde VP8) yayın yapar; gecikme LAN'da düşüktür.
- PC'de kurulum gerekmez; tarayıcıdan `http://<telefon-ip>:<port>` açılır.
- 8080 doluysa uygulama 8081, 8082, ... portlarını dener ve ekranda çalışan adresi gösterir.
- 720p30 varsayılan; 480p/720p/1080p ve 30/60 fps seçilebilir. Ön/arka kamera değiştirilebilir.
- Giriş kodu yoktur; ağdaki herkes adresi bilirse izleyebilir (tek izleyici).
- Uygulama arka plana atılsa da yayın sürer. Bildirimdeki `Durdur` veya uygulamadaki `Durdur` ile kapanır.

## Gereksinimler

- Android 8.0+ (API 26)
- Telefon ve PC aynı Wi-Fi ağında (5 GHz önerilir)
- İlk derleme için internet (Gradle bağımlılıkları)
- JDK 21 (Gradle için). Android Studio'nun JDK'sı 25 ise Gradle 8.11.1 ile çalışmaz.

## Derleme

```powershell
$env:JAVA_HOME = "<JDK 21 yolu>"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat assembleDebug
```

APK: `app\build\outputs\apk\debug\app-debug.apk`

## Kullanım

1. APK'yı telefona kur, uygulamayı aç, kamera ve bildirim izinlerini ver.
2. `Başlat` düğmesine bas.
3. Ekranda çıkan `http://<ip>:<port>` adresini PC tarayıcısında aç. İkinci bir telefon için QR kodu okut.
4. Görüntü gelir. `F` tuşu, çift tıklama veya sağ üstteki düğme tam ekran yapar. `S` tuşu veya dişli düğmesi ayarları açar.
5. `Durdur` yayını kapatır. Bildirimdeki `Durdur` da kapatır.
6. Uygulama arka plana atılınca yayın sürer; bildirimde adres görünür.

## Tarayıcı ayarları

Sağ üstteki dişli düğmesi (veya `S`) ayar panelini açar.

Görüntü (sadece bu tarayıcıyı etkiler, tarayıcıda saklanır):
- **Yakınlaştırma:** 1× ile 4× arası kaydırıcı, `−`/`+` düğmeleri, fare tekeri veya iki parmakla kıstırma.
- **Kaydırma:** yakınlaştırılmışken görüntüyü sürükle.
- **Döndürme:** 90° adımlarla döndür.
- **Ayna:** yatay ve dikey ayna.
- **Yerleşim:** `Sığdır` (tüm görüntü) veya `Doldur` (ekranı kapla, kırpar).
- **Sıfırla:** tüm görüntü ayarlarını başa alır.

Telefon kaynağı (telefonu etkiler):
- **Çözünürlük:** 480p, 720p, 1080p. Değişince bitrate varsayılan değere döner (2/4/8 Mbps).
- **FPS:** 30 veya 60. 60 fps yalnızca telefonun kamerası 720p'de 60 fps destekliyorsa ve ışık yeterliyse akıcı olur; aksi halde telefon yakalama hızını düşürür. Emülatörde 60 fps yazılım kamera yüzünden yavaş kalır.
- **Bitrate:** 1, 2, 4, 6, 8, 12 Mbps.
- **Kamera:** arka veya ön.

Çözünürlük veya kamera değişince bağlantı kısa süre kopabilir; tarayıcı kendiliğinden yeniden bağlanır. Telefon ekranındaki etiketler de güncellenir. Bu uçlar (`/state`, `/control`) giriş kodu istemez; ağdaki herkes ayar değiştirebilir.

## Gecikme ayarları

- Tarayıcı tarafında `RTCRtpReceiver.jitterBufferTarget = 0` istenir; tarayıcı oynatma tamponunu olabildiğince küçük tutar. Wi-Fi dalgalanırsa takılma artabilir.
- Telefon tarafında `MAINTAIN_FRAMERATE` kullanılır; ağ daralınca fps yerine çözünürlük düşer.
- Yayın sırasında Wi-Fi kilidi alınır: Android 10+ için `WIFI_MODE_FULL_LOW_LATENCY`, alt sürümler için `WIFI_MODE_FULL_HIGH_PERF`. Düşük gecikme modu yalnızca uygulama öndeyken ve ekran açıkken etkindir; arka planda normal Wi-Fi kilidine döner.
- Bitrate üst ve alt sınırı `RtpSender.parameters.encodings[]` üzerinden ayarlanır (`maxBitrateBps`, `minBitrateBps = 300000`). Başlangıç bitrate'i için public API yoktur; libwebrtc düşük başlayıp probe ile yükselir.

## Test

- `http://<ip>:<port>/` sayfası tarayıcıda açılmalı ve kendiliğinden bağlanmalı.
- Chrome/Edge H.264 öncelikli teklif eder; telefon H.264 kodlayamazsa VP8'e düşer.
- Sayfa altındaki istatistik çubuğu: codec, çözünürlük, fps, Mbps, `RTT`, `tampon` (jitter buffer ms), `enc` (telefonun kare başına encode süresi), `kısıt` (varsa bandwidth/cpu), encoder adı (`libvpx` yazılım, `hardware` donanım).

## Sınırlar

- HTTP ve şifresiz taşıma; giriş kodu yoktur. Sadece güvenilir yerel ağda kullan; portu internete açma.
- Ses ve kayıt yoktur. Tek izleyici desteklenir.
- Ekran kilidi açıkken önizleme görünür; kilitlenince davranış cihaza göre değişebilir.

## Yapı

- `MainActivity.kt` — arayüz, izinler, QR kod, yaşam döngüsü
- `CameraStreamer.kt` — kamera, WebRTC, SDP/ICE, port seçimi, HTTP sunucu kontrolü
- `HttpServer.kt` — gömülü sayfa, `/offer`, `/close`, `/state` (ayarlar + telefon stats), `/control`
- `StreamService.kt`, `StreamManager.kt` — arka planda yayın için ön plan servisi ve bildirim
- `assets/viewer.html` — tarayıcı izleyicisi
