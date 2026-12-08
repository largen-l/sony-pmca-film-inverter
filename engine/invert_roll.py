"""
Batch-invert a folder of negative scans (the desktop twin of the camera's "Develop" mode).

Examples
--------
  # auto base + roll-level levels, write positives to <folder>/positives
  python invert_roll.py scans/roll01

  # base sampled from a rectangle (fractions x0 y0 x1 y1) on frame DSC01234
  python invert_roll.py scans/roll01 --base-frame DSC01234.ARW --base-rect 0.01 0.4 0.03 0.6

  # reuse a saved profile, punchier, slightly warm
  python invert_roll.py roll01 --profile roll01/roll.json --contrast 1.3 --temp 0.5

The app's own captures and measurement shots (listed in FILMINV/CAPTURED.TXT on the card, found in the
folder or any folder above it) are skipped, like the in-camera Develop does; --no-skip-list keeps them.

Source files are never modified.
"""
from __future__ import annotations

import argparse
import sys
import time
from pathlib import Path

import numpy as np

import negengine as ne

IMG_EXTS = {".jpg", ".jpeg", ".tif", ".tiff", ".png"} | ne.RAW_EXTS


def card_skip_list(folder: Path) -> tuple[Path, set[str]] | None:
    """FILMINV/CAPTURED.TXT from the folder or the nearest folder above it (the card root): (root, upper-cased
    entries). Entries are paths on the card such as DCIM/100MSDCF/DSC01234.JPG; older lists hold bare names."""
    for d in [folder.resolve(), *folder.resolve().parents]:
        f = d / "FILMINV" / "CAPTURED.TXT"
        if f.is_file():
            lines = f.read_text(encoding="utf-8", errors="replace").splitlines()
            return d, {ln.strip().upper() for ln in lines if ln.strip()}
    return None


def pick_sources(folder: Path, prefer: str, skip: tuple[Path, set[str]] | None = None) -> list[Path]:
    """One source per frame: prefer raw (or jpeg) when both exist for the same stem. Stems with a file in
    `skip` (see card_skip_list) are left out."""
    by_stem: dict[str, list[Path]] = {}
    skipped: set[str] = set()
    for p in sorted(folder.iterdir()):
        if p.suffix.lower() in IMG_EXTS and not p.stem.endswith("_POS"):
            by_stem.setdefault(p.stem, []).append(p)
            if skip is not None:
                root, names = skip
                try:
                    rel = p.resolve().relative_to(root).as_posix().upper()
                except ValueError:
                    rel = ""
                if rel in names or p.name.upper() in names:
                    skipped.add(p.stem)
    if skipped:
        print(f"skipping {len(skipped)} of the app's own captures and measurement shots (FILMINV/CAPTURED.TXT)")
    out = []
    for stem, files in by_stem.items():
        if stem in skipped:
            continue
        raws = [f for f in files if f.suffix.lower() in ne.RAW_EXTS]
        others = [f for f in files if f.suffix.lower() not in ne.RAW_EXTS]
        if prefer == "raw":
            out.append((raws or others)[0])
        else:
            out.append((others or raws)[0])
    return out


