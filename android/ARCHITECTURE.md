# ChessCam for Android: architecture

A native Android app that records a game played on a real board through the camera and exports it as PGN.
It reuses ChessCam's model and its move tracking, ported from TypeScript to Kotlin, so it reads games the way the
web app does. The model runs about as fast as in the browser; a native app gains direct control of the camera.

The port is checked frame by frame against the published JS recorder (section 7), the app has a
debug overlay, and section 3 has the time each step takes on a phone. Section 6 says what the app does and doesn't do.

## 1. What is reused from the web app

The web app's recognition lives in [`@chesscam/recorder`](https://github.com/Pbatch/ChessCamRecorder) 0.4.2 (MIT).
It runs one model, `chessq-chesscam-mnv4m-320-v3-fp16.tflite` (pinned in `model.json`, the same pin as the web
app's), at most 4 times a second:

| Step | Web (`@chesscam/recorder`) | Android |
|---|---|---|
| Frame | `<video>` drawn to a 320×320 canvas, RGBA | CameraX `ImageAnalysis` (YUV_420_888), sampled straight into the model's input buffer |
| Model | LiteRT.js, WASM CPU, in a worker | LiteRT (the renamed TensorFlow Lite runtime), bundled; delegate chosen by benchmark (section 4) |
| Board | `vision/board.ts`: robust homography from the 64 predicted square centres | Ported: `BoardFit.kt` |
| Crop | `vision/autoCrop.ts`: padded, axis-aligned box around the board, moved on drift | Ported: `AutoCrop.kt` |
| Moves | `vision/bayesianTracker.ts` + `vision/beamTracker.ts` over `chess/moves.ts` | Ported: `BayesianTracker.kt`, `BeamTracker.kt`, `MovePairs.kt` |
| Rules | `rules/*` (own FEN/SAN/legal moves) | Ported: `Board.kt`, `Position.kt`, `San.kt` (section 5) |
| PGN | `game.ts`, `rules/pgn.ts` (`[%emt]` times, Seven Tag Roster) | Ported: `Game.kt`, `Pgn.kt` |

Not ported: play mode (`playTracker.ts`), broadcasts, Stockfish, Lichess OAuth, i18n beyond English (strings are in
resources, so translations can follow), the centroid-based direction (`toDirection`, only used by v1 models that
can't locate the board), and reading a mid-game position (`readPosition`): a game starts
from the start position or a saved game.

### Why port the tracker instead of a frame-diff scheme

A simpler scheme would detect motion and accept a move seen in N still frames. The recorder's tracker already does
the same job, and has been tuned on replays of 42+ recorded games (39/43 YunkerChess benchmark games perfect with v3):

- Every frame is weighed, not only still ones. A hand over the board makes the touched squares uncertain, so those
  frames carry little evidence for any move; no separate "hand in frame" rule is needed.
- It keeps a probability for no move, every legal move, and every move plus reply. Only legal moves can win, so an
  uncertain read resolves to the most likely legal continuation.
- A move is shown provisionally once its share passes 0.95, and becomes final once a reply confirms it. A beam of 4
  histories lets a misread move (e.g. a knocked-over piece) be corrected a few seconds later.
- Castling, en passant and promotion are modelled square by square (`MovePairs`); promotions are grouped, with the
  queen on a tie.
- Android additions: a castle the rules forbid is weighed like a move but never shown (`illegalCastles`), so it isn't
  recorded as its rook's legal move, and `makeBoard` stops at the first illegal move instead of playing on. The
  [README](../README.md#move-detection) lists what is rejected and the limits.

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
    chess/    Board, Position, San, Pgn (rules/*), GameBoard, MovePairs (chess/*), Game, Constants
    vision/   Model (output meaning), BoardFit, AutoCrop, BayesianTracker, BeamTracker,
              Recorder (recorder.ts's per-frame logic: crop, propose, track, time; rate cap and pause clock)
  app/    Android application
    camera/   CameraPreview (CameraX preview + analysis), VideoFrames (MediaExtractor + MediaCodec)
    vision/   FrameSampler (YUV -> 320x320 RGBA), PieceModel (LiteRT, GPU with CPU fallback)
    ui/       AppViewModel, Compose screens: record, games, game (export), video, about
    data/     GameStore (PGN files), Lichess (import, the only network call)
  benchmark/  developer tool: times the model per accelerator on a phone (tools/README.md); not shipped
tools/    Python model checks and benchmarks; Node script that writes parity fixtures from the JS recorder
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

- **No bitmaps in the hot path.** `FrameSampler` copies the Y, U and V planes into reused arrays (reading them byte by
  byte from their `ByteBuffer`s took 66 ms a frame), then, with their row and pixel strides, computes only the 320×320
  output pixels into one array allocated once. Area-averaged
  sampling matches the web's high-quality canvas downscale; the checks in `tools/` compare the model's outputs against
  a reference resize of the same frames.
- **Coordinates.** All geometry (fit, crop, padding above the board) is in upright image coordinates, as the web
  app's video is. The sampler maps upright coordinates to the sensor buffer with `ImageProxy.imageInfo.rotationDegrees`.
  This matters: `AutoCrop` pads the top of the board more than the bottom, so "top" must be the picture's top.
- **Outside the frame** the crop is filled with black, as in training.
- **Video files** (the Video screen) use the same sampler: `MediaCodec` decodes into an `ImageReader` (YUV_420_888),
  every frame at least 250 ms of video time after the last one analysed is read, and the tracker's clock is the
  presentation timestamp, as the web app's upload mode does. It runs as fast as the device allows, not in real time.
- **Clock.** The tracker runs on a clock that stops while recording is paused (as the recorder's `playClock`), so a
  pause neither counts as evidence time nor uses up the time a move can still be corrected in.
- **Buffers reused** for the model's input and outputs; the board fit and tracker allocate small arrays each frame,
  as the recorder does, which at 4 frames a second is little for the garbage collector: about one collection every
  10 s, none of them pausing the vision thread, with the heap between 7 and 17 MB.
  The tracker's per-position move pairs are cached by position, as in the recorder.
- **Colours.** Camera frames are full-range BT.601; video frames use the stream's colour tags (limited-range BT.709
  for HD video that has none). The sampler averages in YUV and converts once per output pixel, which is the same as
  converting first, as the conversion is linear.

### Time per frame

Measured with the debug overlay on a Pixel 8a, release build, recording from the camera (1280×720) for 5 minutes,
the phone charging and still busy after a system update (load average 5). Medians, with the slowest frame of each
10 s in brackets:

| Step | Measured | Estimated before |
|---|---|---|
| Sample YUV -> 320×320 RGBA, whole frame | 16 ms (22-69) | 1-3 ms |
| Model on the GPU, with copies in and out | 44 ms (47-49) | 24 ms |
| Board fit (10 reweighting rounds, 9×9 eigenproblem) | 1.2 ms (3-5) | < 1 ms |
| Whole frame | 62 ms (68-115) | |

- **4.0 frames a second** throughout, the cap; thermal status "none" the whole time, the battery at 34 °C.
- **The model** takes twice the 24 ms the benchmark measured: there it ran back to back, here once every 250 ms, so the
  GPU likely clocks down in between (and the phone was busy). It is still far inside the 250 ms a frame has.
- **The sampler** was 66 ms before it copied the planes (282 ms in a debug build); a crop of the board takes fewer
  samples than the whole frame. It could be cut further (chroma read once per 2×2 pixels, fewer samples), but at 6% of
  one core it isn't worth the risk to its exactness.
- **The tracker** wasn't measured on the phone, as no board was in view; it runs only on frames with a fitted board.
  Replaying the six parity games on a desktop JVM, an update takes 0.07 ms (median), 0.7 ms (99th percentile) and
  3.3 ms at most, when a move is played and the next position's moves and replies are worked out; a phone's core is
  a few times slower.
- **No step outside the model** is above 10% of the frame time except the sampler, which doesn't call for Rust or C++.

## 4. Inference runtime

**Decision: LiteRT 2's `CompiledModel` with the published FP16 model, unchanged: GPU first, CPU (XNNPACK)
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
  so the app works without them and makes no network calls of its own. LiteRT 2.4.1 asks for Play's AI pack delivery
  (`com.google.android.play:ai-delivery`), which brings Play services client libraries, WorkManager and Room; only
  its `AiPackModelProvider` uses it, for models downloaded from Play, so the build leaves it out. The GPU accelerator needs
  `<uses-native-library>` entries for the vendor's OpenCL library.
- LiteRT 2.4 is built with Kotlin 2.4, newer than AGP's built-in Kotlin, so the project pins Kotlin 2.4.

The Pixel 8a is at the fast end of mid-range; section 3 has the app's own numbers on it. No slower phone was at hand.

## 5. Chess rules and PGN

- The recorder's own rules (`rules/*`, MIT, about 670 lines) are ported, not wrapped around chesslib as first
  planned: chesslib is only published on JitPack, not Maven Central, and the port gives exactly the recorder's move
  order and SAN, which the tracker depends on (it picks the earliest move on a tie, and tells moves apart by SAN).
  Perft on four standard positions checks the move generation.
- PGN is written by a port of the recorder's `makePgn`/`writePgn`, so the Android and web apps export the same text:
  Seven Tag Roster, `SetUp`/`FEN` for other starts, and each move's time as `[%emt]`.

## 6. App

### Screens

- **Record.** Camera preview with the fitted board drawn over it (corners labelled a8/h8/h1/a1), the move list
  (provisional move marked), and buttons: Start/Pause, Undo move, Find board, Finish.
  - Undo removes the last move from the game; the tracker restarts from the shorter game, as with the web app's
    takeback, so the move must also be taken back on the board.
  - Find board forgets the crop and looks for the board in the whole frame again.
  - Promotion: when a promotion is played, a non-blocking chooser shows the detected piece (queen by default);
    choosing another replaces the move.
  - The screen stays on while recording.
  - A check sounds a short tone and a mate three, with the phone's own tones (`ToneGenerator`, media volume), so no
    sound files are shipped. A move sounds once, when the board shows it, not again when a later move is taken back.
  - A mate ends the game: it is saved and opened for export, as with Finish. The tracker plays a mate for good at
    once (no reply can confirm it), so a misread mate ends the game too; it can be continued from Games and the move
    undone.
- **Games.** Past games, newest first; open one to export it again, or continue an unfinished one (e.g. after the
  app was killed during a phone call).
- **Video.** Pick a video, see progress and the moves as they are found, then export.
- **Debug overlay.** Over the camera on the Record screen, switched on in About (another screen would close the
  camera and pause recording): frames read a second, reads per frame, histories kept, each step's median and slowest
  time over the last 10 s (sample, model, fit, tracker, whole frame), GPU or CPU and its threads, thermal status, heap
  and the garbage collector's runs and pauses. The same summary goes to the log every 10 s while frames are read
  (`adb logcat -s ChessCamStats`), from the camera or a video.
- **About.** Credits, licences and a link to the source code (section 8).

### What is left out

- Importing into a Lichess study with a personal token: only the anonymous import is built.
- Recording pauses when the camera closes: when the app goes to the background, another screen opens or the phone
  turns. Start carries on with the same game.
- Reading a video uses the same thread as the camera, so live recording waits until the video is read.

### Storage

Plain PGN files in app-private storage (`files/games/<start time>.pgn`), rewritten after every move, so a crash
loses nothing. The list reads their tags. No database: the PGN is already the export format, and nothing else needs
querying.

### Export

- Share sheet: the PGN as text and as a `.pgn` file through a `FileProvider`.
- Save to a file: the Storage Access Framework's "create document", so no storage permission is needed.
- Open in Lichess: `POST https://lichess.org/api/import` (no login), then open the returned URL in the browser.
- These are the app's only network requests, each started by a tap. `INTERNET` is the only network permission.

## 7. Testing and measurement

- **Parity fixtures** (`ParityTest`). `tools/recorder_fixtures.mjs` runs the published JS recorder (Node) on generated
  model outputs and writes the inputs and its results to text files in `core/src/test/resources/parity` (230 KB); the
  Kotlin port replays them and must show the same games, with the same move times, on the same frames, and crop the
  same way. Six games cover captures, castling on both sides, en passant by both sides, promotion
  with a capture and an under-promotion (from a set-up position), hands over the board, two knocked-over pieces, checks
  to mate, and two takebacks. Each move is played as a camera would see it: a hand over the squares, the piece lifted,
  then put down, with some squares read unsurely or confused with another piece, and now and then a frame missed. The
  crop follows a board found from a proposed crop, drifting, moving, hidden by hands, taken away for longer than
  `LOST_MS` and found again. JS and the JVM round `exp`, `log`, `pow` and `hypot` differently in the last bit, which
  decides two things the tests leave out: whether the beam keeps a history whose share is within rounding of zero,
  and the corners of a fit to a frame with no board in it (ill-conditioned). Changing one tracker or crop constant
  fails four of the seven tests, where the older tests miss it.
- **The recorder's own tests** (vitest) are not in the npm package, so they are not ported; the fixtures check the same
  code against the original instead. `RulesTest` (perft, SAN, PGN), `BoardFitTest` and `TrackerTest` remain.
- **Replays of real games** (videos with known PGN) score accuracy and latency: moves right, corrections needed,
  and time from the last frame with a hand to the move being shown. Target: under 1 s, no crash over a full game.
- **Debug screen** for on-device numbers (section 6).

## 8. Licences

At the ChessCam maintainer's request the app lives in its own repository, under its own namespace, and is not an
official ChessCam app. It is based on [ChessCam](https://github.com/Pbatch/ChessCam) (AGPL-3.0), so every part must
be distributable inside an AGPL-3.0 project:

| Part | Licence | How it is handled |
|---|---|---|
| Android app code (new) | AGPL-3.0-only | Same as the repo (`LICENSE.md`), which the build copies into the app for the About screen |
| Code ported from `@chesscam/recorder` | MIT, © 2026 ChessCam | MIT is compatible with AGPL-3.0. Each ported file names its source; the MIT notice is in `app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt`, shown on the About screen |
| Model weights `chessq-chesscam-*.tflite` | PolyForm Noncommercial 1.0.0, © 2026 Joël Seytre | **Not committed.** A Gradle task downloads the file named in `model.json` (same pinned commit and SHA-256 as the web build) with its `LICENSE` and `NOTICE`, into build-generated assets. The APK ships all three, the About screen shows the licence and its "Required Notice" lines, and the README states that the model limits the app to non-commercial use. The model is a separate work loaded at runtime, as on the website |
| LiteRT, CameraX, Jetpack Compose, AndroidX | Apache-2.0 | Compatible with AGPL-3.0 (via GPLv3); listed with their notices in the licences screen |
| Libraries built into LiteRT's native code (XNNPACK, cpuinfo, pthreadpool, FP16, Eigen, Ooura's FFT and others) | BSD, MIT, MPL-2.0, Apache-2.0 | LiteRT's own `THIRD_PARTY_NOTICE.txt` ships in the app as `licenses/LITERT_THIRD_PARTY_NOTICE.txt`, named on the About screen |
| cburnett piece images (only if a board diagram is shown) | GPLv2+ | Compatible; attributed as in ChessCam's `src/vendor/cburnettPieces.ts` |
| Test footage (YunkerChess test split, ChessFlow) | CC BY-NC 4.0 | Downloaded by `tools/` for local checks only; never committed or shipped |

Also:

- About screen and the README credit Peter Batchelor (Pbatch) and the ChessCam contributors, and the model's
  authors; About links to the source code, as AGPL-3.0 asks of anyone conveying the app.
- No Google Play services dependency (LiteRT's optional one is left out, section 4), no analytics or crash
  reporting.
- "Lichess" is used only to name the export target; no Lichess logo.
- `applicationId` and the Kotlin packages are `io.github.mikahatdichlieb.chesscam`, as ChessCam's maintainer asked for
  the app's own namespace, and the app is named "ChessCam for Android (unofficial)".

## 9. Build

- minSdk 26, targetSdk 36, compileSdk 37 (the current AndroidX libraries ask for it), Gradle Kotlin DSL, versions in
  `gradle/libs.versions.toml`. Compose is held at 1.12 (BOM 2026.09.00), as 1.13 needs the 37.1 SDK.
- ABIs: arm64-v8a and armeabi-v7a (x86_64 too in debug builds, for the emulator). The release APK, shrunk by R8, is
  42 MB, 24 MB of it model. R8 uses Android's default rules (`proguard-android-optimize.txt`, which keeps the names of
  native methods that LiteRT's JNI looks up) and `app/proguard-rules.pro`.
- Time is measured on release builds: a debug build runs the sampler about 4 times slower.
- The build needs the network once, to fetch the model (cached afterwards), as `npm start` does for the web app.

## 10. Known limits

- Test phone: a Pixel 8a (Tensor G3) only. A slower phone, and the CPU path on it, are untested.
- There are no recordings of games with their PGN yet, so the tracker's port is checked against the JS recorder on
  generated inputs. On those the recorder shows a move a median 250 ms (90% within 500 ms) after the hand leaves the
  board. Live games on a real board record well on the phone. One or two recorded games, with their PGN, would allow
  replay tests.
- The model's licence is moving to MIT, ChessCam's maintainer says. Once the pinned model is MIT, the non-commercial
  notice in the README, the About screen and this section can go.
