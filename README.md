# KrazyReader

A native Android ebook reader built with **Kotlin** and **Jetpack Compose**, featuring **CREngine** rendering, **format converters**, and **libmobi** integration for expanded KF8/AZW3 support. The app emphasizes a fully customizable reading experience, robust library management, dynamic theming, and cross-device sync.

---

## 📱 App Overview
- **Package**: `krazy.books.reader`
- **Application ID**: `krazy.books.reader`
- **Min SDK**: 24 | **Compile/target SDK**: 36
- **Modules**: `:app` (Compose UI + Kotlin) and `:crengine` (native C++ rendering engine, `arm64-v8a`)
- **License**: Private / Open-source (see `LICENSE` if present)

---

## ✨ Core Features

### Formats & Detection
- **Reflowable**: EPUB, FB2, MOBI/AZW/AZW3/PRC, DOCX, HTML/XHTML, TXT, MHTML, RTF, Markdown, CSV, ODT/FODT, CHM
- **Fixed‑Layout**: PDF, SVG, XPS/OXPS, DjVu (PDF can be reflowed to EPUB)
- **Comic**: CBZ, CBR, CBT, CB7
- **Audio**: MP3, M4A/M4B, OGG, OPUS, FLAC, WAV, AAC, M3U/M3U8
- Robust `FormatSniffer` using magic bytes & heuristics per format

### Library Management
- Paged/browsing (128 items/batch), debounced 250 ms search (title/author/series)
- Status filter, format filter, custom shelves, parent/child grouping (`title`, `folder`, `author`, `series`, `genre`, `year`, `publisher`)
- Multi‑level sorting, view modes (LIST/COLUMNED/GRID), cover sizing
- Metadata editor (title, author, series, genres, tags, publisher, year, status, description)
- Book context menu: info, add‑to‑shelf, edit status, delete, batch shelf edit
- Missing‑file detection, ignore/list flows, watched folders, KMC folder mount
- COIL cover fetcher with custom keyer, disk/memory caching

### Theme Framework
- **`KrazyTheme`**: Material‑3 light/dark (default blue/black/white), adaptive palette extraction from covers/wallpapers
- **`ApplyScope`**: `READER`, `LIBRARY`, `BOTH` for appearance & wallpaper
- **`LibraryBgMode`**: theme, custom color, image‑adaptive, direct image; bundled presets + user wallpapers
- **`ReaderPageBackgroundSettings`**: solid, image, textures (paper/parchment/linen/slate), presets, custom
- **`ReaderThemeSettings`**: font face (Literata, Plus Jakarta Sans, JetBrains Mono, custom), size, line‑height, indent, margins, hyphenation (off/manual/auto), language, page/scroll mode, columns, viewport breaks
- **`ComicSettings`**: layout, direction, zoom lock, cover skip, color mode, theme tint
- **`FXL/Pdf/DjVu/Xps/Svg`** settings: zoom lock, direction, night invert, DPI, SVG selection, PDF→EPUB reflow
- **`AudioSettings`**: playback speed, skip unit (sentence/paragraph/page), TTS rate/pitch, stream retries
- **`SecuritySettings`**: Argon2id password (80 MB, 3 iters), generated 16‑256 char password, biometric unlock

### Reader UI
- **`ReaderActivity`**: VIEW/SEND intent handling, loading/recoverable‑error UI, locator/progress persistence (1.5 s debounce + immediate on pause/destroy), reading‑session recording, chapter stats sync
- **Viewer hosts**:
  - `ReflowableViewerHost` (CREngine): pagination, TOC/page mapping, CSS/theme rendering, link follow, page text extraction, curl‑snapshot, sub‑page tracking, MemoryManager trimming
  - `FxlViewerHost`: PDF/DjVu/XPS/SVG pages, two‑page layout, cover skip, direction, zoom lock, night invert, TOC, PDF→EPUB reflow
  - `ComicViewerHost`: single/two‑page/scroll, cover skip, direction, zoom lock, color modes
  - Audio host: ExoPlayer/M3U/TTS queue state
- **Toolbars**: configurable top/bottom/floating buttons (KMC, TTS, TOC, Library, Companion, Settings); icon/font/TOC sizes; battery badge; chapter/page/progress badges
- **TOC overlay**: list/grid modes, hierarchical tree, word/estimated‑page counts
- **Companion overlay** (shared with Library): tabs `BOOKMARKS`, `IMAGES`, `DICTIONARY`, `LIBRARY_STATS`; markdown notes with style metadata; extracted images browser; dictionary lookup; chapter stats/reading sessions/quick‑stat cards; locator navigation
- **`KmcBottomSheet`**: KMC folders + M3U playlists scan/mount/rescan/remove, audio playlist playback, TTS chapter controls
- **Selection menu** (`CustomSelectionMenuBar`): copy, highlight/note (5 colors), dictionary lookup, cut/paste (editable fields only)
- **Page‑turn animations**: none/slide/fade/curl + optional OpenGL ES 2.0 wrinkle mesh (control points, duration)
- **PDF reflow prompt**: “Discard Temp” / “Save EPUB” with temp‑artifact tracking
- **Night invert, zoom lock, direction toggles** per format group

