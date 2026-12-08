# Test reports

What was tested, on what, and what came out. The summary table is in the README ("What has been tested");
this file has the details. Newest first. Every release is published before its hardware testing finishes, and
its section here is updated as results come in.

## v0.37.0: review fixes (2026-12-08)

**Not tested on the camera yet.**

A full code review of 0.36 found 75 items; this release fixes them. What changes for you:

- **No changes while busy:** while a shot is saving or a calibration runs, the curve, white balance, mode and
  exposure controls (and Film, Save, Silent shutter, Lens controls, Circle shape, Reset roll) only say "Busy".
- **Focus and lenses:** half-press autofocus works again after a shot; an adapted lens that is slow to answer
  after a shot is still treated as electronic; after one 15 s lens timeout (manual lens mounted) later shots don't wait.
- **Calibration:** a failed calibration goes back to the best measured (or previous) white balance; measurements
  work with Save: RAW only; the G–M tolerance no longer counts the step's color-temperature change.
- **Saved files:** FILMS.TXT and ROLL.TXT are written safely (temporary file, then renamed); an unreadable
  FILMS.TXT is never overwritten. Old ROLL.TXT values are range-checked.
- **Controls and screens:** f/ and shutter stepping no longer overshoot; shutter labels from 1/4 s to 1 s are
  correct; the menu and toasts show on top of the log; Review follows Flip and copes with fast dial turns;
  sliders don't reset on a quick second drag; the theme choice survives restarts.
- **Develop:** works without a film border (base from the brightest unclipped pixels, like the desktop engine),
  refuses all-clipped frames, and never overwrites an existing FILMINV file. The app's own captures are skipped.
- **Pause and exit:** pausing during a shot or calibration no longer reopens the camera; leaving the app restores
  the camera's own white balance, file format and focus mode. The log is written in order and complete.
- **Desktop tool and CI:** decompiled output stays in `toolchain/`; pinned dependencies and reference sources;
  `install` works without the build toolchain; Linux udev rule uses `uaccess`; Java/Python engine parity runs in
  CI; releases are checked against the version numbers.

Pending on the camera:

| Test | Result |
|---|---|
| While "Saving..." or a calibration runs: center button, dials and d-pad only show "Busy"; curve, WB and mode don't change; Menu, Guides and Show log still work; Film, Save, Silent shutter, Lens controls, Circle shape and Reset roll show "Busy" | pending |
| AF lens on the LA-EA2, Lens controls off: full press in one motion, then half-press after the shot autofocuses (also when the log says "no lens info") | pending |
| Calibrate with the LA-EA2 lens: shots are found even after a long "lens answered after" wait, no "no new JPG after 15000 ms" | pending |
| Calibrate with Save: RAW only: measurements work, any fallback shot is RAW+JPEG | pending |
| Failed calibration (lens covered): Temp and G–M go back to the previous or best measured value | pending |
| Calibrate the film base: log shows a G–M limit near 0.05 (not 0.10); check whether it saves as neutral | pending |
| FILMS.TXT and ROLL.TXT survive an app restart; no FILMS.TMP or ROLL.TMP left on the card; ROLL.TXT from 0.36 loads with the same values | pending |
| Optional: a broken copy of FILMS.TXT shows "FILMS.TXT unreadable" and a calibration doesn't change it | pending |
| Calibrate, reset Temp, A–B and G–M, capture RAW+JPEG with sidecars on: toast says "no sidecars: base white balance not active" | pending |
| Pause the app (power save, mode dial, USB) during a shot and during a calibration: live view comes back; leaving restores the camera's WB, file format and focus mode | pending |
| Focus held: several shots in a row stay in manual focus; leaving the app goes back to AF; a failed half-press AF says focus stays where the search stopped | pending |
| Drag Temp, A–B and G–M quickly: live view follows smoothly; leaving right after a shot restores the camera's own WB | pending |
| Lens controls: 3 quick dial clicks on f/ and shutter move exactly 3 thirds; f/ steps the right way even when turned while it shows "f/-" | pending |
| Shutter from 1/4 s to 1 s reads 1/4, 0.3", 0.4", 0.5", 0.6", 0.8", 1" | pending |
| Electronic lens, then a lens without contacts in the same session: first shot waits 15 s, later shots don't | pending |
| EV in M with fixed ISO still shows "EV has no effect" once; f/, shutter and ISO step as before | pending |
| Show log, then MENU: menu on top and usable; log follows new lines; Film/Save/Sidecars toasts show over the menu | pending |
| Minimal theme with Lens controls on: toasts stay below the f/ and shutter pill | pending |
| Flip on, Review: d-pad follows the flipped screen, dials unchanged; keys, dials, center, menu, shutter and half-press work normally and flipped | pending |
| Review: spin quickly through 10+ positives: no crash, no "(could not open)", last frame shown | pending |
| Sliders: drag Black, release, drag again quickly: no reset; two quick taps still reset | pending |
| Theme (themes build): selection survives a restart and a new theme file; a corner radius over 40 draws as 40 | pending |
| Circle shape steps as before; first-start layout matches 0.36 | pending |
| Develop newest frame: a RAW+JPEG negative shot outside the app develops (with or without film border; colors may differ slightly without one); the app's own POS/NEG shots are skipped; a second develop says the file exists; no DEVELOP.TMP left | pending |
| Develop an all-clipped frame (bare light): "is all bare light (clipped)" toast, no file written | pending |
| Gamma row and live view look normal | pending |
| FIPROBE.TXT: all lines in time order, including onPause and settings-restored at the end; first line says "=== Film Inverter 0.37" | pending |
| Desktop: "Download latest release + install" on a PC without setup fetches only Sony-PMCA-RE and installs | pending |
| CI on the v0.37.0 tag: release appears without waiting for macOS, extra executables attached, version check passes | pending |

