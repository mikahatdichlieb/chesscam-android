"""Checks ChessCam's piece model for mobile use: fetches it, makes float32 and int8 variants, and compares them.

The model is the one the web app uses (src/model.json): a LiteRT file with FP16 weights, 320x320 uint8 RGBA in, and
square probabilities, attention centroids and square positions out. Nothing here is committed: the model, its
variants and the test images go to tools/.cache, as the model's licence (PolyForm Noncommercial) and the test set's
(CC BY-NC 4.0) don't fit the repo's.

    python tools/model_tools.py fetch          # model + its LICENSE/NOTICE, and the ChessQ Test images
    python tools/model_tools.py inspect        # inputs, outputs, ops, whether the input size can change
    python tools/model_tools.py variants       # fp32 (FP16 weights folded) and int8 variants
    python tools/model_tools.py evaluate       # each variant on ChessQ Test: accuracy and agreement with FP16
    python tools/model_tools.py device-inputs  # the test crops as raw RGBA, for the on-device comparison
"""
import argparse
import hashlib
import json
import sys
import urllib.request
from collections import Counter
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
CACHE = ROOT / "tools" / ".cache"
MODELS = CACHE / "models"
TESTSET = CACHE / "chessq-test"
DEVICE = CACHE / "device"

SIZE = 320
NUM_CLASSES = 13
# ChessQ Test, pinned so the numbers can be reproduced (CC BY-NC 4.0, https://huggingface.co/datasets/joelseytre/chessq-test)
TESTSET_REPO = "joelseytre/chessq-test"
TESTSET_REVISION = "59e6304ce36168ae37479cea2064d731b549c967"


def model_info():
    return json.loads((ROOT / "src" / "model.json").read_text())


def reference_path() -> Path:
    return MODELS / model_info()["file"]


def variant_paths() -> dict[str, Path]:
    stem = reference_path().stem
    names = ["fp32", "dynamic_wi8_afp32", "weight_only_wi8_afp32", "static_wi8_ai8"]
    return {"fp16": reference_path(), **{name: MODELS / f"{stem}-{name}.tflite" for name in names}}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def download(url: str) -> bytes:
    with urllib.request.urlopen(url) as response:
        return response.read()


def fetch(_args):
    info = model_info()
    MODELS.mkdir(parents=True, exist_ok=True)
    target = reference_path()
    if not (target.exists() and sha256(target.read_bytes()) == info["sha256"]):
        base = f"https://huggingface.co/{info['repo']}/resolve/{info['commit']}"
        print(f"Downloading {info['file']}")
        data = download(f"{base}/{info['file']}")
        if sha256(data) != info["sha256"]:
            sys.exit(f"{info['file']} has SHA-256 {sha256(data)}, but src/model.json expects {info['sha256']}")
        # The weights' licence travels with them
        for name in ["LICENSE", "NOTICE"]:
            (MODELS / name).write_bytes(download(f"{base}/{name}"))
        target.write_bytes(data)

    base = f"https://huggingface.co/datasets/{TESTSET_REPO}/resolve/{TESTSET_REVISION}"
    (TESTSET / "images").mkdir(parents=True, exist_ok=True)
    for name in ["LICENSE", "CHECKSUMS.sha256", "data/test/metadata.jsonl", "benchmark/crops.json"]:
        path = TESTSET / Path(name).name
        if not path.exists():
            path.write_bytes(download(f"{base}/{name}"))
    checksums = {}
    for line in (TESTSET / "CHECKSUMS.sha256").read_text().splitlines():
        digest, name = line.split(maxsplit=1)
        checksums[name.lstrip("*").removeprefix("./")] = digest
    for row in load_metadata():
        path = TESTSET / "images" / row["file_name"]
        if path.exists():
            continue
        name = f"data/test/{row['file_name']}"
        data = download(f"{base}/{name}")
        if checksums.get(name) not in (None, sha256(data)):
            sys.exit(f"{name} doesn't match CHECKSUMS.sha256")
        path.write_bytes(data)
        print(f"Downloaded {name}")
    print("Model and test set ready in", CACHE.relative_to(ROOT))


