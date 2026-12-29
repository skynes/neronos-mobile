<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

NeronOS Mobile 是基于 LineageOS 的实验性 Android 系统。AI 助手 Neron 拥有自己的主屏幕，并可通过系统服务执行超出普通应用权限范围的操作。试验机型为 **Google Pixel 8 Pro**（`husky`）。

## 核心功能

| 功能 | 用途 |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | 从主屏幕直接打开聊天或发出语音指令。 |
| [离线语音指令](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | 无需云端模型，即可查询电量或打开手电筒。 [TinyASR · 94 种语言及变体](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | 处理需要特权的请求前，系统服务会核对调用应用的身份和签名。 |
| [MCP 工具](../../neronos-mcp/registry/neronos-tools.json) | 已连接的智能体可在授权范围内查看电池健康状况或 Wi-Fi 状态。 |
| [定时任务](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | 在手机上设置周期性检查，随时暂停、恢复或取消任务。 |
| [本地或云端 AI](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | 为定时请求选择模型。如果未安装所选的本地模型，请求不会转发到云端。 |
| [Hands · 实验性](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | 经你授权后，智能体可以查找其他应用中的控件并读取字段。支持情况因应用而异。 |

## 为什么需要单独的操作系统？

普通应用可以告诉你**还剩多少电量**，但直接**开启省电模式**需要系统权限。固件将该权限授予 NeronSystem 服务，而非 AI 本身。在需要确认的流程中，服务先征求你的同意，再执行操作并检查结果。仅使用聊天和语音指令无需更换系统。

## NeronOS 与 AOSP、LineageOS 有什么区别？

- **[AOSP](https://source.android.com/docs/core/architecture)** — Android 开源项目（Android Open Source Project）提供 Android 的基础框架、系统服务和运行时环境。
- **[LineageOS](https://wiki.lineageos.org/devices/)** — 在 AOSP 基础上加入自己的应用和设置，并为具体机型提供系统构建版本。
- **[NeronOS](https://os.neron.one/)** — 在 LineageOS 上增加 Neron 主屏幕、智能体工具和特权服务。只要现有系统权限足够，客户端和服务就能分别更新，无需重新刷机。

> **面向开发者。** 本仓库可用于测试工具和构建系统服务，不包含 LineageOS 源码树、可刷写的镜像或已签名的更新包。目前尚不支持在个人手机上安装。

## 为你的设备构建 NeronOS

1. **确认机型。** 在 [NeronOS 设备目录](https://os.neron.one/devices/)和 [LineageOS 设备列表](https://wiki.lineageos.org/devices/)中核对具体型号和设备代号。LineageOS 支持该机型并不代表已有可用的 NeronOS 固件。
2. **让智能体协助构建。** 请 [Neron](https://neron.one/)、Codex、Claude Code 或 Grok Bot 为你的设备适配并构建 NeronOS。可以使用自己的 Linux 电脑，也可以通过 [Skynes Cloud MCP](https://skynes.cloud/mcp) 租用构建服务器。[查看提示词示例](../build.md#build-for-your-device)。
3. **分享构建成果。** 你可以在自己的仓库分支（fork）中独立发布，也可以通过 **Issues → New issue → Community build** [提交给我们](../build.md#share-a-community-build)。我们会发布审核通过的版本。

## 无需手机即可测试

在仓库根目录使用 **Node.js 24** 运行以下命令。它会列出本地目录中的 MCP 工具及其访问模式，不会连接手机或服务器。

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[构建系统服务或完整客户端](../build.md#system-only-build)

## Neron-Android 与 NeronOS

**[Neron-Android](../build.md#full-client)**（`com.f2p.neron`）可在原厂 Android 系统上运行，使用公开 API 和机主授予的权限。**NeronOS** 将 NeronClient（`net.skynes.neronos`）与 NeronSystem（`net.skynes.neronos.system`）配合使用。例如，客户端可以在切换 Wi-Fi 前请求系统服务显示确认对话框。在原厂系统上安装这两个 APK 并不会获得系统权限。

设计目标是让用户在更换桌面启动器后仍能访问任务和记忆。语音交互以单条指令为主。规划中的 **Live Connect** 是独立的通话模式，用户可选择共享屏幕或摄像头画面。在后台控制其他应用仍处于实验阶段。

[NeronDrop](https://github.com/skynes/NeronDrop) 记录了我们对跨设备文件共享、媒体投送和屏幕镜像的研究，包括在 NeronOS 上进行的实验。

## 源码导航

- 主屏幕、语音与本地操作：[客户端](../../NeronOS-Source/app) · [龙形头像](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- 权限与进程间通信：[AIDL 接口](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [系统服务](../../NeronOS-Source/system)
- 固件构建：[LineageOS 集成](../../NeronOS-Source/lineage) · [构建工具](../../NeronOS-Source/tools)
- 设备检查与 MCP：[安装工具](../../neronos-install) · [手机工具注册表](../../neronos-mcp/registry/neronos-tools.json)

## 参与贡献与许可

[贡献指南](../../CONTRIBUTING.md) · [私下报告安全漏洞](../../SECURITY.md)。部分技术文档和贡献说明使用俄语。

NeronOS 原创代码采用 [Apache 2.0](../../LICENSE) 许可。第三方代码、模型、美术资源和 LineageOS 组件适用各自的条款。请参阅[语音依赖项](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt)。

## 致谢

感谢 [@kopenkinda](https://github.com/kopenkinda) 提供价值 3,000 美元的 AI API 使用额度。这份支持帮助我们启动了 NeronOS 项目，也让我们有机会更细致地打磨项目的各个细节。 💛
