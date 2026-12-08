"""
Synthetic tests: build a fake color negative from a known scene with a simple
film model (orange mask + different layer contrasts), run the engine, and check
that (a) gray stays gray, (b) tones stay in order, (c) the roll profile
round-trips. Run:  python -m pytest engine/tests   (or just python test_negengine.py)
"""
import math
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import negengine as ne  # noqa: E402

# crude C-41 model: per-layer contrast (gamma) and base density (orange mask)
LAYER_GAMMA = np.array([0.55, 0.62, 0.70], np.float32)   # R, G, B layers differ
DMIN = np.array([0.20, 0.55, 0.85], np.float32)          # orange mask: blue densest
LIGHT = np.array([0.95, 0.92, 0.97], np.float32)         # slightly uneven light source


def make_negative(scene_lin: np.ndarray, exposure_offset: float = 0.0) -> np.ndarray:
    """Scene linear RGB -> what the camera sees through the negative (linear)."""
    logE = np.log10(np.clip(scene_lin, 1e-4, None)) + exposure_offset
    d = DMIN + LAYER_GAMMA * np.clip(logE + 3.0, 0.0, None)  # no exposure -> density stays at Dmin (clear base)
    return (LIGHT * 10.0 ** (-d)).astype(np.float32) * 1.45  # base lands at ~0.9: exposed to the right


def gray_ramp(h=64, w=256):
    v = np.geomspace(0.01, 1.0, w, dtype=np.float32)
    return np.repeat(np.repeat(v[None, :, None], h, 0), 3, 2)


def color_chart():
    patches = np.array([
        [0.40, 0.20, 0.10], [0.10, 0.30, 0.60], [0.15, 0.45, 0.15],
        [0.60, 0.55, 0.10], [0.50, 0.10, 0.10], [0.18, 0.18, 0.18],
    ], np.float32)
    return np.repeat(np.repeat(patches[None], 40, 0), 40, 1).reshape(40, 6 * 40, 3)


def with_base_strip(neg):
    """Add a strip of clear film base (scene exposure ~0) on the left, like a frame rebate."""
    h, w, _ = neg.shape
    base = make_negative(np.full((h, 12, 3), 1e-4, np.float32))
    return np.concatenate([base, neg], 1)


def test_gray_stays_neutral():
    neg = with_base_strip(make_negative(gray_ramp()))
    base = ne.sample_rect(neg, (0.0, 0.0, 0.03, 1.0))
    prof = ne.RollProfile(base=base.tolist())
    pos = ne.invert(neg, prof)[:, 20:]               # skip the base strip
    spread = (pos.max(axis=2) - pos.min(axis=2))      # per-pixel channel disagreement
    assert float(np.median(spread)) < 0.03, np.median(spread)


def test_tones_monotonic():
    neg = with_base_strip(make_negative(gray_ramp()))
    base = ne.sample_rect(neg, (0.0, 0.0, 0.03, 1.0))
    pos = ne.invert(neg, ne.RollProfile(base=base.tolist()))[:, 20:]
    lum = pos.mean(axis=(0, 2))
    assert np.all(np.diff(lum[2:-2]) >= -1e-3)          # brighter scene -> brighter positive
    assert lum[-1] - lum[0] > 0.8                        # uses most of the range


def test_auto_base_close_to_true_base():
    neg = with_base_strip(make_negative(gray_ramp()))
    true_base = ne.sample_rect(neg, (0.0, 0.0, 0.03, 1.0))
    guess = ne.auto_base(neg)
    assert np.allclose(guess, true_base, rtol=0.15), (guess, true_base)


def test_roll_levels_consistent_across_frames():
    # same chart shot at two exposures within one roll: roll levels keep the gray patch neutral in both
    a = with_base_strip(make_negative(color_chart(), 0.0))
    b = with_base_strip(make_negative(np.concatenate([color_chart(), gray_ramp(40, 240)], 0), 0.3))
    base = ne.sample_rect(a, (0.0, 0.0, 0.03, 1.0))
    prof = ne.calibrate_roll([a, b], ne.RollProfile(base=base.tolist()))
    pa = ne.invert(a, prof)
    gray = pa[5:35, 12 + 5 * 40 + 5: 12 + 6 * 40 - 5].reshape(-1, 3).mean(0)
    assert gray.max() - gray.min() < 0.04, gray


