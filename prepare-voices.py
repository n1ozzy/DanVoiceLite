"""Export one fixed, desktop-encoded OmniVoice prompt per speaker. Build host only."""
import json
import shutil
import sys
import tempfile
import tomllib
from pathlib import Path

import numpy as np
from dan.voice import omnivoice_adapter as dan

root, config = map(Path, sys.argv[1:])
dan.MODEL_DIR = root / "models" / tomllib.loads(config.read_text())["voice"]["omnivoice_model"]
dan.LIB = root / "refs"
out = Path("local/assets/voices")
out.mkdir(parents=True, exist_ok=True)
speakers = {"Joniu", "Tomasz", "Laura", "Lily"}
with tempfile.TemporaryDirectory() as work:
    # Let DAN validate the cache key and generate any missing prompts in isolation.
    dan.CACHE = Path(work)
    if (root / "cache/prompts").is_dir():
        shutil.copytree(root / "cache/prompts", dan.CACHE / "prompts")
    engine = dan.Engine()
    for name, profile in dan.library().items():
        if profile["name"] not in speakers:
            continue
        variant = next(k for k in ("rozmowa", "narrator", "gaweda", "spokoj") if k in profile["variants"])
        engine.load_voice(f"{name}/{variant}")
        prompt = engine.prompt
        codes = np.asarray(prompt.ref_tokens).T
        assert codes.shape[0] == 8 and codes.min() >= 0 and codes.max() < 2048
        # The Android codec reads [codebook, frame], 11 bits per code, LSB first.
        bits = (codes.reshape(-1, 1) >> np.arange(11)) & 1
        data = np.packbits(bits.astype("uint8"), bitorder="little")
        dest = out / profile["name"]
        dest.with_suffix(".rvq").write_bytes(data.tobytes())
        dest.with_suffix(".txt").write_text(prompt.ref_text)
        print(name, variant, codes.shape[1], flush=True)
for ext in (".rvq", ".txt"):
    if {p.stem for p in out.glob("*" + ext)} != speakers:
        raise SystemExit("Expected only the four Lite voices. Check local/assets/voices.")
