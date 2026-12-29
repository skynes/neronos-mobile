<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

NeronOS Mobile ist ein experimentelles Android-System auf Basis von LineageOS. Der KI-Assistent Neron hat einen eigenen Startbildschirm und einen Systemdienst für Aktionen, die über die Rechte einer normalen App hinausgehen. Das Pilotgerät ist das **Google Pixel 8 Pro** (`husky`).

## Kernfunktionen

| Funktion | Nutzen |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | Starte einen Chat oder einen Sprachbefehl direkt auf dem Startbildschirm. |
| [Offline-Sprachbefehle](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | Frage nach dem Akkustand oder schalte die Taschenlampe ein, ganz ohne Cloud-Modell. [TinyASR · 94 Sprachvarianten](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | Der Dienst prüft Identität und Signatur der anfragenden App, bevor er privilegierte Anfragen bearbeitet. |
| [MCP-Werkzeuge](../../neronos-mcp/registry/neronos-tools.json) | Ein verbundener Agent kann im Rahmen deiner Freigaben den Akkuzustand oder den WLAN-Status abfragen. |
| [Geplante Aufgaben](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | Plane regelmäßige Prüfungen auf dem Gerät. Du kannst sie pausieren, fortsetzen oder abbrechen. |
| [Lokale oder Cloud-KI](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | Wähle ein Modell für eine geplante Anfrage. Fehlt das lokale Modell, geht die Anfrage nicht an die Cloud. |
| [Hands · experimentell](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | Mit deiner Erlaubnis kann der Agent Bedienelemente in anderen Apps finden und Felder auslesen. Die Unterstützung hängt von der App ab. |

## Warum ein eigenes Betriebssystem?

Eine normale App kann dir **den Akkustand anzeigen**. Um **den Energiesparmodus direkt einzuschalten**, braucht sie jedoch eine Systemberechtigung. Das ROM erteilt sie NeronSystem, nicht der KI. Im Ablauf mit Bestätigung fragt der Dienst zuerst nach deiner Zustimmung und prüft danach das Ergebnis. Für Chat und Sprachbefehle allein musst du das Betriebssystem nicht wechseln.

## Was unterscheidet NeronOS von AOSP und LineageOS?

- **[AOSP](https://source.android.com/docs/core/architecture)** — Das Android Open Source Project liefert die Android-Basis: Framework, Systemdienste und Laufzeitumgebung.
- **[LineageOS](https://wiki.lineageos.org/devices/)** — Ergänzt AOSP um eigene Apps und Einstellungen und bietet gerätespezifische Builds.
- **[NeronOS](https://os.neron.one/)** — Erweitert LineageOS um Neron Home, Agentenwerkzeuge und einen privilegierten Dienst. Reichen die vorhandenen Rechte aus, lassen sich Client und Dienst unabhängig voneinander und ohne neues ROM aktualisieren.

> **Für die Entwicklung.** Hier kannst du die Werkzeuge testen und den Dienst kompilieren. Das Repository enthält weder den vollständigen LineageOS-Quellbaum noch ein installierbares Systemabbild oder signierte Updates. Die Installation auf privaten Geräten wird noch nicht unterstützt.

## NeronOS für dein Gerät bauen

1. **Modell prüfen.** Suche im [NeronOS-Gerätekatalog](https://os.neron.one/devices/) und in der [Geräteliste von LineageOS](https://wiki.lineageos.org/devices/) nach der genauen Variante und dem Codenamen. Die Unterstützung durch LineageOS garantiert kein fertiges NeronOS-Image.
2. **Einen Agenten beauftragen.** Bitte [Neron](https://neron.one/), Codex, Claude Code oder Grok Bot, NeronOS für dein Gerät anzupassen und zu bauen. Nutze deinen Linux-Rechner oder miete über [Skynes Cloud MCP](https://skynes.cloud/mcp) einen Build-Server. [Beispielauftrag](../build.md#build-for-your-device).
3. **Build teilen.** Veröffentliche ihn in deinem eigenen Fork oder [reiche ihn bei uns ein](../build.md#share-a-community-build) unter **Issues → New issue → Community build**. Nach der Prüfung veröffentlichen wir die freigegebenen Builds.

## Ohne Smartphone testen

Führe diesen Befehl im Stammverzeichnis mit **Node.js 24** aus. Er zeigt die MCP-Werkzeuge und ihre Zugriffsmodi aus dem lokalen Katalog an, ohne eine Verbindung zu einem Telefon oder Server aufzubauen.

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[Systemdienst oder vollständigen Client bauen](../build.md#system-only-build)

## Neron-Android und NeronOS

**[Neron-Android](../build.md#full-client)** (`com.f2p.neron`) läuft auf unverändertem Android und nutzt öffentliche APIs und die vom Besitzer erteilten Berechtigungen. **NeronOS** verbindet NeronClient (`net.skynes.neronos`) mit NeronSystem (`net.skynes.neronos.system`). Der Client kann den Dienst etwa bitten, vor dem Umschalten des WLANs eine Bestätigung einzuholen. Die Installation beider APKs auf unverändertem Android verleiht keine Systemrechte.

Das Ziel ist, dass Aufgaben und gespeicherte Erinnerungen auch nach einem Launcher-Wechsel verfügbar bleiben. Die Sprachsteuerung ist für einzelne Befehle ausgelegt. **Live Connect** ist als separater Anrufmodus mit optionaler Bildschirm- oder Kamerafreigabe geplant. Die Steuerung anderer Apps im Hintergrund ist noch experimentell.

In [NeronDrop](https://github.com/skynes/NeronDrop) dokumentieren wir unsere Forschung zu Dateiaustausch, Medienübertragung und Bildschirmspiegelung zwischen Geräten, einschließlich unserer Tests mit NeronOS.

## Quellcode

- Startbildschirm, Sprache und lokale Aktionen: [Client](../../NeronOS-Source/app) · [Drachenavatar](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- Berechtigungen und Prozesskommunikation: [AIDL-Schnittstelle](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [Dienst](../../NeronOS-Source/system)
- ROM: [LineageOS-Integration](../../NeronOS-Source/lineage) · [Build-Werkzeuge](../../NeronOS-Source/tools)
- Geräteprüfung und MCP: [Installer](../../neronos-install) · [Werkzeugverzeichnis](../../neronos-mcp/registry/neronos-tools.json)

## Mitwirken und Lizenz

[Leitfaden für Beiträge](../../CONTRIBUTING.md) · [Sicherheitslücke vertraulich melden](../../SECURITY.md). Einige technische Hinweise und Anleitungen sind auf Russisch.

Der eigene Code von NeronOS steht unter der [Apache-Lizenz 2.0](../../LICENSE). Für Drittanbietercode, Modelle, Grafiken und LineageOS-Komponenten gelten eigene Bedingungen. Siehe [Sprachbibliotheken](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt).

## Danksagung

Vielen Dank an [@kopenkinda](https://github.com/kopenkinda) für das Guthaben von 3.000 US-Dollar für die Nutzung von KI-APIs. Diese Unterstützung hat uns geholfen, NeronOS ins Leben zu rufen und das Projekt weiter auszuarbeiten. 💛