### Services
- **Audio/TTS** (`AudioPlaybackService` + `AudioPlayerController` + `M3uParser`): Media3 `MediaSessionService`, ExoPlayer streaming with retry, M3U playlists, KMC media scanning, TTS paragraph queue across chapters (`TtsTextSanitizer` strips scripts/styles/code/HTML), skips, speed/rate/pitch, notification metadata
- **Dictionary Engine**: multi‑format import (StarDict, Slob, MDict, Babylon `.bgl`, Dictzip, DICT); enable/disable; lookup; vocabulary notes save; copy definition
- **Cloud Sync** (`CloudSyncManager`): custom server/WebDAV, Google Drive multipart uploads, OneDrive, OneNote page creation, and Supabase REST upserts; resumable Range downloads; reading‑data JSON sync; Notion Markdown/OneNote HTML/KOReader Lua export & import; note style header (`---krazy-note---`)
- **Security Manager**: Argon2id (80 MB, 3 iters, 16‑byte salt, 32‑byte hash), Android Keystore AES‑GCM, BiometricPrompt, random password generator, session unlock
- **Crash Reporter**: uncaught‑exception handler, pending‑log storage/loading, dialog review
- **App Permissions**: all‑files access + notifications runtime request, dialogs, persistent state

### Cloud Sync Setup
- Google Drive and Microsoft Graph sync currently require an OAuth bearer access token in the Sync screen. OAuth client ID placeholders are in `.env.example`; the account-picker sign-in flow still requires app registrations.
- Supabase sync expects a `public.reader_sync` table and an authenticated user's access token. Example schema and row-level security policy:
  ```sql
  create table public.reader_sync (
    user_id uuid primary key references auth.users(id) on delete cascade,
    exported_at bigint not null,
    payload jsonb not null
  );
  alter table public.reader_sync enable row level security;
  create policy "reader_sync_owner" on public.reader_sync
    for all to authenticated
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);
  ```
  Enter the project URL, anon key, and signed-in user's access token in the Sync screen. Do not put a Supabase service-role key in the app.

### Rendering & Conversion Pipeline
- **`CrengineDocument`** JNI wrapper (open/metadata/TOC/page count/render/config/links/current‑page text)
- **`CrengineBookEngine`**: maps RFL settings & theme to CREngine CSS/config; pagination, TOC helpers
- **`FormatConverters`** / `ConvertedBook`: FB2, DOCX, ODT/FODT, MHTML, RTF, TXT, CSV, Markdown→HTML (Flexmark), `HtmlSplitter`
- **`MobiParser`** + **`MobiNative`** (`krazy.libmobi.MobiNative`: `nativeOpen`, `nativeClose`, `nativeMetadata`, `nativeExtractParts`): MOBI/KF8/AZW3 metadata & content extraction (JNI)
- **`PdfToEpubConverter`**: MuPDF structured text → heading‑aware EPUB, temp‑artifact tracking, orphan cleanup, save‑to‑library
- **`ComicArchiveReader`**: CBZ/CBR/CBT/CB7 via 7‑Zip, natural page ordering
- **`ChapterMeasurer`**, **`MemoryManager`**, **`BoundedStreams`**, **`SevenZipArchives`**, **`ReflowThemeCss`**, **`ReaderSurfacePalette`**, **`ReflowModels`**

### Resources
- `res/values/strings.xml`, `colors.xml`, `themes.xml`
- Bundled fonts: Literata, Plus Jakarta Sans, JetBrains Mono
- Wallpaper presets (drawable assets)
- Launcher mipmaps, icons

---

## 🛣️ Implementation Status & Roadmap
*Ordered from **partially implemented** (earliest) → **hinted / planned** → **unwired / not yet done** (latest)*

