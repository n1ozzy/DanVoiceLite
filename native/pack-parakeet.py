"""Store each original graph and its INT8 weights in a single mappable ORT file."""
from pathlib import Path
import onnxruntime as ort
import sys
src = Path(sys.argv[1])
dst = Path(sys.argv[2])
dst.mkdir(parents=True, exist_ok=True)
for stage in ("encoder", "decoder", "joiner"):
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 4
    opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED
    opts.add_session_config_entry("session.disable_prepacking", "1")
    opts.add_session_config_entry("session.save_model_format", "ORT")
    opts.optimized_model_filepath = str(dst / (stage + ".ort"))
    session = ort.InferenceSession(str(src / (stage + ".int8.onnx")), opts,
                                   providers=["CPUExecutionProvider"])
    del session
