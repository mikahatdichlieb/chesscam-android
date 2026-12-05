// Writes the parity fixtures for the Android port (android/core/src/test/resources/parity): runs the published
// @chesscam/recorder, as `npm ci` installs it, on generated model outputs and records what it gives, so the Kotlin port
// is checked against the original frame by frame (ParityTest.kt). The inputs are generated, so the fixtures carry no
// dataset licence. Run with `node tools/recorder_fixtures.mjs` after updating the recorder, then port what changed.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { BeamTracker, GameBoard, START_FEN } from "@chesscam/recorder";

const recorderDist = path.dirname(fileURLToPath(import.meta.resolve("@chesscam/recorder")));
// Not exported by the package, so loaded by path
const load = (file) => import(pathToFileURL(path.join(recorderDist, file)).href);
const { fitBoard, project } = await load("vision/board.js");
const { AutoCrop } = await load("vision/autoCrop.js");
const { toUpdate } = await load("vision/model.js");
const { version } = JSON.parse(fs.readFileSync(path.join(recorderDist, "../package.json"), "utf8"));

const out = path.resolve(import.meta.dirname, "../android/core/src/test/resources/parity");

// mulberry32: the same frames on every run
const random = (seed) => () => {
  seed = (seed + 0x6d2b79f5) | 0;
  let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
};
const between = (rand, low, high) => low + Math.floor(rand() * (high - low + 1));
const pick = (rand, items) => items[Math.floor(rand() * items.length)];

// A frame is one token per square, in the model's order (a8..h1): its most likely class, then optionally its
// probability in hundredths (0.95 if left out), then optionally "/", a second class and its probability. The other
// classes share what is left equally. ParityTest.kt decodes them the same way.
const CLASSES = ".PNBRQKpnbrqk";
const TOKEN = /([.PNBRQKpnbrqk])(\d\d)?(?:\/([.PNBRQKpnbrqk])(\d\d))?/g;
const decode = (frame) => {
  const probs = new Float32Array(64 * 13);
  const tokens = [...frame.matchAll(TOKEN)];
  if (tokens.length !== 64) {
    throw new Error(`A frame has ${tokens.length} squares`);
  }
  tokens.forEach(([, c1, d1, c2, d2], i) => {
    const p1 = (d1 === undefined) ? 0.95 : Number(d1) / 100;
    const p2 = (c2 === undefined) ? 0 : Number(d2) / 100;
    const rest = (1 - p1 - p2) / (13 - ((c2 === undefined) ? 1 : 2));
    probs.fill(rest, 13 * i, 13 * (i + 1));
    probs[13 * i + CLASSES.indexOf(c1)] = p1;
    if (c2 !== undefined) {
      probs[13 * i + CLASSES.indexOf(c2)] = p2;
    }
  });
  return probs;
};

// The board's 64 classes in the model's order, from a FEN
const squaresOf = (fen) => fen.split(" ")[0].replace(/\d/g, (n) => ".".repeat(Number(n))).replaceAll("/", "");
// Squares within one file and rank of any of `squares`, by index in the model's order
const around = (squares) => {
  const near = new Set();
  for (const s of squares) {
    for (let r = -1; r <= 1; r++) {
      for (let f = -1; f <= 1; f++) {
        const rank = Math.floor(s / 8) + r;
        const file = (s % 8) + f;
        if (rank >= 0 && rank < 8 && file >= 0 && file < 8) {
          near.add(8 * rank + file);
        }
      }
    }
  }
  return near;
};
const two = (p) => String(p).padStart(2, "0");

// How the model might read `squares`: most squares surely, some less surely or confused with another class, and the
// squares in `hidden` (under a hand) barely at all
const read = (rand, squares, hidden = new Set()) => [...squares].map((c, i) => {
  if (hidden.has(i)) {
    const guess = pick(rand, [c, ".", pick(rand, CLASSES)]);
    const p1 = between(rand, 25, 55);
    return (rand() < 0.5) ? `${guess}${p1}` : `${guess}${p1}/${pick(rand, CLASSES)}${two(between(rand, 10, 40))}`;
  }
  const r = rand();
  if (r < 0.85) {
    return c;
  }
  if (r < 0.95) {
    return `${c}${between(rand, 70, 94)}`;
  }
  // A piece read partly as another, or as an empty square, or the other way round
  const other = (c === ".") ? pick(rand, CLASSES.slice(1)) : pick(rand, [".", pick(rand, CLASSES.slice(1))]);
  const p1 = between(rand, 45, 70);
  return `${c}${p1}/${other === c ? "." : other}${two(between(rand, 15, 95 - p1))}`;
}).join("");

