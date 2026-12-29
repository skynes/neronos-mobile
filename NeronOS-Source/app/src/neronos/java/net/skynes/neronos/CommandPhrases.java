package net.skynes.neronos;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static net.skynes.neronos.LocalCommand.*;

public final class CommandPhrases {
    private static final Map<String, Map<String, LocalCommand>> LANGUAGES = new LinkedHashMap<>();

    static {
        register(List.of(BATTERY, TIME, DATE, STORAGE, LIGHT_ON, LIGHT_OFF), """
                en|battery level/battery/what is my battery level|what time is it/time|what is the date/date/what's the date|free space/free storage|turn on the flashlight/turn on flashlight/flashlight on|turn off the flashlight/turn off flashlight/flashlight off
                ru|заряд|который час|дата|свободное место|включи фонарик|выключи фонарик
                uk|рівень заряду/заряд|котра година/час|дата/яка сьогодні дата|вільне місце|увімкни ліхтарик/включи ліхтарик|вимкни ліхтарик/виключи ліхтарик
                es|nivel de batería/batería|qué hora es|fecha/qué fecha es hoy|espacio libre|enciende la linterna/encender la linterna|apaga la linterna/apagar la linterna
                it|livello della batteria/batteria|che ore sono|data di oggi|spazio libero|accendi la torcia|spegni la torcia
                pt|nível da bateria/bateria|que horas são|data de hoje|espaço livre|ligue a lanterna/liga a lanterna|desligue a lanterna/desliga a lanterna
                uz-Latn uz-Latin-Russian|batareya quvvati|soat necha|bugungi sana|bo'sh joy|chiroqni yoq|chiroqni o'chir
                uz-Cyrl|батарея қуввати|соат неча|бугунги сана|бўш жой|чироқни ёқ|чироқни ўчир
                fa|شارژ باتری|ساعت چند است/ساعت چنده|تاریخ امروز|فضای خالی|چراغ قوه را روشن کن|چراغ قوه را خاموش کن
                km|ថ្មនៅសល់ប៉ុន្មាន|ម៉ោងប៉ុន្មាន|កាលបរិច្ឆេទថ្ងៃនេះ|ទំហំទំនេរ|បើកពិល|បិទពិល
                ar ar-EG ar-Levantine ar-Gulf ar-IQ ar-MA ar-DZ ar-TN ar-LY ar-SD ar-YE ar-MR|مستوى البطارية/شحن البطارية|كم الساعة/الساعة كام|تاريخ اليوم|المساحة المتاحة|شغل المصباح/شغل الكشاف/شغل الفلاش|أطفئ المصباح/اطفئ المصباح/طفي الكشاف/طفي الفلاش
                id|daya baterai|jam berapa|tanggal hari ini|ruang kosong|nyalakan senter|matikan senter
                ms|tahap bateri|pukul berapa|tarikh hari ini|ruang kosong|hidupkan lampu suluh|matikan lampu suluh
                fr|niveau de batterie/batterie|quelle heure est-il/quelle heure est il|date du jour/quelle est la date|espace libre|allume la lampe torche/allume la lampe|éteins la lampe torche/éteins la lampe
                de|akkustand/batteriestand|wie spät ist es/wie viel uhr ist es|heutiges datum/datum|freier speicherplatz|taschenlampe an/schalte die taschenlampe ein|taschenlampe aus/schalte die taschenlampe aus
                zh-Hans|电量/剩余电量|现在几点/几点了|今天几号/今天的日期|剩余空间|打开手电筒/开启手电筒|关闭手电筒/关掉手电筒
                zh-Hant|電量/剩餘電量|現在幾點/幾點了|今天幾號/今天的日期|剩餘空間|打開手電筒/開啟手電筒|關閉手電筒/關掉手電筒
                tr|pil seviyesi/şarjım ne kadar|saat kaç|bugünün tarihi|boş alan|el fenerini aç|el fenerini kapat
                az|batareya səviyyəsi|saat neçədir|bugünkü tarix|boş yer|fənəri yandır|fənəri söndür
                hi hi-Deva|बैटरी कितनी है/बैटरी|कितने बजे हैं|आज की तारीख/आज की तारीख़|खाली जगह|टॉर्च चालू करो/टॉर्च जलाओ|टॉर्च बंद करो/टॉर्च बुझाओ
                mr mr-Deva|बॅटरी किती आहे|किती वाजले|आजची तारीख|मोकळी जागा|टॉर्च चालू कर|टॉर्च बंद कर
                ur|بیٹری کتنی ہے|کیا وقت ہوا ہے|آج کی تاریخ|خالی جگہ|ٹارچ جلاؤ|ٹارچ بند کرو
                pl|poziom baterii|która godzina|dzisiejsza data|wolne miejsce|włącz latarkę|wyłącz latarkę
                cs|stav baterie|kolik je hodin|dnešní datum|volné místo|zapni svítilnu|vypni svítilnu
                sk|stav batérie|koľko je hodín|dnešný dátum|voľné miesto|zapni baterku|vypni baterku
                bg|заряд на батерията|колко е часът|днешната дата|свободно място|включи фенерчето|изключи фенерчето
                sr|ниво батерије|колико је сати|данашњи датум|слободан простор|укључи лампу|искључи лампу
                sr_latn bs|nivo baterije|koliko je sati|današnji datum|slobodan prostor|uključi lampu|isključi lampu
                hr|razina baterije|koliko je sati|današnji datum|slobodan prostor|uključi svjetiljku|isključi svjetiljku
                sl|stanje baterije|koliko je ura|današnji datum|prosti prostor|vklopi svetilko|izklopi svetilko
                mk|ниво на батеријата|колку е часот|денешен датум|слободен простор|вклучи ја ламбата|исклучи ја ламбата
                ko|배터리 잔량|지금 몇 시야/몇 시야|오늘 날짜|남은 공간|손전등 켜 줘/손전등 켜줘/손전등 켜|손전등 꺼 줘/손전등 꺼줘/손전등 꺼
                vi|mức pin|mấy giờ rồi|ngày hôm nay|dung lượng trống|bật đèn pin|tắt đèn pin
                nl|batterijniveau|hoe laat is het|datum van vandaag|vrije ruimte|zet de zaklamp aan|zet de zaklamp uit
                sv|batterinivå|vad är klockan|dagens datum|ledigt utrymme|slå på ficklampan|stäng av ficklampan
                no-Bokmål|batterinivå|hva er klokka/hva er klokken|dagens dato|ledig plass|slå på lommelykten|slå av lommelykten
                no-Nynorsk|batterinivå|kva er klokka|dagens dato|ledig plass|slå på lommelykta|slå av lommelykta
                da|batteriniveau|hvad er klokken|dagens dato|ledig plads|tænd lommelygten|sluk lommelygten
                is|hleðsla rafhlöðu|hvað er klukkan|dagsetning dagsins|laust pláss|kveiktu á vasaljósinu|slökktu á vasaljósinu
                af|batteryvlak|hoe laat is dit|vandag se datum|beskikbare spasie|skakel die flitslig aan|skakel die flitslig af
                ja|バッテリー残量|今何時|今日の日付|空き容量|ライトをつけて/ライトを点けて/懐中電灯をつけて|ライトを消して/懐中電灯を消して
                ja-Hira|ばってりーざんりょう|いまなんじ|きょうのひづけ|あきようりょう|らいとをつけて|らいとをけして
                ja-Kana|バッテリーザンリョウ|イマナンジ|キョウノヒヅケ|アキヨウリョウ|ライトヲツケテ|ライトヲケシテ
                he|מצב הסוללה|מה השעה|התאריך היום|מקום פנוי|הדלק את הפנס|כבה את הפנס
                kk|батарея заряды|сағат қанша|бүгінгі күн|бос орын|шамды қос|шамды өшір
                ky|батареянын заряды|саат канча|бүгүнкү дата|бош орун|чыракты күйгүз|чыракты өчүр
                th|ระดับแบตเตอรี่|กี่โมงแล้ว|วันที่วันนี้|พื้นที่ว่าง|เปิดไฟฉาย|ปิดไฟฉาย
                lo|ລະດັບແບັດເຕີຣີ|ຈັກໂມງແລ້ວ|ວັນທີມື້ນີ້|ພື້ນທີ່ຫວ່າງ|ເປີດໄຟສາຍ|ປິດໄຟສາຍ
                my|ဘက်ထရီလက်ကျန်|ဘယ်နှနာရီရှိပြီလဲ|ဒီနေ့ရက်စွဲ|နေရာလွတ်|ဓာတ်မီးဖွင့်ပါ|ဓာတ်မီးပိတ်ပါ
                gu|બેટરી કેટલી છે|કેટલા વાગ્યા|આજની તારીખ|ખાલી જગ્યા|ટોર્ચ ચાલુ કરો|ટોર્ચ બંધ કરો
                bn|ব্যাটারি কত আছে|কয়টা বাজে|আজকের তারিখ|খালি জায়গা|টর্চ জ্বালাও|টর্চ বন্ধ কর
                pa|ਬੈਟਰੀ ਕਿੰਨੀ ਹੈ|ਕਿੰਨੇ ਵੱਜੇ ਹਨ|ਅੱਜ ਦੀ ਤਾਰੀਖ|ਖਾਲੀ ਥਾਂ|ਟਾਰਚ ਚਾਲੂ ਕਰੋ|ਟਾਰਚ ਬੰਦ ਕਰੋ
                si|බැටරි මට්ටම|දැන් වෙලාව කීයද|අද දිනය|නිදහස් ඉඩ|ටෝච් එක දල්වන්න|ටෝච් එක නිවන්න
                or|ବ୍ୟାଟେରୀ କେତେ ଅଛି|କେତେ ବାଜିଲା|ଆଜିର ତାରିଖ|ଖାଲି ସ୍ଥାନ|ଟର୍ଚ୍ଚ ଜଳାଅ|ଟର୍ଚ୍ଚ ବନ୍ଦ କର
                as|বেটাৰী কিমান আছে|কেইটা বাজিছে|আজিৰ তাৰিখ|খালী ঠাই|টৰ্চ জ্বলোৱা|টৰ্চ বন্ধ কৰা
                ta|பேட்டரி அளவு|மணி என்ன|இன்றைய தேதி|காலி இடம்|டார்ச் விளக்கை இயக்கு|டார்ச் விளக்கை அணை
                te|బ్యాటరీ స్థాయి|సమయం ఎంత|ఈ రోజు తేదీ|ఖాళీ స్థలం|టార్చ్ ఆన్ చేయి|టార్చ్ ఆఫ్ చేయి
                kn|ಬ್ಯಾಟರಿ ಮಟ್ಟ|ಸಮಯ ಎಷ್ಟು|ಇಂದಿನ ದಿನಾಂಕ|ಖಾಲಿ ಜಾಗ|ಟಾರ್ಚ್ ಆನ್ ಮಾಡು|ಟಾರ್ಚ್ ಆಫ್ ಮಾಡು
                ml|ബാറ്ററി നില|സമയം എത്രയായി|ഇന്നത്തെ തീയതി|ഒഴിഞ്ഞ സ്ഥലം|ടോർച്ച് ഓൺ ചെയ്യൂ|ടോർച്ച് ഓഫ് ചെയ്യൂ
                hu|akkumulátor töltöttsége|mennyi az idő|mai dátum|szabad hely|kapcsold be a zseblámpát|kapcsold ki a zseblámpát
                fi|akun varaustaso|paljonko kello on|tämän päivän päivämäärä|vapaa tila|laita taskulamppu päälle|sammuta taskulamppu
                et|aku tase|mis kell on|tänane kuupäev|vaba ruum|lülita taskulamp sisse|lülita taskulamp välja
                ro|nivelul bateriei|cât este ceasul|data de azi|spațiu liber|aprinde lanterna|stinge lanterna
                sq|niveli i baterisë|sa është ora|data e sotme|hapësira e lirë|ndiz elektrik dore/ndiz dritën|fik elektrik dore/fik dritën
                el|στάθμη μπαταρίας|τι ώρα είναι|σημερινή ημερομηνία|ελεύθερος χώρος|άναψε τον φακό|σβήσε τον φακό
                ka|ბატარეის დონე|რომელი საათია|დღევანდელი თარიღი|თავისუფალი ადგილი|ჩართე ფანარი|გამორთე ფანარი
                hy|մարտկոցի լիցքը|ժամը քանիսն է|այսօրվա ամսաթիվը|ազատ տարածք|միացրու լապտերը|անջատիր լապտերը
                yue|剩餘電量/電量|而家幾點|今日幾號|剩餘空間|開電筒/開手電筒|熄電筒/熄手電筒
                lt|baterijos lygis|kiek valandų|šiandienos data|laisva vieta|įjunk žibintuvėlį|išjunk žibintuvėlį
                lv|akumulatora uzlādes līmenis|cik ir pulkstenis|šodienas datums|brīvā vieta|ieslēdz lukturīti|izslēdz lukturīti
                ku-Kurmanji|asta pîlê|saet çend e|dîroka îro|cihê vala|çirayê pê bixe|çirayê vemirîne
                ku-Sorani|ئاستی پاتری|کاتژمێر چەندە|بەرواری ئەمڕۆ|بۆشایی بەتاڵ|گڵۆپەکە هەڵبکە|گڵۆپەکە بکوژێنەوە
                tt|батарея заряды|сәгать ничә|бүгенге дата|буш урын|фонарьны кабыз|фонарьны сүндер
                ba|батарея заряды|сәғәт нисә|бөгөнгө дата|буш урын|фонарҙы тоҡандыр|фонарҙы һүндер
                mn|батерейн цэнэг|цаг хэд болж байна|өнөөдрийн огноо|сул зай|гар чийдэнг асаа|гар чийдэнг унтраа
                tg|заряди батарея|соат чанд аст|санаи имрӯз|ҷойи холӣ|чароғро фурӯзон кун|чароғро хомӯш кун
                tk|batareýanyň zarýady|sagat näçe|şu günki sene|boş ýer|çyrany ýak|çyrany öçür
                am|የባትሪ መጠን|ስንት ሰዓት ነው|የዛሬ ቀን|ነፃ ቦታ|የእጅ ባትሪውን አብራ|የእጅ ባትሪውን አጥፋ
                be|зарад батарэі|колькі часу|сённяшняя дата|вольнае месца|уключы ліхтарык|выключы ліхтарык
                """);
        register(List.of(LIGHT_CHOICE, WIFI_ON, WIFI_OFF, BLUETOOTH_ON, BLUETOOTH_OFF, DND_ON, DND_OFF,
                POWER_SAVE_ON, POWER_SAVE_OFF, BRIGHTNESS_UP, BRIGHTNESS_DOWN, ROTATION_ON, ROTATION_OFF,
                TIMEOUT_SHORT, VOLUME_UP, VOLUME_DOWN, APPS, ALARM, PLAY_MUSIC, PAUSE_MUSIC, NEXT_TRACK,
                PREVIOUS_TRACK, JAZZ, RADIO, MOVIE), """
                en|flashlight|turn on wi-fi/turn on wifi|turn off wi-fi/turn off wifi|turn on bluetooth|turn off bluetooth|enable do not disturb|disable do not disturb|enable battery saver|disable battery saver|increase brightness|decrease brightness|enable auto rotate|disable auto rotate|set screen timeout to one minute|volume up|volume down|open apps|open alarms/set an alarm|play music|pause music|next track|previous track|play jazz on spotify|play radio one|find a movie
                uk|ліхтарик|увімкни вай фай/увімкни wi-fi|вимкни вай фай/вимкни wi-fi|увімкни блютуз/увімкни bluetooth|вимкни блютуз/вимкни bluetooth|увімкни режим не турбувати|вимкни режим не турбувати|увімкни енергозбереження|вимкни енергозбереження|збільш яскравість|зменш яскравість|увімкни автоповорот|вимкни автоповорот|встанови тайм аут на хвилину|збільш гучність|зменш гучність|відкрий застосунки|будильник/встанови будильник|увімкни музику|постав музику на паузу|наступний трек|попередній трек|увімкни джаз у spotify|увімкни радіо один|знайди фільм
                """);
    }

