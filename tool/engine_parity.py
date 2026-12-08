"""Java/Python engine parity on a synthetic roll (no personal scans needed, so CI can run it).

Builds a few synthetic negatives from smoketest.strip() (rebate at the bottom, at the top, a 300 px tall frame where
the picture-rect inset rounds at x.5, and a frame without rebate for the auto-base fallback), develops them with
engine/invert_roll.py and with NegEngine.java (app/FilmInverter/test/NegEngineDesktopTest.java), and fails when the
base or levels differ or the positives differ by more than the test's threshold.

    python tool/engine_parity.py          (needs javac/java on PATH, in JAVA_HOME, or toolchain/jdk)
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "engine"))
sys.path.insert(0, str(ROOT / "tool"))
import invert_roll  # noqa: E402
import negengine as ne  # noqa: E402
from smoketest import strip  # noqa: E402

TOL_LEVELS = 0.02     # density; Java takes percentiles from 8-bit code histograms, numpy interpolates


def java_tool(name: str) -> str:
    exe = name + (".exe" if os.name == "nt" else "")
    for d in [os.environ.get("JAVA_HOME"), str(ROOT / "toolchain" / "jdk")]:
        if d and (Path(d) / "bin" / exe).is_file():
            return str(Path(d) / "bin" / exe)
    found = shutil.which(name)
    if not found:
        sys.exit(f"{name} not found: install a JDK or set JAVA_HOME")
    return found


def frames() -> dict:
    s = strip()                                                       # 160 picture rows, rebate, unlit band
    pic = s[:160, :150]                                               # thin (bright) left half of the ramp
    return {
        "FRAME001.PNG": s,
        "FRAME002.PNG": np.ascontiguousarray(s[::-1]),                # rebate at the top
        "FRAME003.PNG": np.concatenate([s[:160], s[52:160], s[160:]]),  # 300 rows: inset 0.015*300 = 4.5
        "FRAME004.PNG": np.concatenate([pic[:, ::-1], pic], 1),        # no border: brightest-pixels base
    }


def main() -> int:
    with tempfile.TemporaryDirectory() as d:
        d = Path(d)
        roll, py_out, build = d / "roll", d / "py", d / "build"
        roll.mkdir()
        for name, img in frames().items():
            Image.fromarray(img).save(roll / name)
        if invert_roll.main([str(roll), "--prefer", "jpeg", "--out", str(py_out)]) != 0:
            print("FAIL: invert_roll failed")
            return 1
        app = ROOT / "app" / "FilmInverter"
        subprocess.run([java_tool("javac"), "-d", str(build), str(app / "src/com/filminverter/engine/NegEngine.java"),
                        str(app / "test/NegEngineDesktopTest.java")], check=True)
        r = subprocess.run([java_tool("java"), "-cp", str(build), "NegEngineDesktopTest", str(roll), "auto",
                            str(py_out)], capture_output=True, text=True)
        print(r.stdout + r.stderr)
        if r.returncode != 0:
            print("FAIL: positives differ (or the Java test failed)")
            return 1
        bad = []
        for ln in r.stdout.splitlines():                              # each frame's base (rebate or fallback)
            if " autoBase " in ln:
                name, _, *v = ln.split()
                py_base = ne.auto_base(ne.load_linear(roll / name))
                diff = float(np.max(np.abs(np.subtract([float(x) for x in v], py_base))))
                print(f"{name} base: java {np.round([float(x) for x in v], 4)}  python {np.round(py_base, 4)}")
                if diff > 1e-3:
                    bad.append(name + " base")
        java = json.loads(next(ln for ln in r.stdout.splitlines() if ln.startswith('{"base"')))
        py = json.loads((py_out / "roll.json").read_text())
        for k, tol in (("base", 1e-3), ("d_lo", TOL_LEVELS), ("d_hi", TOL_LEVELS)):
            diff = float(np.max(np.abs(np.subtract(java[k], py[k]))))
            print(f"{k}: java {np.round(java[k], 4)}  python {np.round(py[k], 4)}  max diff {diff:.4f}")
            if diff > tol:
                bad.append(k)
        if bad:
            print("FAIL: Java and Python differ in " + ", ".join(bad))
            return 1
    print("ENGINE PARITY OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
