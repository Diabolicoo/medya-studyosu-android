# Graph Report - medya_studyosu_android  (2026-12-31)

## Corpus Check
- 22 files · ~40,671 words
- Verdict: corpus is large enough that graph structure adds value.
- Unclassified: 19 file(s) not represented in the graph (top: .xml 7, .ttf 5, .properties 3)

## Summary
- 653 nodes · 1829 edges · 29 communities (10 shown, 19 thin omitted)
- Extraction: 99% EXTRACTED · 1% INFERRED · 0% AMBIGUOUS · INFERRED: 11 edges (avg confidence: 0.77)
- Token cost: 0 input · 0 output

## Graph Freshness
- Built from commit: `e0a7b3d0`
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
- Image Processing Engine
- .videoToGif
- Gradle PdfBox Asset Task
- Office Engine XML Imports
- Converter Workspace Screens
- JobCancellationRegistry
- PDF Inspection & Picking
- StudioViewModel
- Listener
- InputStream

## God Nodes (most connected - your core abstractions)
1. `PptxPdfRenderer` - 65 edges
2. `OfficeEngine` - 47 edges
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
- `ConverterWorkspaceScreen()` --references--> `StudioViewModel`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioScreen.kt → app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt
- `ImageSettingsCard()` --references--> `StudioViewModel`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioScreen.kt → app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt
- `VideoSettingsCard()` --references--> `StudioViewModel`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioScreen.kt → app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt
- `AudioSettingsCard()` --references--> `StudioViewModel`  [EXTRACTED]
  app/src/main/java/com/medyastudyosu/app/ui/StudioScreen.kt → app/src/main/java/com/medyastudyosu/app/ui/StudioViewModel.kt

## Import Cycles
- None detected.

## Hyperedges (group relationships)
- **Offline Conversion and Studio Feature Suite** — readme_image_features, readme_video_gif_features, readme_audio_features, readme_office_opendocument_features, readme_pdf_latex_studio [EXTRACTED]
- **Android UI and Platform Stack** — readme_medya_studyosu_android, readme_android_platform, readme_kotlin, readme_jetpack_compose, readme_material_3 [EXTRACTED]
- **Media, Office, PDF, and LaTeX Processing Libraries** — readme_media3_transformer, readme_pdfbox_android, readme_jump3r, readme_jlatexmath_android, readme_jxl, readme_pptx_pdf_renderer [INFERRED]

## Communities (29 total, 19 thin omitted)

### Community 0 - "PPTX 2D PDF Renderer"
Cohesion: 0.11
Nodes (14): PptxPdfRenderer, BoxTransform, FontBank, GroupMap, LayoutSegment, ParagraphData, PlaceholderMatch, RelEntry (+6 more)

### Community 1 - "Office Engine & Models"
Cohesion: 0.10
Nodes (12): DeckModel, DocBlock, Heading, PageBreak, Paragraph, Table, DocModel, DocRun (+4 more)

### Community 3 - ".runDocBatch"
Cohesion: 0.06
Nodes (16): AudioEngine, DecodedPcmInfo, AudioOptions, ImageOptions, JobExecutionSupport, Runnable, PickedFile, SavedOutput (+8 more)

### Community 8 - "README Architecture Overview"
Cohesion: 0.14
Nodes (19): Android Platform (minSdk 26, compileSdk 36), Audio Extraction & Conversion, gradlew.bat, Image Conversion & Processing, Jetpack Compose, jlatexmath-android, jump3r (LAME MP3), jxl (+11 more)

### Community 9 - "StudioViewModel.kt"
Cohesion: 0.05
Nodes (14): MainActivity, MedyaApplication, JobStatus, CANCELLED, COMPLETED, FAILED, RUNNING, StudioTab (+6 more)

### Community 10 - "Image Processing Engine"
Cohesion: 0.18
Nodes (3): ByteArrayOutputStream, ImageEngine, CropRect

### Community 11 - ".videoToGif"
Cohesion: 0.14
Nodes (4): GifEncoder, BitSubBlockWriter, InputStream, ByteArrayOutputStream

### Community 16 - "Converter Workspace Screens"
Cohesion: 0.33
Nodes (8): AudioSettingsCard(), BeforeAfterDialog(), ChipRow(), ConverterWorkspaceScreen(), DocOfficeSettingsCard(), ImageSettingsCard(), JobCard(), VideoSettingsCard()

### Community 20 - "PDF Inspection & Picking"
Cohesion: 0.33
Nodes (3): PDFTextStripper, PdfPageMeta, PdfSpan

### Community 23 - "StudioViewModel"
Cohesion: 0.23
Nodes (4): PdfOverlay, MedyaStudyosuApp(), PdfLatexStudioScreen(), StudioViewModel

## Knowledge Gaps
- **18 isolated node(s):** `PageBreak`, `IMAGE`, `VIDEO`, `AUDIO`, `DOC` (+13 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 153 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **19 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `OfficeEngine` connect `Office Engine & Models` to `PPTX 2D PDF Renderer`, `StudioViewModel.kt`, `Office Engine XML Imports`, `Office Unit Test Imports`?**
  _High betweenness centrality (0.104) - this node is a cross-community bridge._
- **What connects `PageBreak`, `IMAGE`, `VIDEO` to the rest of the system?**
  _18 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `PPTX 2D PDF Renderer` be split into smaller, more focused modules?**
  _Cohesion score 0.10895061728395061 - nodes in this community are weakly interconnected._
- **Why does `StudioViewModel` connect `StudioViewModel` to `.runDocBatch`, `StudioViewModel.kt`, `MediaInstrumentedSmokeTest.kt`, `Converter Workspace Screens`, `JobCancellationRegistry`?**
  _High betweenness centrality (0.066) - this node is a cross-community bridge._
- **Should `Office Engine & Models` be split into smaller, more focused modules?**
  _Cohesion score 0.10396270396270396 - nodes in this community are weakly interconnected._
- **Why does `PptxPdfRenderer` connect `PPTX 2D PDF Renderer` to `PptxPdfRenderer.kt`?**
  _High betweenness centrality (0.050) - this node is a cross-community bridge._
- **Should `AudioEngine.kt` be split into smaller, more focused modules?**
  _Cohesion score 0.08695652173913043 - nodes in this community are weakly interconnected._