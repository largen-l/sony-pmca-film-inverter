# Film Inverter

In-camera **color negative inversion** for the **Sony a6500**, built as a PlayMemories Camera App (PMCA),
installed with [Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE). Plus a desktop reference engine.

> Status: **early (0.36)**: inverted live view and in-camera positives work; calibration features are new
> and still being tested on the camera. Not ready for everyday use.
> Unofficial, not affiliated with Sony. Installing custom apps is at your own risk.

**Cameras:** tested on the a6500 only. Other Sony bodies with PlayMemories Camera Apps may work: see
[docs/cameras.md](docs/cameras.md) for the list, and please
[report how it went](https://github.com/largen-l/sony-pmca-film-inverter/issues/new?template=camera_report.yml) on yours.

## Goals

- Shoot film negatives with the a6500 (copy stand / light source) and get **positives in camera**.
- **The RAW is never touched.** The camera writes its ARW as usual; the app adds a positive JPEG
  (and optionally a Lightroom/ACR XMP sidecar that opens the ARW pre-inverted).
- Output is chosen in the app (Menu › Save): RAW+JPEG, JPEG only or RAW only.
- **Manual controls** throughout; roll-level calibration (custom WB on the film base, exposure locked
  per roll, black/white points from the whole roll) so frames match like a lab scan.
- Inverted **live view**: the camera's own image processor shows the positive (works since the early probes).

## Layout

| Path | What |
|---|---|
| `engine/` | Python reference engine (`negengine.py`) + batch CLI (`invert_roll.py`) + tests |
| `app/FilmInverter/` | The camera app (Java, Android API 10; the a6500 runs Android 4.1) |
| `app/FilmInverter/src/.../engine/NegEngine.java` | LUT-based port of the engine for 8-bit camera JPEGs |
| `tool/` | **Desktop tool** (Windows, macOS, Linux): CLI + GUI for setup, build, install, develop, themes |
| `docs/` | Plan, checkpoints, API findings |
| `toolchain*/`, `scans/`, `build/`, `dist/` | Local only (git-ignored) |

## On the camera (0.36)

The app opens straight into **inverted live view**: the camera's own image processor applies an inverted
tone curve, so live view and captured JPEGs are positives (the RAW stays the untouched negative).

- **Chips / up-down**: Black, White, Gamma, Temp, A–B, G–M. **Slider / left-right / dials**: adjust. Double-tap
  the slider to reset. **Center**: positive ↔ negative. **Shutter / round button**: capture.
- **Menu**: *Calibrate film base* (makes the clear film base neutral with the camera's white balance: the
  orange mask stops turning blue, and the base becomes the black point),
  *Film* (saved base measurements, one per film: choosing one loads its white balance and black point with no shots; calibrating saves to the selected film, or as a new "Film N". Names can be edited in `FILMINV/FILMS.TXT`), *Check alignment* (measures the film edge angle and says which way to rotate), *Review captures*
  (browse the positives the app made; left/right or the dials, or tap the screen's left/right third), alignment guides,
  2 s capture delay, silent shutter, display flip, *Develop newest frame* (in-camera positive of the
  newest RAW+JPEG negative shot outside the app, auto-cropped), log, reset roll, exit.
- **Lens controls** (Menu, off by default; for lenses with electronic contacts): adds an *Exposure ›* page of
  chips for **f/**, **Shutter**, **ISO** and **EV**, a status pill with the current exposure, and autofocus on a
  shutter half-press. Aperture moves in A/M mode and shutter speed in S/M (the mode dial is physical; the app
  tells you if a step had no effect). Like the camera's own dials, these settings stay after the app exits.
  With a fully manual lens leave it off; when the app sees an electronic lens it points you to it.
  EV only applies in P, A and S (or M with ISO Auto); the shutter stops at 30" (never BULB). First tested in 0.33
  with an A-mount macro lens on an LA-EA2 adapter; 0.34 fixes the shutter control.
- **Autofocus lenses:** with the camera in AF, the app focuses once (first shot, or a shutter half-press) and then
  holds that focus for the following shots, so the lens doesn't move between frames. To focus again, half-press
  and hold for about a second. If
  focus can't be found (common on flat film), the shot is still taken; set the lens to MF and focus by hand then.
  With the lens or the camera set to MF, the app never touches focus.
- Every shot takes about 6 s: the camera saves only one shot per live-view session, so the app closes and reopens
  the camera after each one. Measurement shots (calibration: usually 2) are small JPEGs listed in `FILMINV/MEASURE.TXT`.
- **Save** (Menu): RAW+JPEG, JPEG only, or RAW only (review then uses the preview inside the ARW).
- **Sidecars** (Menu): a settings file next to each ARW so it opens as a positive in **Lightroom / Camera Raw**,
  **darktable** or **RawTherapee**. darktable and RawTherapee need one step after copying the card:
  `filminverter sidecars <folder>`. Details, tuning and Lightroom test steps: [docs/sidecars.md](docs/sidecars.md).
- Calibration and levels are kept per roll in `FILMINV/ROLL.TXT`.
- **Themes**: the app uses the Minimal look. The other 7 built-in themes and theme files from the card
  (`FILMINV/THEMES/*.JSN`, made in the desktop tool's **Themes** tab or with `filminverter theme ...`) are a
  build option: `python tool/run.py build --themes`. Release APKs leave them out.
- Every camera setting the app changes is restored when it exits, except the exposure settings from Lens controls
  (see above).

## Desktop tool (Windows, macOS, Linux)

One program, `filminverter`, as a window (run it with no arguments) or a command line:

| Command | What it does |
|---|---|
| `filminverter` / `gui` | Window with Camera, Develop, Themes and Developer tabs |
| `doctor` | Checks this system and prints the exact install command for anything missing |
| `install [apk] [--latest]` | Installs the app on the camera (USB Mass Storage mode), retrying through the mode switch |
| `develop <folder> [--prefer raw] [--crop]` | Inverts a folder of scans on the computer (originals untouched) |
| `sidecars [folder]` | Readies the camera's darktable/RawTherapee sidecars (rename + white balance), see [docs/sidecars.md](docs/sidecars.md) |
| `theme list / export / install` | Camera UI themes (8.3 file names, as the camera requires) |
| `card find / logs` | Finds the camera card; copies the app's log and outputs to the computer |
| `setup`, `build [--themes]` | Developer: download the toolchain (~1 GB) and build the camera app (needs a source checkout; `--themes` adds the 8 UI themes) |
| `decompile <apk>`, `udev` | Developer: inspect a camera app; Linux USB permission rule |

**Get it:** single-file executables are attached to each [GitHub release](../../releases) (built and tested
by CI). Or from source: `pip install -r tool/requirements.txt`, then `python tool/run.py`.

**App signing:** release APKs (v0.29.4 on) are all signed with the project's key, so a newer release installs
over an older one. If you `build` the app yourself, it is signed with a key generated on your computer
(`debug.keystore` in your toolchain folder, never shared). The camera only accepts an update signed with the
same key as the installed app, so when switching between your own builds and release APKs, uninstall
Film Inverter once on the camera (Menu › Application Management) first; otherwise the install stops with
"Communication error 100". To sign your builds with another keystore, set `FI_KEYSTORE` to its path, and
`FI_KEYSTORE_PASS`, `FI_KEY_ALIAS` and `FI_KEY_PASS` if they differ from the defaults (`android`, `fi`, same as
the store password); a missing `FI_KEYSTORE` file stops the build instead of creating a new key.
Project key certificate, SHA-256 (check with `keytool -printcert -jarfile FilmInverter-vX.apk`):
`56:3D:9C:58:F3:24:D8:C6:10:FB:94:10:AA:13:BC:7F:EE:F1:EB:D1:4A:8F:74:0C:0E:28:A3:CB:89:8B:5D:9B`.

**Per system:**
- **Windows:** run `filminverter-windows-x64.exe`. Nothing else needed.
- **macOS:** `filminverter-macos-arm64` (Apple Silicon). The file isn't signed: the first time, right-click ›
  Open, or run `xattr -d com.apple.quarantine filminverter-macos-arm64`.
- **Linux (Debian/Ubuntu, Fedora, Arch):** `chmod +x filminverter-linux-x64`. For camera installs you need
  libusb and a one-time USB permission rule (`filminverter udev` prints it). `filminverter doctor` names the
  right packages for your distro, e.g. `sudo apt install libusb-1.0-0`, `sudo dnf install libusb1`,
  `sudo pacman -S libusb`.
- **Linux on ARM (Raspberry Pi 4/5, ARM servers):** `filminverter-linux-arm64`, same steps. Building the camera
  app there also needs the distro's `aapt`, `zipalign` and `adb`, because Google only ships them for x86_64
  (Debian/Ubuntu: `sudo apt install aapt zipalign adb`; `setup` tells you if they're missing).

### What has been tested

| | Windows 10/11 x64 | macOS (Apple Silicon) | macOS (Intel) | Debian/Ubuntu | Linux ARM64 | Fedora | Arch |
|---|---|---|---|---|---|---|---|
| Engine tests, develop (JPEG + RAW) | ✅ owner's PC + CI | ✅ CI | – | ✅ CI (Ubuntu 22.04) | ✅ Debian 13 VM | – | – |
| Executable runs (smoke test: CLI, themes, develop a synthetic negative) | ✅ owner's PC + CI | ✅ CI | ✅ CI (macOS 15) | ✅ CI (Ubuntu 22.04/24.04, Debian 12 containers) | ✅ Debian 13 VM (built there) | ✅ CI (Fedora 41 container) | ✅ CI (Arch container) |
| GUI opens | ✅ (screenshots checked) + CI | ✅ CI | ❓ | ✅ CI (virtual display) | ✅ Debian 13 VM (virtual display) | ❓ | ❓ |
| Toolchain setup + app build | ✅ | ❓ | ❓ | ✅ CI (Ubuntu 22.04) | ✅ Debian 13 VM (distro aapt/zipalign/adb) | ❓ | ❓ |
| Install on the camera | ✅ (pmca-console, Proxmox VM USB passthrough) | ❓ | ❓ | ❓ | ✅ Debian 13 VM (Proxmox USB port passthrough) | ❓ | ❓ |
| Card detection / logs | ✅ code path, ❓ with the new tool | ❓ | ❓ | ❓ | ✅ Debian 13 VM (card mounted under /mnt) | ❓ | ❓ |

Details per release: [docs/testing.md](docs/testing.md).
✅ tested (CI = the GitHub Actions workflow `.github/workflows/tool.yml`, all green on 2026-11-20) ·
❓ needs testing on real hardware · – not separately tested (same code as the column next to it).
Camera USB on macOS/Linux is the biggest unknown: Sony-PMCA-RE runs from source with libusb on Linux, and
its macOS binary is Intel-only, so Apple Silicon uses Rosetta. GUI on Fedora/Arch is the same Tk code as
Ubuntu but needs the distro's Tk package (`filminverter doctor` names it).

Desktop engine directly (from source): `python engine/invert_roll.py scans/roll01 --crop` and
`python -m pytest engine/tests`.

## How the inversion works

1. Linearize the scan (sRGB decode for JPEG; linear half-size demosaic for RAW).
2. Divide each channel by the **film base** color (clear unexposed film) → removes the orange mask.
3. Convert to density `D = -log10(v / base)`.
4. Per-channel black/white points in density from the **whole roll** (0.1 / 99.9 percentiles), measured on
   each frame's **picture area** only (film border, sprocket holes and unlit edges found and excluded
   automatically; the film base is taken from the clear rebate) → neutral grays and consistent color.
5. Print-style tone curve (contrast, gamma, temp/tint) → output.

For 8-bit camera JPEGs this whole chain is three 256-entry lookup tables, which is why it is cheap
enough for the camera's Cortex-A5 CPUs.

## Authorship

All code, scripts and documentation in this repository were written by **Claude** (Anthropic's AI
model), working in [Claude Code](https://claude.com/claude-code) and directed by the repository owner,
who set the goals, owns the camera and runs the on-camera tests. Commits carry a
`Co-Authored-By: Claude` trailer. The parts adapted from other projects are listed under Credits.

## Credits

`SonyActivity.java` and `ExitCompletedReceiver.java` are adapted from
[PMCADemo](https://github.com/ma1co/PMCADemo) (MIT, © 2015 ma1co).
[Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE) and
[OpenMemories](https://github.com/ma1co/OpenMemories-Framework) by ma1co and contributors;
[Recipe Lab](https://github.com/voxivoid/recipe-lab-sony-pmca) for showing what settings writes look like on these bodies.

## License

MIT (see `LICENSE`). No Sony code is included in this repository; decompiled output stays in the
git-ignored `toolchain/` folder.