## v0.36.0: d-pad with Flip; calibration at the G–M step limit (2026-12-02)

- With Flip display on, the d-pad's right key stepped up like the left key, for every row (aperture, Black,
  Temp…): the dial check also matched the left/right keys and skipped the Flip swap. The dials and touch were fine.
- Calibration accepts the closest G–M setting the camera has: when one G–M step swings the green ratio past
  neutral, being within ~60% of that step's effect counts as neutral (and the film is saved). The log shows the limit.

| Test | Result |
|---|---|
| d-pad left/right with Flip on: both directions | pending |
| Calibrate film base (Ektacolor Pro 160): neutral and saved | pending |

## v0.35.0: wait for an adapted lens before each shot (2026-12-02)

**Found on the camera (v0.34.0, Kodak Ektacolor Pro 160 base calibration, A-mount 50mm F2.8 Macro on an LA-EA2 adapter):**
the calibration never settled, and one run failed with "base too bright". Every second measurement shot was pure
white (255 255 255) while the others read ~120. The log shows why: after the app opens the camera again (after
every shot), the adapted lens often doesn't answer for ~10 s ("no lens info", aperture 0). A shot in that window is
taken wide open (f/2.8 instead of f/10), about 3½ stops brighter.

Fixed: once an electronic lens has answered in a session, each shot first waits (up to 15 s) for the lens to answer
again; if it doesn't, the shot is taken anyway with a message to check the lens and adapter contacts. Also: the
"EV has no effect" message shows once per session instead of on every step.

| Test | Result |
|---|---|
| Measurement shots with the adapted lens: consistent exposure after the camera reopens | ✅ base read 137/138/134 then 137/136/142 (was 120 then 255) |
| Calibrate film base (Ektacolor Pro 160) | ❌ always "close (check)", 2% / 6–10% off, nothing saved: the camera's G–M shift moves in whole steps and one step seemed to swing the green ratio ~0.17 (that estimate also counted the step's color-temperature change; fixed after v0.36), so the < 5% target was out of reach → v0.36.0 |
| One shot clipped right after the lens dropped out and came back wide open (f/2.8) | ⚠️ once in 4 runs |
| d-pad left/right with Flip on | ❌ both stepped up (all rows) → v0.36.0 |

## v0.34.0: lens controls fixes (2026-12-02)

First test of Lens controls (added in 0.13) on the camera, with v0.33.0 and the A-mount 50mm F2.8 Macro on an
adapter, mode dial in M:

