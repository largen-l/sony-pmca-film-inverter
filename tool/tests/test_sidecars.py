"""Desktop tool: `sidecars` renames and the darktable white balance merge (no real ARW or rawpy needed)."""
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from filminverter import sidecars  # noqa: E402

# the layout Sidecars.darktable writes on the camera (params shortened)
DTX = ('<?xml version="1.0" encoding="UTF-8"?>\n'
       '<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="XMP Core 4.4.0-Exiv2">\n'
       ' <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">\n'
       '  <rdf:Description rdf:about=""\n'
       '    xmlns:darktable="http://darktable.sf.net/"\n'
       '   darktable:xmp_version="4"\n'
       '   darktable:auto_presets_applied="1"\n'
       '   darktable:iop_order_version="4"\n'
       '   darktable:history_end="1">\n'
       '   <darktable:history>\n    <rdf:Seq>\n     <rdf:li\n'
       '      darktable:num="0"\n      darktable:operation="negadoctor"\n      darktable:enabled="1"\n'
       '      darktable:modversion="2"\n      darktable:params="00"\n'
       '      darktable:multi_name=""\n      darktable:multi_name_hand_edited="0"\n      darktable:multi_priority="0"\n'
       f'      darktable:blendop_version="13"\n      darktable:blendop_params="{sidecars.NO_BLEND}"/>\n'
       '    </rdf:Seq>\n   </darktable:history>\n  </rdf:Description>\n </rdf:RDF>\n</x:xmpmeta>\n')


def test_merge_puts_white_balance_first():
    out = sidecars.darktable_with_wb(DTX, 2.0, 1.5)
    assert 'darktable:history_end="2"' in out
    t = out.index('darktable:operation="temperature"')
    n = out.index('darktable:operation="negadoctor"')
    assert t < n
    assert out.rfind('darktable:num="0"', 0, t) > out.rfind('<rdf:li', 0, t)
    assert out.rfind('darktable:num="1"', 0, n) > out.rfind('<rdf:li', 0, n)
    assert sidecars.darktable_with_wb(out, 2.0, 1.5) == out          # idempotent


def test_merge_rejects_unknown_layout():
    with pytest.raises(ValueError):
        sidecars.darktable_with_wb(DTX.replace("    <rdf:Seq>\n", "  <rdf:Seq>\n"), 2.0, 1.5)


def _roll(tmp_path):
    (tmp_path / "DSC00001.ARW").write_bytes(b"raw")
    (tmp_path / "DSC00001.DTX").write_bytes(DTX.encode())
    (tmp_path / "DSC00001.PP3").write_bytes(b"[Version]\nVersion=353\n")
    return tmp_path


def test_rename_keep_and_force(tmp_path, monkeypatch):
    monkeypatch.setattr(sidecars, "as_shot_wb", lambda raw: (2.0, 1.5))
    d = _roll(tmp_path)
    assert sidecars.fix(d, lambda s: None) == 2
    xmp = (d / "DSC00001.ARW.xmp").read_bytes()
    assert b"\r\n" not in xmp and b'operation="temperature"' in xmp
    assert (d / "DSC00001.ARW.pp3").read_bytes() == b"[Version]\nVersion=353\n"
    assert not (d / "DSC00001.DTX").exists() and not (d / "DSC00001.PP3").exists()
    lines = []
    assert sidecars.fix(d, lines.append) == 0                        # second run: its own .ARW.* files are ignored
    assert not any(s.startswith("  skip") for s in lines)
    (d / "DSC00001.PP3").write_bytes(b"new\n")
    (d / "DSC00001.ARW.pp3").write_bytes(b"edited\n")
    assert sidecars.fix(d, lambda s: None) == 0                       # kept without --force
    assert (d / "DSC00001.ARW.pp3").read_bytes() == b"edited\n"
    assert sidecars.fix(d, lambda s: None, force=True) == 1
    assert (d / "DSC00001.ARW.pp3").read_bytes() == b"new\n"


def test_dtx_kept_until_white_balance_is_known(tmp_path, monkeypatch):
    d = _roll(tmp_path)
    monkeypatch.setattr(sidecars, "as_shot_wb", lambda raw: None)
    sidecars.fix(d, lambda s: None)
    assert (d / "DSC00001.DTX").exists() and (d / "DSC00001.ARW.xmp").exists()
    monkeypatch.setattr(sidecars, "as_shot_wb", lambda raw: (2.0, 1.5))
    assert sidecars.fix(d, lambda s: None) == 1
    assert not (d / "DSC00001.DTX").exists()
    assert b'operation="temperature"' in (d / "DSC00001.ARW.xmp").read_bytes()


def test_bad_raw_does_not_stop_the_run(tmp_path, monkeypatch):
    d = _roll(tmp_path)

    def boom(raw):
        raise OSError("truncated")
    monkeypatch.setattr(sidecars, "as_shot_wb", boom)
    lines = []
    assert sidecars.fix(d, lines.append) == 1                        # the .PP3 still goes through
    assert any("skip DSC00001.DTX: truncated" in s for s in lines)
    assert (d / "DSC00001.DTX").exists()
