# ChessCam for Android

A native Android app that records a game played on a real board through the phone's camera, and exports it as PGN
(share, save to a file, or open in Lichess). It reads the board with ChessCam's model and tracks moves with a Kotlin
port of [`@chesscam/recorder`](https://github.com/Pbatch/ChessCamRecorder), so it reads games as the web app does,
without the browser's overhead. Everything runs on the phone; the only network request is a Lichess export the user
asks for.

How it is built, and why, is in [ARCHITECTURE.md](ARCHITECTURE.md).

## Credits and licences

ChessCam was created by Peter Batchelor ([Pbatch](https://github.com/Pbatch)) with the ChessCam contributors.

- This app is part of ChessCam and, like it, licensed under the GNU Affero General Public License 3.0
  ([LICENSE.md](../LICENSE.md)).
- The move tracking, board fitting and chess rules in `core/` are ported from `@chesscam/recorder` 0.4.2 (MIT,
  © 2026 ChessCam); each ported file names its source.
- The piece model, `chessq-chesscam-mnv4m-320-v3-fp16.tflite` (weights © 2026 Joël Seytre), is licensed under the
  [PolyForm Noncommercial License 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0), so **the app may
  only be used for non-commercial purposes**. It is not in this repository: the build downloads the version pinned in
  [`src/model.json`](../src/model.json), checks its SHA-256, and ships it with its licence and notice.
- LiteRT, CameraX, Jetpack Compose and the other AndroidX libraries are Apache-2.0.

The app's About screen shows all of these, their full licence texts, and a link to the source code.

## Building

Needs JDK 21 and the Android SDK with platform 37, and the network once, to fetch the model.

```sh
cd android
./gradlew :core:test            # the ported logic, on the JVM
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:installDebug     # onto a connected phone
```

`benchmark/` is a developer tool that times the model on a phone; see [`tools/README.md`](../tools/README.md).

## Layout

- `core/`: plain Kotlin, no Android: chess rules, PGN, board fitting, cropping and move tracking.
- `app/`: the Android app: camera and video frames, the model, the screens, saved games and export.
- `benchmark/`: model timing on a phone (not shipped).