| Test | Result (v0.33.0) |
|---|---|
| f/ steps | ⚠️ moved, but the app often gave up after two steps (the lens reports back slowly) |
| Shutter steps | ❌ the slider position was computed from 30" instead of 1/4000, so every speed came out negative: the slider stuck, the app said "won't move" while the speed did change, and stepping ran past 30" into BULB (shown as 65535") |
| Shots on BULB | ❌ the app holds the shutter 2.5 s, so BULB made a 2.5 s exposure plus long-exposure noise reduction: captures took ~10 s instead of ~6 s |
| ISO steps | ✅ the camera took each value (log readback), including Auto and 51200 |
| EV steps | ❌ no effect: in M with a fixed ISO the camera ignores exposure compensation |
| Develop newest frame | "No RAW+JPEG negative found": correct, every frame on the card was an app capture (already a positive), but the message didn't say so |
| Calibrate film base (Kodak Gold 200) | ❌ "base too bright (clipped)": shot on BULB at the time; to repeat |

Fixed in v0.34.0: the shutter control counts from the fastest speed and stops at 30" (stepping into BULB steps back);
capture refuses BULB with a message; f/ and shutter step at a slower pace and wait longer for the lens; EV says when
it can't apply; Develop explains that it needs a negative (NEG mode or a shot outside the app).