def load_metadata() -> list[dict]:
    return [json.loads(line) for line in (TESTSET / "metadata.jsonl").read_text().splitlines() if line.strip()]


def load_crops() -> dict[str, list[int]]:
    return {row["id"]: row["crop_xyxy"] for row in json.loads((TESTSET / "crops.json").read_text())["images"]}


def model_input(row: dict, crop: list[int]) -> np.ndarray:
    """The test set's own board crop, resized as the model card's evaluation does: decoded RGB with EXIF ignored,
    cropped ([left, top, right, bottom), right and bottom exclusive), stretched to 320x320 with PIL's bilinear filter
    (antialiased when shrinking), and given an opaque alpha channel."""
    image = Image.open(TESTSET / "images" / row["file_name"]).convert("RGB").crop(tuple(crop))
    rgb = np.asarray(image.resize((SIZE, SIZE), Image.Resampling.BILINEAR), dtype=np.uint8)
    rgba = np.concatenate([rgb, np.full((SIZE, SIZE, 1), 255, np.uint8)], axis=2)
    return rgba[None]


def interpreter(path: Path):
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=str(path), num_threads=4)
    it.allocate_tensors()
    return it


def run(it, pixels: np.ndarray) -> dict[str, np.ndarray]:
    """Outputs by name, told apart by size as the recorder does, as their order is up to the converter."""
    it.set_tensor(it.get_input_details()[0]["index"], pixels)
    it.invoke()
    by_size = {64 * NUM_CLASSES: "probs", 64 * 2: "centroids", 64 * 3: "positions"}
    outputs = {}
    for d in it.get_output_details():
        values = it.get_tensor(d["index"]).astype(np.float32)
        # Fully quantized variants give integers, with their scale and zero point
        scale, zero = d["quantization"]
        if scale:
            values = (values - zero) * scale
        outputs[by_size[values.size]] = values.reshape(64, -1)
    return outputs


def inspect(_args):
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=str(reference_path()))
    for d in it.get_input_details():
        print("input ", d["name"], d["shape"].tolist(), d["dtype"].__name__)
    for d in it.get_output_details():
        print("output", d["name"], d["shape"].tolist(), d["dtype"].__name__)
    ops = Counter(op["op_name"] for op in it._get_ops_details())
    print(f"{sum(ops.values())} ops:", ", ".join(f"{name} {count}" for name, count in ops.most_common()))
    for size in [256, 384]:
        try:
            it.resize_tensor_input(it.get_input_details()[0]["index"], [1, size, size, 4])
            it.allocate_tensors()
            it.set_tensor(it.get_input_details()[0]["index"], np.zeros((1, size, size, 4), np.uint8))
            it.invoke()
            print(f"input {size}x{size}: runs")
        except Exception as error:  # noqa: BLE001 - any failure means the size isn't supported
            print(f"input {size}x{size}: fails ({str(error).splitlines()[0]})")