    private static void register(List<LocalCommand> actions, String table) {
        for (String row : table.split("\n")) {
            String[] fields = row.split("\\|");
            if (fields.length != actions.size() + 1) throw new IllegalStateException(fields[0]);
            for (String language : fields[0].split(" ")) {
                Map<String, LocalCommand> phrases = LANGUAGES.computeIfAbsent(language, key -> new LinkedHashMap<>());
                for (int column = 1; column < fields.length; column++) {
                    for (String phrase : fields[column].split("/")) {
                        String key = normalize(language, phrase);
                        if (key.isEmpty() || phrases.put(key, actions.get(column - 1)) != null) {
                            throw new IllegalStateException(language + ": " + phrase);
                        }
                    }
                }
            }
        }
    }

    private static String normalize(String language, String text) {
        Locale locale = language.equals("tr") || language.equals("az") ? Locale.forLanguageTag(language) : Locale.ROOT;
        return Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(locale).trim()
                .replaceAll("[’‘ʻʼ]", "'").replaceAll("[\\p{Zs}]+", " ")
                .replaceFirst("^[¿¡]", "").replaceFirst("[.!?。！？，؟।։።။។۔]$", "").trim();
    }

    static LocalRequest parse(String language, String text) {
        if ("ru".equals(language)) return LocalRequest.parse(text);
        Map<String, LocalCommand> phrases = LANGUAGES.get(language);
        if (phrases == null || text == null || text.length() > 120) return LocalRequest.plain(UNKNOWN);
        return LocalRequest.plain(phrases.getOrDefault(normalize(language, text), UNKNOWN));
    }

    public static List<String> examples(String language) {
        Map<LocalCommand, String> examples = new LinkedHashMap<>();
        LANGUAGES.get(language).forEach((phrase, action) -> examples.putIfAbsent(action, phrase));
        return List.copyOf(examples.values());
    }
}
