# ChessCam for Android (unofficial)

An unofficial native Android app that records a game played on a real board through the phone's camera, and exports
it as PGN (share, save to a file, or open in Lichess). It reads the board with ChessCam's model and tracks moves with a
Kotlin port of [`@chesscam/recorder`](https://github.com/Pbatch/ChessCamRecorder), so it reads games as the web app
does. The model runs about as fast as in the browser; a native app gains direct control of the camera. Everything
runs on the phone; the only network request is a Lichess export the user asks for.

This app is not made by the ChessCam project. It is based on [ChessCam](https://github.com/Pbatch/ChessCam) and lives
in its own repository, under its own namespace, as ChessCam's maintainer asked.

How it is built, and why, is in [ARCHITECTURE.md](android/ARCHITECTURE.md).

## Move detection

Moves are not read off a difference between two still frames. Each frame the model gives every square a probability
for each of 13 labels (six white pieces, six black, empty), and the tracker
(`android/core/…/vision/BayesianTracker.kt`) keeps a probability for no move, every legal move, and every legal move
with a reply. Each frame weighs them by how well
they explain the squares they change, against the board not changing:

- A move is shown provisionally (marked in the move list) once its share passes 95%, and recorded for good once a
  reply by the other side confirms it; a mate or stalemate is recorded at once. A beam of four histories
  (`BeamTracker.kt`) can still correct a recorded move for 10 seconds, e.g. after a hand made a square look different.
- Only legal moves are weighed, from the rules in `android/core/…/chess` (checked with perft). So whose turn it is, a
  piece's path and blocked squares, pins, moving into check, castling rights and castling out of or through check,
  en passant only straight after the double step, and promotion are the rules', not heuristics. A board no legal move
  (or move and reply) leads to shows nothing, until the board matches the game again: Black moving first, a bishop
  jumping a pawn, a pawn moving back or three squares, a piece taking its own, a piece knocked off the board.
- Castling, en passant and promotion are modelled square by square: castling changes the king's and the rook's
  squares, en passant also empties the taken pawn's square, and a promotion is told apart by the piece on the last
  rank (the queen on a tie). A rook moved first when castling is shown as a rook move, then replaced by the castle.

Changes from `@chesscam/recorder` 0.4.2, which the tracker is otherwise a faithful port of:

- **Illegal castling is not recorded.** A castle the rules forbid (no castling right, in check, through check) was
  recorded as its rook's move (`Rf1`), which is legal on its own, and played for good once the other side replied.
  The tracker now also weighs each such castle, with the king and rook on their own squares and the two squares they
  land on empty, like a move it never shows, so those frames are explained by it and nothing is recorded.
- **Move text stops at the first illegal move.** `makeBoard` skipped a move that isn't legal and played on, which can
  give the next move to the wrong side (`1. e4 Ke2 2. e5` became `1. e4 e5`). A saved game with an illegal move is
  not opened, so carrying it on can't overwrite the moves after it.

Limits: the tracker picks the legal game that best explains the board, so it can't flag a move the rules forbid when
a legal game reaches the same board. Two moves in a row by one side are recorded as a legal game with a move the other
side never made (`1. e4` and `d4`, then `...e5` and `Nf3`, is recorded as `1. e4 e6 2. d4 e5 3. Nf3`); Undo corrects
it. `TrackerTest` and `RulesTest` cover each case above.

## Credits and licences

ChessCam was created by Peter Batchelor ([Pbatch](https://github.com/Pbatch)) with the ChessCam contributors.

- This app is based on ChessCam and, like it, licensed under the GNU Affero General Public License 3.0
  ([LICENSE.md](LICENSE.md)).
- The move tracking, board fitting and chess rules in `android/core/` are ported from `@chesscam/recorder` 0.4.2 (MIT,
  © 2026 ChessCam); each ported file names its source.
- The piece model, `chessq-chesscam-mnv4m-320-v3-fp16.tflite` (weights © 2026 Joël Seytre), is licensed under the
  [PolyForm Noncommercial License 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0), so **the app may
  only be used for non-commercial purposes**. It is not in this repository: the build downloads the version pinned in
  [`model.json`](model.json) (the same pin as ChessCam's web app), checks its SHA-256, and ships it with its licence
  and notice.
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

Release builds are signed with the key named in `~/.gradle/gradle.properties`, outside the repository:

```properties
chesscamAndroid.storeFile=/path/to/chesscam-android-release.p12
chesscamAndroid.storePassword=…
chesscamAndroid.keyAlias=chesscam-android
```

Without it, a release build is signed with the debug key, for testing only: it can't update the app signed with the
release key.

`android/benchmark/` is a developer tool that times the model on a phone; see [`tools/README.md`](tools/README.md).

## Layout

- `android/core/`: plain Kotlin, no Android: chess rules, PGN, board fitting, cropping and move tracking.
- `android/app/`: the Android app: camera and video frames, the model, the screens, saved games and export.
- `android/benchmark/`: model timing on a phone (not shipped).
- `tools/`: model checks (Python) and the parity fixtures from the JS recorder (Node); see
  [`tools/README.md`](tools/README.md).
