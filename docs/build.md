# Building and checking NeronOS Mobile

[Back to NeronOS](../README.md) · [CI workflow](../.github/workflows/ci.yml)

Run commands from the repository root unless a block starts with `cd`. Each block starts a new shell. On Windows, use `gradlew.bat` instead of `gradlew` and `py -3` if `python` is not on your path. On Linux, use `python3` if needed.

## Choose a starting point

| Goal | Requirements |
| --- | --- |
| [List the phone tools](../README.md#try-it-without-a-phone) | Node.js 24 only |
| [Inspect a community build](#create-the-inventory) | Python 3.10+ and Git |
| [Build the system service](#system-only-build) | JDK 21 and Android SDK Platform 36 |
| [Build the client too](#full-client) | The system build prerequisites, Python 3.10+, Rust with Cargo, Android NDK and matching Neron-Android sources |

The checks above do not flash a phone, sign a release or build LineageOS. Initial dependency downloads need network access. For a full ROM, see [Build for your device](#build-for-your-device).

## Build for your device

Check the exact model number, regional variant and codename in the [NeronOS catalog](https://os.neron.one/devices/) and the [LineageOS device wiki](https://wiki.lineageos.org/devices/). Open the build instructions for that specific device. A catalog entry does not mean a NeronOS image exists. If the device has no matching target, the first task is a port, not a rebuild.

Give [Neron](https://neron.one/), Codex, Claude Code or Grok Bot access to your fork and a Linux build environment. If you need a remote machine, an MCP-capable agent can use [Skynes Cloud MCP](https://skynes.cloud/mcp) to check server options and provision one with your approval. Check available CPU, memory, disk space and cost first. MCP manages the server; the build itself runs on Linux.

Replace the brackets in this request before sending it to your agent:

> Build NeronOS for [manufacturer, model number, variant, codename] in [my fork]. Check the LineageOS device page and build guide. Identify the matching branch, device tree, kernel, vendor files and required Neron-Android sources. Show me missing inputs and the estimated build resources first. Ask before spending money. If the target or inputs cannot be verified, stop and explain what is missing.
>
> Adapt the NeronOS integration for this target and build the ROM. Record the source revisions, commands, artifact names and SHA-256 checksums. Prepare the source diff, pinned manifest and inventory described in “Share a community build”. Distinguish build checks from tests on a phone. Do not flash a device, use private signing keys or publish anything.

The [LineageOS integration](../NeronOS-Source/lineage/vendor) contains templates, not a complete device tree or a hosted build environment. A successful [system-only build](#system-only-build) produces an APK and a library, not a ROM.

For a port, start with a working LineageOS build for the exact target. In a separate source tree, merge the [product](../NeronOS-Source/lineage/vendor/extra/product.mk) and [board](../NeronOS-Source/lineage/vendor/extra/BoardConfigExtra.mk) hooks, replacing `@NERON_PRODUCT@` with the exact `TARGET_PRODUCT`. Keep the `userdebug` guard. Review the permissions and overlays before enabling them. The [Soong imports](../NeronOS-Source/lineage/vendor/neron/Android.bp) expect `NeronClient.apk` and `NeronSystem.apk` signed with a matching, dedicated development certificate, not the platform key. Preserve the unsigned inputs for comparison. Do not copy device-specific patches or activate optional privileged components without reviewing them for your target.

## Build time and cost

An official first-install image needs no build server. For a prepared target, allow roughly **5 hours and $6** as an initial VPS estimate, not a guaranteed price or a budget for porting. Check current rates and agree on a spending limit before ordering.

Our Pixel 8 Pro (`husky`) dev11 run on December 21, 2026 used a Skynes Linux VPS with 16 vCPUs, 64 GiB RAM and a 1,280 GB disk. We synced sources, extracted vendor files, built the baseline, applied the NeronOS changes, then exported and checked the artifacts. Retrying extraction and correcting a device-specific animation check added time. Keeping the build output avoided another full compile.

| Measured on this run | Result |
| --- | --- |
| Build commands including retries | 7 h 50 min |
| Sync start to finished ROM, including pauses | 9 h 15 min |
| Peak filesystem usage before packaging | 421.29 GB |
| Total rental including packaging and transfer | 13 h 52 min, about 7 USDT |

These timings overlap; do not add them. Peak disk usage is not a minimum disk recommendation. Export and verify your files before ending the rental. Powering off alone may not stop billing.

## Share a community build

- **Publish independently:** create a release in your fork, mark it as an unofficial community build and attach the artifacts, checksums and test notes. Keep large binaries out of Git history.
- **Submit to NeronOS:** open **Issues → New issue → Community build** in the upstream repository. Use the [submission form](../.github/ISSUE_TEMPLATE/community-build.yml) to link the public source, diff, files and build instructions. We review source changes before considering publication. Binary-only submissions are not eligible.

Only share files you have permission to redistribute. Never upload signing keys, tokens, device identifiers or raw phone logs. A pull request is welcome but a public, immutable source revision and reviewable changes are required even without one.

### Create the inventory

The [offline checker](../NeronOS-Source/tools/community_build.py) currently supports **full A/B OTA ZIPs** with `payload.bin` and text metadata. For other formats, submit the source port for review, not an allegedly verified binary. Use the same upstream checker revision for both inventories, not a script supplied with the download.

In a clean source checkout, record the full 40-character upstream `BASE` and fork `COMMIT` IDs. Link the commit and the GitHub comparison or PR. If no NeronOS code changed, use the same ID twice. Record separate public diffs for changes outside this repository. Include the exact Neron-Android revision, device tree, kernel, vendor and other prebuilt inputs with hashes, build environment, commands, flags, timestamps and public signing certificate fingerprints. Do not leave local changes out of the source record.

Prepare a flat `incoming/` directory with exactly these files. Keep it outside your source checkout in practice; adjust the example paths accordingly.

| File | What to provide |
| --- | --- |
| `changes.patch` | Full binary Git diff between the recorded commits, generated below. Review for secrets before sharing. |
| `manifest.xml` | Flattened LineageOS manifest from `repo manifest -r -o /absolute/path/to/incoming/manifest.xml` in the ROM tree. Pin each project to a commit. |
| `NeronClient.apk`, `NeronSystem.apk` | Unsigned release APKs used as inputs before signing. Include their versions and codes in the issue. |
| `ota.zip` | Complete, unmodified A/B build for the stated codename, not a delta, overlay or APK bundle. |

Run from the NeronOS repository root in a POSIX shell. Set `BASE`, `COMMIT` and `DEVICE` to the selected IDs and device codename. Use Git’s `--output` to preserve the patch bytes.

```sh
git --no-replace-objects diff --no-color --no-ext-diff --no-textconv --no-renames \
  --binary --full-index --src-prefix=a/ --dst-prefix=b/ --output=incoming/changes.patch "$BASE" "$COMMIT" --
python3 -B NeronOS-Source/tools/community_build.py incoming --repo . \
  --device "$DEVICE" --base "$BASE" --commit "$COMMIT" --out inventory.json
```

Publish `inventory.json` **next to**, not inside, the five-file directory. Paste the printed inventory SHA-256 and the five file hashes into the issue. The inventory includes ZIP entry names, sizes and SHA-256 hashes, including DEX files, native libraries and the OTA payload. It does not decode partitions inside `payload.bin`, prove that the supplied APKs are embedded, or verify signatures.

### Review and rebuild

1. **Freeze the submission.** Record the issue revision, inventory digest, file hashes, device and commit IDs independently of the download. Choose the trusted upstream base yourself. Review the public diff, pinned external sources, prebuilt provenance, permissions, privileged services, SELinux policy and build scripts. A changed submission needs a new review.
2. **Inspect offline.** Use a trusted copy of the checker and a maintainer-controlled Git clone containing both commits. Never use Git configuration or scripts from an archive. Use an isolated, resource-limited environment without secrets. Regenerate the inventory with `--out reviewer.json` and compare its SHA-256 with the value recorded in the issue. Check the manifest and file hashes. Stop on discrepancies.
3. **Rebuild independently.** Use a fresh disposable builder with reviewed source inputs, no release keys and no access to production. Recreate all five files under `rebuilt/` from source, including the manifest and diff. Never copy the submitted artifacts into the reference directory. Set `EXPECTED` to the inventory SHA-256 recorded in step 1 and run:

```sh
python3 -B NeronOS-Source/tools/community_build.py incoming --repo . \
  --device "$DEVICE" --base "$BASE" --commit "$COMMIT" \
  --rebuilt rebuilt --expected-sha256 "$EXPECTED"
```

The checker recomputes the inventory from local bytes, checks the patch against Git and compares **all five files** against the reference by SHA-256. It does not download anything from an issue, execute submitted build scripts or perform the rebuild. A second copy of the download is not an independent rebuild.

To locate differences, run the inventory command on `rebuilt/` with `--out rebuilt.json`, then compare `reviewer.json` and `rebuilt.json` with `diff -u reviewer.json rebuilt.json`. Check for unexpected DEX files, native libraries, changes in the manifest and differences in `payload.bin`. Matching ZIP members do not override a whole-file mismatch.

**Publication decision:** a nonzero exit blocks acceptance of the submitted binary. If signing, timestamps or other differences prevent an exact match, investigate and record the mismatch; do not strip signatures or skip the OTA comparison. A reviewed source port may still be built and released separately by maintainers. Report the reviewed revisions, hashes, comparison outcome and actual device tests in the issue. A match is not a security audit or permission to flash. For official releases, sign only maintainer-built artifacts in a separate trusted step, verify the resulting signatures and publish fresh hashes for the signed files.

### Pixel 8 Pro: rotation suggestions on first boot

After clean setup without restoring settings, check the defaults **before** touching the Auto-rotate tile. Use the [Android rotation suggestion](https://source.android.com/docs/core/display/rotate-suggestions) provided by SystemUI, not an app overlay. These checks are read-only:

```sh
adb shell settings --user current get system accelerometer_rotation
adb shell settings --user current get secure show_rotation_suggestions
adb shell cmd overlay lookup com.android.systemui com.android.systemui:bool/floating_rotation_button_position_left
```

Expect `0` (auto-rotate off), `null` (framework default enabled) or `1` for suggestions, and `true` for placement. With gesture navigation, open Settings → Display and turn the phone sideways. The lower-left button should disappear after a few seconds without rotating the screen. Turn back and repeat, this time tapping the button. Return to portrait using the next suggestion. Enabling auto-rotate should hide suggestions. An OTA must preserve the user's choice, not reapply first-boot defaults.

### Pixel 8 Pro: LineageOS defaults on first boot

After clean owner setup, before changing preferences, check the **LineageOS** provider rather than Android's `settings` tables:

```sh
adb shell content query --user 0 --uri content://lineagesettings/system/qs_quick_pulldown
adb shell content query --user 0 --uri content://lineagesettings/secure/qs_show_brightness_slider
adb shell content query --user 0 --uri content://lineagesettings/system/status_bar_clock_auto_hide
adb shell content query --user 0 --uri content://lineagesettings/system/charging_control_enabled
adb shell content query --user 0 --uri content://lineagesettings/system/charging_control_mode
adb shell content query --user 0 --uri content://lineagesettings/system/key_edge_long_swipe_action
adb shell dumpsys lineagehealth
```

Expect `1`, `2`, `1`, `1`, `1`, `8` and an enabled charging controller in automatic mode. Pull down from the top right for all tiles, then from the center for notifications with the brightness slider. Check that the default Launcher3 workspace contains the clock widget, the status clock hides throughout the launcher and returns in apps. Verify overnight charging with a morning alarm separately.

With gesture navigation, open two apps in succession. A long swipe from either side should switch to the previous app (`8`), while a short swipe should still go Back. Set the long swipe action to None (`0`) under Buttons. Confirm that this and other user choices survive reboot and OTA. See the [phone features guide](phone-features.md).

## Public tools

With Node.js 24 alone, run the [offline examples](../neronos-install/offline-check.mjs) as tests. They simulate a declined USB prompt, a battery read before and after access is revoked, and a transport failure. No account, server or USB device is used.

```sh
node --test neronos-install/offline-check.mjs
```

The installer has its own lockfile. To load the browser adapter and inspect the build checker without connecting a device:

```sh
npm ci --prefix neronos-install --ignore-scripts --no-audit --no-fund
node --input-type=module -e "import './neronos-install/web-shiba.mjs'"
python -B NeronOS-Source/tools/community_build.py --help
```

## System-only build

Set `ANDROID_HOME` to your SDK directory. From the repository root, build the bridge and unsigned system service without signing keys or shared client sources:

```sh
./NeronOS-Source/gradlew -p NeronOS-Source -PsystemOnly :bridge:assembleRelease :system:assembleRelease
```

Look in `bridge/build/outputs/aar/` and `system/build/outputs/apk/release/` under `NeronOS-Source/`. Add `--offline` if the required Gradle dependencies are cached.

## Full client

The full client **cannot be built from this checkout alone**. It needs matching shared Java sources and resources from Neron-Android (`app/src/main/java`, `app/src/main/res` and `app/src/neronos/java`). [Dialog resources](../NeronOS-Source/dialogs/res) are included here. [Gradle settings](../NeronOS-Source/settings.gradle) verify the external files against the [source lock](../NeronOS-Source/gradle/neron-android.lock.json). Use the exact `baseRevision` from the lock, not the latest branch. Check out that commit from [Neron Android](https://github.com/skynes/neron-android) and verify all files before building. Access to that repository may still be restricted during the source preview. If you do not have matching inputs, use `-PsystemOnly` instead. Do not repin the lock to bypass a mismatch.

Use a Rust toolchain supporting edition 2024, both Android targets and NDK `29.0.14206865` (override with `-PtinyNdk=<installed-version>`). These are not needed for `-PsystemOnly`.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
sdkmanager "ndk;29.0.14206865"
cd NeronOS-Source
python -B tools/shared_client.py verify /path/to/Neron-Android
./gradlew -PneronAndroidDir=/path/to/Neron-Android :app:assembleNeronosRelease :system:assembleRelease
```

The first build fetches [pinned TinyASR sources, models and notices](../NeronOS-Source/tools/build_tinyasr.py), the [Russian Vosk model](../NeronOS-Source/gradle/voice-model.sha256) and [Tesseract OCR data](../NeronOS-Source/app/build.gradle), checking SHA-256 before use. To prime just these caches, run `:app:prepareTinyAsr :app:prepareVoiceModel :app:prepareOcr` with the same Gradle settings. Subsequent builds can use `--offline` once all dependencies are cached. Do not skip the preparation tasks.

**Redistribution:** TinyASR and its speech models are GPL-3.0-or-later, not Apache-2.0. See the [pinned upstream revision](https://github.com/dkaraush/tinyasr/tree/39021c5372df3d311c9968583c60331e03ab097b) and [voice notices](../NeronOS-Source/app/src/main/assets/licenses/voice.txt). Before distributing an APK or ROM, review the combined distribution and provide the corresponding sources, build inputs and required notices. The original NeronOS source license alone does not cover the complete APK.

The default client also packages [Xray Rust Mobile](../NeronOS-Source/app/src/main/assets/licenses/Xray.txt) and [Silero VAD](../NeronOS-Source/app/src/main/assets/licenses/Silero-VAD.txt). Check the bundled notices against the exact release inputs before redistributing a build. For optional Paddle OCR, run `python app/prepare_paddle_ocr.py` from `NeronOS-Source` with PyYAML installed before building with `-PpaddleOcr`. The script checks the runtime and models; keep their notices with the assets.

## Offline voice languages

Open **Voice & commands · offline → Speech language**. Choose one language, then speak or type a whole example from the screen. English, Russian and Ukrainian work without a download. For other languages, confirm the one-time model download from GitHub. Languages in the same row share a model. The client checks its size and SHA-256 before switching. You can then disconnect from the network.

**TinyASR is the primary recognizer** for all 94 language, script and dialect options. Audio stays on the device. Vosk is a Russian-only fallback if TinyASR cannot initialize. It never retries an unrecognized, cancelled or disputed command. Commands require agreement between two decoding passes; existing action confirmations still apply.

| Command coverage | Languages |
| --- | --- |
| Battery level, time, date, free storage, flashlight on and off | Every option below |
| All 31 fixed commands, including volume, Wi-Fi, Bluetooth and playback | English, Russian, Ukrainian |
| Alarm times, app names, movie titles and the three-question “Нерон” session | Russian |

The speech setting also selects the dictation model. It does not change the interface language or spoken replies. The table lists selectable models, not a guarantee of recognition accuracy on every microphone or dialect. See the [model catalog](../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/voice/TinyModel.java), [command phrases](../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) and [Russian grammar](../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalCommand.java).

| Language or model group | TinyASR codes | Download |
| --- | --- | ---: |
| English, Russian, Ukrainian | `en`, `ru`, `uk` | Included |
| Spanish, Italian, Portuguese | `es`, `it`, `pt` | 32.2 MB |
| Uzbek | `uz-Latn`, `uz-Latin-Russian`, `uz-Cyrl` | 34.2 MB |
| Persian | `fa` | 35.8 MB |
| Khmer | `km` | 30.1 MB |
| Arabic | `ar`, `ar-EG`, `ar-Levantine`, `ar-Gulf`, `ar-IQ`, `ar-MA`, `ar-DZ`, `ar-TN`, `ar-LY`, `ar-SD`, `ar-YE`, `ar-MR` | 31.3 MB |
| Indonesian, Malay | `id`, `ms` | 31.3 MB |
| French, German | `fr`, `de` | 32.3 MB |
| Chinese (Simplified / Traditional) | `zh-Hans`, `zh-Hant` | 37.2 MB |
| Turkish, Azerbaijani | `tr`, `az` | 31.3 MB |
| Hindi, Marathi, Urdu | `hi`, `hi-Deva`, `mr`, `mr-Deva`, `ur` | 31.8 MB |
| Polish, Czech, Slovak | `pl`, `cs`, `sk` | 31.8 MB |
| Bulgarian, Serbian, Croatian, Bosnian, Slovenian, Macedonian | `bg`, `sr`, `sr_latn`, `hr`, `bs`, `sl`, `mk` | 36.8 MB |
| Korean | `ko` | 37.8 MB |
| Vietnamese | `vi` | 36.8 MB |
| Dutch, Swedish, Norwegian (Bokmål / Nynorsk), Danish, Icelandic, Afrikaans | `nl`, `sv`, `no-Bokmål`, `no-Nynorsk`, `da`, `is`, `af` | 38.3 MB |
| Japanese | `ja`, `ja-Hira`, `ja-Kana` | 38.8 MB |
| Hebrew | `he` | 37.8 MB |
| Kazakh, Kyrgyz | `kk`, `ky` | 37.8 MB |
| Thai, Lao | `th`, `lo` | 36.8 MB |
| Burmese | `my` | 35.8 MB |
| Gujarati, Punjabi, Sinhala, Odia, Assamese | `gu`, `pa`, `si`, `or`, `as` | 38.3 MB |
| Tamil, Telugu, Kannada, Malayalam | `ta`, `te`, `kn`, `ml` | 38.7 MB |
| Hungarian, Finnish, Estonian | `hu`, `fi`, `et` | 37.8 MB |
| Romanian, Albanian | `ro`, `sq` | 36.8 MB |
| Greek | `el` | 35.8 MB |
| Georgian, Armenian | `ka`, `hy` | 36.8 MB |
| Cantonese | `yue` | 39.7 MB |
| Lithuanian, Latvian | `lt`, `lv` | 36.8 MB |
| Kurdish (Kurmanji / Sorani) | `ku-Kurmanji`, `ku-Sorani` | 36.8 MB |
| Tatar, Bashkir | `tt`, `ba` | 37.8 MB |
| Mongolian | `mn` | 36.7 MB |
| Tajik | `tg` | 36.7 MB |
| Turkmen | `tk` | 36.8 MB |
| Amharic | `am` | 36.7 MB |
| Belarusian | `be` | 36.8 MB |
| Bengali | `bn` | 35.8 MB |

## Before pushing

Run the relevant commands above and inspect the staged diff, including binary assets. Keep device logs, internal test suites, server configuration, deployment scripts and signing material out of the repository. Report which checks ran and whether you used real hardware. Public CI checks the exported source; it does not certify a device build.
