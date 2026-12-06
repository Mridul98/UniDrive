"""The committed golden vectors in spec/ must match what the Python engine produces."""

import importlib.util
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def _load():
    spec = importlib.util.spec_from_file_location("gen_spec", ROOT / "scripts" / "gen_spec.py")
    mod = importlib.util.module_from_spec(spec)
    sys.modules["gen_spec"] = mod
    spec.loader.exec_module(mod)
    return mod


def test_vectors_are_up_to_date():
    gen = _load()
    stale = []
    for name, build in gen.FILES.items():
        text = json.dumps(build(), indent=2, ensure_ascii=False) + "\n"
        path = gen.OUT / name
        if not path.exists() or path.read_text(encoding="utf-8") != text:
            stale.append(name)
    assert not stale, f"spec/vectors out of date ({', '.join(stale)}): run scripts/gen_spec.py"
