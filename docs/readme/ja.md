<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

NeronOS Mobile は LineageOS をベースにした実験的な Android システムです。AI アシスタントの Neron は専用のホーム画面を持ち、通常のアプリの権限では実行できない操作にシステムサービスを利用します。試験対象は **Google Pixel 8 Pro**（`husky`）です。

## 主な機能

| 機能 | できること |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | ホーム画面からチャットを開いたり、音声で指示したりできます。 |
| [オフライン音声操作](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | クラウドモデルを使わずに、電池残量を確認したりライトを点灯したりできます。 [TinyASR · 94 種類の言語・表記・方言](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | 特権を必要とするリクエストを処理する前に、呼び出し元アプリの識別情報と署名を確認します。 |
| [MCP ツール](../../neronos-mcp/registry/neronos-tools.json) | 接続したエージェントが、許可された範囲でバッテリーの劣化状態や Wi-Fi の状態を確認します。 |
| [タスクの予約](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | 端末で定期的な確認を予約し、一時停止、再開、キャンセルできます。 |
| [ローカルとクラウドの AI](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | 予約した質問ごとにモデルを選べます。ローカルモデルがない場合も、質問はクラウドに送信されません。 |
| [Hands · 実験段階](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | 許可を得たエージェントが他のアプリの操作部品を探し、入力欄を読み取ります。対応状況はアプリによって異なります。 |

## 専用の OS が必要な理由

一般のアプリでも**電池残量の確認**はできますが、**バッテリーセーバーを直接オンにする**にはシステム権限が必要です。ROM はこの権限を AI ではなく NeronSystem に付与します。確認が必要な操作では、サービスが事前に許可を求め、操作後に結果を確認します。チャットや音声操作だけなら OS を変更する必要はありません。

## AOSP、LineageOS、NeronOS の違い

- **[AOSP](https://source.android.com/docs/core/architecture)** — Android Open Source Project は Android の基盤となるフレームワーク、システムサービス、実行環境を提供します。
- **[LineageOS](https://wiki.lineageos.org/devices/)** — AOSP に独自のアプリや設定を追加し、対応機種ごとのビルドを提供します。
- **[NeronOS](https://os.neron.one/)** — LineageOS に Neron のホーム画面、エージェント用ツール、特権サービスを追加します。既存の権限で足りる場合は、ROM を書き換えずにクライアントとサービスを個別に更新できます。

> **開発者向けです。** このリポジトリではツールのテストとサービスのビルドができます。LineageOS のソースツリー、書き込み用イメージ、署名済みアップデートは含まれません。個人端末へのインストールはまだサポートしていません。

## 自分の端末向けに NeronOS をビルドする

1. **機種を確認する。** [NeronOS の端末カタログ](https://os.neron.one/devices/)と [LineageOS の対応端末一覧](https://wiki.lineageos.org/devices/)で、正確な型番とコードネームを確認します。LineageOS が対応していても、NeronOS のイメージが用意されているとは限りません。
2. **エージェントに依頼する。** [Neron](https://neron.one/)、Codex、Claude Code、Grok Bot に、端末に合わせた NeronOS の移植とビルドを依頼できます。自分の Linux マシンを使うか、[Skynes Cloud MCP](https://skynes.cloud/mcp) を接続してビルド用サーバーを借りてください。[依頼文の例](../build.md#build-for-your-device)。
3. **ビルドを共有する。** 自分のフォークで公開するか、**Issues → New issue → Community build** から[チームに送ってください](../build.md#share-a-community-build)。審査を通過したビルドを公開します。

## 端末なしで試す

リポジトリのルートで **Node.js 24** を使って次のコマンドを実行します。端末やサーバーに接続せず、ローカルのカタログから MCP ツールとアクセスモードを一覧表示します。

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[システムサービスまたはクライアント全体のビルド方法](../build.md#system-only-build)

## Neron-Android と NeronOS

**[Neron-Android](../build.md#full-client)**（`com.f2p.neron`）は標準の Android 上で公開 API と所有者が許可した権限を使います。**NeronOS** は NeronClient（`net.skynes.neronos`）と NeronSystem（`net.skynes.neronos.system`）を組み合わせます。例えば Wi-Fi の切り替え前に、クライアントからサービスに確認画面の表示を依頼できます。標準の Android に両方の APK をインストールしてもシステム権限は付与されません。

設計の目標は、ランチャーを変更してもタスクや記憶を引き続き利用できるようにすることです。音声操作では一度に一つの指示を扱います。**Live Connect** は画面やカメラ映像を任意で共有できる別の通話モードとして構想中です。他のアプリのバックグラウンド操作はまだ実験段階です。

[NeronDrop](https://github.com/skynes/NeronDrop) では、デバイス間のファイル共有、メディアのキャスト、画面ミラーリングに関する研究や、NeronOS での実験結果を公開しています。

## ソースコード

- ホーム、音声、ローカル操作：[クライアント](../../NeronOS-Source/app) · [ドラゴンのアバター](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- 権限とプロセス間通信：[AIDL インターフェース](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [サービス](../../NeronOS-Source/system)
- ROM：[LineageOS との統合](../../NeronOS-Source/lineage) · [ビルドツール](../../NeronOS-Source/tools)
- 端末の確認と MCP：[インストーラー](../../neronos-install) · [ツール一覧](../../neronos-mcp/registry/neronos-tools.json)

## 参加方法とライセンス

[コントリビューションガイド](../../CONTRIBUTING.md) · [脆弱性を非公開で報告](../../SECURITY.md)。技術資料や参加手順の一部はロシア語です。

NeronOS 独自のコードには [Apache 2.0](../../LICENSE) が適用されます。第三者のコード、モデル、画像、LineageOS の各コンポーネントにはそれぞれの条件があります。[音声関連の依存関係](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt)をご確認ください。

## 謝辞

AI API の利用クレジットを 3,000 米ドル分ご提供くださった [@kopenkinda](https://github.com/kopenkinda) さんに感謝します。おかげで NeronOS を立ち上げ、プロジェクトの細部までじっくりと練り上げることができました。 💛
