<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

NeronOS Mobile — экспериментальная система на базе Android и LineageOS. У ИИ-помощника Нерона есть домашний экран и системная служба для действий, которые требуют больше прав, чем доступно обычному приложению. Пилотное устройство — **Google Pixel 8 Pro** (`husky`).

## Ключевые возможности

| Функция | Что она даёт |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | Открывайте чат и давайте голосовые команды прямо с домашнего экрана. |
| [Полезные функции телефона](../phone-features.md) | Узнайте, как настроить жесты, экран и уведомления и какие функции пришли из Android, LineageOS и Google Pixel. |
| [Голос без интернета](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | Узнайте заряд батареи или включите фонарик без облачной модели. [TinyASR · 94 варианта речи](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | Служба проверяет, какое приложение отправило запрос и кем оно подписано, прежде чем выполнить системное действие. |
| [Инструменты MCP](../../neronos-mcp/registry/neronos-tools.json) | Подключённый агент может проверить состояние аккумулятора или Wi-Fi в пределах выданного доступа. |
| [Задачи по расписанию](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | Настройте регулярные проверки на телефоне. Их можно приостановить, возобновить или отменить. |
| [Локальный и облачный ИИ](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | Выберите модель для запроса по расписанию. Если локальная модель не установлена, запрос не уйдёт в облако. |
| [Hands · эксперимент](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | С вашего разрешения агент может найти элемент управления и прочитать поле в другом приложении. Поддержка зависит от приложения. |

## Зачем нужна отдельная ОС?

Обычное приложение может сказать, **сколько заряда осталось**. Чтобы **включить энергосбережение** напрямую, нужно системное разрешение. В прошивке его получает служба NeronSystem, а не сам ИИ. В сценарии с подтверждением служба сначала спрашивает владельца, а после действия проверяет результат. Ради чата и голосовых команд менять ОС не нужно.

## Чем NeronOS отличается от AOSP и LineageOS?

- **[AOSP](https://source.android.com/docs/core/architecture)** — Android Open Source Project — открытая основа Android: программная платформа, системные службы и среда выполнения приложений.
- **[LineageOS](https://wiki.lineageos.org/devices/)** — Развивает AOSP, добавляет свои приложения и настройки, выпускает сборки для конкретных устройств.
- **[NeronOS](https://os.neron.one/)** — Добавляет к LineageOS домашний экран Нерона, инструменты агента и привилегированную службу. Если прав системы достаточно, клиент и службу можно обновлять по отдельности без перепрошивки.

> **Для разработчиков.** Здесь можно проверить инструменты и [собрать библиотеку и системную службу](../build.md#system-only-build) без телефона и ключей подписи. Для [сборки клиента](../build.md#full-client) нужны отдельные исходники Neron-Android, совпадающие с контрольными суммами. В репозитории нет дерева исходников LineageOS, готовой прошивки и подписанных обновлений. Установка на личный телефон пока не поддерживается.

## Соберите NeronOS для своего устройства

1. **Проверьте модель.** Найдите точную модификацию и кодовое имя в [каталоге NeronOS](https://os.neron.one/devices/) и [списке устройств LineageOS](https://wiki.lineageos.org/devices/). Поддержка LineageOS — отправная точка, а не гарантия готовой прошивки NeronOS.
2. **Поручите сборку агенту.** Попросите [Нерона](https://neron.one/), Codex, Claude Code или Grok Bot адаптировать и собрать NeronOS для вашего устройства. Используйте свой компьютер с Linux или подключите [Skynes Cloud MCP](https://skynes.cloud/mcp), чтобы арендовать сервер для сборки. [Пример запроса агенту](../build.md#build-for-your-device).
3. **Поделитесь сборкой.** Опубликуйте её самостоятельно в своём форке или [пришлите нам](../build.md#share-a-community-build) через **Issues → New issue → Community build**. После проверки мы опубликуем одобренные сборки.

## Быстрая проверка без телефона

В корне репозитория запустите команду с **Node.js 24**. Она покажет инструменты MCP и их режимы доступа из локального каталога без подключения к телефону или серверу.

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[Как собрать системную службу или полный клиент](../build.md#system-only-build)

## Neron-Android и NeronOS

**[Neron-Android](../build.md#full-client)** (`com.f2p.neron`) работает на обычном Android через публичные API и разрешения владельца. В **NeronOS** клиент NeronClient (`net.skynes.neronos`) обращается к службе NeronSystem (`net.skynes.neronos.system`). Например, перед переключением Wi-Fi клиент может запросить у службы подтверждение владельца. Установка обоих APK на штатную ОС не даёт системных прав.

Цель проекта — сохранить доступ к поручениям и памяти при смене лаунчера. По замыслу, на обращение «Нерон» помощник выполняет одну команду и отвечает. **Live Connect** задуман как отдельный режим звонка с возможностью показать экран или изображение с камеры. Фоновое управление приложениями пока экспериментальное.

В [NeronDrop](https://github.com/skynes/NeronDrop) мы публикуем исследования обмена файлами, трансляции медиа и зеркалирования экрана между устройствами, в том числе результаты экспериментов на NeronOS.

## Исходники

- Домашний экран, голос и локальные команды: [клиент](../../NeronOS-Source/app) · [аватар дракона](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- Права и взаимодействие процессов: [контракт AIDL](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [служба](../../NeronOS-Source/system)
- Прошивка: [интеграция LineageOS](../../NeronOS-Source/lineage) · [инструменты сборки](../../NeronOS-Source/tools)
- Проверка устройств и MCP: [установщик](../../neronos-install) · [реестр команд телефона](../../neronos-mcp/registry/neronos-tools.json)
- Сайт проекта: [os.neron.one](https://os.neron.one/) · [исходники и локальный просмотр](../../site/README.md).

## Участие и лицензия

[Как предложить изменение](../../CONTRIBUTING.md) · [Как сообщить об уязвимости приватно](../../SECURITY.md)

Собственный код NeronOS распространяется по [Apache 2.0](../../LICENSE). Для стороннего кода, моделей, графики и компонентов LineageOS действуют отдельные условия. См. [голосовые зависимости](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt).

## Благодарности

Благодарим [@kopenkinda](https://github.com/kopenkinda) за поддержку проекта — 3 000 долларов в виде кредитов на использование API моделей ИИ. Это помогло нам запустить NeronOS и тщательнее проработать проект. 💛
