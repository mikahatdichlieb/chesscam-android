# ChessCam for Android (unofficial)

[![Licence: AGPL-3.0](https://img.shields.io/badge/licence-AGPL--3.0-blue)](LICENSE.md)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#requirements)
[![Kotlin and Jetpack Compose](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](android/)

Record a chess game played on a real board with your phone's camera, and export it as PGN.

Point the phone at the board and play: the app reads the pieces four times a second with an on-device neural network
and turns what it sees into legal moves. When the game is over, share it, save it as a `.pgn` file or open it in
Lichess. Everything runs on the phone.

> [!NOTE]
> This is an unofficial app, not made by or affiliated with the ChessCam project. It is based on
> [ChessCam](https://github.com/Pbatch/ChessCam) by Peter Batchelor and lives in its own repository, as ChessCam's
> maintainer asked.

## Contents

- [Features](#features)
- [Requirements](#requirements)
- [Installation](#installation)
- [Usage](#usage)
- [How move detection works](#how-move-detection-works)
- [Building](#building)
- [Project structure](#project-structure)
- [Credits and licences](#credits-and-licences)

## Features

- **Live recording.** Finds the board in the camera image by itself and shows each move as it is played. The latest
  move is marked until the reply confirms it.
- **Video analysis.** Reads a game from a video of the board.
- **Only legal moves.** The tracker weighs every legal move and reply, so it never records a move the rules forbid,
  and it can still correct a misread move for 10 seconds.
- **Corrections.** Undo the last move, choose the piece a pawn promoted to, or find the board again after the phone
  moved.
- **Check and mate tones.** A mate ends the game and saves it.
- **Saved games.** The game is saved after every move, so nothing is lost if the app closes, and an unfinished game
  can be continued later.
- **PGN export.** Share, save to a file, or open in Lichess. Each move's time is kept as a `[%emt]` comment.
- **Private.** Camera images never leave the phone. No account, no analytics, no Google Play services. The only
  network request is a Lichess export you ask for.

## Requirements

- Android 8.0 (API level 26) or newer, with a camera.
- The model runs on the GPU where the phone supports it, otherwise on the CPU. Tested on a Pixel 8a, where reading a
  frame takes about 24 ms on the GPU.

## Installation

Download `chesscam-android-<version>.apk` from the [latest release](../../releases/latest), open it on the phone and
allow the installation when Android asks (installing apps from outside the Play Store has to be allowed once for the
browser or file manager you open it with). Updates install over the previous version and keep your games.

To build it yourself instead, see [Building](#building).

## Usage

1. Put the phone where it sees the whole board and stays still, for example on a stand.
2. Open **Record** and tap **Start**. Once the board is found, its outline is drawn over the camera image.
3. Play. Moves appear in the move list as they are made.
4. To correct the game, tap **Undo move** (and take the move back on the board too), **Find board** after the phone
   moved, or pick another piece when a pawn promotes.
5. Tap **Finish** to save the game and open it for export. Past games are under **Games**, a video is read under
   **Video**.

## How move detection works

Moves are not read off a difference between two still frames. For every frame, the model gives each square a
probability for each of 13 labels (six white pieces, six black pieces, empty). The tracker
([`BayesianTracker.kt`](android/core/src/main/kotlin/io/github/mikahatdichlieb/chesscam/vision/BayesianTracker.kt))
keeps a probability for no move, every legal move, and every legal move with a reply, and weighs them by how well they
explain the squares they change.

- **Showing and confirming.** A move is shown as soon as its probability passes 95%, and recorded for good once a
  reply confirms it; a mate or stalemate is recorded at once. A beam of four alternative histories
  ([`BeamTracker.kt`](android/core/src/main/kotlin/io/github/mikahatdichlieb/chesscam/vision/BeamTracker.kt)) can
  still correct a recorded move for 10 seconds, for example after a hand made a square look different.
- **The rules decide.** Only legal moves are weighed, from the chess rules in
  [`android/core`](android/core/src/main/kotlin/io/github/mikahatdichlieb/chesscam/chess) (checked with perft). Whose
  turn it is, blocked paths, pins, moving into check, castling rights and castling out of or through check, en passant
  straight after the double step, and promotion are all enforced by the rules, not by heuristics. A board that no
  legal move leads to (Black moving first, a bishop jumping a pawn, a pawn moving backwards, a piece taking its own, a
  piece knocked off the board) records nothing until the board matches the game again.
- **Special moves.** Castling, en passant and promotion are modelled square by square. A rook moved first when
  castling is shown as a rook move, then replaced by the castle.
- **Illegal castling.** A castle the rules forbid would explain the frames as the rook's move alone, which is legal.
  The tracker also weighs such a castle as a move it never shows, so nothing is recorded.

The tracker is a Kotlin port of [`@chesscam/recorder`](https://github.com/Pbatch/ChessCamRecorder) 0.4.2, checked frame
by frame against the original. Two things differ: the illegal castling above, and move text stops at the first
illegal move instead of playing on, so a saved game with an illegal move is not opened rather than changed.

**Known limit.** The tracker picks the legal game that best explains the board. Two moves in a row by one side
therefore become a legal game with a move the other side never made (`1. e4` and `d4`, then `...e5` and `Nf3`, is
recorded as `1. e4 e6 2. d4 e5 3. Nf3`). **Undo move** corrects it.

More on the design, the measurements and the tests is in [ARCHITECTURE.md](android/ARCHITECTURE.md).

## Building

Requires JDK 21 and the Android SDK with platform 37. The first build downloads the piece model, so it needs the
network once.

```sh
cd android
./gradlew :core:test            # unit and parity tests of the core logic, on the JVM
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:installDebug     # install on a connected phone
```

### Release signing

Release builds are signed with the key named in `~/.gradle/gradle.properties`, outside the repository:

```properties
chesscamAndroid.storeFile=/path/to/chesscam-android-release.p12
chesscamAndroid.storePassword=…
chesscamAndroid.keyAlias=chesscam-android
```

Without these, a release build is signed with the debug key, for testing only: it can't update an app signed with the
release key.

## Project structure

| Path | Contents |
|---|---|
| [`android/core`](android/core) | Plain Kotlin, no Android: chess rules, PGN, board fitting, cropping and move tracking |
| [`android/app`](android/app) | The app: camera and video frames, the model, the screens, saved games and export |
| [`android/benchmark`](android/benchmark) | A developer tool that times the model on a phone (not shipped) |
| [`tools`](tools) | Model checks (Python) and the parity fixtures from the JavaScript recorder (Node); see [`tools/README.md`](tools/README.md) |
| [`model.json`](model.json) | The pinned piece model: its source, version and SHA-256 |

## Credits and licences

ChessCam was created by Peter Batchelor ([Pbatch](https://github.com/Pbatch)) with the ChessCam contributors.

- This app is based on ChessCam and, like it, licensed under the
  [GNU Affero General Public License 3.0](LICENSE.md).
- The move tracking, board fitting and chess rules in `android/core` are ported from `@chesscam/recorder` 0.4.2 (MIT,
  © 2026 ChessCam). Each ported file names its source.
- The piece model, `chessq-chesscam-mnv4m-320-v3-fp16.tflite` (weights © 2026 Joël Seytre), is licensed under the
  [PolyForm Noncommercial License 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0), so **the app may
  only be used for non-commercial purposes**. It is not in this repository: the build downloads the version pinned in
  [`model.json`](model.json), checks its SHA-256, and ships it with its licence and notice.
- LiteRT, CameraX, Jetpack Compose and the other AndroidX libraries are licensed under Apache 2.0.

The app's About screen shows all of these, their full licence texts and a link to this repository. Lichess is named
only as an export target; this app is not affiliated with Lichess.
