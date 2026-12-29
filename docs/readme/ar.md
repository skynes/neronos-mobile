<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

<div dir="rtl" lang="ar">

NeronOS نظام أندرويد تجريبي مبني على LineageOS. للمساعد الذكي Neron شاشة رئيسية وخدمة نظام لتنفيذ إجراءات تتطلب صلاحيات تتجاوز ما يُتاح للتطبيقات العادية. الجهاز المخصّص للتجربة هو **Google Pixel 8 Pro** (`husky`).

## الميزات الرئيسية

| الميزة | ما تتيحه لك |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | افتح محادثة أو أعطِ أمرًا صوتيًا من الشاشة الرئيسية مباشرةً. |
| [الأوامر الصوتية دون إنترنت](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | اسأل عن مستوى شحن البطارية أو شغّل المصباح دون استخدام نموذج سحابي. [TinyASR · 94 خيارًا للغات واللهجات](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | تتحقق الخدمة من هوية التطبيق الذي أرسل الطلب وتوقيعه قبل معالجة الطلبات التي تتطلب صلاحيات خاصة. |
| [أدوات MCP](../../neronos-mcp/registry/neronos-tools.json) | يستطيع الوكيل المتصل التحقق من صحة البطارية أو حالة شبكة Wi-Fi ضمن الصلاحيات التي تمنحها له. |
| [المهام المجدولة](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | جدوِل فحوصًا دورية على الهاتف وأوقفها مؤقتًا أو استأنفها أو ألغها. |
| [الذكاء الاصطناعي المحلي أو السحابي](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | اختر نموذجًا للطلب المجدول. إذا لم يكن النموذج المحلي مثبتًا، فلن يُرسل الطلب إلى السحابة. |
| [Hands · تجريبي](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | بإذنك يمكن للوكيل العثور على عناصر التحكم وقراءة الحقول في تطبيقات أخرى. يختلف الدعم باختلاف التطبيق. |

## لماذا نحتاج إلى نظام تشغيل منفصل؟

يمكن لتطبيق عادي أن يخبرك **بمقدار الشحن المتبقي**، لكن **تفعيل موفّر البطارية مباشرةً** يتطلب إذنًا من النظام. تمنح صورة النظام هذا الإذن لخدمة NeronSystem وليس للذكاء الاصطناعي نفسه. في مسار التأكيد، تطلب الخدمة موافقتك أولًا ثم تتحقق من النتيجة. لا تحتاج إلى تغيير نظام التشغيل لمجرد الدردشة أو استخدام الأوامر الصوتية.

## ما الفرق بين AOSP وLineageOS وNeronOS؟

- **[AOSP](https://source.android.com/docs/core/architecture)** — يوفّر مشروع أندرويد مفتوح المصدر (Android Open Source Project) أساس أندرويد من إطار العمل وخدمات النظام وبيئة التشغيل.
- **[LineageOS](https://wiki.lineageos.org/devices/)** — يضيف إلى AOSP تطبيقات وإعدادات خاصة به ويوفّر إصدارات مخصّصة للأجهزة المدعومة.
- **[NeronOS](https://os.neron.one/)** — يضيف إلى LineageOS شاشة Neron الرئيسية وأدوات الوكيل وخدمة ذات صلاحيات خاصة. عندما تكفي الصلاحيات الحالية، يمكن تحديث العميل والخدمة كلٌّ على حدة دون إعادة تثبيت النظام.

> **للمطوّرين.** يمكنك اختبار الأدوات وبناء خدمة النظام هنا. لا يتضمن المستودع شجرة مصادر LineageOS أو صورة نظام جاهزة للتثبيت أو تحديثات موقّعة. التثبيت على الهواتف الشخصية غير مدعوم حتى الآن.

## بناء NeronOS لجهازك

1. **تحقق من الطراز.** ابحث عن الإصدار الدقيق والاسم الرمزي لجهازك في [دليل أجهزة NeronOS](https://os.neron.one/devices/) و[قائمة أجهزة LineageOS](https://wiki.lineageos.org/devices/). دعم LineageOS لا يضمن وجود صورة NeronOS جاهزة.
2. **اطلب من وكيل بناء النظام.** اطلب من [Neron](https://neron.one/) أو Codex أو Claude Code أو Grok Bot تكييف NeronOS لجهازك وبناءه. استخدم حاسوبك الذي يعمل بنظام Linux أو اربط الوكيل بخدمة [Skynes Cloud MCP](https://skynes.cloud/mcp) لاستئجار خادم للبناء. [مثال على الطلب](../build.md#build-for-your-device).
3. **شارك نسختك.** انشرها في نسختك المستقلة من المستودع (fork) أو [أرسلها إلينا](../build.md#share-a-community-build) عبر **Issues → New issue → Community build**. سننشر النسخ التي تجتاز المراجعة.

## الاختبار من دون هاتف

من جذر المستودع استخدم **Node.js 24** لعرض أدوات MCP وأوضاع الوصول إليها من الفهرس المحلي من دون الاتصال بهاتف أو خادم.

</div>

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

<div dir="rtl" lang="ar">

[كيفية بناء خدمة النظام أو تطبيق العميل الكامل](../build.md#system-only-build)

## الفرق بين Neron-Android وNeronOS

يعمل **[Neron-Android](../build.md#full-client)** (`com.f2p.neron`) على أندرويد الأصلي باستخدام الواجهات العامة والصلاحيات التي يمنحها المالك. يجمع **NeronOS** بين NeronClient (`net.skynes.neronos`) وNeronSystem (`net.skynes.neronos.system`). يمكن للعميل مثلاً أن يطلب من الخدمة عرض رسالة تأكيد قبل تغيير حالة شبكة Wi-Fi. لا يمنح تثبيت ملفّي APK على أندرويد الأصلي صلاحيات النظام.

الهدف من التصميم هو إتاحة المهام والذاكرة حتى عند تغيير مشغّل الشاشة الرئيسية. صُمّمت الواجهة الصوتية للتعامل مع أمر واحد في كل مرة. أما **Live Connect** فهو وضع مكالمات مقترح يتيح مشاركة الشاشة أو صورة الكاميرا اختياريًا. لا يزال التحكم في التطبيقات الأخرى في الخلفية تجريبيًا.

نشرنا في [NeronDrop](https://github.com/skynes/NeronDrop) أبحاثنا حول مشاركة الملفات وبث الوسائط وعكس الشاشة بين الأجهزة، بما فيها نتائج تجاربنا على NeronOS.

## الشيفرة المصدرية

- الشاشة الرئيسية والصوت والإجراءات المحلية: [العميل](../../NeronOS-Source/app) · [شخصية التنين](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- الصلاحيات والتواصل بين العمليات: [واجهة AIDL](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [خدمة النظام](../../NeronOS-Source/system)
- بناء النظام: [التكامل مع LineageOS](../../NeronOS-Source/lineage) · [أدوات البناء](../../NeronOS-Source/tools)
- فحص الأجهزة وMCP: [أداة التثبيت](../../neronos-install) · [سجل أدوات الهاتف](../../neronos-mcp/registry/neronos-tools.json)

## المساهمة والترخيص

[دليل المساهمة](../../CONTRIBUTING.md) · [الإبلاغ عن ثغرة بسرية](../../SECURITY.md). بعض الملاحظات التقنية والتعليمات مكتوبة بالروسية.

تخضع شيفرة NeronOS الأصلية لترخيص [Apache 2.0](../../LICENSE). للشيفرات الخارجية والنماذج والرسومات ومكوّنات LineageOS شروطها الخاصة. راجع [مكتبات الصوت](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt).

## شكر وتقدير

نشكر [@kopenkinda](https://github.com/kopenkinda) على تقديم رصيد بقيمة 3,000 دولار أمريكي لاستخدام واجهات برمجة التطبيقات لنماذج الذكاء الاصطناعي. ساعدنا هذا الدعم على إطلاق NeronOS والعمل على تفاصيل المشروع بدقة أكبر. 💛

</div>