def film_strip(scene):
    """
    Picture + what a real 35 mm scan has below it (probe 2 cat frame): clear rebate (film base) with
    sprocket holes (bare light: brighter than the base and neutral, but not clipped), then an unlit
    black band outside the film.
    """
    neg = make_negative(scene)
    h, w, _ = neg.shape
    rebate = make_negative(np.full((18, w, 3), 1e-4, np.float32))
    for x in range(8, w - 16, 40):                     # holes: 16 px wide every 40 px
        rebate[4:14, x:x + 16] = 0.93
    unlit = np.full((6, w, 3), 0.001, np.float32)
    return np.concatenate([neg, rebate, unlit], 0), rebate[0, 0].copy()


def scene_chart_and_ramp():
    return np.concatenate([color_chart(), gray_ramp(40, 240)], 0)


def test_frame_analysis_finds_picture_and_base():
    strip, true_base = film_strip(scene_chart_and_ramp())
    info = ne.analyze_frame(strip)
    x0, y0, x1, y1 = info.rect
    assert info.border_found
    assert y1 <= 80 and y1 >= 70, info.rect          # picture is rows 0..79; border starts at 80
    assert x0 == 0 and y0 == 0 and x1 == strip.shape[1], info.rect
    assert info.base is not None and np.allclose(info.base, true_base, rtol=0.05), (info.base, true_base)


def test_auto_base_ignores_sprocket_holes():
    strip, true_base = film_strip(scene_chart_and_ramp())
    assert np.allclose(ne.auto_base(strip), true_base, rtol=0.05)


def test_auto_levels_ignore_film_border():
    # fully automatic (auto base, per-frame levels): the gray patch must stay gray despite holes + unlit band
    strip, _ = film_strip(scene_chart_and_ramp())
    pos = ne.invert(strip, ne.RollProfile(base=ne.auto_base(strip).tolist()))
    gray = pos[5:35, 5 * 40 + 5: 6 * 40 - 5].reshape(-1, 3).mean(0)
    assert gray.max() - gray.min() < 0.04, gray


def tilted_strip(slope: float):
    """Chart picture whose bottom edge (picture -> rebate) slopes by `slope` px per px: a slightly rotated film."""
    scene = np.concatenate([color_chart(), gray_ramp(40, 240), gray_ramp(40, 240)], 0)   # 120 x 240
    neg = make_negative(scene)
    base_px = make_negative(np.full((1, 1, 3), 1e-4, np.float32))[0, 0]
    h, w, _ = neg.shape
    out = np.empty((h + 30, w, 3), np.float32)
    for x in range(w):
        edge = int(round(100 + slope * x))                 # picture rows [0, edge), rebate below
        out[:edge, x] = neg[:edge, x]
        out[edge:, x] = base_px
    return out


def test_tilt_measured_from_film_edge():
    slope = 0.026                                           # ~1.5 degrees, clockwise (right side lower)
    info = ne.analyze_frame(tilted_strip(slope))
    assert info.tilt_deg is not None, info
    assert abs(info.tilt_deg - math.degrees(math.atan(slope))) < 0.3, info.tilt_deg


def test_no_tilt_on_straight_strip():
    strip, _ = film_strip(scene_chart_and_ramp())
    info = ne.analyze_frame(strip)
    assert info.tilt_deg is not None and abs(info.tilt_deg) < 0.3, info.tilt_deg


def test_profile_roundtrip(tmp_path=None):
    import tempfile
    p = ne.RollProfile(base=[0.5, 0.3, 0.2], d_lo=[0.1, 0.12, 0.14], d_hi=[1.1, 1.2, 1.3], lo_pct=0.5,
                       hi_pct=99.5, contrast=1.2, gamma=0.85, temp=0.3, tint=-0.2, film_type="bw")
    d = Path(tmp_path or tempfile.mkdtemp())
    p.save(d / "roll.json")
    assert ne.RollProfile.load(d / "roll.json") == p     # every field is non-default, so a lossy to_json fails


