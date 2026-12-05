# ChessCam for Android: architecture

A native Android app that records a game played on a real board through the camera and exports it as PGN.
It reuses ChessCam's model and its move tracking, ported from TypeScript to Kotlin, so it reads games the way the
web app does, without the browser's overhead.

Status: Phase 2 done (runtime chosen by measurement, section 4). The app itself is not built yet; the other
estimates here are replaced by measurements in Phase 4.

## 1. What is reused from the web app

The web app's recognition lives in [`@chesscam/recorder`](https://github.com/Pbatch/ChessCamRecorder) 0.4.2 (MIT).
It runs one model, `chessq-chesscam-mnv4m-320-v3-fp16.tflite` (pinned in `src/model.json`), at most 4 times a second:

| Step | Web (`@chesscam/recorder`) | Android |
|---|---|---|
| Frame | `<video>` drawn to a 320×320 canvas, RGBA | CameraX `ImageAnalysis` (YUV_420_888), sampled straight into the model's input buffer |
| Model | LiteRT.js, WASM CPU, in a worker | LiteRT (the renamed TensorFlow Lite runtime), bundled; delegate chosen by benchmark (section 4) |
| Board | `vision/board.ts`: robust homography from the 64 predicted square centres | Ported: `BoardFit.kt` |
| Crop | `vision/autoCrop.ts`: padded, axis-aligned box around the board, moved on drift | Ported: `AutoCrop.kt` |
| Moves | `vision/bayesianTracker.ts` + `vision/beamTracker.ts` over `chess/moves.ts` | Ported: `BayesianTracker.kt`, `BeamTracker.kt`, `MovePairs.kt` |
| Rules | `rules/*` (own FEN/SAN/legal moves) | [chesslib](https://github.com/bhlangonijr/chesslib) (Apache-2.0) behind a small adapter |
| PGN | `game.ts`, `rules/pgn.ts` (`[%emt]` times, Seven Tag Roster) | Ported: `Game.kt`, `Pgn.kt` |

Not ported: play mode (`playTracker.ts`), broadcasts, Stockfish, Lichess OAuth, i18n beyond English (strings are in
resources, so translations can follow), the centroid-based direction (`toDirection`, only used by v1 models that
can't locate the board), and reading a mid-game position (`readPosition`; a later option).

### Why port the tracker instead of the brief's frame-diff scheme

The brief proposed motion detection plus "accept a move seen in N still frames". The recorder's tracker already does
the same job, and has been tuned on replays of 42+ recorded games (39/43 YunkerChess benchmark games perfect with v3):

- Every frame is weighed, not only still ones. A hand over the board makes the touched squares uncertain, so those
  frames carry little evidence for any move; no separate "hand in frame" rule is needed.
- It keeps a probability for no move, every legal move, and every move plus reply. Only legal moves can win, so an
  uncertain read resolves to the most likely legal continuation.
- A move is shown provisionally once its share passes 0.95, and becomes final once a reply confirms it. A beam of 4
  histories lets a misread move (e.g. a knocked-over piece) be corrected a few seconds later.
- Castling, en passant and promotion are modelled square by square (`MovePairs`); promotions are grouped, with the
  queen on a tie.

A motion gate (skip inference while the picture changes a lot) is kept as an optional CPU saver only. It changes
which frames the tracker sees, so it ships only if replays show no loss of accuracy (section 7).

### Why not a separate corner model or a rectified crop

There is no corner model any more: the same pass that reads the pieces predicts each square's centre, and the
homography is fitted to those. The model is trained on padded, axis-aligned perspective crops (and random quarter
turns), not on top-down warped boards, so the Android app crops exactly as the web app does and never warps.
The crop is cached and only moved when the board drifts, as `AutoCrop` already does.

## 2. Modules and packages

```
android/
  settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml    Gradle Kotlin DSL, versions pinned in one file
  core/   pure Kotlin/JVM library: no Android dependency, fast JVM unit tests
    chess/    ChessRules (chesslib adapter), MovePairs, Game, Pgn
    vision/   BoardFit, AutoCrop, BayesianTracker, BeamTracker, Replay, FrameSampler, ModelOutputs
  app/    Android application
    camera/   CameraX setup, live frame source, video file frame source (MediaExtractor + MediaCodec)
    vision/   PieceModel (LiteRT interpreter + delegate fallback), Recorder (frame loop, clock, rate cap)
    ui/       Compose screens: record, games list, game detail/export, analyze video, debug, about
    data/     GameStore (PGN files), LichessClient (export only)
  benchmark/  developer tool: times the model per accelerator on a phone (tools/README.md); not shipped
tools/    Python model checks and benchmarks (Phase 2); Node script that writes parity fixtures from the JS recorder
```

`core` mirrors the recorder's file names, so a later change upstream can be found and ported file by file. Each
ported file starts with a header naming its source file and version.

## 3. Frame pipeline

```
CameraX ImageAnalysis (YUV_420_888, STRATEGY_KEEP_ONLY_LATEST, single background executor)
  -> rate cap: run when 250 ms have passed since the last run started (4 fps, as the web app)
  -> FrameSampler: crop + resize + YUV->RGBA in one pass, written into the model's reused input ByteBuffer
  -> PieceModel.run: probs (64x13), positions (64x3), told apart by element count, into reused output buffers
  -> BoardFit + AutoCrop: use this read? move the crop?
  -> BeamTracker.update(probs, clockMs, game) -> new game? -> StateFlow -> UI + autosave
```

- **No bitmaps in the hot path.** `FrameSampler` reads the Y, U and V planes (with their row and pixel strides) and
  computes only the 320×320 output pixels, writing them into one direct `ByteBuffer` allocated once. Area-averaged
  sampling matches the web's high-quality canvas downscale; Phase 2 checks the model's outputs against a reference
  resize of the same frames.
- **Coordinates.** All geometry (fit, crop, padding above the board) is in upright image coordinates, as the web
  app's video is. The sampler maps upright coordinates to the sensor buffer with `ImageProxy.imageInfo.rotationDegrees`.
  This matters: `AutoCrop` pads the top of the board more than the bottom, so "top" must be the picture's top.
- **Outside the frame** the crop is filled with black, as in training.
- **Video files** ("Analyze video") use the same sampler: `MediaCodec` decodes into an `ImageReader` (YUV_420_888),
  every frame at least 250 ms of video time after the last one analysed is read, and the tracker's clock is the
  presentation timestamp, as the web app's upload mode does. It runs as fast as the device allows, not in real time.
- **Clock.** The tracker runs on a clock that stops while recording is paused (as the recorder's `playClock`), so a
  pause neither counts as evidence time nor uses up the time a move can still be corrected in.
- **No allocation per frame** in the sampler, model call or board fit; the tracker's per-position move pairs are
  cached by position, as in the recorder.

### Estimated time per frame (to be measured in Phase 4)

| Step | Estimate | Basis |
|---|---|---|
| Sample YUV -> 320×320 RGBA | 1-3 ms | 102,400 output pixels, simple loop |
| Inference | 24 ms GPU, 34-55 ms CPU | Measured in Phase 2 on a Pixel 8a (see section 4) |
| Board fit (10 reweighting rounds, 9×9 eigenproblem) | < 1 ms | 64 points |
| Tracker | < 2 ms per frame, 5-20 ms once per new position | ~1,000-1,500 move pairs, a few squares each |

Inference dominates, so the rest stays in Kotlin. Rust (or C++) is only considered if the debug screen shows a
non-inference step above 10% of the frame time on a target device.

## 4. Inference runtime

**Decision (Phase 2): LiteRT 2's `CompiledModel` with the published FP16 model, unchanged: GPU first, CPU (XNNPACK)
as the fallback. No quantized model.** Measurements and method are in [`tools/README.md`](../tools/README.md); in
short, on a Pixel 8a (Tensor G3), per frame including input and output copies:

| | GPU (FP16) | CPU, 4 threads | CPU, 1 thread |
|---|---:|---:|---:|
| FP16 model, as published | 24 ms | 34-55 ms | 95 ms |
| Dynamic-range INT8 | doesn't compile | 21 ms | 31 ms |
| Agreement with the web app's results (ChessQ Test, 3,200 squares) | 99.97% | 100% | 100% |
| Dynamic-range INT8's agreement | | 99.0% | |

- **GPU first.** The whole model runs on the GPU (no CPU fallback needed for any op), in 5.7 ms of GPU time; the rest
  is copying in and out. Its FP16 arithmetic changes one square in 3,200. It leaves the CPU free for the camera, the
  tracker and the UI, which matters most on phones with few fast cores.
- **First start.** Compiling the GPU programs takes about 10 s once; they are cached in the app's files (LiteRT's
  `serializationDir` and `modelCacheKey`), after which loading takes 0.1 s. The app compiles them in the background at
  first launch and shows that it is preparing.
- **CPU fallback** if the GPU fails to load or gives non-finite outputs on a warm-up run: XNNPACK, 4 threads, with
  its packed weights cached. It gives exactly the web app's results. At 4 frames a second each frame may take 250 ms;
  even four small Cortex-A510 cores take 148 ms.
- **No INT8.** Dynamic-range INT8 is faster on the CPU but changes about 1% of squares and moves square centres by
  2.4 px; the tracker's settings were tuned on the FP16 model's outputs, and the GPU can't run it. Static INT8 is less
  accurate still. It would also mean shipping a modified model rather than the published one. Worth revisiting only
  for phones without a usable GPU that miss 4 frames a second.
- **Not used:** ONNX Runtime (needs a conversion, and can't beat 24 ms by enough to matter at 4 frames a second),
  NNAPI (deprecated, not offered by LiteRT 2), NPUs (need a model compiled for each chip, and the copies, not the
  arithmetic, are most of the time).
- **Input size** stays 320×320: the model doesn't run at 256×256, and the model card says it only works well at 320.
- The runtime is bundled (`com.google.ai.edge.litert:litert` and `litert-gpu`), not taken from Google Play services,
  so the app works without them and makes no network calls of its own. The GPU accelerator needs
  `<uses-native-library>` entries for the vendor's OpenCL library.
- LiteRT 2.4 is built with Kotlin 2.4, newer than AGP's built-in Kotlin, so the project pins Kotlin 2.4.

The Pixel 8a is at the fast end of mid-range. Phase 4 repeats the run on the debug screen, sustained for minutes,
and on a slower phone if one is available.

## 5. Chess rules and PGN

- chesslib gives legal moves, SAN, FEN and position cloning. A thin adapter (`ChessRules`) presents them as the
  tracker needs them: castling as the king's two-square move, en passant's captured square, promotions listed queen
  first (the tracker picks the earliest move on a tie).
- PGN is written by a port of the recorder's `makePgn`/`writePgn`, so the Android and web apps export the same text:
  Seven Tag Roster, `SetUp`/`FEN` for other starts, and each move's time as `[%emt]`.
- If chesslib disagrees with the recorder's rules on any parity fixture (section 7) and can't be wrapped around it,
  the fallback is porting the recorder's own `rules/*` (MIT, ~670 lines).

## 6. App

### Screens

- **Record.** Camera preview with the fitted board drawn over it (corners labelled a8/h8/h1/a1), the move list
  (provisional move marked), and buttons: Start/Pause, Undo move, Recalibrate board, Finish & export.
  - Undo removes the last move from the game; the tracker restarts from the shorter game, as with the web app's
    takeback, so the move must also be taken back on the board.
  - Recalibrate forgets the crop and looks for the board in the whole frame again.
  - Promotion: when a promotion is played, a non-blocking chooser shows the detected piece (queen by default);
    choosing another replaces the move.
  - The screen stays on while recording.
- **Games.** Past games, newest first; open one to export it again, or continue an unfinished one (e.g. after the
  app was killed during a phone call).
- **Analyze video.** Pick a video, see progress and the moves as they are found, then export.
- **Debug.** FPS, time per step (sample, inference, fit, tracker), active delegate and thread count, thermal status.
- **About.** Credits, licences and a link to the source code (section 8).

### Storage

Plain PGN files in app-private storage (`files/games/<start time>.pgn`), rewritten after every move, so a crash
loses nothing. The list reads their tags. No database: the PGN is already the export format, and nothing else needs
querying.

### Export

- Share sheet: the PGN as text and as a `.pgn` file through a `FileProvider`.
- Save to a file: the Storage Access Framework's "create document", so no storage permission is needed.
- Open in Lichess: `POST https://lichess.org/api/import` (no login), then open the returned URL in the browser.
- Optional personal API token (entered in settings, kept in app-private storage, never sent anywhere but
  lichess.org): import into one of the user's studies, as the web app does.
- These are the app's only network requests, each started by a tap. `INTERNET` is the only network permission.

## 7. Testing and measurement

- **Parity fixtures.** `tools/` runs the official JS recorder (Node) on sequences of model outputs and writes the
  inputs and its results (games shown, moves and times) to small JSON files in `core/src/test/resources`. Kotlin
  tests replay the same inputs and must produce the same games. Fixtures committed to the repo are synthetic
  (generated probabilities), so they carry no dataset licence.
- **Ported unit tests.** The recorder's own vitest suites (trackers, board fit, auto crop, move pairs, game) are
  ported alongside the code.
- **Move inference cases** required by the brief: captures, castling both sides, en passant, promotion (queen and
  under-promotion), a hand over the board, a piece knocked over and put back.
- **Replays of real games** (videos with known PGN) score accuracy and latency: moves right, corrections needed,
  and time from the last frame with a hand to the move being shown. Target: under 1 s, no crash over a full game.
- **Debug screen** for on-device numbers (section 6).

## 8. Licences

The goal is a pull request to [Pbatch/ChessCam](https://github.com/Pbatch/ChessCam), so every part must be
distributable inside an AGPL-3.0 project:

| Part | Licence | How it is handled |
|---|---|---|
| Android app code (new) | AGPL-3.0-only | Same as the repo (`LICENSE.md`); no new licence file |
| Code ported from `@chesscam/recorder` | MIT, © 2026 ChessCam | MIT is compatible with AGPL-3.0. Each ported file names its source; the MIT notice ships in the app's licences screen and in `android/THIRD_PARTY_NOTICES.md` |
| Model weights `chessq-chesscam-*.tflite` | PolyForm Noncommercial 1.0.0, © 2026 Joël Seytre | **Not committed.** A Gradle task downloads the file named in `src/model.json` (same pinned commit and SHA-256 as the web build) with its `LICENSE` and `NOTICE`, into build-generated assets. The APK ships all three, the About screen shows the licence and its "Required Notice" lines, and the README states that the model limits the app to non-commercial use. The model is a separate work loaded at runtime, as on the website |
| LiteRT, CameraX, Jetpack Compose, AndroidX | Apache-2.0 | Compatible with AGPL-3.0 (via GPLv3); listed with their notices in the licences screen |
| chesslib | Apache-2.0 | Same |
| cburnett piece images (only if a board diagram is shown) | GPLv2+ | Compatible; attributed as in `src/vendor/cburnettPieces.ts` |
| Test footage (YunkerChess test split, ChessFlow) | CC BY-NC 4.0 | Downloaded by `tools/` for local checks only; never committed or shipped |

Also:

- About screen and `android/README.md` credit Peter Batchelor (Pbatch) and the ChessCam contributors, and the model's
  authors; About links to the source code, as AGPL-3.0 asks of anyone conveying the app.
- No Google Play services dependency, no analytics or crash reporting.
- "Lichess" is used only to name the export target; no Lichess logo.
- `applicationId` is a placeholder until the maintainer picks one (the web app's TWA uses `com.camerachess.www.twa`).

## 9. Build

- minSdk 26, compileSdk/targetSdk 36, Gradle Kotlin DSL, versions in `gradle/libs.versions.toml`.
- ABIs: arm64-v8a and armeabi-v7a (x86_64 only for the emulator), so the APK is about 35-40 MB, 24 MB of it model.
- The build needs the network once, to fetch the model (cached afterwards), as `npm start` does for the web app.
- `android/` and `tools/` don't touch the web app's build: `tsconfig.json`, Vitest and `npm run lint` only look at
  `src/`. Biome's config itself includes everything, so the Node script in `tools/` follows the repo's Biome rules.

## 10. Open points

- Test phone: a Pixel 8a (Tensor G3). A slower phone would make Phase 4's numbers more telling.
- There are no recordings of games with their PGN yet, so the tracker's port is checked against the JS recorder on
  generated inputs, and the end-to-end target (move shown within 1 s) is checked by playing games live in Phase 4.
  One or two recorded games, with their PGN, would allow replay tests.
- Upstream's `CONTRIBUTING.md` asks for an issue before a pull request; opening one early lets the maintainer weigh
  in on `android/` living in this repo versus a repo of its own.
