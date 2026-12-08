"""Put the camera's raw-editor sidecars under the names darktable and RawTherapee read.

The camera can only create 8.3 file names, so it writes (next to each DSC00001.ARW):
  DSC00001.XMP  Lightroom / Camera Raw  (already the right name, nothing to do)
  DSC00001.DTX  darktable    -> DSC00001.ARW.xmp, plus the ARW's as-shot white balance (see below)
  DSC00001.PP3  RawTherapee  -> DSC00001.ARW.pp3
Run this on the copied folder, before importing it into darktable; with no folder it works in place on the card's
DCIM (renames there and removes the camera's .DTX/.PP3). ARW and JPEG files are never touched; an existing
.ARW.xmp/.ARW.pp3 (your edits, or the empty one darktable writes on import) is kept unless --force.

darktable's negative module needs the film base neutral, i.e. white balance "as shot", but its white balance module
stores the multipliers themselves, and Sony keeps them encrypted in the ARW where the camera app can't read them.
So the darktable sidecar gets that entry here, from rawpy. Must match Sidecars.darktableWithWb in the camera app.
"""
from __future__ import annotations

import math
import os
import struct
from pathlib import Path

RENAMES = ((".DTX", ".xmp"), (".PP3", ".pp3"))
NO_BLEND = "gz11eJxjYGBgkGAAgRNODGiAEV0AJ2iwh+CRyscOAAdeGQQ="


def darktable_wb_entry(red: float, blue: float) -> str:
    hexp = struct.pack("<4fi", red, 1.0, blue, 1.0, 0).hex()       # temperature v4, preset 0 = as shot
    return ("     <rdf:li\n      darktable:num=\"0\"\n      darktable:operation=\"temperature\"\n      darktable:enabled=\"1\"\n"
            f"      darktable:modversion=\"4\"\n      darktable:params=\"{hexp}\"\n"
            "      darktable:multi_name=\"\"\n      darktable:multi_name_hand_edited=\"0\"\n      darktable:multi_priority=\"0\"\n"
            f"      darktable:blendop_version=\"13\"\n      darktable:blendop_params=\"{NO_BLEND}\"/>\n")


HISTORY_ANCHOR = "<darktable:history>\n    <rdf:Seq>\n"


def darktable_with_wb(xmp: str, red: float, blue: float) -> str:
    """Add the white balance as history entry 0 (negadoctor becomes 1). Only for the camera's own layout: raises
    ValueError otherwise, rather than writing a broken history."""
    if 'darktable:operation="temperature"' in xmp:
        return xmp
    if (xmp.count(HISTORY_ANCHOR) != 1 or xmp.count('darktable:num="0"') != 1
            or xmp.count('darktable:history_end="1"') != 1):
        raise ValueError("unexpected darktable sidecar layout")
    return (xmp.replace('darktable:history_end="1"', 'darktable:history_end="2"')
               .replace('darktable:num="0"', 'darktable:num="1"')
               .replace(HISTORY_ANCHOR, HISTORY_ANCHOR + darktable_wb_entry(red, blue)))


def as_shot_wb(raw: Path):
    """(red, blue) multipliers normalized to green, or None without rawpy or without usable multipliers."""
    try:
        import rawpy
    except ImportError:
        return None
    with rawpy.imread(str(raw)) as r:
        wb = r.camera_whitebalance
    if not wb[1] or not all(math.isfinite(x) for x in wb[:3]):
        return None
    return wb[0] / wb[1], wb[2] / wb[1]


def _write(dst: Path, text: str) -> None:
    """LF line endings on every OS (as the camera writes them), via a temp file so an interruption leaves no
    partial sidecar behind."""
    tmp = dst.with_name(dst.name + ".tmp")
    tmp.write_bytes(text.encode("utf-8"))
    os.replace(tmp, dst)


def fix(folder: Path, log, force: bool = False, recursive: bool = True) -> int:
    folder = Path(folder)
    if not folder.is_dir():
        raise RuntimeError(f"not a folder: {folder}")
    files = folder.rglob("*") if recursive else folder.iterdir()
    done = skipped = 0
    warned = [False]
    for f in sorted(files):
        if not f.is_file() or "." in f.stem:          # only the camera's 8.3 names, not NAME.ARW.pp3 etc.
            continue
        for src_ext, dst_ext in RENAMES:
            if f.suffix.upper() != src_ext:
                continue
            try:
                if _fix_one(f, src_ext, dst_ext, force, log, warned):
                    done += 1
                else:
                    skipped += 1
            except Exception as e:                    # noqa: BLE001  (one bad file must not stop the rest)
                log(f"  skip {f.name}: {e}")
                skipped += 1
            break
    log(f"{done} sidecar(s) ready, {skipped} skipped; Lightroom's .XMP files need no change")
    return done


def _fix_one(f: Path, src_ext: str, dst_ext: str, force: bool, log, warned: list) -> bool:
    raw = next((r for r in f.parent.glob(f.stem + ".*") if r.suffix.upper() == ".ARW"), None)
    if raw is None:
        log(f"  skip {f.name}: no {f.stem}.ARW next to it")
        return False
    dst = raw.with_name(raw.name + dst_ext)
    text = f.read_text(encoding="utf-8")
    existed = dst.exists()
    if existed and not force:
        # a .DTX still here means an earlier run had no white balance; finish it only if the sidecar is unedited
        unedited = (src_ext == ".DTX" and 'darktable:operation="temperature"' not in text
                    and dst.read_text(encoding="utf-8") == text)
        if not unedited:
            log(f"  keep {dst.name} (exists; --force replaces it)")
            return False
    note = ""
    keep_src = False
    if src_ext == ".DTX":
        wb = as_shot_wb(raw)
        if wb is None:
            if not warned[0]:
                log("  note: no as-shot white balance (rawpy is not installed: pip install rawpy), so darktable "
                    "sidecars get none; the .DTX files are kept and a later run adds it")
                warned[0] = True
            if existed and not force:
                log(f"  keep {dst.name} (white balance still missing)")
                return False
            keep_src = True
            note = f" (no white balance yet, kept {f.name})"
        else:
            try:
                text = darktable_with_wb(text, *wb)
                note = f" (white balance as shot: R {wb[0]:.3f} B {wb[1]:.3f})"
            except ValueError as e:
                note = f" ({e}, white balance not added)"
    _write(dst, text)
    if not keep_src:
        f.unlink()
    log(f"  {f.name} -> {dst.name}{note}")
    return True