def test_bw_roll_levels_neutral():
    # roll-level levels for B&W come from the mean density: one curve, so the output has no color cast
    a, _ = film_strip(scene_chart_and_ramp())
    b, _ = film_strip(scene_chart_and_ramp() * 0.5)
    prof = ne.RollProfile(base=ne.auto_base(a).tolist(), film_type="bw", temp=1.0, tint=0.5)
    prof = ne.calibrate_roll([a, b], prof)
    pos = ne.invert(a, prof)
    assert float(np.abs(pos - pos[..., :1]).max()) < 1e-6
    prof.d_lo, prof.d_hi = [0.1, 0.2, 0.3], [1.0, 1.2, 1.4]           # per-channel levels from a C-41 profile
    pos = ne.invert(a, prof)
    assert float(np.abs(pos - pos[..., :1]).max()) < 1e-6


def test_rgb16_tiff_keeps_16_bits(tmp_path=None):
    import struct
    import tempfile
    px = np.array([[[256, 256, 256], [511, 511, 511], [300, 3000, 30000]]], "<u2")
    data = px.tobytes()
    h, w = px.shape[:2]
    tags = [(256, 3, 1, w), (257, 3, 1, h), (258, 3, 3, None), (259, 3, 1, 1), (262, 3, 1, 2),
            (273, 4, 1, None), (277, 3, 1, 3), (278, 3, 1, h), (279, 4, 1, len(data)), (284, 3, 1, 1)]
    bps_off = 8 + 2 + 12 * len(tags) + 4
    data_off = bps_off + 6
    ifd = struct.pack("<H", len(tags))
    for tag, typ, count, val in tags:
        val = {258: bps_off, 273: data_off}.get(tag, val)
        if typ == 3 and count == 1:
            ifd += struct.pack("<HHIHH", tag, typ, count, val, 0)
        else:
            ifd += struct.pack("<HHII", tag, typ, count, val)
    f = Path(tmp_path or tempfile.mkdtemp()) / "rgb48.tif"
    f.write_bytes(b"II*\x00" + struct.pack("<I", 8) + ifd + struct.pack("<I", 0) + struct.pack("<HHH", 16, 16, 16) + data)
    lin = ne.load_linear(f)
    assert lin[0, 0, 0] < lin[0, 1, 0]                                   # 256 and 511 were both code 1 at 8 bits
    assert np.allclose(lin[0, 2], ne.srgb_to_linear(px[0, 2] / 65535.0), rtol=1e-4)


def test_invert_roll_survives_bare_light_frame(tmp_path=None):
    import tempfile
    from PIL import Image
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
    import invert_roll
    d = Path(tmp_path or tempfile.mkdtemp())
    roll = d / "roll"
    roll.mkdir()
    strip, _ = film_strip(scene_chart_and_ramp())
    Image.fromarray((ne.linear_to_srgb(strip) * 255 + 0.5).astype(np.uint8)).save(roll / "A.PNG")
    Image.fromarray(np.full((60, 80, 3), 255, np.uint8)).save(roll / "B.PNG")        # bare light, no film
    assert invert_roll.main([str(roll), "--out", str(d / "out")]) == 0
    assert (d / "out" / "A_POS.JPG").exists() and not (d / "out" / "B_POS.JPG").exists()


def test_invert_roll_skips_app_captures(tmp_path=None):
    import tempfile
    from PIL import Image
    import invert_roll
    card = Path(tmp_path or tempfile.mkdtemp())
    roll = card / "DCIM" / "100MSDCF"
    roll.mkdir(parents=True)
    (card / "FILMINV").mkdir()
    (card / "FILMINV" / "CAPTURED.TXT").write_text("DCIM/100MSDCF/DSC00002.JPG\nDSC00003.JPG\n")
    for n in ("DSC00001", "DSC00002", "DSC00003"):
        Image.fromarray(np.full((8, 8, 3), 128, np.uint8)).save(roll / f"{n}.JPG")
    names = [p.name for p in invert_roll.pick_sources(roll, "raw", invert_roll.card_skip_list(roll))]
    assert names == ["DSC00001.JPG"], names
    assert len(invert_roll.pick_sources(roll, "raw")) == 3


def test_srgb_roundtrip():
    x = np.linspace(0, 1, 101, dtype=np.float32)
    assert np.allclose(ne.linear_to_srgb(ne.srgb_to_linear(x)), x, atol=1e-5)


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_"):
            fn()
            print("ok", name)
