# Medya Stüdyosu (Android)

Çevrimdışı ve tamamen yerel olarak çalışan Android resim, video, ses, Office, PDF ve LaTeX dönüştürme/sıkıştırma uygulaması.

- **Platform:** Android (`minSdk = 26`, `compileSdk = 36`)
- **Teknolojiler:** Kotlin, Jetpack Compose, Material 3, Media3 Transformer, `pdfbox-android`, `jump3r` (LAME MP3), `jlatexmath-android`, `jxl`
- **Eşlik eden PC (Windows) uygulaması:** [medya-studyosu](https://github.com/Diabolicoo/medya-studyosu)

## Özellikler

- **Resim:** WEBP, JPG, PNG, BMP, ICO, tek/çoklu PDF ve PPTX dönüştürme; kalite, ölçek, kırpma, EXIF/döndürme, hedef KB ve metin filigranı.
- **Video & GIF:** Media3 Transformer ile MP4 (H.264 / H.265 fallback), çözünürlük düşürme, hedef MB, kırpma, sessize alma, hareketli GIF89a ve kapak JPG çıkarma.
- **Ses:** Videodan/ses dosyasından MP3 (`jump3r` LAME), M4A (AAC) ve WAV çıktısı; bit hızı sınırı, mono downmix ve kırpma.
- **Office & OpenDocument (Saf Kotlin):** DOCX, DOC, RTF, ODT, XLSX, XLS, ODS, CSV, TSV, JSON, XML, PPTX, ODP, MD, HTML, TXT, TEX, PDF dönüşümleri ve DrawingML tabanlı 2D vektör **PPTX → PDF** çizici (`PptxPdfRenderer`).
- **PDF & LaTeX Stüdyosu:** PDF sıkıştırma, birleştirme, ayırma, şifreleme/çözme, damga/filigran, etkileşimli metin/imza/LaTeX formül yerleştirme ve çevrimdışı `.tex → PDF` derleme.

## Derleme ve Testler

```powershell
# JVM birim testleri (16 test)
.\gradlew.bat testDebugUnitTest --console=plain

# Debug APK derleme
.\gradlew.bat assembleDebug

# Bağlı cihaz/emülatörde opsiyonel duman testleri
.\gradlew.bat connectedAndroidTest
```

> **İmzalama Notu:** Release imzalama anahtarı (`keystore/`) ve `local.properties` güvenlik nedeniyle depoda yer almaz. Kendi release paketinizi imzalamak için `keystore/signing.properties` dosyasını oluşturabilir veya `MEDYA_STORE_FILE`, `MEDYA_STORE_PASSWORD`, `MEDYA_KEY_ALIAS`, `MEDYA_KEY_PASSWORD` ortam değişkenlerini tanımlayabilirsiniz.
