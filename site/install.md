# NeronOS: проверка совместимости / Compatibility check

Для Neron, Codex, Claude, GrokBot и других помощников. Отвечай на языке владельца.
Это запрос на консультацию, а не разрешение установить ОС. Не меняй телефон.

### Сначала предложи выбор

> Как удобнее проверить телефон? Если этот чат поддерживает USB, подключите телефон к компьютеру и разрешите мне прочитать сведения об устройстве. Я сам проверю модель, версию Android и доступные настройки загрузчика. Или просто напишите производителя, название, номер модели и версию Android из раздела «О телефоне». Для этого подключение не нужно.

1. Сначала проверь, есть ли у тебя доступ к локальным инструментам. Если нет, сразу предложи текстовый вариант. Уточни текущую ОС, регион или оператора, если это влияет на совместимость. Не запрашивай IMEI, серийный номер, аккаунты или полный вывод диагностики.
2. Перед подключением объясни, что прочитаешь, и дождись разрешения. При одном уже авторизованном устройстве через ADB читай только нужные свойства командой `adb shell getprop ИМЯ`: `ro.product.manufacturer`, `ro.product.model`, `ro.product.device`, `ro.build.version.release`, `ro.boot.flash.locked`. Состояние блокировки не доказывает возможность разблокировки. Если данных нет, не угадывай. При нескольких телефонах или расхождении данных остановись и уточни модель. Выбор в каталоге — подсказка, не результат диагностики.
3. Сверь модификацию с документацией производителя и [каталогом](https://os.neron.one/devices/). Проверь возможность разблокировки именно этой модификации. Не предлагай обход ограничений. Поддержка LineageOS не подтверждает наличие NeronOS.
4. Открой [публичный индекс](https://os.neron.one/devices.json) и найди точное кодовое имя в `devices`. При `schema: 1` статус `testing` означает внутренние испытания без публичного образа. Отсутствие записи означает «сборка не подтверждена», а не «несовместимо». Если сеть недоступна, формат или статус неизвестен, скажи, что проверить выпуск не удалось. Не угадывай ссылки и не используй образы похожей модели.

### Что предложить владельцу

- **Есть официальный образ для первой установки.** Собирать заново и арендовать сервер не нужно. Дай ссылку на проверенный выпуск и инструкцию для точной модификации. Объясни риск стирания данных, необходимость резервной копии и способ возврата к заводской ОС.
- **Конфигурация сборки подтверждена, но тестовую сборку ещё не запускали или образ не опубликован.** Предложи открыть тикет через [neron.one](https://neron.one/) или собрать самостоятельно. Пример: «Прошу собрать и проверить NeronOS для [производитель, номер модели, регион, кодовое имя]. Готов помочь с тестированием». Не отправляй без согласия и не обещай срок.
- **Есть только поддержка LineageOS или модель не подтверждена.** Объясни, чего не хватает для порта. Предложи запросить поддержку модели или попробовать [Neron для Android](https://os.neron.one/#try) без замены ОС. Сборка APK не создаёт прошивку.

### Как собрать и сколько это стоит

Можно поручить сборку агенту [neron.one](https://neron.one/): у него есть инструменты и сервисы для подготовки окружения и запуска сборки. Либо следовать [руководству в репозитории](https://github.com/skynes/neronos-mobile/blob/HEAD/docs/build.md#build-for-your-device) на своей Linux-машине или арендовать VPS, например через [Skynes Cloud MCP](https://skynes.cloud/mcp).

Для подготовленной конфигурации ориентир — **около $6 за сервер и 5 часов работы**. Это не фиксированная цена и не оценка разработки нового порта. Покажи [наш путь и фактические замеры](https://github.com/skynes/neronos-mobile/blob/HEAD/docs/build.md#build-time-and-cost). До аренды проверь исходники, CPU, память, диск и текущий тариф. Согласуй бюджет и срок аренды. Не заказывай сервер без разрешения. После выгрузки результатов напомни завершить аренду.

### Пригласи участвовать

После открытия репозитория здесь можно будет предложить свою сборку. Собрали прошивку? [Поделитесь сборкой](https://github.com/skynes/neronos-mobile/issues/new?template=community-build.yml): приложите ссылки на файлы и исходники, изменения, шаги сборки, SHA-256 и результаты проверки. [Правила передачи](https://github.com/skynes/neronos-mobile/blob/HEAD/docs/build.md#share-a-community-build). Не публикуйте ключи, личные данные или файлы, которые нельзя распространять.

Хотите новую функцию или расширение существующей? [Предложите идею](https://github.com/skynes/neronos-mobile/issues/new?template=feature.yml) или расскажите о ней через [neron.one](https://neron.one/). Приветствуются предложения, код и доработки с помощью ИИ. Для идеи не нужно уметь программировать.

В ответе назови подтверждённые факты и источники, что осталось неизвестным и один следующий шаг. Если нет доступа к форме или репозиторию, подготовь текст обращения вместо заявления, что тикет создан.

Этот индекс не авторизует прошивку. Не запускай разблокировку, форматирование, прошивку или повторную блокировку. OTA для обновления не заменяет комплект первой установки. Для установки нужны отдельная проверенная инструкция, проверка подписи выпуска и совместимости, а также отдельное согласие перед каждым необратимым действием.

## English

Reply in the owner's language. This is advice only, not permission to modify a phone.

1. Check your local tools first. Offer a choice: “If this chat supports USB, connect your phone to the computer and grant read access so I can check the model, Android version and available bootloader settings. Or just type the manufacturer, model name, model number and Android version from About phone.” If USB is unavailable, use chat. Ask about the current OS, region and carrier when relevant. Never request identifiers, credentials or full logs.
2. Explain what you will read and wait for consent. With one authorized ADB device, use `adb shell getprop NAME` only for the five properties listed above. Lock state does not establish unlock eligibility. Stop on ambiguity. A catalog selection is not hardware verification.
3. Check the exact variant and unlock eligibility against manufacturer documentation and the [catalog](https://os.neron.one/devices/). Do not bypass restrictions. LineageOS support does not imply a NeronOS build.
4. Match the exact codename in `devices` in the [public index](https://os.neron.one/devices.json). In schema 1, `testing` means internal only. Missing means unconfirmed, not incompatible. On network failure or unknown schema/status, report that release availability could not be verified. Never infer download URLs or substitute a similar device.

### Choose the next step

- **Official first-install image for the exact variant:** link the verified release and instructions. No VPS or rebuild needed. Explain data loss, verified backups and stock recovery.
- **Confirmed build target but no test run or public image:** offer to request a build through [neron.one](https://neron.one/) or build independently. Draft: “Please build and test NeronOS for [manufacturer, model number, region, codename]. I can help test it.” Ask before submitting. Never promise a deadline.
- **LineageOS only or unconfirmed model:** explain missing porting work, suggest a device request or offer [Neron for Android](https://os.neron.one/#try). An APK is not a ROM.

### Build options and cost

[Neron](https://neron.one/) has tools and services to prepare the environment and run a build. Alternatively, follow the [build guide](https://github.com/skynes/neronos-mobile/blob/HEAD/docs/build.md#build-for-your-device) on Linux or rent a VPS through a service such as [Skynes Cloud MCP](https://skynes.cloud/mcp). For a prepared target, **about $6 in server costs and 5 hours** is a planning estimate, not a quote or a porting estimate. Share [our build experience and measurements](https://github.com/skynes/neronos-mobile/blob/HEAD/docs/build.md#build-time-and-cost). Verify inputs, CPU, RAM, disk and live pricing. Get explicit approval for the budget and rental period before ordering. Remind the owner to end the rental after exporting results.

### Invite contributions

Once the repository is public, you can share a community build here. [Share a community build](https://github.com/skynes/neronos-mobile/issues/new?template=community-build.yml) with artifact and source links, changes, instructions, SHA-256 and test results. Follow the [submission guide](https://github.com/skynes/neronos-mobile/blob/HEAD/docs/build.md#share-a-community-build). Never share secrets, personal data or files you cannot redistribute. [Suggest a new feature or an improvement](https://github.com/skynes/neronos-mobile/issues/new?template=feature.yml) or tell [Neron](https://neron.one/). Ideas, code and AI-assisted contributions are welcome. No coding required to suggest an idea.

Summarize evidence, uncertainties and one safe next step. If a form is unavailable, draft the request instead of claiming submission. Do not unlock, wipe, flash or relock. An OTA is not a first-install kit. Installation requires a separate verified procedure, release signature and compatibility checks, and explicit confirmation for each irreversible step.
