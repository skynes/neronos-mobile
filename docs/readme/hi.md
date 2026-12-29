<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

NeronOS Mobile, LineageOS पर आधारित एक प्रयोगात्मक Android सिस्टम है। इसके एआई सहायक Neron की अपनी होम स्क्रीन है। जिन कामों के लिए सामान्य ऐप से ज़्यादा अनुमतियाँ चाहिए, उनके लिए एक सिस्टम सेवा है। शुरुआती परीक्षण के लिए **Google Pixel 8 Pro** (`husky`) चुना गया है।

## मुख्य सुविधाएँ

| सुविधा | क्या कर सकते हैं |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | होम स्क्रीन से सीधे चैट खोलें या आवाज़ से निर्देश दें। |
| [ऑफ़लाइन वॉइस कमांड](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | क्लाउड मॉडल के बिना बैटरी का स्तर पूछें या टॉर्च चालू करें। [TinyASR · भाषाओं और बोलियों के 94 विकल्प](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | विशेष अनुमति वाला अनुरोध पूरा करने से पहले सेवा उसे भेजने वाले ऐप की पहचान और हस्ताक्षर जाँचती है। |
| [MCP टूल](../../neronos-mcp/registry/neronos-tools.json) | जुड़ा हुआ एजेंट आपकी दी गई अनुमतियों के दायरे में बैटरी की सेहत या वाई-फ़ाई की स्थिति जाँच सकता है। |
| [तय समय पर काम](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | फ़ोन पर नियमित जाँच का समय तय करें। आप जाँच रोक सकते हैं, फिर से शुरू कर सकते हैं या रद्द कर सकते हैं। |
| [लोकल या क्लाउड एआई](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | तय समय पर पूछे जाने वाले सवाल के लिए मॉडल चुनें। अगर लोकल मॉडल नहीं है, तो सवाल क्लाउड पर नहीं भेजा जाएगा। |
| [Hands · प्रयोगात्मक](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | आपकी अनुमति से एजेंट दूसरे ऐप में बटन खोज सकता है और फ़ील्ड पढ़ सकता है। यह सुविधा हर ऐप में एक जैसी नहीं है। |

## अलग ऑपरेटिंग सिस्टम क्यों चाहिए?

सामान्य ऐप बता सकता है कि **बैटरी कितनी बची है**। लेकिन **बैटरी सेवर सीधे चालू करने** के लिए सिस्टम की विशेष अनुमति चाहिए। ROM यह अनुमति NeronSystem को देता है, एआई को नहीं। पुष्टि वाले विकल्प में सेवा पहले आपसे अनुमति लेती है और फिर नतीजा जाँचती है। सिर्फ़ चैट या वॉइस कमांड के लिए सिस्टम बदलना ज़रूरी नहीं है।

## NeronOS, AOSP और LineageOS में क्या अंतर है?

- **[AOSP](https://source.android.com/docs/core/architecture)** — Android Open Source Project, Android का आधार देता है: फ़्रेमवर्क, सिस्टम सेवाएँ और रनटाइम।
- **[LineageOS](https://wiki.lineageos.org/devices/)** — AOSP में अपने ऐप और सेटिंग जोड़ता है और अलग-अलग डिवाइस के लिए बिल्ड उपलब्ध कराता है।
- **[NeronOS](https://os.neron.one/)** — LineageOS में Neron की होम स्क्रीन, एजेंट के टूल और विशेषाधिकार वाली सेवा जोड़ता है। मौजूदा अनुमतियाँ काफ़ी हों तो ROM बदले बिना क्लाइंट और सेवा अलग-अलग अपडेट किए जा सकते हैं।

> **डेवलपर के लिए।** यहाँ आप टूल की जाँच कर सकते हैं और सिस्टम सेवा बिल्ड कर सकते हैं। इस रिपॉज़िटरी में LineageOS का पूरा सोर्स ट्री, फ़्लैश करने योग्य इमेज या हस्ताक्षरित अपडेट नहीं हैं। निजी फ़ोन पर इंस्टॉलेशन अभी समर्थित नहीं है।

## अपने डिवाइस के लिए NeronOS बिल्ड करें

1. **मॉडल जाँचें।** [NeronOS के कैटलॉग](https://os.neron.one/devices/) और [LineageOS की डिवाइस सूची](https://wiki.lineageos.org/devices/) में अपने फ़ोन का सटीक वेरिएंट और कोडनेम देखें। LineageOS का समर्थन होने का मतलब यह नहीं कि NeronOS की इमेज तैयार है।
2. **एजेंट से बिल्ड करवाएँ।** [Neron](https://neron.one/), Codex, Claude Code या Grok Bot से अपने डिवाइस के मुताबिक NeronOS में बदलाव करने और उसे बिल्ड करने को कहें। अपना Linux कंप्यूटर इस्तेमाल करें या [Skynes Cloud MCP](https://skynes.cloud/mcp) जोड़कर बिल्ड के लिए सर्वर किराए पर लें। [अनुरोध का उदाहरण](../build.md#build-for-your-device)।
3. **बिल्ड साझा करें।** इसे अपने फ़ोर्क में प्रकाशित करें या **Issues → New issue → Community build** के ज़रिए [हमें भेजें](../build.md#share-a-community-build)। समीक्षा के बाद हम स्वीकृत बिल्ड प्रकाशित करेंगे।

## फ़ोन के बिना जाँच करें

रिपॉज़िटरी की मूल डायरेक्टरी में **Node.js 24** से यह कमांड चलाएँ। यह फ़ोन या सर्वर से जुड़े बिना स्थानीय सूची से MCP टूल और उनके एक्सेस मोड दिखाती है।

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[सिस्टम सेवा या पूरा क्लाइंट बिल्ड करने का तरीका](../build.md#system-only-build)

## Neron-Android और NeronOS

**[Neron-Android](../build.md#full-client)** (`com.f2p.neron`) सामान्य Android पर सार्वजनिक API और मालिक की दी गई अनुमतियों से काम करता है। **NeronOS** में NeronClient (`net.skynes.neronos`) और NeronSystem (`net.skynes.neronos.system`) साथ काम करते हैं। जैसे, वाई-फ़ाई चालू या बंद करने से पहले क्लाइंट सिस्टम सेवा से पुष्टि का संवाद दिखाने को कह सकता है। सामान्य Android पर दोनों APK इंस्टॉल करने से सिस्टम अधिकार नहीं मिलते।

डिज़ाइन का लक्ष्य है कि लॉन्चर बदलने पर भी काम और सहेजी गई यादें उपलब्ध रहें। आवाज़ से एक बार में एक निर्देश देने की योजना है। **Live Connect** एक प्रस्तावित अलग कॉल मोड है, जिसमें आप चाहें तो स्क्रीन या कैमरे का दृश्य साझा कर सकेंगे। बैकग्राउंड में दूसरे ऐप का नियंत्रण अभी प्रयोगात्मक है।

[NeronDrop](https://github.com/skynes/NeronDrop) में हम अलग-अलग डिवाइसों के बीच फ़ाइल साझा करने, मीडिया कास्ट करने और स्क्रीन मिरर करने से जुड़े अपने शोध और NeronOS पर किए गए प्रयोगों के नतीजे प्रकाशित करते हैं।

## सोर्स कोड

- होम स्क्रीन, आवाज़ और स्थानीय काम: [क्लाइंट](../../NeronOS-Source/app) · [ड्रैगन अवतार](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- अनुमतियाँ और प्रक्रियाओं के बीच संचार: [AIDL इंटरफ़ेस](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [सेवा](../../NeronOS-Source/system)
- ROM: [LineageOS एकीकरण](../../NeronOS-Source/lineage) · [बिल्ड टूल](../../NeronOS-Source/tools)
- डिवाइस की जाँच और MCP: [इंस्टॉलर](../../neronos-install) · [फ़ोन के टूल की सूची](../../neronos-mcp/registry/neronos-tools.json)

## योगदान और लाइसेंस

[योगदान की गाइड](../../CONTRIBUTING.md) · [सुरक्षा की खामी की निजी रिपोर्ट भेजें](../../SECURITY.md)। कुछ तकनीकी दस्तावेज़ और निर्देश रूसी में हैं।

NeronOS का मूल कोड [Apache 2.0](../../LICENSE) लाइसेंस के तहत उपलब्ध है। तीसरे पक्ष के कोड, मॉडल, ग्राफ़िक्स और LineageOS के घटकों की अपनी शर्तें हैं। [आवाज़ से जुड़ी लाइब्रेरी](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt) देखें।

## आभार

एआई मॉडल के एपीआई इस्तेमाल करने के लिए 3,000 अमेरिकी डॉलर के क्रेडिट देने पर [@kopenkinda](https://github.com/kopenkinda) का धन्यवाद। इस सहयोग से हमें NeronOS शुरू करने और परियोजना की बारीकियों पर बेहतर ढंग से काम करने में मदद मिली। 💛
