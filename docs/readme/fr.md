<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

NeronOS Mobile est un système Android expérimental basé sur LineageOS. Neron, l’assistant IA, dispose d’un écran d’accueil et d’un service système pour les actions qui nécessitent des droits supplémentaires. L’appareil pilote est le **Google Pixel 8 Pro** (`husky`).

## Fonctionnalités principales

| Fonction | Utilisation |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | Ouvrez une conversation ou lancez une commande vocale depuis l’écran d’accueil. |
| [Commandes vocales hors ligne](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | Demandez le niveau de charge de la batterie ou allumez la lampe torche sans modèle dans le cloud. [TinyASR · 94 variantes linguistiques](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | Le service vérifie l’identité et la signature de l’application avant de traiter une demande nécessitant des privilèges. |
| [Outils MCP](../../neronos-mcp/registry/neronos-tools.json) | Un agent connecté peut consulter l’état de santé de la batterie ou du Wi-Fi dans les limites des droits accordés. |
| [Tâches planifiées](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | Programmez des vérifications régulières sur le téléphone, puis suspendez-les, reprenez-les ou annulez-les. |
| [IA locale ou distante](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | Choisissez le modèle pour une requête planifiée. Si le modèle local manque, la requête n’est pas envoyée dans le cloud. |
| [Hands · expérimental](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | Avec votre autorisation, l’agent peut repérer des commandes et lire des champs dans d’autres applications. La compatibilité varie selon l’application. |

## Pourquoi un système d’exploitation distinct ?

Une application ordinaire peut indiquer **la charge restante**. Pour **activer directement l’économiseur de batterie**, il faut une autorisation système. La ROM l’accorde à NeronSystem, pas à l’IA. Dans le parcours avec confirmation, le service demande votre accord puis vérifie le résultat. Inutile de changer de système pour discuter ou utiliser les commandes vocales.

## Quelle différence entre NeronOS, AOSP et LineageOS ?

- **[AOSP](https://source.android.com/docs/core/architecture)** — Android Open Source Project fournit le socle d’Android : framework, services système et environnement d’exécution.
- **[LineageOS](https://wiki.lineageos.org/devices/)** — Ajoute à AOSP ses propres applications, réglages et versions adaptées à chaque appareil pris en charge.
- **[NeronOS](https://os.neron.one/)** — Ajoute à LineageOS l’écran d’accueil de Neron, des outils pour les agents et un service privilégié. Si les droits existants suffisent, le client et le service peuvent être mis à jour séparément sans réinstaller la ROM.

> **Pour les développeurs.** Vous pouvez tester les outils et compiler le service. Ce dépôt ne contient ni les sources complètes de LineageOS, ni image à installer, ni mise à jour signée. L’installation sur un téléphone personnel n’est pas encore prise en charge.

## Compiler NeronOS pour votre appareil

1. **Vérifiez le modèle.** Recherchez la variante exacte et le nom de code dans le [catalogue NeronOS](https://os.neron.one/devices/) et la [liste des appareils LineageOS](https://wiki.lineageos.org/devices/). La prise en charge par LineageOS ne garantit pas la disponibilité d’une image NeronOS.
2. **Confiez la compilation à un agent.** Demandez à [Neron](https://neron.one/), Codex, Claude Code ou Grok Bot d’adapter et de compiler NeronOS pour votre appareil. Utilisez votre machine Linux ou connectez [Skynes Cloud MCP](https://skynes.cloud/mcp) pour louer un serveur de compilation. [Exemple de demande](../build.md#build-for-your-device).
3. **Partagez votre version.** Publiez-la dans votre propre fork ou [envoyez-la-nous](../build.md#share-a-community-build) via **Issues → New issue → Community build**. Nous publierons les versions validées après examen.

## Tester sans téléphone

À la racine du dépôt, utilisez **Node.js 24** pour afficher les outils MCP et leurs modes d’accès. La commande lit le catalogue local sans se connecter à un téléphone ni à un serveur.

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[Compiler le service système ou le client complet](../build.md#system-only-build)

## Neron-Android et NeronOS

**[Neron-Android](../build.md#full-client)** (`com.f2p.neron`) fonctionne sur Android d’origine avec les API publiques et les autorisations accordées par le propriétaire. **NeronOS** associe NeronClient (`net.skynes.neronos`) à NeronSystem (`net.skynes.neronos.system`). Par exemple, le client peut demander au service d’afficher une confirmation avant de modifier le Wi-Fi. Installer les deux APK sur Android d’origine ne confère aucun privilège système.

L’objectif est de conserver l’accès aux tâches et à la mémoire même en changeant de lanceur. L’interface vocale est conçue pour une commande à la fois. **Live Connect** est un projet de mode d’appel distinct avec partage facultatif de l’écran ou de la caméra. Le contrôle des autres applications en arrière-plan reste expérimental.

Dans [NeronDrop](https://github.com/skynes/NeronDrop), nous présentons nos recherches sur le partage de fichiers, la diffusion de contenus multimédias et la recopie d’écran entre appareils, notamment nos essais sur NeronOS.

## Code source

- Accueil, voix et actions locales : [client](../../NeronOS-Source/app) · [avatar de dragon](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- Autorisations et communication entre processus : [contrat AIDL](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [service](../../NeronOS-Source/system)
- ROM : [intégration LineageOS](../../NeronOS-Source/lineage) · [outils de compilation](../../NeronOS-Source/tools)
- Appareils et MCP : [installateur](../../neronos-install) · [registre des outils](../../neronos-mcp/registry/neronos-tools.json)

## Contributions et licence

[Guide de contribution](../../CONTRIBUTING.md) · [Signaler une vulnérabilité en privé](../../SECURITY.md). Certaines notes techniques et consignes sont en russe.

Le code original de NeronOS est sous licence [Apache 2.0](../../LICENSE). Les composants tiers, modèles, ressources graphiques et composants de LineageOS ont leurs propres conditions. Consultez les [dépendances vocales](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt).

## Remerciements

Merci à [@kopenkinda](https://github.com/kopenkinda) pour les 3 000 dollars américains de crédits destinés à l’utilisation d’API d’IA. Ce soutien nous a permis de lancer NeronOS et d’affiner le projet. 💛