### Partially Implemented (code exists, some gaps or UI refinements needed)
- Library scanning, metadata extraction, cover fetching
- Core reflowable reading via `CrengineBookEngine` + `CrengineDocument`
- Basic theme engine, palette extraction, wallpaper presets
- Library ViewModel, grouped/sorted browsing, custom shelves
- Reader activity flow, intent handling, progress/persist, overlays (TOC, companion, KMC)
- Selection menu, highlight/note, dictionary lookup
- Audio playback, TTS queue, M3U playlists
- Cloud sync JSON export/import, Notion/OneNote/KOReader pipelines
- Security lock (password + biometric), Argon2id hashing
- Room DB v3, migrations, DAOs, entities
- Format detection/sniffer enum/lists, `BookFormat`/`ViewerCategory`
- `PdfToEpubConverter` with temp‑artifact tracking
- `MobiParser` + `MobiNative` JNI hooks (metadata only; KF8→EPUB pipeline incomplete)
- `FxlDocumentEngine`, `ComicArchiveReader`, `ChapterMeasurer`, `MemoryManager`
- UI panels: `BookInfoFullScreen`, `AddToShelfDialog`, `DeleteBookConfirmDialog`, `MetadataEditorPanel`, `SyncFullScreenView`, `FolderWatcherFullScreenView`, `MissingFilesLibraryPanel`, `KmcBottomSheet`, `DictionaryManagementDialog`
- `CustomSelectionMenuBar`, `KrazyWebView`, `WebViewJsInterface`, `KrazyContextMenu`

### Hinted / Planned but Not Yet Started
- **Full KF8/AZW3 → EPUB → CREngine pipeline**: implement `MobiToEpubConverter` that extracts KF8 markup, images, embedded fonts, cover, EXTH metadata, TOC/NCX, and assembles a spec‑valid EPUB (mimetype‑first, `META-INF/container.xml`, OPF spine/manifest/guide, NCX + EPUB3 nav, sanitized XHTML chapters preserving CSS/SVG/fonts/images, rewritten internal links). Feed temp EPUB into `CrengineBookEngine`/`CrengineDocument` with locator/progress mapping; guaranteed cleanup via `TempArtifactEntity`.
- Advanced cloud sync: OAuth account-picker sign-in for Google Drive/Microsoft Graph, downloads beyond resumable Range GET, and per-book encryption.
- AI‑assisted features: chapter‑summary generation, OCR for scanned comics, dynamic font‑subsetting for custom fonts.
- Expanded FXL support: SVG animation rendering, PDF form field extraction, DjVu progressive decoding.
- Reader‑side full‑text search across library (indexing backend).
- Per‑book language override & auto‑translation subtitles.

### Unwired / Not Yet Done (latest roadmap items)
- Native `crengine` C++ module full‑replace with pure‑Compose/WebView fallback (performance / memory trade‑off study)
- Multi‑user / profile support
- Text‑to‑Speech engine swap (e.g., OpenSource TTS, offline engines)
- Full‑screen ambient mode / reading‑timer overlay
- In‑app purchase / subscription for cloud‑sync tiers
- Wear OS companion or Android Auto integration
- Accessibility overhaul (TalkBack‑optimized chapter navigation, high‑contrast presets beyond WCAG)
- Automated testing suite (UI + unit) for format conversion, chapter measurement, sync pipelines

---

## 🛠️ Build & Run
```bash
# From the project root
cd KrazyReader
./gradlew assembleDebug   # app module
# Native crengine libs are under crengine/build/ (arm64-v8a)
```
- **Dependencies** (see `build.gradle.kts`, `libs.versions.toml`): Compose BOM, Room+KSP, DataStore, Kotlin Serialization, Coil 2, Media3 ExoPlayer, OkHttp, Biometric, WebKit, Flexmark, Jsoup, AndroidSVG, MuPDF‑Fitz, DjVuLibre, 7‑Zip‑JBinding, BouncyCastle (Argon2), and XZ. MOBI metadata uses the in-app Kotlin header reader; supported MOBI books are opened by CREngine.
- **NDK**: `arm64-v8a` for `:crengine` CMake module

---

## 📂 Project Layout (key folders)
```
KrazyReader/
├── app/
│   ├── src/main/kotlin/krazy/books/reader/
│   │   ├── data/           ← DB, prefs, scanner, coil
│   │   ├── engine/         ← reflowable, fxl, comic
│   │   ├── model/          ← formats, settings, metadata
│   │   ├── services/       ← audio, crash, dict, sync, security, permissions
│   │   ├── ui/             ← theme, library, reader, companion, components
│   │   └── AndroidManifest.xml
│   └── build.gradle.kts
├── crengine/
│   └── CMake/NDK native code (arm64-v8a)
├── gradle/
├── res/                    ← strings, colors, themes, drawables, fonts
└── settings.gradle.kts
```

---

*This README is a living document. As features move from “partially implemented” to “completed” or “unwired,” the roadmap will be updated accordingly.* 

--- 