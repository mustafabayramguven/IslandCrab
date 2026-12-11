# IslandCrab

Android için kamera deliğinin etrafında yaşayan bir ada. Hap değil.

**Tek kural:**
- **Halka = süren şeyler.** Müzik, zamanlayıcı, şarj lensi saran yaylardır, aynı anda olunca iç içe girerler.
- **Damla = gelen şeyler.** Bildirim, gelen arama ve müzik kadranı lensten sıvı gibi süzülür, iş bitince deliğe geri emilir.

Lense dokununca lensten bir kadran damlar. Halkayı parmağınla çevirerek şarkıyı sararsın, ortaya dokunarak duraklatırsın, sağa/sola kaydırarak şarkı değiştirirsin.

## Yapı

```
core/      Rust: durum makinesi, yay fiziği, "ne zaman uyanmalıyım" hesabı (JNI ile)
android/   Kotlin kabuk: erişilebilirlik overlay'i, bildirim dinleyici, iki View
```

- `core/src/engine.rs`: hangi halka görünür, halkalar nasıl iç içe geçer, damla ve kadranın yayları, bir sonraki uyanma zamanı. `cargo test` ile test edilir.
- `IslandService.kt`: `TYPE_ACCESSIBILITY_OVERLAY` penceresi. Pencere sadece çizilen yer kadar büyür; ekranın geri kalanına dokunuşlar geçer.
- `NotifListener.kt`: bildirimler, aramalar (`CATEGORY_CALL`), zamanlayıcılar (geri sayan kronometre) ve medya oturumları.
- `Views.kt`: `GooView`, sıvının kendisi (siyah şekiller → bulanıklaştır → alfa eşiği; tasarımdaki SVG "goo" filtresinin aynısı, `RenderEffect` ile). `IslandView` ise halkalar, yazılar ve dokunma.

AndroidX yok, Compose yok, kütüphane yok. Sadece framework.

## Neden boşta CPU harcamaz

Frame döngüsü sürekli çalışmaz. Kotlin, Rust'a yalnızca bir olay geldiğinde ya da Rust'ın istediği an geldiğinde frame çizdirir:

| Durum | Uyanma |
|---|---|
| Hiçbir şey yok | hiç (`next_wake = -1`) |
| Müzik duraklatılmış | hiç |
| Müzik çalıyor, küçük halka | 2 sn'de bir (halka saniyede 1 pikselden az ilerliyor) |
| Kadran açık | saniye sınırında, sayaç doğru değişsin diye |
| Zamanlayıcı | saniye sınırında |
| Animasyon | sadece hareket bitene kadar her frame |
| Ekran kapalı | hiç |

Sıvı efekti (`GooView`) sadece damla ya da kadran dışarıdayken görünür; geri kalan zamanda `GONE` olur.

> Tasarımda kapak renkli boncuk lensin etrafında sürekli dönüyordu. Sürekli dönen bir şey sürekli frame demek, bu da "boşta %0 CPU" hedefini bozar. O yüzden boncuk yayın ucunda duruyor ve şarkıyla birlikte ilerliyor.

## Derleme

GitHub Actions `main`'e her push'ta APK üretir (`.github/workflows/apk.yml`): Rust testleri → `cargo ndk` ile `arm64-v8a`, `armeabi-v7a`, `x86_64` → `gradle assembleRelease` (R8 açık). APK hem Actions çalışmasının **Artifacts** kısmına hem de **Releases** sayfasına (`v0.1.<build no>`) yüklenir. Sürüm kodu build numarasıdır, yani yeni sürüm eskisinin üzerine kurulabilir (imza aynı kaldığı sürece, aşağıya bak).

İmza: secret yoksa her build rastgele bir debug anahtarıyla imzalanır, yani yeni sürümü kurmadan önce eskisini kaldırman gerekir. Güncellemelerin üst üste kurulmasını istiyorsan:

```sh
keytool -genkeypair -keystore island.jks -alias island -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 island.jks   # → ISLAND_KEYSTORE_B64 secret'ı
```

ve `ISLAND_KS_PASS` secret'ına şifreyi koy.

Yerelde: Android SDK + NDK, `cargo install cargo-ndk`, sonra workflow'daki iki komut.

## Kurulum

1. APK'yı kur, IslandCrab'ı aç.
2. **Bildirim erişimini aç** → IslandCrab.
3. **Erişilebilirlik ayarlarını aç** → IslandCrab. Anahtar gri ve "Kısıtlanmış ayar" diyorsa (Android 13+ sideload): Uygulama bilgisi → ⋮ → *Kısıtlanmış ayarlara izin ver*, sonra tekrar dene.
4. **Dene** bölümündeki butonlar gerçek bir olay beklemeden her durumu gösterir: medya demosu (halka + kadran), bildirim damlası, gelen arama, 30 sn zamanlayıcı, şarj.

Gereken Android sürümü 10+. Sıvı birleşme efekti için 12+ gerekiyor; altındaki sürümlerde şekiller yine çizilir ama erimiş gibi birleşmez.

## Bilinen sınırlar

- Henüz gerçek bir cihazda çalıştırılmadı. Rust çekirdeği testli, JNI köprüsü JVM'de denendi, Kotlin derleniyor; ama overlay konumu, `RenderEffect` görünümü ve dokunma alanları telefonda ayar isteyebilir.
- Zamanlayıcı, saat uygulamasının geri sayan kronometreli bildiriminden okunur. Saat uygulaman bunu yapmıyorsa zamanlayıcı halkası çıkmaz.
- Aramayı cevaplama ve reddetme, arama uygulamasının bildirimindeki butonları tetikler. Bu butonlar uygulamadan uygulamaya değişir.
- RAM ölçülmedi. Tasarım hedefi ~60 MB (tavan 100 MB): tek bir süreç, tek bir küçük pencere, kütüphane yok. Albüm kapağı 192 px'lik bir kopya olarak tutulur.