def fold_fp16(source: Path, target: Path):
    """The same model with float32 weights: each DEQUANTIZE of a constant FP16 tensor is replaced by the tensor's
    values as float32. The quantizer only quantizes float32 weights, so it needs this first."""
    import flatbuffers
    from ai_edge_litert import schema_py_generated as schema

    raw = source.read_bytes()
    model = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(raw, 0))
    # The converter stores large constants after the flatbuffer, by offset and size; repacking would lose them, so
    # they are moved inside (fine for a model far below the 2 GB flatbuffer limit)
    for buffer in model.buffers:
        if buffer.offset > 1:
            buffer.data = np.frombuffer(raw[buffer.offset:buffer.offset + buffer.size], np.uint8)
            buffer.offset = buffer.size = 0
    dequantize = {i for i, code in enumerate(model.operatorCodes)
                  if max(code.builtinCode, code.deprecatedBuiltinCode) == schema.BuiltinOperator.DEQUANTIZE}
    folded = 0
    for graph in model.subgraphs:
        kept = []
        for op in graph.operators:
            src = graph.tensors[op.inputs[0]] if op.opcodeIndex in dequantize else None
            data = None if src is None else model.buffers[src.buffer].data
            if src is None or src.type != schema.TensorType.FLOAT16 or data is None or len(data) == 0:
                kept.append(op)
                continue
            values = np.frombuffer(np.asarray(data, np.uint8).tobytes(), "<f2").astype("<f4")
            buffer = schema.BufferT()
            buffer.data = np.frombuffer(values.tobytes(), np.uint8)
            model.buffers.append(buffer)
            graph.tensors[op.outputs[0]].buffer = len(model.buffers) - 1
            folded += 1
        graph.operators = kept
        drop_unused_tensors(model, graph)
    builder = flatbuffers.Builder(64 * 1024 * 1024)
    builder.Finish(model.Pack(builder), file_identifier=b"TFL3")
    target.write_bytes(builder.Output())
    print(f"fp32: folded {folded} FP16 weights -> {target.name} ({target.stat().st_size / 1e6:.1f} MB)")


def drop_unused_tensors(model, graph):
    """Removes the tensors no op reads or writes (the FP16 weights after folding), and empties their buffers, so
    neither the file nor the quantizer's calibration, which reads every tensor, sees them."""
    used = sorted({i for op in graph.operators for i in [*op.inputs, *op.outputs] if i >= 0}
                  | set(graph.inputs) | set(graph.outputs))
    index = {old: new for new, old in enumerate(used)}
    kept_buffers = {graph.tensors[i].buffer for i in used}
    for i, tensor in enumerate(graph.tensors):
        if i not in index and tensor.buffer not in kept_buffers:
            model.buffers[tensor.buffer].data = None
    graph.tensors = [graph.tensors[i] for i in used]
    for op in graph.operators:
        op.inputs = [index[i] if i >= 0 else i for i in op.inputs]
        op.outputs = [index[i] if i >= 0 else i for i in op.outputs]
    graph.inputs = [index[i] for i in graph.inputs]
    graph.outputs = [index[i] for i in graph.outputs]
    for signature in model.signatureDefs or []:
        for tensor_map in [*signature.inputs, *signature.outputs]:
            tensor_map.tensorIndex = index[tensor_map.tensorIndex]


def calibration_ids() -> list[str]:
    """Half the test images calibrate static quantization; the other half show whether it holds on unseen images."""
    return [row["id"] for row in load_metadata()][::2]


def variants(_args):
    from litert_quantizer import quantizer, recipe

    paths = variant_paths()
    fold_fp16(paths["fp16"], paths["fp32"])
    for name in ["dynamic_wi8_afp32", "weight_only_wi8_afp32", "static_wi8_ai8"]:
        qt = quantizer.Quantizer(str(paths["fp32"]), getattr(recipe, name)())
        calibration = None
        if qt.need_calibration:
            crops = load_crops()
            rows = [row for row in load_metadata() if row["id"] in calibration_ids()]
            data = [{"args_0": model_input(row, crops[row["id"]])} for row in rows]
            calibration = qt.calibrate({"serving_default": data})
        qt.quantize(calibration, enable_progress_bar=False).export_model(str(paths[name]), overwrite=True)
        print(f"{name}: {paths[name].name} ({paths[name].stat().st_size / 1e6:.1f} MB)")


