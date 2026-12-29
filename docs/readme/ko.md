<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

NeronOS Mobile는 LineageOS 기반의 실험적인 Android 시스템입니다. AI 비서 Neron에는 전용 홈 화면과 일반 앱의 권한을 넘어서는 작업을 처리하는 시스템 서비스가 있습니다. 시험 기기는 **Google Pixel 8 Pro**(`husky`)입니다.

## 핵심 기능

| 기능 | 할 수 있는 일 |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | 홈 화면에서 바로 채팅을 열거나 음성 명령을 내릴 수 있습니다. |
| [오프라인 음성 명령](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | 클라우드 모델 없이 배터리 잔량을 확인하거나 손전등을 켤 수 있습니다. [TinyASR · 언어 및 변형 94개](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | 시스템 권한이 필요한 요청을 처리하기 전에 호출한 앱의 신원과 서명을 확인합니다. |
| [MCP 도구](../../neronos-mcp/registry/neronos-tools.json) | 연결된 에이전트가 허용된 범위에서 배터리 상태나 Wi-Fi 연결 상태를 확인합니다. |
| [예약 작업](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | 휴대전화에서 주기적인 점검을 예약하고 일시 중지, 재개 또는 취소할 수 있습니다. |
| [로컬 또는 클라우드 AI](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | 예약한 질문에 사용할 모델을 선택합니다. 로컬 모델이 없어도 질문을 클라우드로 보내지 않습니다. |
| [Hands · 실험 단계](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | 사용자가 허용하면 에이전트가 다른 앱의 조작 요소를 찾고 입력란을 읽을 수 있습니다. 지원 범위는 앱마다 다릅니다. |

## 별도의 운영체제가 필요한 이유

일반 앱도 **배터리 잔량을 알려 줄 수 있지만**, **절전 모드를 직접 켜려면** 시스템 권한이 필요합니다. ROM은 이 권한을 AI가 아닌 NeronSystem에 부여합니다. 확인이 필요한 작업은 서비스가 먼저 사용자 동의를 받고 실행 후 결과를 확인합니다. 채팅이나 음성 명령만 이용한다면 운영체제를 바꿀 필요가 없습니다.

## AOSP, LineageOS, NeronOS의 차이점

- **[AOSP](https://source.android.com/docs/core/architecture)** — Android Open Source Project는 Android의 기반인 프레임워크, 시스템 서비스, 실행 환경을 제공합니다.
- **[LineageOS](https://wiki.lineageos.org/devices/)** — AOSP에 자체 앱과 설정을 추가하고 지원 기기별 빌드를 제공합니다.
- **[NeronOS](https://os.neron.one/)** — LineageOS에 Neron 홈 화면, 에이전트 도구, 특권 서비스를 추가합니다. 기존 권한으로 충분하다면 ROM을 교체하지 않고 클라이언트와 서비스를 각각 업데이트할 수 있습니다.

> **개발자용입니다.** 이 저장소에서 도구를 테스트하고 서비스를 빌드할 수 있습니다. LineageOS 소스 트리, 기기에 설치할 이미지, 서명된 업데이트는 포함하지 않습니다. 아직 개인 휴대전화에 설치하는 절차는 지원하지 않습니다.

## 내 기기용 NeronOS 빌드하기

1. **모델을 확인하세요.** [NeronOS 기기 카탈로그](https://os.neron.one/devices/)와 [LineageOS 지원 기기 목록](https://wiki.lineageos.org/devices/)에서 정확한 모델과 코드명을 확인하세요. LineageOS가 지원하는 기기라도 NeronOS 이미지가 준비되어 있다는 뜻은 아닙니다.
2. **에이전트에 빌드를 맡기세요.** [Neron](https://neron.one/), Codex, Claude Code 또는 Grok Bot에 내 기기에 맞게 NeronOS를 이식하고 빌드해 달라고 요청하세요. 자신의 Linux 컴퓨터를 사용하거나 [Skynes Cloud MCP](https://skynes.cloud/mcp)를 연결해 빌드 서버를 임대할 수 있습니다. [요청 예시](../build.md#build-for-your-device).
3. **빌드를 공유하세요.** 자신의 포크에서 직접 배포하거나 **Issues → New issue → Community build**에서 [저희에게 제출하세요](../build.md#share-a-community-build). 검토를 거쳐 승인된 빌드를 공개합니다.

## 휴대전화 없이 테스트하기

저장소 루트에서 **Node.js 24**로 다음 명령을 실행하세요. 휴대전화나 서버에 연결하지 않고 로컬 카탈로그에서 MCP 도구와 접근 모드를 확인할 수 있습니다.

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[시스템 서비스 또는 전체 클라이언트 빌드 방법](../build.md#system-only-build)

## Neron-Android와 NeronOS

**[Neron-Android](../build.md#full-client)**(`com.f2p.neron`)는 기본 Android에서 공개 API와 소유자가 허용한 권한을 사용합니다. **NeronOS**는 NeronClient(`net.skynes.neronos`)와 NeronSystem(`net.skynes.neronos.system`)을 연동합니다. 예를 들어 클라이언트는 Wi-Fi를 켜거나 끄기 전에 서비스에 확인 창을 표시하도록 요청할 수 있습니다. 기본 Android에 두 APK를 모두 설치해도 시스템 권한이 부여되지는 않습니다.

설계 목표는 런처를 바꿔도 작업과 기억을 계속 이용할 수 있게 하는 것입니다. 음성 인터페이스는 한 번에 하나의 명령을 처리하도록 설계했습니다. **Live Connect**는 화면이나 카메라 영상을 선택적으로 공유하는 별도의 통화 모드로 구상 중입니다. 백그라운드에서 다른 앱을 제어하는 기능은 아직 실험 단계입니다.

[NeronDrop](https://github.com/skynes/NeronDrop)에서는 기기 간 파일 공유, 미디어 전송, 화면 미러링에 관한 연구와 NeronOS에서 진행한 실험 결과를 공개합니다.

## 소스 코드

- 홈 화면, 음성 및 로컬 작업: [클라이언트](../../NeronOS-Source/app) · [드래곤 아바타](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- 권한 및 프로세스 간 통신: [AIDL 인터페이스](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [서비스](../../NeronOS-Source/system)
- ROM: [LineageOS 통합](../../NeronOS-Source/lineage) · [빌드 도구](../../NeronOS-Source/tools)
- 기기 확인 및 MCP: [설치 도구](../../neronos-install) · [기기 도구 목록](../../neronos-mcp/registry/neronos-tools.json)

## 기여 및 라이선스

[기여 가이드](../../CONTRIBUTING.md) · [보안 취약점 비공개 신고](../../SECURITY.md). 일부 기술 문서와 기여 안내는 러시아어로 작성되어 있습니다.

NeronOS 자체 코드에는 [Apache 2.0](../../LICENSE)이 적용됩니다. 외부 코드, 모델, 그래픽 및 LineageOS 구성 요소에는 별도 조건이 적용됩니다. [음성 관련 의존성](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt)을 확인하세요.

## 감사의 글

미화 3,000달러 상당의 AI API 크레딧을 지원해 주신 [@kopenkinda](https://github.com/kopenkinda) 님께 감사드립니다. 덕분에 NeronOS를 시작하고 프로젝트의 세부 사항을 더욱 꼼꼼히 다듬을 수 있었습니다. 💛
