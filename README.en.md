<p align="center">
  <a href="README.md">简体中文</a> | <b>English</b>
</p>

# Higurashi When They Cry · Android Port (Native Runtime)

> **Current Main Branch (`main`)**: A newly rewritten **native Android runtime** for *Higurashi When They Cry*. Lightweight direct-install launcher that reads your locally prepared PC edition data directly to run all 8 original chapters.  
> The earlier **Ren'Py 7.3.5 all-in-one port** is archived and no longer maintained on the [`legacy-renpy`](https://github.com/hps915/higurashi-android-chinese-port/tree/legacy-renpy) branch.
>
> **🤖 AI-Assisted Development Note**: This project was **developed with AI assistance** and informed by user feedback. If you encounter a bug, crash, or visual glitch, please open an [Issue](../../issues/new/choose).

---

## Contents

- [📥 Download, Requirements & Storage Space](#-download-requirements--storage-space)
- [⚠️ Preparing PC Game Data (Read First)](#-preparing-pc-game-data-read-first)
- [🖼️ Prevent Gallery Clutter (Create `.nomedia` FIRST!)](#-prevent-gallery-clutter-create-nomedia-first)
- [📱 Step-by-Step Setup Guide](#-step-by-step-setup-guide)
- [🎮 In-Game Touch Gestures & Controls](#-in-game-touch-gestures--controls)
- [💾 Save Backups & PC Save Compatibility](#-save-backups--pc-save-compatibility)
- [❓ FAQ & Troubleshooting](#-faq--troubleshooting)
- [📁 Documentation, Build & Changelog](#-documentation-build--changelog)
- [⚖️ License & Copyright](#-license--copyright)

---

## 📥 Download, Requirements & Storage Space

See the **[Releases page](https://github.com/hps915/higurashi-android-chinese-port/releases)** for published APKs.

- **`v0.2.16` APK filename**: `Higurashi-Android-v0.2.16-arm64.apk`
- **Requirements**: Android 8.0 (API 26) or newer, **64-bit (`arm64-v8a`)**
- **Permissions**: **No sensitive or all-files storage permission required** (uses Android's system Storage Access Framework / SAF for read-only folder access only)
- **Upgrading**: `v0.2.16` keeps the package name `org.higurashi.aplus.lab` and original signing certificate, and raises `versionCode` to `16`. To upgrade from `v0.2.15` or an earlier build with the same package and signature, export a save backup first, then install over the existing app. Do not uninstall or clear app data if you want to keep your saves and folder grants.
- **Validation scope**: `v0.2.16` focuses on extreme performance and smoothness optimizations (dedicated low-priority `HiguScan` thread & on-demand `UiAtlas` decoding, C++ `unordered_map`/streaming JSON serialization/`GADVMode` look-ahead prefetch/one-shot SE IPC suppression during force-skip, API 28+ single-open `ImageDecoder` & `1×1` uniform image collapse, oversized image downscaling with `4096` max dimension, and `demandPin` eliminating force-skip `LruCache` thrashing and 10s freeze). All 11 host regression suites passed, and the original `arm64-v8a` APK was tested on a local Android 15 x86_64 emulator via `libndk_translation`; **not yet tested on a physical ARM64 device** (minor hitches may still appear during heavy scene transitions).

> 💾 **Storage Space Tip (Plan Ahead)**: The **extracted PC data for all 8 original chapters takes roughly 16–18 GB** (~1.3–2.7 GB per chapter). If you plan to extract archives directly on your phone, reserve **at least double that space (35 GB+)**.

---

## ⚠️ Preparing PC Game Data (Read First)

This app **includes no game data** (scripts, sprites, backgrounds, music, voices, or videos) and does not ship the EAgent_2 bundles. Prepare the chapters you want to play from PC copies you legally own.

### EAgent_2 Bundle Compatibility

- **Ep01–Ep06 and Ep08**: Only these seven specific variants checked in the prior Windows host/native validation are supported. The launcher matches exact fingerprints of the DLL, the tips file actually used, the selected scripts, and chapter auxiliary files—not the folder or archive name. For Ep05, select `HigurashiEp05_Data` under `07th-mod版`.
- **Ep07 (Minagoroshi)**: The known EAgent_2 variant is recognized by its exact fingerprint and allowed to launch, but it shows a “some lines may be silent” warning. The runtime observed **3,335 distinct missing voice assets** in that bundle (**3,328 more than the baseline**). This is a warning about the tested bundle, not a scan of the selected folder. The normal Ep07 baseline is unaffected.
- **Unregistered variants**: If all other strict checks pass and only `.mg` script contents differ, the existing “Script version mismatch; the game may not run correctly” warning still allows launch. That is not a verified match, and story behavior and save compatibility are not guaranteed.

### Option 1: Patch Your Own Steam Copies

1. Prepare the **Steam edition of all 8 original chapters** (Ep01 Onikakushi through Ep08 Matsuribayashi).
2. Install **07th-Mod** on every chapter (for HD sprites, backgrounds, voices, and visual effects).
3. Install the Simplified Chinese translation patches:
   - **Chapters 1–7**: Install the **YCX** Chinese patch.
   - **Chapter 8 (Matsuribayashi)**: Install Bilibili creator "雪原"'s fan translation patch (`v1.0`):  
     👉 [Higurashi Ep8 "Matsuribayashi" Chinese Patch [Steam + 07th-Mod] - Bilibili](https://b23.tv/mG521Hw)

### Option 2: Use Pre-Patched Data You Already Obtained Legally

- The runtime supports the **eight original Steam chapters patched with 07th-Mod**, not legacy non-Steam PC releases or *Rei* (`礼`). See the exact EAgent_2 compatibility scope above; the known Ep07 bundle can launch, but some lines may be silent.
- If your data is archived, extract it fully into regular folders. The app cannot read `.zip`, `.7z`, or `.rar` directly. The game contains many small files, so extract on a PC before copying them to your phone if possible.

---

## 🖼️ Prevent Gallery Clutter (Create `.nomedia` FIRST!)

All 8 chapters contain **tens of thousands of sprites, backgrounds, and CGs**. Place a `.nomedia` file in the root game folder so Android's media scanner skips them:

> ❗ **Order Matters — Do This FIRST**:  
> **Create the parent game folder and place `.nomedia` inside it *BEFORE* extracting or copying any game files into it!**  
> If you add `.nomedia` after extraction finishes, your gallery app may have already cached the images — you will need to **reboot your phone** or **clear cache/data for Gallery / Media Storage** in system settings.

1. Create a dedicated folder under your internal storage root (e.g., `Internal Storage/Games/Higurashi/`).
   - ⚠️ **Android 11+ SAF Tip**: Do **NOT** place game files inside `Android/data/`, and do **NOT** dump them directly in the `Download` root directory (Android restricts SAF folder grants on those paths).
2. Inside that new parent folder, create an empty `0 B` file named strictly **`.nomedia`** (leading dot `.`, **no extension**).
   - *Tip*: If your stock file manager blocks creating dot-files, create it on PC or use **MT Manager**.
3. Finally, copy or extract the 8 chapter folders into that directory. The resulting structure should look like the reference below (parent folder on the left, inside Ep01 on the right):

<p align="center">
  <img src="docs/images/directory-layout-guide.png" alt="Android folder layout and .nomedia placement guide" width="360" />
</p>

---

## 📱 Step-by-Step Setup Guide

### Launcher Previews

| Launcher Home (Ep01 Ready) | Left Chapter Drawer (01–08) | Switched Chapter (Ep05 Pending) |
| :---: | :---: | :---: |
| ![Launcher Home](docs/images/launcher-ep01-ready.jpg) | ![Chapter Drawer](docs/images/launcher-chapter-drawer.jpg) | ![Ep05 Pending](docs/images/launcher-ep05-pending.jpg) |

### Setup Steps

1. **Install & Open the Launcher**  
   Install `Higurashi-Android-v0.2.16-arm64.apk`, open it, and tap **`≡ 01 · 鬼隐篇 ▾`** in the top-left corner to open the chapter drawer and pick any episode.
2. **Grant Access to the Exact Chapter Data Folder (Most Important!)**  
   - Tap **`选择数据目录` (Select Data Folder)** in the bottom-left corner to open Android's system folder picker.
   - Navigate inside your chapter folder and **select the `HigurashiEp0X_Data` folder itself** (`HigurashiEp01_Data` through `HigurashiEp08_Data`), then tap **"Use this folder / Allow"**.
   - ❌ **Common mistakes**: Do NOT stop at the outer folder containing `.exe`, and do NOT go deeper into `StreamingAssets`!
3. **Start Playing**  
   Once validation passes, the status changes to **`已就绪` (Ready)** — tap the ivory **`开始游戏` (Start Game)** button to launch.

> 💡 **Chapter 8 (*Matsuribayashi*) Chinese UI Tip**:  
> Ep08's patch ships with English menu sprites. If you have also granted access to any of Ep05, Ep06, or Ep07, Ep08 automatically borrows native Chinese title/preview/menu textures from that authorized Answer Arc. If only Ep08 is installed, it gracefully switches to clean Chinese-rendered UI without affecting Chinese text, voices, or the fragment list.

---

## 🎮 In-Game Touch Gestures & Controls

| Gesture / Control | Action |
| --- | --- |
| **Single tap** | Advance text / finish typewriter effect / confirm choice |
| **Vertical swipe (1 finger)** | Open text backlog (tap lines with voice icon to replay voice) |
| **Two-finger tap (right-click)** | Open game menu or hide dialogue box (configurable under `Settings → Display & Controls → Two-Finger Right Click`) |
| **Three-finger press & hold** | **Force skip** (persists across scene transitions until released) |
| **Bottom-right quick bar** | `Auto` / `Skip` / `Log` / `Menu` (can be hidden in settings) |
| **Top-right `≡` button** | Quick access to host menu, settings, and **`Runtime Diagnostics`** |

- **Settings include**: `Body Font Size (90% / 100% / 115% / 130%, default 100%)`, `Text Speed`, `Auto Speed`, `Skip Unread`, `Slow Skip`, `ADV/NVL Mode`, `Sprite Style (Console / Remake / Original)`, `Background Style`, `Window Opacity`, `Cut Voice on Click`, `Lip Sync`, `Voice Matching Level (0–5)`, and audio preset selection.

---

## 💾 Save Backups & PC Save Compatibility

- **`.zip` Backup / Restore**: Use **`导出存档` (Export Saves)** and **`导入存档` (Import Saves)** in the launcher to read and write `.zip` backups via the system file picker. Import replaces only the save buckets included in the archive (including their global saves and thumbnails), leaving other data versions of the same episode untouched.
- **Separate saves for baseline and bundled data**: Saves are stored by episode and data identity, for example `saves/ep01/<dataId>/`. Each recognized EAgent_2 variant uses its own save bucket. The baseline bucket stays where it was. If an older build wrote saves from bundled data into the baseline bucket, they **will not migrate automatically** to the new variant bucket. Export a backup before switching.
- **Not Compatible with PC Saves**: Android uses its own plain JSON save format and **cannot import PC binary `.dat` saves**. Do not place PC save files inside backup archives.

---

## ❓ FAQ & Troubleshooting

<details>
<summary><b>1. Selecting a folder does not show "Ready" / reports version or file mismatch?</b></summary>

Check these 4 items:
1. **Folder depth**: Make sure you tapped "Use this folder" on **`HigurashiEp0X_Data`** itself — not the outer `.exe` folder and not `StreamingAssets` inside it.
2. **Restricted paths**: On Android 11+, move data out of `Android/data/` and out of the `Download` root into a normal folder like `Internal Storage/Games/Higurashi/`.
3. **Complete extraction and correct patch version**: Use the appropriate baseline or one of the supported variants listed above. For more complete voice coverage, use your own baseline Ep07 copy. Extracting the same bundle again will not restore the missing voices.
4. **Inspect exact error**: Check the status line above the buttons or tap **`诊断` (Diagnostics)** in the top-right corner for per-chapter details.

</details>

<details>
<summary><b>2. Android says "App not compatible / Parse error / App not installed"?</b></summary>

- This APK requires **Android 8.0 (API 26)+** and a **64-bit (`arm64-v8a`)** CPU. Legacy 32-bit devices or pure x86 emulators are not supported.
- The old Ren'Py package uses a different package name and does not conflict. A test build with the same package name but a different signature cannot be upgraded in place; export a save backup before uninstalling that test build. For releases with the same package and signature, install over the existing app without uninstalling it.

</details>

<details>
<summary><b>3. No voice, black screen, stutter, or crash in-game?</b></summary>

1. If the UI still responds, open **`≡` → `运行诊断` (Runtime Diagnostics)** in-game (or **`诊断`** on the launcher) and take a screenshot.
2. Open a **[new Issue](../../issues/new/choose)** with your **phone model, Android version, APK version, chapter, reproduction steps**, and screenshot.

</details>

---

## 📁 Documentation, Build & Changelog

- **Changelog**: Full milestone history (`P1 → P2.15`) in [`CHANGELOG.md`](CHANGELOG.md) (Chinese).
- **Offline Build & Test Guide**: Toolchain requirements, packaging, and signing instructions in [`docs/BUILD.md`](docs/BUILD.md) (Chinese).
- **Archived Engineering Records**: Historical handoff notes, technical audits, and signed APK verification reports in [`docs/archive/`](docs/archive/) and [`reports/`](reports/).

<details>
<summary><b>Repository Layout & Unit Tests (For Developers)</b></summary>

```text
.
├── android/          # Android Java sources, Manifest, launcher icons & backgrounds
├── runtime/mg/       # C++ MGSC interpreter core, scene state machine, saves & tests
├── profiles/         # Ep01–Ep08 opcode tables and validation profiles
├── tools/            # Build, packaging, and offline post-signing verification scripts
├── tests/            # Python unit tests, JNI host tests, geometry & perf regressions
├── reports/          # Offline APK verification reports and compatibility notes
├── docs/             # Build guide (BUILD.md), images (images/), and archive (archive/)
├── .github/          # Bug report Issue template
├── CMakeLists.txt    # Host C++ test build entry point
├── CHANGELOG.md      # Release changelog
└── LICENSE           # GPL-2.0 license
```

Run Python packaging contract and static unit tests (48 tests):

```powershell
python -I -B -X utf8 -m unittest discover -s tests -p "test_*.py"
```

</details>

---

## ⚖️ License & Copyright

- **Launcher Original Assets**: The adaptive app icon and all 8 launcher chapter backgrounds are **AI-generated original artwork** containing no extracted assets from the original game.
- **Open-Source License**: Runtime source code extends and rewrites [VN Player](https://github.com/abdurrahmakar-png/vn-player) (`v0.4.1`, `engines/mg`) and is licensed under the **GNU General Public License v2.0 (GPL-2.0)** — see [LICENSE](LICENSE).
- **Game Copyright**: All *Higurashi When They Cry* scripts, sprites, backgrounds, music, voices, and opening videos belong to **07th Expansion** and respective patch creators (MangaGamer, 07th-Mod, YCX, 雪原, etc.) and are **not included in this repository or its APK releases**.