| Test | Result |
|---|---|
| Shutter slider and steps, no BULB | ✅ 1/1000 to 4/5", both directions, no false "won't move" |
| f/ steps reliably | ✅ f/4 to f/20, both directions |
| Lens recognized again after the lens info dropped out mid-session | ✅ "recognized from its aperture range" |
| EV in M with a fixed ISO | ✅ says it has no effect (⚠️ the message repeats on every step) |
| Captures back to ~6 s | ✅ |
| Develop newest frame (a frame shot in NEG) | ✅ positive saved to FILMINV/, edge -0.69° (the app's own NEG captures are skipped since 0.28, so this was most likely an older frame shot outside the app) |
| Calibrate film base (Kodak Gold 200) | ✅ neutral in 2 shots: 2800 K, G1, saved as a new film "Film 2" (rename in FILMS.TXT). A repeat run ended "close (check)", 3%/7% off |
| Check alignment | ✅ tilt 0.61° |
| Desktop tool `card find` / `card logs` on Linux ARM64 (Debian 13 VM, camera in Mass Storage, card mounted under /mnt) | ✅ found the card, copied the log and FILMINV (12 files) |

## v0.33.0: focus stays held through the shot cycle; one theme (2026-12-02)

- After each shot the app closes and reopens the camera (the only way this body saves the next shot). It used to
  restore AF during that close, and the camera started focusing on its own, moving the lens. With focus held, the
  camera now stays in manual focus through that cycle; AF comes back when you leave the app.
- Lens controls: the exposure pill and the "Exposure ›" chip have their own row under the top pills.
- Themes: release builds have the Minimal look only. `python tool/run.py build --themes` brings back the 8
  built-in themes and theme files from the card.

| Test | Result |
|---|---|
| Focus holds across several shots (A-mount 50mm F2.8 Macro on an LA-EA2 adapter, 4 frames) | ✅ live view stays sharp between shots, and the saved frames are sharp at 100% |
| No autofocus while the camera closes after a shot (`focus-mode=held` in the log) | ✅ |
| AF restored after exit | ✅ |
| Release build shows one theme, no Theme menu item | ✅ (log: "theme Minimal, 1 themes") |
| Top row with Lens controls on: nothing overlaps | ✅ |

Note: each time the camera is opened again it reports AF on its own (the app's setting doesn't carry over), so
the app sets manual focus again right after opening. That was enough here.

## v0.32.0: focus hold fixes (2026-12-02)

Only the first answer to each autofocus counts, one autofocus per half-press (the body sends several key-downs),
none during a capture. With focus held, a half-press refocuses only when held about a second without shooting, so
a normal shutter press keeps the focus. A failed refocus holds focus where the search stopped (the earlier focus is not restored).

| Test | Result |
|---|---|
| One autofocus per half-press; the second answer ignored; manual focus kept when the camera reopens | ✅ (log) |
| Focus holds across several shots | ❌ the app put the camera back in AF while closing it after each shot, and the camera then focused by itself → v0.33.0 |
| Lens controls: top row | ❌ the exposure pills overlapped the film and white balance pills → v0.33.0 |

## v0.31.0: hold focus between shots, lens controls layout (2026-12-02)

From the v0.30.0 test below:
- With an autofocus lens in AF the app focuses once (first shot or a shutter half-press) and then keeps the camera
  in manual focus for the following shots, so the lens no longer refocuses or hunts at each frame. Half-press
  focuses again. Settings come back on exit. When autofocus fails the shot is still taken, and the app says to
  focus by hand.
- Half-press autofocus works with any autofocus lens, not only with Lens controls on.
- Lens controls: the "Exposure ›" chip moved to the top row (Minimal and Material layouts); it pushed the color
  chips off the bottom bar.
- A lens whose info is empty at start is recognized once it reports its aperture range.

| Test | Result |
|---|---|
| First focus locks and the shot is sharp | ✅ |
| Focus holds across shots (autofocus lens in AF) | ❌ the camera answers one autofocus twice ("locked", then "failed"), and the second answer dropped the hold → v0.32.0 |
| Half-press refocuses | ❌ a full shutter press starts with a half-press, so every shot refocused → v0.32.0 |
| Lens recognized at every start | ✅ |
| Lens controls on: color and exposure chips both reachable | pending |

## v0.30.0: shots with an autofocus lens (2026-12-02)

**Found on the camera (a6500, 0.29, A-mount 50mm F2.8 Macro on an LA-EA2 adapter, in AF):** two of three shots saved
nothing. The camera tried to focus at each shot and, with no focus found on the film, never released. Now the
app focuses first and waits for the answer; if focus fails, that shot is taken in manual focus (the lens stays
where autofocus left it, and the setting is restored after the shot). The camera's focus settings are logged
once per start.

| Test | Result |
|---|---|
| Shots with an autofocus lens in AF: every shot saves (8 of 8, RAW+JPEG) | ✅ |
| Focus settings logged (`focus-mode` auto/manual/dmf, `af-mode` af-a/af-s/af-c, focus hold supported) | ✅ |
| Switching to manual focus when autofocus fails | ✅ the shot saves, but the lens stays where the failed search left it (out of focus) → v0.31.0 |
| Lens controls on: the color chips stay on the bar | ❌ the Exposure chip pushed them off → v0.31.0 |
| Lens recognized | ❌ for part of the session the camera reported no lens info → v0.31.0 |

## v0.29.4: release APKs signed with one project key (2026-11-24)

**Found while testing camera installs from Linux ARM64:** the install from the Debian 13 arm64 VM (camera
passed through by USB port) worked up to the camera's install step, then the camera answered "Communication
error 100" twice. Cause: CI signed every release APK with a newly generated key, and the camera (like Android)
only accepts an update signed with the key of the installed app. The same app signed with the key of the
earlier install went through: **camera install from Linux ARM64 works**, including the switch from Mass
Storage to install mode.

Fixed: CI signs release APKs with the project key (kept as a private GitHub Actions secret, not in the
repository). Self-built apps keep their own generated key; see "App signing" in the README. `install` now
explains error 100. (Tags v0.29.2 and v0.29.3 have no release: v0.29.2 was pushed by mistake on the previous
commit and cancelled, and v0.29.3 failed to decode the key secret.)

| Test | Result |
|---|---|
| Release APK certificate matches the project key (SHA-256 in the README) | ✅ |
| Install the v0.29.4 release APK from the Linux ARM64 VM over the app built on the owner's Windows PC | ✅ |
| Camera install from Linux ARM64: Mass Storage → install mode switch, upload, install | ✅ (Proxmox, passed through by USB port) |

## v0.29.1: Linux executable setup fix (2026-11-24)

`setup` run from the Linux executable (not from source) failed on Debian 13 arm64: the programs it starts
inherited the executable's bundled libraries, so the system Python that builds the Sony-PMCA-RE environment
loaded the wrong SSL library and pip could not download anything. Child processes now get the original
library path back, a failed package install is retried on the next `setup`, and CI now runs `setup` from the
Linux executable. **Tested:** `setup` from the released v0.29.1 `filminverter-linux-arm64` on the Debian 13
arm64 VM completes, including the Sony-PMCA-RE packages ✅.

## v0.29.0: camera clock fix (2026-11-24)

The app's log and the "measured" date of saved films were 6 hours behind the camera's own clock (the
camera's time-zone offset, applied twice). Now they use the camera's local clock, as on its file times.
**Tested on the camera (2026-12-02):** the log's time for a capture matches that JPEG's file time on the card
to the second ✅.

## v0.28 on the camera (a6500, 2026-11-24)

| Test | Result |
|---|---|
| Menu › Film: the earlier base measurement became the saved film "Kodak Ektacolor Pro 160" and loads at start | ✅ |
| Save › RAW only, JPEG only, RAW+JPEG: each saves the right files; the setting is restored on exit | ✅ |
| Sidecars › Lightroom / darktable / RawTherapee / all three: the right files next to each RAW (`.XMP`, `.DTX`, `.PP3`) | ✅ |
| Sidecars with JPEG only: none written, and the menu says so | ✅ |
| `filminverter sidecars <folder>` on the copied card folder (adds darktable's as-shot white balance) | ✅ |
| darktable 5.6 and RawTherapee 5.13 open the camera-written sidecars as positives (command-line render) | ✅ see below |
| Lightroom Classic | ❓ |
| Device line in the log (model, firmware, Android, API; no serial number) | ✅ |
| Clean exit | ✅ |
| Check alignment with no film edge in the frame | ✅ says to include some rebate |
| Log timestamps | ❌ 6 h behind the camera clock; fixed in v0.29.0 |

Sidecars on Kodak Ektacolor Pro 160 (the owner's roll; sheet made during tuning): the camera's own positive
JPEG, then RawTherapee and darktable opening the RAW with only the sidecar applied. They are starting points,
flatter than the camera's JPEG; levels are set per frame in the editor.

![Camera positive, RawTherapee sidecar, darktable sidecar](images/sidecars-ektacolor160.jpg)

## v0.28.2: Linux ARM64 (2026-11-24)

**Machine:** Debian 13 (trixie) arm64 VM, 16 cores, 8 GB RAM, Python 3.13.5. The VM's CPU is emulated by
QEMU on an x86 host (no KVM), so it checks correctness, not speed: everything runs several times slower
than on real ARM hardware.

| Test | Result |
|---|---|
| `pip install numpy pillow rawpy pytest` (arm64 wheels exist for all) | ✅ |
| Engine tests (`pytest engine/tests`, 11 tests) | ✅ |
| `doctor` | ✅ names `python3-tk` and the udev rule when missing |
| Smoke test from source (CLI, themes, develop a synthetic negative) | ✅ |
| GUI from source (virtual display) | ✅ |
| `setup` | ✅ after the fix below |
| `build PMCADemo`, `build` (camera app) | ✅ the APK's contents are identical, file for file, to the Windows build (only the signature differs) |
| Executable (`tool/package.py`): smoke test | ✅ |
| Executable GUI | ✅ after the fix below |
| Released `filminverter-linux-arm64`: `doctor`, smoke test, GUI | ✅ |
| Released executable: `setup` picks the system aapt/zipalign/adb on aarch64 | ✅ (downloads still running at the time of writing) |
| Released executable: `build` | by design needs a source checkout; says so |
| Camera USB install | ❓ not tried (the VM has no camera passed through) |

**Fixed in this release:**
- Google's `aapt`, `zipalign` and `adb` exist only for x86_64 Linux, so on ARM `setup` now uses the
  distribution's native builds (Debian/Ubuntu: `sudo apt install aapt zipalign adb`) and stops with that
  command if they are missing. Everything else in the Android SDK is Java and works as downloaded.
- An executable built on a machine without Tk had no GUI. `tool/package.py` now refuses to build without Tk.

**CI added:** a Linux ARM64 executable and APK build (GitHub's arm64 runners), a Windows ARM64 executable
(GitHub's Windows 11 ARM runners), and every executable now opens its GUI in CI, not only the smoke test.

**Not possible here:** a Windows or macOS VM inside this ARM VM. It has no hardware virtualization (it is
itself emulated), and macOS for Apple chips only runs in VMs on Apple hardware. Windows ARM is covered by the
CI runners above, and macOS on Apple chips by GitHub's macOS runners.
