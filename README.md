# Medya Stüdyosu (Android)

Çevrimdışı ve tamamen cihaz üzerinde çalışan yerel **resim, video, ses, Office/OpenDocument, PDF ve LaTeX** dönüştürme, sıkıştırma ve düzenleme uygulaması.

- **Platform:** Android (`minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`)
- **Teknolojiler:** Kotlin, Jetpack Compose, Material 3, Media3 Transformer, `pdfbox-android`, `jump3r` (LAME MP3), `jlatexmath-android`, `jxl`
- **Eşlik eden PC (Windows) uygulaması:** [medya-studyosu](https://github.com/Diabolicoo/medya-studyosu)
- **Mimari Özet Raporu:** [graphify-out/GRAPH_REPORT.md](graphify-out/GRAPH_REPORT.md)

---

## Özellikler

| Kategori | Başlıca İşlemler |
| :--- | :--- |
| **Resim** (`ImageEngine`) | WEBP, JPG, PNG, BMP, ICO, tek/çoklu PDF ve PPTX dönüşümü; kalite, ölçek, en-boy kırpma (`1:1`, `4:3`, `16:9`, `9:16`, `4:5`), EXIF/döndürme, hedef KB (ikili arama), PNG renk nicemleme ve metin filigranı |
| **Video & GIF** (`VideoEngine`, `GifEncoder`) | Media3 Transformer ile MP4 (H.264 ve H.265 → H.264 otomatik yedeği), çözünürlük sınırı, hedef MB bit hızı hesabı, kırpma, döndürme, sessize alma, LZW tabanlı hareketli GIF89a ve kapak JPG çıkarma |
| **Ses** (`AudioEngine`) | Videodan veya ses dosyasından MP3 (`jump3r` LAME), M4A/AAC (Media3) ve WAV çıktısı; bit hızı sınırı, mono downmix ve zaman aralığı kırpma |
| **Office & OpenDocument** (`OfficeEngine`, `PptxPdfRenderer`) | Saf Kotlin ile DOCX, DOC, RTF, ODT, XLSX, XLS, ODS, CSV, TSV, JSON, XML, PPTX, PPSX, ODP, EML, MD, HTML, TXT, TEX, PDF çapraz dönüşümleri ve DrawingML 2D vektör **PPTX → PDF** çizici |
| **PDF & LaTeX Stüdyosu** (`PdfLatexEngine`) | PDF sıkıştırma, birleştirme, sayfa aralığı ayırma, AES-256 şifreleme/kilit açma, sayfa numarası ve çapraz filigran; PDF üzerinde etkileşimli metin, imza, vurgulama, silgi ve Computer Modern LaTeX denklem yerleştirme; çevrimdışı `.tex → PDF` derleme |
| **İş Kuyruğu & Depolama** (`StudioViewModel`, `StorageHelper`) | Çoklu dosya kuyruğu, çalışan işlerde canlı **İptal** (`JobStatus.CANCELLED`), Öncesi/Sonrası görsel karşılaştırma (`BeforeAfterDialog`), tamamlanan çıktıları tek dokunuşla ZIP paketleme/paylaşma ve `İndirilenler/MedyaStudyosu` (`MediaStore.Downloads`) kaydı |

---

## Mimari ve Son İyileştirmeler

- **Sabit bellekli (`O(1)`) ses akışı:** `AudioEngine.decodeToPcm16File` ham PCM verisini bellekte biriktirmek yerine tekrar kullanılan `≤ 32 KB` tamponlarla geçici dosyaya yazar; `opts.mono` açıksa satır içi (inline) kare sınırı korumalı downmix uygular. `encodeWav` ve `encodeMp3` akış tabanlı kodlama yapar (`writeWavFromPcmStream`, `encodePcmStreamToMp3File`), geçici PCM dosyası `NonCancellable` `finally` bloğunda silinir.
- **Ortak Media3 koşucusu ve zaman aşımı:** `VideoEngine.transcodeMedia3` ve `AudioEngine.encodeM4a`, ortak `JobExecutionSupport.runTransformer(...)` yardımcısını (`Handler` + ilerleme yoklama + `Transformer.Listener` + `invokeOnCancellation`) ve `withTimeout(5 dk)` korumasını kullanır; zaman aşımında H.265 → H.264 yedeği tekrar çalıştırılmaz ve kısmi çıktı temizlenir.
- **Güvenli iptal ve önbellek temizliği:** `JobCancellationRegistry` tüm toplu işlere bağlandı; kullanıcı iptali `JobStatus.FAILED` yerine `JobStatus.CANCELLED` olarak görünür ve kısmi çıktılarla staged giriş dosyaları `NonCancellable` `finally` içinde silinir. `MedyaApplication.onCreate`, `cacheDir/inputs` ve `cacheDir/outputs` altındaki 24 saatten eski dosyaları `Dispatchers.IO` üzerinde temizler.
- **Güvenli Scoped Storage yazımı:** `StorageHelper.publishToDownloads` sessiz hata yutmaz; MediaStore `insert`/`openOutputStream`/`copyTo`/`update` hatalarında `IS_PENDING` hayalet satırını siler ve `IOException` yükseltir.
- **UI dostu Öncesi/Sonrası önizleme & PDF optimizasyonu:** `BeforeAfterDialog` önizlemeleri `Dispatchers.IO` üzerinde `maxDim = 1080` örnekleme ve 8 yönlü `ExifInterface` düzeltmesiyle çözer, `DisposableEffect` çıkışında `recycle()` çağırmadan referansları temizler. `PdfLatexEngine.renderAllPagesToPngBytes` tek `ParcelFileDescriptor` + `PdfRenderer` örneğini tüm sayfalarda yeniden kullanır; `applyEdits` yalnızca yeni oluşturduğu geçici `Bitmap`'i geri dönüştürür.
- **Office / XML / RTF sağlamlaştırma:** `writeDocx`, `writeRtf`, `writeOdfZip` (`odt`/`ods`/`odp`) ve `writePptx` kardeş `.tmp` dosyasına atomik yazım yapar. RTF okuyucu ilk 256 baytta `\ansicpg` (`65001` UTF-8, `1252` windows-1252, varsayılan `windows-1254`) kodlamasını algılar. `sheetsToXml` geçersiz/sayısal/boş başlıklara `col_` öneki ekler. `writePptx` ve `writeOdp` aynı slaytta madde + görsel + tabloyu korur ve 15 satır üstü tabloları devam slaytlarına böler. `readWorkbook`, sıfır bağımlılıkla `parseXml` (DTD/harici entity kapalı) ve saf Kotlin `JsonReader` (`LinkedHashMap`, `maxDepth = 64`) üzerinden yapılandırılmış XML/JSON tablolarını okur.

---

## Proje Yapısı

```text
app/src/
├── main/java/com/medyastudyosu/app/
│   ├── MedyaApplication.kt          # PDFBox init + 24s önbellek temizliği
│   ├── MainActivity.kt              # Compose giriş noktası
│   ├── engine/
│   │   ├── ImageEngine.kt           # Görsel dönüştürme, EXIF, hedef KB, PDF
│   │   ├── VideoEngine.kt           # Media3 MP4 transcode, GIF, kapak JPG
│   │   ├── GifEncoder.kt            # Saf Kotlin LZW GIF89a kodlayıcı
│   │   ├── AudioEngine.kt           # Akış tabanlı PCM/WAV/LAME MP3 ve Media3 M4A
│   │   ├── OfficeEngine.kt          # Saf Kotlin Office & OpenDocument motoru
│   │   ├── PptxPdfRenderer.kt       # DrawingML 2D vektör PPTX → PDF çizici
│   │   ├── PdfLatexEngine.kt        # PDF araçları, görsel düzenleme & .tex → PDF
│   │   ├── StorageHelper.kt         # MediaStore Downloads, FileProvider, ZIP, temizlik
│   │   └── JobExecutionSupport.kt   # Ortak runTransformer, iptal & hata eşleme
│   └── ui/
│       ├── StudioViewModel.kt       # Kuyruk, iptal kaydı ve PDF/LaTeX durumu
│       ├── StudioScreen.kt          # Compose ekranlar, JobCard, BeforeAfterDialog
│       └── Theme.kt                 # Material 3 koyu tema
├── test/java/com/medyastudyosu/app/
│   ├── MediaParametersAndLocaleUnitTest.kt
│   └── OfficeAndPdfUnitTest.kt
└── androidTest/java/com/medyastudyosu/app/
    └── MediaInstrumentedSmokeTest.kt
graphify-out/GRAPH_REPORT.md         # Depoda takip edilen hafif mimari özet
```

---

## Gereksinimler

- **JDK 17** (ör. Android Studio gömülü JBR: `C:\Program Files\Android\Android Studio\jbr`)
- **Android SDK** (`compileSdk = 36`, `local.properties` içinde `sdk.dir` veya `ANDROID_HOME`)
- **Gradle Wrapper** (depo içinde mevcut: `gradlew.bat` / `gradlew`)

---

## Derleme ve Doğrulanmış Test Sonuçları

| Paket | Toplam | Başarılı | Başarısız | Atlanan | Ortam |
| :--- | :---: | :---: | :---: | :---: | :--- |
| **Android JVM Unit** (`testDebugUnitTest`) | 25 | 25 | 0 | 0 | Host JVM (`MediaParametersAndLocaleUnitTest`: 16, `OfficeAndPdfUnitTest`: 9) |
| **Android Instrumented Smoke** (`connectedAndroidTest`) | 5 | 5 | 0 | 0 | Pixel 10a AVD (API 37) |
| **Toplam** | **30** | **30** | **0** | **0** | Tüm testler yeşil |

```powershell
# JVM birim testleri (25 test)
.\gradlew.bat testDebugUnitTest --rerun --console=plain

# Debug APK ve androidTest derleme
.\gradlew.bat assembleDebug assembleDebugAndroidTest

# Bağlı cihaz/emülatörde duman testleri (5 test)
.\gradlew.bat connectedAndroidTest
```

> **İmzalama Notu:** Release imzalama anahtarı (`keystore/`) ve `local.properties` güvenlik nedeniyle depoda yer almaz. Kendi release paketinizi imzalamak için `keystore/signing.properties` dosyasını oluşturabilir veya `MEDYA_STORE_FILE`, `MEDYA_STORE_PASSWORD`, `MEDYA_KEY_ALIAS`, `MEDYA_KEY_PASSWORD` ortam değişkenlerini tanımlayabilirsiniz.

> **Bilinen Sınırlar:** Android 8–9 (`API 26–28`) cihazlardaki legacy `Environment.getExternalStoragePublicDirectory` dalı yalnızca JVM testinde doğrulandı; gerçek 5 dakikalık codec zaman aşımı tetiklemesi canlı simüle edilmedi.
