# CLAUDE.md: handoff for Claude Code

You are continuing development of **Film Inverter**: an in-camera color-negative inverter for the
owner's **Sony a6500**, built as a PMCA Android app. Read `docs/plan.md` first, then this file.

## Where things stand (0.36, 2026-12-08)

The history is in `docs/testing.md` (one section per release, newest first, with what is still pending on the
camera) and `docs/api-usage/*.md` (probe findings). The README's "What has been tested" table is the summary.

- **Camera app** (`app/FilmInverter`, `com.filminverter`, camera menu "Film Inverter"): opens into inverted live
  view; captured JPEGs are full-resolution positives, the ARW stays the negative. Release APKs use only the Minimal
  theme since 0.33 (the other themes and `FILMINV/THEMES/*.JSN` are a build option: `build --themes`). Features: Black/White/Gamma/Temp/A–B/G–M chips,
  film base calibration (closed loop over measurement shots; saved per film in `FILMINV/FILMS.TXT`), alignment
  check, review captures, develop newest frame with auto-crop, guides, capture delay, silent shutter, Flip,
  Menu › Save (RAW+JPEG / JPEG / RAW), Lens controls (f/, shutter, ISO, EV; tested in 0.33–0.35 with an adapted
  A-mount macro), AF on half-press with focus held between shots. Touch and d-pad/dials both work.
- **Platform facts** (details in `docs/api-usage/`): a6500 = Android 4.1.2 / API 16, 24 MB heap. The CameraEx
  gamma table is 1×1024 u16 LE (10-bit output) and applies to live view and captures; reuse two GammaTables per
  session (many tables hang the camera after exit). Only 8.3 file names work. Release the shutter only after
  Sony's ShutterListener; no picture-size changes in live view; the camera saves one shot per live-view session,
  so the app reopens the camera after every shot (~6 s per shot).
- **Engine**: `engine/negengine.py` (reference, 15 tests in `engine/tests/test_negengine.py`) and
  `NegEngine.java` (LUT port for 8-bit JPEGs, no Android imports) are bit-identical on a real roll; check with
  `test/NegEngineDesktopTest.java` (see its header) or `tool/engine_parity.py`.
- **Desktop tool** `tool/filminverter/`: `python tool/run.py <setup|build|install|develop|theme|card|sidecars|decompile|doctor|udev|gui>`,
  or the single-file executables CI builds on v* tags (`.github/workflows/tool.yml`). Build notes: OpenMemories
  stubs are Jasmin `.j`; the framework compiles against android-16; d8/apksigner run as jars. Paths come from
  `toolchain*/toolchain.json`. Linux/macOS use toolchain-linux/ or toolchain-macos/ (only CI and test boxes have
  run them; camera USB on them is untested).
- **Releases**: the version is in MainActivity's startup log line, AndroidManifest (`versionCode`/`versionName`)
  and `tool/filminverter/__init__.py`; CI refuses to publish a tag that doesn't match them. Release first, then
  report camera tests in `docs/testing.md`.
- Repo is **public** (https://github.com/largen-l/sony-pmca-film-inverter): no personal data or secrets, ever.
- Still open: roll-level analysis across frames, B&W mode.
- US spelling and vocabulary everywhere (color, center, gray, analyze), identifiers included.
- Owner wants the app **touch-friendly wherever possible**; design for both buttons/dials and touch.

## Environment

- Windows PC, project at `A:\auto-film-scan` (local folder keeps the old name; the project is now
  **Film Inverter**, repo `sony-pmca-film-inverter`, camera menu "Film Inverter", package `com.filminverter`). Tool: `.venv\Scripts\python.exe tool\run.py ...` (the venv has numpy etc.).
- The first probe was installed as the earlier name "Neg to Pos" (`com.negtopos`, log `NTPPROBE.TXT`,
  `DCIM/NTPTEST`). After installing Film Inverter, the owner can delete it via the camera's
  Application Management menu.
- Proxmox VM: the camera must be passed through **by USB port**; it changes product ID when
  pmca-console switches it to app-install mode (054C:0AC4 mass storage → 054C:06A8 MTP/install).
- Camera connects over USB in Mass Storage mode for `pmca-console`. Once the owner enables adb via
  OpenMemories: Tweak, `tool/run.py install --adb <apk>` and `adb logcat` are faster.
- The owner installed many apps from https://archive.org/details/sony-playmemories-camera-apps.
  Sony's **Multiple Exposure** APK (and others) can be decompiled locally with `tool/run.py decompile <apk>`.

## Next steps

1. **On the camera (owner):** verify 0.36: calibration at the G–M step limit (neutral and saved) and d-pad
   left/right with Flip on (see the v0.36.0 section of `docs/testing.md`), plus whatever later releases list as
   pending there.
2. Then M2 (Mode A Develop) per `docs/plan.md`.

## Rules

- **Never modify or delete ARW/JPG originals on the card.** Outputs are new files only.
- Never commit Sony code or decompiled output. It stays in `toolchain/` (git-ignored). Only
  hand-written notes in `docs/api-usage/`.
- Java source level 8 (d8 desugars for API 10); no AndroidX, no lambdas needed for clarity; keep
  `NegEngine.java` free of Android imports so it stays desktop-testable.
- Keep `negengine.py` and `NegEngine.java` behaviorally identical; re-run the desktop comparison
  after changing either.
- Settings writes to the camera: read back and verify; IDs can differ between bodies (Recipe Lab).
- Ask the owner before anything that touches the updater shell, service mode, or camera settings
  backup.

## Owner checkpoints (summary)

| When | Owner does |
|---|---|
| Live view research | Provide APK paths from the archive for `tool/run.py decompile` |
| Engine tuning | Shoot test rolls RAW+JPEG with base visible (`scans/rollNN-<stock>/`) |
| Every new APK | Install + quick test on camera, results into `docs/testing.md` |
