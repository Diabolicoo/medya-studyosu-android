# Graph Report - medya_studyosu_android  (2027-01-01)

## Corpus Check
- 22 files · ~41,975 words
- Verdict: corpus is large enough that graph structure adds value.
- Unclassified: 19 file(s) not represented in the graph (top: .xml 7, .ttf 5, .properties 3)

## Summary
- 668 nodes · 1877 edges · 27 communities (9 shown, 18 thin omitted)
- Extraction: 99% EXTRACTED · 1% INFERRED · 0% AMBIGUOUS · INFERRED: 11 edges (avg confidence: 0.77)
- Token cost: 0 input · 0 output

## Graph Freshness
- Built from commit: `3ba6d7d7`
- Run `git rev-parse HEAD` and compare to check if the graph is stale.
- Run `graphify update .` after code changes (no API cost).

## Community Hubs (Navigation)
- PPTX 2D PDF Renderer
- Office Engine & Models
- .runDocBatch
- Compose UI Styling Imports
- MediaInstrumentedSmokeTest
- PDF & LaTeX Engine
- README Architecture Overview
- StudioViewModel.kt
- MainActivity.kt
- .videoToGif
- Gradle PdfBox Asset Task
- Office Engine XML Imports
- Converter Workspace Screens
- OfficeAndPdfUnitTest.kt
- JsonReader
- PDF Inspection & Picking
- StudioViewModel
- AudioEngine

## God Nodes (most connected - your core abstractions)
1. `PptxPdfRenderer` - 65 edges
2. `OfficeEngine` - 53 edges
3. `StudioViewModel` - 38 edges
4. `ImageEngine` - 22 edges
5. `StorageHelper` - 22 edges
6. `MediaInstrumentedSmokeTest` - 21 edges
7. `PdfLatexEngine` - 21 edges
8. `Rgba` - 21 edges
9. `AudioEngine` - 20 edges
10. `DocModel` - 19 edges

## Surprising Connections (you probably didn't know these)
- `StudioViewModel` --calls--> `JobCancellationRegistry`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt → app/src/main/java/com/medyastudyosu/app/engine/JobExecutionSupport.kt
- `MedyaStudyosuApp()` --references--> `StudioViewModel`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioScreen.kt → app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt
- `JobCard()` --references--> `StudioJob`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioScreen.kt → app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt
- `BeforeAfterDialog()` --references--> `StudioJob`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioScreen.kt → app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt
- `PdfLatexStudioScreen()` --references--> `StudioViewModel`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioScreen.kt → app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt

## Import Cycles
- None detected.

## Hyperedges (group relationships)
- **Offline Conversion and Studio Feature Suite** — readme_image_features, readme_video_gif_features, readme_audio_features, readme_office_opendocument_features, readme_pdf_latex_studio [EXTRACTED]
- **Android UI and Platform Stack** — readme_medya_studyosu_android, readme_android_platform, readme_kotlin, readme_jetpack_compose, readme_material_3 [EXTRACTED]
- **Media, Office, PDF, and LaTeX Processing Libraries** — readme_media3_transformer, readme_pdfbox_android, readme_jump3r, readme_jlatexmath_android, readme_jxl, readme_pptx_pdf_renderer [INFERRED]

## Communities (27 total, 18 thin omitted)

### Community 0 - "PPTX 2D PDF Renderer"
Cohesion: 0.11
Nodes (14): PptxPdfRenderer, BoxTransform, FontBank, GroupMap, LayoutSegment, ParagraphData, PlaceholderMatch, RelEntry (+6 more)

### Community 1 - "Office Engine & Models"
Cohesion: 0.09
Nodes (12): DeckModel, DocBlock, Heading, PageBreak, Paragraph, Table, DocModel, DocRun (+4 more)

### Community 3 - ".runDocBatch"
Cohesion: 0.06
Nodes (13): ByteArrayOutputStream, ImageEngine, CropRect, ImageOptions, JobCancellationRegistry, JobExecutionSupport, PickedFile, SavedOutput (+5 more)

### Community 7 - "PDF & LaTeX Engine"
Cohesion: 0.14
Nodes (3): PdfLatexEngine, PdfPageMeta, PdfSpan

### Community 8 - "README Architecture Overview"
Cohesion: 0.14
Nodes (19): Android Platform (minSdk 26, compileSdk 36), Audio Extraction & Conversion, gradlew.bat, Image Conversion & Processing, Jetpack Compose, jlatexmath-android, jump3r (LAME MP3), jxl (+11 more)

### Community 9 - "StudioViewModel.kt"
Cohesion: 0.07
Nodes (12): MedyaApplication, JobStatus, CANCELLED, COMPLETED, FAILED, RUNNING, StudioTab, AUDIO (+4 more)

### Community 11 - ".videoToGif"
Cohesion: 0.11
Nodes (8): GifEncoder, BitSubBlockWriter, VideoEngine, GifEncodePlan, VideoTranscodePlan, VideoOptions, InputStream, ByteArrayOutputStream

### Community 16 - "Converter Workspace Screens"
Cohesion: 0.33
Nodes (9): AudioSettingsCard(), BeforeAfterDialog(), ChipRow(), ConverterWorkspaceScreen(), DocOfficeSettingsCard(), ImageSettingsCard(), JobCard(), VideoSettingsCard() (+1 more)

### Community 24 - "AudioEngine"
Cohesion: 0.12
Nodes (5): AudioEngine, DecodedPcmInfo, AudioOptions, Listener, Runnable

## Knowledge Gaps
- **18 isolated node(s):** `PageBreak`, `IMAGE`, `VIDEO`, `AUDIO`, `DOC` (+13 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 153 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **18 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `OfficeEngine` connect `Office Engine & Models` to `PPTX 2D PDF Renderer`, `PDF & LaTeX Engine`, `StudioViewModel.kt`, `Office Engine XML Imports`, `OfficeAndPdfUnitTest.kt`, `JsonReader`?**
  _High betweenness centrality (0.135) - this node is a cross-community bridge._
- **What connects `PageBreak`, `IMAGE`, `VIDEO` to the rest of the system?**
  _18 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `PPTX 2D PDF Renderer` be split into smaller, more focused modules?**
  _Cohesion score 0.10895061728395061 - nodes in this community are weakly interconnected._
- **Why does `StudioViewModel` connect `Converter Workspace Screens` to `.runDocBatch`, `PDF & LaTeX Engine`, `StudioViewModel.kt`, `MainActivity.kt`, `MediaInstrumentedSmokeTest.kt`, `StudioViewModel`?**
  _High betweenness centrality (0.065) - this node is a cross-community bridge._
- **Should `Office Engine & Models` be split into smaller, more focused modules?**
  _Cohesion score 0.09467918622848201 - nodes in this community are weakly interconnected._
- **Why does `PptxPdfRenderer` connect `PPTX 2D PDF Renderer` to `OfficeAndPdfUnitTest.kt`?**
  _High betweenness centrality (0.048) - this node is a cross-community bridge._
- **Should `AudioEngine.kt` be split into smaller, more focused modules?**
  _Cohesion score 0.09523809523809523 - nodes in this community are weakly interconnected._