// Plays a scripted game in front of the recorder's BeamTracker, as the web app's record mode runs it: the app's game
// follows each game the tracker shows, and is changed by a takeback. Each frame's line is followed by the game the
// tracker showed, if any, as each move's time ("-" for none) and the moves. Not how many histories it keeps: a history
// whose share is within rounding of 0 (1e-16) is kept or not by rounding, which differs between JS and the JVM.
const trackerFixture = (name, seed, start, script) => {
  const rand = random(seed);
  const tracker = new BeamTracker();
  const truth = new GameBoard(start);
  let game = { start, moves: "" };
  let time = 0;
  const lines = [`# @chesscam/recorder ${version}, tools/recorder_fixtures.mjs`, `start ${start}`];
  // Reads one frame and records what the tracker gives for it
  const emit = (text) => {
    const shown = tracker.update(toUpdate(decode(text)), time, game);
    lines.push(`f ${time} ${text}`);
    if (shown !== null) {
      game = { start, moves: shown.board.moves };
    }
    lines.push((shown === null) ? "=" : `= ${shown.times.map((t) => t ?? "-").join(",")}|${shown.board.moves}`);
    // Now and then a frame isn't read (a slow frame, or the board not fitted)
    time += (rand() < 0.1) ? 500 : 250;
  };
  const frame = (squares, hidden) => emit(read(rand, squares, hidden));
  const hold = (frames) => {
    for (let i = 0; i < frames; i++) {
      frame(squaresOf(truth.fen));
    }
  };
  for (const step of script) {
    if (step.undo) {
      // The player takes the last move back on the board, and the app takes it back too
      truth.undo();
      const board = new GameBoard(start);
      for (const san of sans(game.moves).slice(0, -1)) {
        board.playSan(san);
      }
      game = { start, moves: board.moves };
      lines.push("undo");
      hold(between(rand, 8, 12));
    } else if (step.knock) {
      // A piece knocked over: read as empty or as another piece for a while, then stood up again
      const before = squaresOf(truth.fen);
      const i = 8 * (8 - Number(step.knock[1])) + "abcdefgh".indexOf(step.knock[0]);
      for (let k = between(rand, 6, 10); k > 0; k--) {
        const tokens = read(rand, before).match(TOKEN);
        tokens[i] = `${pick(rand, [".", "P", "p"])}${between(rand, 50, 70)}/${before[i]}${between(rand, 15, 30)}`;
        emit(tokens.join(""));
      }
      hold(between(rand, 4, 8));
    } else if (step.hand) {
      // A hand passing over the board without moving anything
      const hidden = around([between(rand, 0, 63)]);
      for (let k = 0; k < step.hand; k++) {
        frame(squaresOf(truth.fen), hidden);
      }
      hold(between(rand, 4, 8));
    } else {
      const before = squaresOf(truth.fen);
      if (truth.playSan(step) === null) {
        throw new Error(`${name}: ${step} is illegal after ${truth.moves}`);
      }
      const after = squaresOf(truth.fen);
      const changed = [...before].flatMap((c, i) => (c === after[i]) ? [] : [i]);
      const hidden = around(changed);
      // The hand reaches in, lifts the piece, puts it down and leaves
      for (let k = between(rand, 1, 2); k > 0; k--) {
        frame(before, hidden);
      }
      frame([...before].map((c, i) => changed.includes(i) ? "." : c).join(""), hidden);
      for (let k = between(rand, 0, 2); k > 0; k--) {
        frame(after, hidden);
      }
      hold(between(rand, 6, 14));
    }
  }
  fs.writeFileSync(path.join(out, `tracker-${name}.txt`), `${lines.join("\n")}\n`);
  console.log(`${name}: the board ends at ${truth.moves}; the recorder shows ${game.moves}`);
};

fs.mkdirSync(out, { recursive: true });
const sans = (moves) => moves.split(" ").filter((s) => !/^\d+\.$/.test(s));

// Captures and both sides castling kingside
trackerFixture("kingside", 1, START_FEN,
  sans("1. e4 e5 2. Nf3 Nc6 3. Bc4 Bc5 4. O-O Nf6 5. d3 O-O 6. Bg5 h6 7. Bxf6 Qxf6 8. Nc3 d6 9. Nd5 Qd8"));
// Both sides castling queenside
trackerFixture("queenside", 2, START_FEN,
  sans("1. d4 d5 2. Nc3 Nc6 3. Bf4 Bf5 4. Qd2 Qd7 5. O-O-O O-O-O 6. e3 e6 7. Kb1 Kb8"));
// En passant by both sides
trackerFixture("en-passant", 3, START_FEN, sans("1. e4 Nf6 2. e5 d5 3. exd6 cxd6 4. d4 g5 5. h4 g4 6. f4 gxf3 7. Nxf3"));
// Promotion with a capture to a queen, and an under-promotion to a knight, from a set-up position
trackerFixture("promotion", 4, "r3k3/1P6/8/8/8/8/6p1/4K3 w - - 0 1",
  sans("1. bxa8=Q+ Kd7 2. Qb7+ Ke6 3. Kd2 g1=N 4. Qc6+ Kf5 5. Ke1 Nh3"));