def all_clipped(img: np.ndarray) -> bool:
    """Bare light only (no film in the frame): no density to measure."""
    return not (img < ne.CLIP).all(axis=2).any()


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("folder", type=Path)
    ap.add_argument("--out", type=Path, help="output folder (default: <folder>/positives)")
    ap.add_argument("--prefer", choices=["raw", "jpeg"], default="raw")
    ap.add_argument("--profile", type=Path, help="load an existing roll profile JSON")
    ap.add_argument("--base-frame", help="file name to sample the film base from")
    ap.add_argument("--base-rect", type=float, nargs=4, metavar=("X0", "Y0", "X1", "Y1"),
                    help="sample the base from this rectangle (fractions) of --base-frame")
    ap.add_argument("--film", choices=["c41", "bw", "slide"], help="film type (default c41, or the profile's)")
    ap.add_argument("--per-frame-levels", action="store_true", help="levels per frame instead of per roll")
    ap.add_argument("--contrast", type=float)
    ap.add_argument("--gamma", type=float)
    ap.add_argument("--temp", type=float)
    ap.add_argument("--tint", type=float)
    ap.add_argument("--max-side", type=int, default=0, help="downscale longest side (0 = full)")
    ap.add_argument("--crop", action="store_true", help="auto-crop each positive to its picture area (no film border)")
    ap.add_argument("--no-skip-list", action="store_true",
                    help="also develop the files FILMINV/CAPTURED.TXT lists (the app's captures and measurement shots)")
    args = ap.parse_args(argv)
    if args.profile and not args.profile.is_file():
        ap.error(f"--profile {args.profile} not found")
    if args.base_rect and not args.base_frame:
        ap.error("--base-rect needs --base-frame (the frame to sample it from)")

    skip = None if args.no_skip_list else card_skip_list(args.folder)
    sources = pick_sources(args.folder, args.prefer, skip)
    if not sources:
        print("no images found", file=sys.stderr)
        return 1
    out_dir = args.out or (args.folder / "positives")
    if args.base_frame and not any(p.name == args.base_frame for p in sources):
        print(f"--base-frame {args.base_frame} not found", file=sys.stderr)
        return 1

    def load(p: Path) -> np.ndarray:
        img = ne.load_linear(p)
        if args.max_side and max(img.shape[:2]) > args.max_side:
            s = int(np.ceil(max(img.shape[:2]) / args.max_side))
            img = np.ascontiguousarray(img[::s, ::s])          # a copy: the full-size array can be freed
        return img

    prof = ne.RollProfile.load(args.profile) if args.profile else None
    if prof is not None and args.film:
        prof.film_type = args.film
    need_base = prof is None
    need_levels = not args.per_frame_levels and (prof is None or prof.d_lo is None or prof.d_hi is None)

    # Pass 1, one frame in memory at a time: the base and the pixels the roll's levels are measured on.
    clipped: set[Path] = set()
    bases: list[np.ndarray] = []
    base = None
    samples: list[np.ndarray] = []
    if need_base or need_levels:
        t0 = time.time()
        for p in sources:
            img = load(p)
            if all_clipped(img):
                print(f"  {p.name}: bare light only (no film?), left out of the roll's base and levels", file=sys.stderr)
                clipped.add(p)
                continue
            info = ne.analyze_frame(img)
            if need_base:
                if args.base_frame:
                    if p.name == args.base_frame:
                        base = ne.sample_rect(img, tuple(args.base_rect)) if args.base_rect else ne.auto_base(img, info=info)
                else:
                    try:
                        bases.append(ne.auto_base(img, info=info))
                    except ValueError as e:
                        print(f"  {p.name}: no film base ({e}), left out of the roll's base", file=sys.stderr)
            if need_levels:
                samples.append(ne.level_samples(img, info))
            del img
        print(f"measured {len(sources)} frames in {time.time() - t0:.1f}s")

    if need_base:
        if args.base_frame and base is None:
            print(f"--base-frame {args.base_frame} is bare light only: no film base to sample", file=sys.stderr)
            return 1
        if not args.base_frame:
            if not bases:
                print("no film base found in any frame (all bare light?) - lower the exposure", file=sys.stderr)
                return 1
            # auto: median of each frame's auto_base (the rebate base from analyze_frame, else the brightest
            # unclipped pixels)
            base = np.median(np.stack(bases), axis=0)
        prof = ne.RollProfile(base=np.asarray(base).tolist(), film_type=args.film or "c41")

    for k in ("contrast", "gamma", "temp", "tint"):
        v = getattr(args, k)
        if v is not None:
            setattr(prof, k, v)

    if args.per_frame_levels:
        prof.d_lo = prof.d_hi = None
    elif need_levels:
        if not samples:
            print("no frame with film in it to measure levels on", file=sys.stderr)
            return 1
        prof = ne.calibrate_roll_samples(samples, prof)
    samples = []

    out_dir.mkdir(parents=True, exist_ok=True)
    prof.save(out_dir / "roll.json")
    print("base (linear RGB):", np.round(prof.base, 4))

    # Pass 2: invert, analyze, crop and save one frame at a time.
    for p in sources:
        if p in clipped:
            print(f"  {p.name}: skipped (bare light only)")
            continue
        t = time.time()
        img = load(p)
        pos = ne.invert(img, prof)
        info = ne.analyze_frame(img)
        if args.crop:
            pos = ne.crop_to_picture(pos, info)
        ne.save_srgb(pos, out_dir / f"{p.stem}_POS.JPG")
        tilt = "" if info.tilt_deg is None else f", film edge tilt {info.tilt_deg:+.2f} deg"
        print(f"  {p.name} -> {p.stem}_POS.JPG  ({time.time() - t:.2f}s{tilt})")
        del img, pos
    print(f"done -> {out_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
