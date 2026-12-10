# Model tools

Checks ChessCam's piece model for the Android app: whether it can be made smaller or faster, and how it runs on a
phone; and writes the fixtures that check the app's port of the move tracking (see the end). Nothing the model tools
download or make is committed: the model is under PolyForm Noncommercial 1.0.0 and the test images under CC BY-NC 4.0,
so both stay in `tools/.cache` (ignored by git).

## Setup

```
python3 -m venv tools/.venv
tools/.venv/bin/pip install -r tools/requirements.txt
```

## Commands

```
tools/.venv/bin/python tools/model_tools.py fetch          # model named in model.json (SHA-256 checked), with its
                                                          # LICENSE and NOTICE; ChessQ Test images (checksums checked)
tools/.venv/bin/python tools/model_tools.py inspect        # inputs, outputs, ops, which input sizes run
tools/.venv/bin/python tools/model_tools.py variants       # float32 and int8 variants
tools/.venv/bin/python tools/model_tools.py evaluate       # each variant on ChessQ Test
tools/.venv/bin/python tools/model_tools.py device-inputs  # test crops as raw RGBA for the benchmark app
tools/.venv/bin/python tools/model_tools.py device-compare <folder>  # the app's outputs against the desktop's
```

The benchmark app (`android/benchmark`, a developer tool, not part of the app) packs the models and test crops from
`tools/.cache`, times each model with each accelerator, and writes its outputs for `device-compare`:

```
cd android && ./gradlew :benchmark:installDebug
adb shell am start -n io.github.mikahatdichlieb.chesscam.benchmark/.BenchmarkActivity \
  --es models chessq-chesscam-mnv4m-320-v3-fp16.tflite --es configs cpu1,cpu4,gpu,gpucache --ei runs 50 --ez check true
adb logcat -s ChessCamBench
adb pull /sdcard/Android/data/io.github.mikahatdichlieb.chesscam.benchmark/files/ results
```

The phone must be unlocked with the screen on: a backgrounded app is kept to the slow cores, which made the CPU 3-8
times slower in a first run.

## Results (2026-12-05, model v3, Pixel 8a, Tensor G3, Android 17 beta, LiteRT 2.4.1)

### Accuracy

ChessQ Test (pinned revision `59e6304`): 50 photos, cropped to the set's own board boxes, single frames, no tracking.
"Agree" is the share of the 3,200 squares where a variant's most likely class is the same as the FP16 model's;
"pos px" is how far its square centres move, in input pixels (a square is about 40 px).

| Variant | Size | Exact boards | Squares right | Agree | Mean / max change in probability | pos px |
|---|---:|---:|---:|---:|---:|---:|
| FP16 (as published), desktop CPU | 24.0 MB | 16/50 | 94.62% | - | - | - |
| FP32 (FP16 weights folded) | 46.8 MB | 16/50 | 94.62% | 100% | 0 / 0 | 0 |
| Dynamic-range INT8 | 13.1 MB | 16/50 | 94.44% | 98.97% | 0.0016 / 0.68 | 2.4 |
| Weight-only INT8 | 13.1 MB | 16/50 | 94.50% | 99.69% | 0.0004 / 0.13 | 1.6 |
| Static INT8 (calibrated on 25 of the images) | 13.2 MB | 18/50 | 94.16% | 98.34% | 0.0028 / 0.70 | 3.9 |
| FP16 on the phone's CPU | | | 94.62% | 100% | 0 / 0 | |
| FP16 on the phone's GPU (FP16 arithmetic) | | | 94.66% | 99.97% | 0.0001 / 0.027 | |
| FP16 on the phone's GPU (FP32 arithmetic) | | | 94.62% | 100% | 0 / 0 | |
| Dynamic-range INT8 on the phone's CPU | | | 94.34% | 99.00% | 0.0017 / 0.77 | |

The model card gives 17/50 and 94.31% for v3 on the same crops; the small difference is likely the resize (here PIL's
antialiased bilinear filter).

### Speed on the phone

Time per frame as the app pays it: writing the input, the run, and reading all outputs back. Medians of 50-60 runs.

| Model | Accelerator | Load | Per frame |
|---|---|---:|---:|
| FP16 | GPU, FP16 | 9.6 s once (compiling GPU programs)\*, 0.1 s with them cached | 23-24 ms (5.7 ms on the GPU) |
| FP16 | GPU, FP32\* | 8.0 s once | 32 ms |
| FP16 | CPU, 1 / 2 / 4 / 6 threads | 0.05-0.2 s | 95 / 73 / 34-55 / 31 ms |
| Dynamic INT8 | CPU, 1 / 2 / 4 threads | 0.02-0.07 s | 31 / 32 / 21 ms |
| Dynamic or static INT8 | GPU | - | fails to compile |

\* From the first run, with the phone locked. The CPU times of that run were 3-8 times too slow and are left out; the
GPU's FP16 frame time was the same locked and unlocked. Static INT8 was only timed locked, and its outputs on the
phone failed the accuracy check's export; it was dropped for its accuracy, so neither was looked into further.

To estimate slower phones, the folded FP32 model and the dynamic INT8 model ran with LiteRT's older `benchmark_model`
tool, pinned to each kind of core (`taskset`). In ms:

| Cores | FP32 | Dynamic INT8 |
|---|---:|---:|
| Cortex-A510 (small), 1 thread / 4 threads | 400 / 148 | 230 / 138 |
| Cortex-A715 (medium), 1 / 2 / 4 threads | 147 / 77 / 41 | 58 / 36 / 28 |
| Cortex-X3 (large), 1 thread | 117 | 32 |

At the app's 4 frames a second each frame has 250 ms, so even the CPU path fits on phones with only small cores.

### Input size

The input is fixed at 320x320: at 256x256 the model fails to run (its position codes are sized for 320), and 384x384
runs but is slower, and the model card says it only works well at 320. A smaller input needs a new export from the
training code, which isn't public.

### Not tried

- ONNX Runtime: the model only exists as LiteRT and PyTorch weights that can't be rebuilt without unpublished code.
  LiteRT already runs it unchanged on the GPU in 24 ms with the same results, so a conversion can't pay for itself.
- NNAPI: deprecated from Android 15, and not offered by LiteRT 2's `CompiledModel`.
- NPU: LiteRT can use Tensor, Qualcomm and MediaTek NPUs with a model compiled ahead of time for each chip. The GPU
  takes 5.7 ms of the 24 ms; the rest is copying in and out, which an NPU wouldn't remove.

## Parity fixtures for the Android port

`recorder_fixtures.mjs` runs the published `@chesscam/recorder` (the version `npm ci` installs) on generated model
outputs and writes what it gives into `android/core/src/test/resources/parity`: six games played in front of the move
tracker (both castlings, en passant, promotion and under-promotion, hands over the board, a knocked-over piece,
takebacks) and a board followed through the auto crop. `ParityTest.kt` replays them through the Kotlin port, which must
give the same games, with the same move times, on the same frames. The inputs are generated, so the fixtures carry no
dataset licence.

```
npm ci
node tools/recorder_fixtures.mjs
cd android && ./gradlew :core:test
```

After a recorder update, write the fixtures again and port the recorder's changes until the tests pass. Two things are
left out on purpose, as JS and the JVM round some maths functions differently in the last bit: how many histories the
beam keeps (one whose share is within rounding of zero may be kept or not), and fits of frames with no board in them,
which are ill-conditioned (what the crop does with them is still compared).