// Hands over the board, a piece knocked over and stood up again, and checks to mate
trackerFixture("hands", 5, START_FEN, [
  ...sans("1. e4 e5 2. Nf3 d5 3. Nxe5 c6"), { hand: 3 }, ...sans("4. exd5 b6 5. dxc6 b5"), { knock: "f7" },
  ...sans("6. Bxb5 Nxc6 7. Bxc6+ Ke7 8. Qh5 Qd7"), { hand: 2 }, ...sans("9. Qxf7+ Kd6 10. Qxd7+ Kc5"),
  { knock: "g7" }, ...sans("11. Qd5+ Kb6 12. Na3 Bd7 13. Nac4+ Ka6 14. a4 Bxc6 15. a5 Bb7 16. Ra4 Bc6 17. Nd6 g6"),
  ...sans("18. Qxc6#"),
]);
// A move taken back in the app and on the board, then another played instead
trackerFixture("takeback", 6, START_FEN,
  [...sans("1. e4 e5 2. Nf3 Nc6 3. Bb5"), { undo: true }, "Bc4", "Nf6", { undo: true }, "Bc5", "c3"]);

// Follows a board in a 1280x720 frame through AutoCrop, as the recorder does: each frame is read in the crop (or the
// whole frame), fitted, maybe read again in a proposed crop, and passed to update. Positions are in ten-thousandths of
// the read's input. Lines: "c <now>" a frame, "r <roi or -> <positions>" a read and "= <corners> <inliers> <sigma>"
// (or "= -") its fit, "p <roi or ->" the crop proposed, "u <used> <roi or ->" update's answer and the crop after.
const cropFixture = () => {
  const rand = random(7);
  const width = 1280;
  const height = 720;
  const crop = new AutoCrop();
  const lines = [`# @chesscam/recorder ${version}, tools/recorder_fixtures.mjs`, `size ${width} ${height}`];
  const roiText = (roi) => (roi === null) ? "-" : `${roi.x},${roi.y},${roi.width},${roi.height}`;
  const gauss = () => Math.sqrt(-2 * Math.log(1 - rand())) * Math.cos(2 * Math.PI * rand());
  // Square coordinates (0-8) to frame pixels, for a board seen at an angle: `shift` and `scale` move the camera
  const homography = (dx, dy, scale) => [
    [scale * 30, scale * -4, 420 + dx],
    [scale * 1.5, scale * 26, 200 + dy],
    [0, scale * -0.004, 1],
  ];
  const readIn = (roi, scene) => {
    const rect = roi ?? { x: 0, y: 0, width, height };
    const positions = new Float32Array(64 * 3);
    const values = [];
    for (let i = 0; i < 64; i++) {
      let x;
      let y;
      if (scene.board === null || scene.hidden?.has(i)) {
        // No board here: the model puts the square anywhere
        x = rand() * rect.width;
        y = rand() * rect.height;
      } else {
        [x, y] = project(scene.board, [(i % 8) + 0.5, Math.floor(i / 8) + 0.5]);
        x += 1.5 * gauss() - rect.x;
        y += 1.5 * gauss() - rect.y;
      }
      const sigma = 3 + 2 * rand();
      values.push(Math.round(10000 * x / rect.width), Math.round(10000 * y / rect.height),
        Math.round(10000 * sigma / ((rect.width + rect.height) / 2)));
    }
    values.forEach((v, k) => {
      positions[k] = v / 10000;
    });
    lines.push(`r ${roiText(roi)} ${values.join(" ")}`);
    const fit = fitBoard(positions, rect);
    lines.push((fit === null) ? "= -" : `= ${fit.corners.flat().join(" ")} ${fit.inliers} ${fit.sigma}`);
    return fit;
  };
  let now = 0;
  const frame = (scene) => {
    lines.push(`c ${now}`);
    let fit = readIn(crop.roi, scene);
    const proposed = crop.propose(fit, width, height);
    lines.push(`p ${roiText(proposed)}`);
    if (proposed !== null) {
      fit = readIn(proposed, scene);
    }
    const used = crop.update(fit, width, height, now);
    lines.push(`u ${used} ${roiText(crop.roi)}`);
    now += 250;
  };
  // Small in the frame, so found by a proposed crop; then steady, with hands over it
  const board = homography(0, 0, 1);
  for (let k = 0; k < 6; k++) {
    frame({ board, hidden: (k === 4) ? around([27, 36]) : null });
  }
  // The camera drifts a little (the crop stays), then moves (the crop follows after a few fits)
  for (let k = 0; k < 6; k++) {
    frame({ board: homography(4 * k, 2 * k, 1) });
  }
  for (let k = 0; k < 6; k++) {
    frame({ board: homography(90, 40, 1.15) });
  }
  // The board taken away for longer than the crop waits, then back, bigger
  for (let k = 0; k < 14; k++) {
    frame({ board: null });
  }
  for (let k = 0; k < 5; k++) {
    frame({ board: homography(-40, -30, 1.3) });
  }
  // A hand over most of the board
  for (let k = 0; k < 2; k++) {
    frame({ board: homography(-40, -30, 1.3), hidden: around([18, 21, 42, 45]) });
  }
  frame({ board: homography(-40, -30, 1.3) });
  fs.writeFileSync(path.join(out, "autocrop.txt"), `${lines.join("\n")}\n`);
};

cropFixture();
console.log(`Wrote the parity fixtures for @chesscam/recorder ${version} to ${path.relative(process.cwd(), out)}`);