def evaluate(_args):
    rows = load_metadata()
    crops = load_crops()
    inputs = {row["id"]: model_input(row, crops[row["id"]]) for row in rows}
    labels = {row["id"]: np.array(row["labels"]) for row in rows}
    held_out = set(labels) - set(calibration_ids())

    reference = None
    print(f"{'variant':24} {'MB':>5} {'exact':>6} {'squares':>8} {'held-out':>8} {'agree':>7} "
          f"{'mean|dp|':>9} {'max|dp|':>8} {'pos px':>7}")
    for name, path in variant_paths().items():
        if not path.exists():
            print(f"{name:24} missing; run `variants` first")
            continue
        it = interpreter(path)
        outputs = {key: run(it, pixels) for key, pixels in inputs.items()}
        if name == "fp16":
            reference = outputs
        wrong = {key: int((out["probs"].argmax(1) != labels[key]).sum()) for key, out in outputs.items()}
        exact = sum(count == 0 for count in wrong.values())
        accuracy = 1 - sum(wrong.values()) / (64 * len(rows))
        held = 1 - sum(wrong[key] for key in held_out) / (64 * len(held_out))
        ref = [(outputs[key], reference[key]) for key in outputs]
        agree = np.mean([(o["probs"].argmax(1) == r["probs"].argmax(1)).mean() for o, r in ref])
        dp = np.concatenate([np.abs(o["probs"] - r["probs"]).ravel() for o, r in ref])
        # Square centres in input pixels; a square is about 40 px in a tight crop
        pos = np.concatenate([np.abs(o["positions"][:, :2] - r["positions"][:, :2]).ravel() * SIZE for o, r in ref])
        print(f"{name:24} {path.stat().st_size / 1e6:5.1f} {exact:3d}/{len(rows)} {accuracy:8.2%} {held:8.2%} "
              f"{agree:7.2%} {dp.mean():9.5f} {dp.max():8.4f} {pos.mean():7.3f}")


def device_inputs(_args):
    """Each test crop as raw RGBA bytes, plus the FP16 model's outputs on the desktop, for the on-device check."""
    (DEVICE / "inputs").mkdir(parents=True, exist_ok=True)
    it = interpreter(reference_path())
    crops = load_crops()
    reference = {}
    for row in load_metadata():
        pixels = model_input(row, crops[row["id"]])
        (DEVICE / "inputs" / f"{row['id']}.rgba").write_bytes(pixels.tobytes())
        reference[row["id"]] = run(it, pixels)["probs"].tolist()
    (DEVICE / "reference_probs.json").write_text(json.dumps(reference))
    print(f"Wrote {len(reference)} inputs to {DEVICE.relative_to(ROOT)}")


def device_compare(args):
    """Compares probabilities written by the benchmark app (one JSON per accelerator) with the desktop FP16 run."""
    reference = {key: np.array(value) for key, value in json.loads((DEVICE / "reference_probs.json").read_text()).items()}
    labels = {row["id"]: np.array(row["labels"]) for row in load_metadata()}
    for path in sorted(Path(args.dir).glob("probs-*.json")):
        probs = {key: np.array(value).reshape(64, NUM_CLASSES) for key, value in json.loads(path.read_text()).items()}
        agree = np.mean([(probs[k].argmax(1) == reference[k].argmax(1)).mean() for k in probs])
        dp = np.concatenate([np.abs(probs[k] - reference[k]).ravel() for k in probs])
        wrong = sum(int((probs[k].argmax(1) != labels[k]).sum()) for k in probs)
        print(f"{path.stem:32} agree {agree:7.2%}  mean|dp| {dp.mean():.5f}  max|dp| {dp.max():.4f}  "
              f"squares {1 - wrong / (64 * len(probs)):.2%}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(required=True)
    for name, function in [("fetch", fetch), ("inspect", inspect), ("variants", variants), ("evaluate", evaluate),
                           ("device-inputs", device_inputs)]:
        commands.add_parser(name).set_defaults(function=function)
    compare = commands.add_parser("device-compare")
    compare.add_argument("dir", help="folder with the benchmark app's probs-*.json")
    compare.set_defaults(function=device_compare)
    args = parser.parse_args()
    args.function(args)


if __name__ == "__main__":
    main()
