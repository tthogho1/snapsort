"""Export YOLO26n to LiteRT (.tflite) and report its tensor contract.

Usage (from the tools/ directory):
    uv run python export_model.py [--model yolo26n.pt] [--imgsz 640] [--out ../android/app/src/main/assets/models]

The exported model is FP32 so that the NMS-free (end-to-end) head is kept.
See docs/specs/detailed-design.md 6-6.
"""

from __future__ import annotations

import argparse
import json
import shutil
from pathlib import Path

MODEL_FILE = "yolo26n.tflite"


def _interpreter(path: Path):
    """Create an allocated LiteRT interpreter (ai_edge_litert, falling back to TensorFlow)."""
    try:
        from ai_edge_litert.interpreter import Interpreter  # type: ignore
    except ImportError:
        from tensorflow.lite.python.interpreter import Interpreter  # type: ignore

    interp = Interpreter(model_path=str(path))
    interp.allocate_tensors()
    return interp


def inspect_tflite(path: Path) -> dict:
    """Return input/output tensor details of a .tflite model."""
    interp = _interpreter(path)

    def to_dict(d: dict) -> dict:
        return {"name": d["name"], "shape": [int(x) for x in d["shape"]], "dtype": str(d["dtype"])}

    return {
        "inputs": [to_dict(d) for d in interp.get_input_details()],
        "outputs": [to_dict(d) for d in interp.get_output_details()],
    }


def probe_output(path: Path, imgsz: int, layout: str) -> dict:
    """Run one dummy inference and summarise the value range of the output columns."""
    import numpy as np

    interp = _interpreter(path)
    inp = interp.get_input_details()[0]
    shape = (1, 3, imgsz, imgsz) if layout == "NCHW" else (1, imgsz, imgsz, 3)
    interp.set_tensor(inp["index"], np.random.default_rng(0).random(shape, dtype=np.float32))
    interp.invoke()
    out = interp.get_tensor(interp.get_output_details()[0]["index"])
    flat = out.reshape(-1, out.shape[-1])
    return {
        "column_min": [float(v) for v in flat.min(axis=0)],
        "column_max": [float(v) for v in flat.max(axis=0)],
    }


def check_model_json(out_dir: Path, info: dict, num_labels: int) -> list[str]:
    """Compare the exported tensors with model.json and return human-readable mismatches.

    model.json is the contract the app validates at load time (ModelLoader); a mismatch here
    would otherwise only show up on the device as MODEL_INVALID.
    """
    config_path = out_dir / "model.json"
    if not config_path.exists():
        return [f"{config_path} does not exist"]
    cfg = json.loads(config_path.read_text(encoding="utf-8"))
    in_shape = info["inputs"][0]["shape"]
    out_shape = info["outputs"][0]["shape"]
    expected_in = [1, 3, cfg["inputSize"], cfg["inputSize"]] if cfg["inputLayout"] == "NCHW" else [1, cfg["inputSize"], cfg["inputSize"], 3]
    problems = []
    if cfg["modelFile"] != MODEL_FILE:
        problems.append(f"modelFile is {cfg['modelFile']!r}, exported file is {MODEL_FILE!r}")
    if in_shape != expected_in:
        problems.append(f"input shape {in_shape} != {expected_in} (inputSize/inputLayout)")
    if out_shape != [1, cfg["maxDetections"], 6]:
        problems.append(f"output shape {out_shape} != [1, {cfg['maxDetections']}, 6] (maxDetections; was nms=False used?)")
    if num_labels <= 0:
        problems.append("no labels were written")
    return problems


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", default="yolo26n.pt")
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--out", default="../android/app/src/main/assets/models")
    args = parser.parse_args()

    # Import litert_torch (and thus torchao / torch._inductor) before Ultralytics starts exporting.
    # Importing it lazily inside the export raised
    # "duplicate registrations for aten.miopen_batch_norm.default" with torch 2.14 / torchao 0.18.
    import litert_torch  # noqa: F401
    from ultralytics import YOLO

    model = YOLO(args.model)
    # nms=False selects the NMS-free (end2end) head; the default (None) exports the raw one-to-many head [1, 84, 8400].
    exported = Path(model.export(format="litert", imgsz=args.imgsz, nms=False))
    if exported.is_dir():  # some exporters return a directory
        candidates = sorted(exported.glob("*.tflite"))
        if not candidates:
            raise SystemExit(f"no .tflite found in {exported}")
        exported = candidates[0]

    info = inspect_tflite(exported)
    in_shape = info["inputs"][0]["shape"]
    layout = "NCHW" if in_shape[1] == 3 else "NHWC"
    info["layout"] = layout
    info["probe"] = probe_output(exported, args.imgsz, layout)
    info["names"] = model.names
    print(json.dumps({k: v for k, v in info.items() if k != "names"}, indent=2))

    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(exported, out_dir / MODEL_FILE)
    labels = [model.names[i] for i in sorted(model.names)]
    (out_dir / "labels.txt").write_text("\n".join(labels) + "\n", encoding="utf-8")
    (Path("export_report.json")).write_text(json.dumps(info, indent=2, default=str), encoding="utf-8")
    print(f"copied model and {len(labels)} labels to {out_dir}")

    problems = check_model_json(out_dir, info, len(labels))
    if problems:
        print("WARNING: model.json does not match the exported model; update it before building the app:")
        for p in problems:
            print(f"  - {p}")
        raise SystemExit(1)
    print("model.json matches the exported model")


if __name__ == "__main__":
    main()
