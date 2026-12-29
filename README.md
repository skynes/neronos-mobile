<img src="NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

**English** · [Русский](docs/readme/ru.md) · [简体中文](docs/readme/zh-CN.md) · [Español](docs/readme/es.md) · [Português (Brasil)](docs/readme/pt-BR.md) · [Français](docs/readme/fr.md) · [Deutsch](docs/readme/de.md) · [日本語](docs/readme/ja.md) · [한국어](docs/readme/ko.md) · [हिन्दी](docs/readme/hi.md) · [العربية](docs/readme/ar.md)

NeronOS Mobile is an experimental Android system based on LineageOS. It gives Neron, an AI assistant, a home screen and a system service for actions that need more than standard app permissions. The pilot device is the **Google Pixel 8 Pro** (`husky`).

> **Source preview, not a phone image.** You can inspect the tools and build the bridge and unsigned system service from this checkout. The full client needs [matching Neron-Android sources](docs/build.md#full-client) that are not bundled here. There is no supported installation procedure for personal devices yet.

## Try it without a phone

Use **Node.js 24** from the repository root to list the MCP tools and their access modes. This reads a local catalog; it does not connect to a phone or server.

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

With **JDK 21** and **Android SDK Platform 36**, set `ANDROID_HOME` to your SDK directory and run:

```sh
cd NeronOS-Source
./gradlew -PsystemOnly :bridge:assembleRelease :system:assembleRelease
```

On Windows use `./gradlew.bat`. See the [build guide](docs/build.md#system-only-build) for output paths and prerequisites. Neither command signs an APK or flashes a device.

## Key features

| Feature | What it does |
| --- | --- |
| [Neron Home](NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | Open a chat or start a voice command from the home screen. |
| [Offline voice commands](NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | Check the battery level or turn on the flashlight without a cloud model. [TinyASR · 94 speech options](docs/build.md#offline-voice-languages) |
| [NeronSystem](NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | Checks the calling app’s identity and signature before handling privileged requests. |
| [MCP tools](neronos-mcp/registry/neronos-tools.json) | Let a connected agent read battery health or check Wi-Fi status within the access you grant. |
| [Scheduled tasks](NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | Schedule recurring checks on the phone, then pause, resume or cancel them. |
| [Local or cloud AI](NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | Choose a model for a scheduled prompt. If the local model is missing, the prompt stays off the cloud. |
| [Hands · experimental](NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | With permission, an agent can find controls and read fields in another app. Support varies by app. |

## Why a separate OS?

An ordinary app can tell you **how much charge is left**. To **turn on Battery Saver** directly, Neron needs a system permission. The ROM grants it to NeronSystem, not the assistant. In the confirmation flow, the service asks you first and checks the resulting state. Chat and voice commands alone do not require a new OS.

## How does NeronOS differ from AOSP and LineageOS?

- **[AOSP](https://source.android.com/docs/core/architecture)** — The Android Open Source Project provides the core Android platform: the framework, system services and runtime.
- **[LineageOS](https://wiki.lineageos.org/devices/)** — Builds on AOSP with its own apps, settings and device-specific builds.
- **[NeronOS](https://os.neron.one/)** — Builds on LineageOS with Neron Home, agent tools and a privileged service. The client and service can be updated separately without replacing the ROM when existing permissions are enough.

The [phone features guide](docs/phone-features.md) (Russian) explains which gestures and display settings come from Android, LineageOS and NeronOS.

## Build NeronOS for your device

For a read-only compatibility check, share the [agent guide](site/install.md) with Neron, Codex, Claude, GrokBot or another assistant. The [public device index](site/devices.json) is not a flash authorization.

1. **Check your model.** Look up the exact variant and codename in the [NeronOS device catalog](https://os.neron.one/devices/) and the [LineageOS device list](https://wiki.lineageos.org/devices/). LineageOS support is a starting point, not a guarantee that a NeronOS build is available.
2. **Build with an agent.** Ask [Neron](https://neron.one/), Codex, Claude Code or Grok Bot to adapt and build NeronOS for your device. Use your own Linux machine or optionally connect [Skynes Cloud MCP](https://skynes.cloud/mcp) to provision a build server. [Start with this prompt](docs/build.md#build-for-your-device).
3. **Share your build.** Publish it independently in your fork or [submit it to us](docs/build.md#share-a-community-build) via **Issues → New issue → Community build**. We publish approved builds after review.

## Neron-Android and NeronOS

**[Neron-Android](docs/build.md#full-client)** (`com.f2p.neron`) runs on stock Android. It uses public APIs and permissions granted by the owner. **NeronOS** pairs NeronClient (`net.skynes.neronos`) with NeronSystem (`net.skynes.neronos.system`). For example, the client can ask the service to show a confirmation before changing Wi-Fi settings. Installing both APKs on stock Android does not grant system privileges.

The design goal is to keep tasks and memory available even if you switch launchers. The voice interface is designed around single commands. **Live Connect** is a proposed separate call mode with optional screen or camera sharing. Background control of other apps is still experimental.

## Explore the source

| Area | Where to start |
| --- | --- |
| Home, voice and local actions | [Client](NeronOS-Source/app) · [Dragon avatar](NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java) |
| System permissions and IPC | [AIDL contract](NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [Service](NeronOS-Source/system) |
| ROM integration and packaging | [LineageOS integration](NeronOS-Source/lineage) · [Build tools](NeronOS-Source/tools) |
| Device checks and MCP | [Installer](neronos-install) · [Phone tool registry](neronos-mcp/registry/neronos-tools.json) |
| Project website | [os.neron.one](https://os.neron.one/) · [Static site and local preview](site/README.md) |

## Contributing and licensing

Read the [contribution guide](CONTRIBUTING.md) before opening a pull request. [Report vulnerabilities privately](SECURITY.md). Some technical notes and contributor instructions are in Russian.

Original NeronOS code is licensed under [Apache 2.0](LICENSE). Third-party code, models, artwork and LineageOS components have separate terms. See the [voice dependencies](NeronOS-Source/app/src/main/assets/licenses/voice.txt).

If your applicable terms require a [license notice](https://github.com/skynes/neronos-mobile/issues/new?template=license-notice.yml), update the same issue for later changes. This form does not change the license.

## Acknowledgments

Thank you to [@kopenkinda](https://github.com/kopenkinda) for $3,000 in AI API credits. This support helped us get NeronOS off the ground and refine the project. 💛
