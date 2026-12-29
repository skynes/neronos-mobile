package net.skynes.neronos.voice;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

record TinyModel(String file, int compressed, int size, String sha256) {
    static final TinyModel VAD = new TinyModel("silero_vad.onnx", 1936861, 2204103,
                "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31");
    private static final Map<String, TinyModel> MODELS = new LinkedHashMap<>();

    static {
        register(new TinyModel("en-ru-uk.tzf", 33400935, 38257705,
                "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"), "en", "ru", "uk");
        register(new TinyModel("en-es-it-pt.tzf", 32201841, 36923569,
                "93d31b5893148bc52012611ad0075fd84d1b51eee5b32bac8fca39fa1c8afdf3"), "es", "it", "pt");
        register(new TinyModel("uz.tzf", 34192850, 39151265,
                "1d792a998e99f902e9fb5222efcbf9c0672bcd933f7b547f796dc5e29586058a"), "uz-Latn", "uz-Latin-Russian", "uz-Cyrl");
        register(new TinyModel("fa.tzf", 35815700, 40114515,
                "a80a02ad9ebf8d07b44ab748f7117a76406dab060b4db24d919095e4aab18d8e"), "fa");
        register(new TinyModel("en-km.tzf", 30127841, 34618350,
                "5ab914b9d8e694ebfbb97483e732b0988ba2921baf4d36ce65f75182ca8d92d1"), "km");
        register(new TinyModel("ar.tzf", 31288207, 47732701,
                "9d7104277ee5cb5e6e2b66ad135ea1eea841ea43b1eb4108227e1ad47bcfaf41"), "ar", "ar-EG", "ar-Levantine", "ar-Gulf", "ar-IQ", "ar-MA", "ar-DZ", "ar-TN", "ar-LY", "ar-SD", "ar-YE", "ar-MR");
        register(new TinyModel("id-ms.tzf", 31307751, 37020915,
                "6cf71c6dff66da4e56b82cba4aa1b2042674cd3da3ba599e84e9fdf9b3533b3b"), "id", "ms");
        register(new TinyModel("fr-de.tzf", 32274593, 37013290,
                "18d414e8063fc51930fde88790432d1072043f8a23962c494371471d3cdbb4dc"), "fr", "de");
        register(new TinyModel("zh.tzf", 37248441, 49852403,
                "77e634e6b16298862169df056b9f279dc9d4fd13f982eccc4f690c86a35e1bdd"), "zh-Hans", "zh-Hant");
        register(new TinyModel("tr-az.tzf", 31313514, 37020527,
                "7026d94521e77c9a85daa14a24a5b255cb27fce9455de2bb4d1c92a3ff2cd3e6"), "tr", "az");
        register(new TinyModel("hi-mr-ur.tzf", 31845599, 42916681,
                "8b936c34c4aa1857425c016e5e304db87419129d3509835fd539ade5ddd4a133"), "hi", "hi-Deva", "mr", "mr-Deva", "ur");
        register(new TinyModel("pl-cs-sk.tzf", 31813790, 39697123,
                "85fe86f3c4dd21c290d8e564def1b3c0b45c92590a39f17baf3205d16189ca84"), "pl", "cs", "sk");
        register(new TinyModel("bg-sr-hr-bs-sl-mk.tzf", 36792926, 41178617,
                "e368b3d48c6cf6d33f7b601eda3eed32c29240ac84ee03950daedcc41e4f9eb3"), "bg", "sr", "sr_latn", "hr", "bs", "sl", "mk");
        register(new TinyModel("ko.tzf", 37771646, 42241406,
                "e35c44fd5da9f41daed7a7a2f18ef5cf3c00946a828de698258a28dce367dc4b"), "ko");
        register(new TinyModel("vi.tzf", 36794081, 41179177,
                "6c4f2ad58ad6444bae8c636c98d0ed6ef8305f266bac5769d948dcb366ade31f"), "vi");
        register(new TinyModel("nl-sv-no-da-is-af.tzf", 38278216, 42774575,
                "e1e95c3cee91f2c3f812ef772588260b91312858924b791976af831baa1604be"), "nl", "sv", "no-Bokmål", "no-Nynorsk", "da", "is", "af");
        register(new TinyModel("ja.tzf", 38764152, 43302166,
                "a26b9d0a81371d26fd8bb53feff6488051496d9843da86a74f5838dc560b6da8"), "ja", "ja-Hira", "ja-Kana");
        register(new TinyModel("he.tzf", 37799563, 42249722,
                "5e31c234cc34fa53237b0064ddf077f2d82379948b7897390817b63c9e6e02bf"), "he");
        register(new TinyModel("kk-ky.tzf", 37766871, 42249763,
                "10a4794ec58ad81a25be9e41e15c06f7a0e8fb567091730cdf69309a50a094fd"), "kk", "ky");
        register(new TinyModel("th-lo.tzf", 36804890, 41183271,
                "2d80ed75a6ac3e7e7bf7a584f8ec3c879e82f100e5d0a5559147623e1764a42e"), "th", "lo");
        register(new TinyModel("my.tzf", 35838550, 40117529,
                "98a6517d220300f8fe9ff2a40b54097a0157149f2efbdf3bc453377b4c65ea09"), "my");
        register(new TinyModel("gu-bn-pa-si-or-as.tzf", 38290793, 42788832,
                "51e11a0bd0b8f4d5ca1f5fd30211fb9f5f06e9de6a19a7a14af079e7c96bbab1"), "gu", "pa", "si", "or", "as");
        register(new TinyModel("ta-te-kn-ml.tzf", 38749394, 43324246,
                "f00f25e36f8c93b2fa5dc013551082da6084efc23154eab9f60aaf35500659e4"), "ta", "te", "kn", "ml");
        register(new TinyModel("hu-fi-et.tzf", 37774766, 42240304,
                "0195c174615b8ebf537631b4d7e701afccb4267fbca371d0db6b58ab89790566"), "hu", "fi", "et");
        register(new TinyModel("ro-sq.tzf", 36809390, 41175750,
                "4e87e1938a0ec5c6e709c9e8188cb206e70c85abaa02097ce4ea2d7e6da335bf"), "ro", "sq");
        register(new TinyModel("el.tzf", 35845004, 40113843,
                "1812d4438bf59356ffc03658f2a6889b59a7dec00269f3735a0c7465e55c5c6a"), "el");
        register(new TinyModel("ka-hy.tzf", 36813389, 41183471,
                "597b4283e5d0656afa6442e6e01d080370b4706e089fc518c429cc75a971d2df"), "ka", "hy");
        register(new TinyModel("yue.tzf", 39728127, 44359429,
                "a1976fee77ded43003a17bfd6c77645b264c79b3d09543e2bb07d26fa648132c"), "yue");
        register(new TinyModel("lt-lv.tzf", 36807639, 41175992,
                "6b9cd898258b9e7eef85879e0b41a2af56e91ca6975aa5a570ef3e5f3b388148"), "lt", "lv");
        register(new TinyModel("ku.tzf", 36787172, 41178347,
                "0c0a05fb7876b20ebe3abbe58ccddf56f2294561bd75ee175e4a8939f26d20ca"), "ku-Kurmanji", "ku-Sorani");
        register(new TinyModel("tt-ba.tzf", 37754690, 42248672,
                "ec7282b816c9a8f2086b3ca97ee88a585f14b576c27fed3679b79039700b326c"), "tt", "ba");
        register(new TinyModel("mn.tzf", 36715471, 41184009,
                "499b413f1e53cedb90c535c62ed024622130e67bfe0762fcf4b8a075b583d32d"), "mn");
        register(new TinyModel("tg.tzf", 36742404, 41182427,
                "1b08f1e609a6d5f92e7f1e38ef9177318736edba49846278df07078a0ae0fd21"), "tg");
        register(new TinyModel("tk.tzf", 36778359, 41178490,
                "949368e54cf9627e7efb169359b4efbc371a05f72db30a0065d5cb939d579fac"), "tk");
        register(new TinyModel("am.tzf", 36730123, 41182851,
                "a055c0c0e7b50a5ee20f1a7185f8da096138e3f6f863abac93cb2eae8f4b59e6"), "am");
        register(new TinyModel("be.tzf", 36771925, 41182431,
                "9a7deed4e0a6d5e9a6c700b4f50a450fccd0866c13aebea8cd6600aca3491e40"), "be");
        register(new TinyModel("bn.tzf", 35834382, 40115488,
                "4ffebaba81f6b29ea4a17e36c7027469b582ef53bd813c640176db3418bb8d04"), "bn");
    }

    private static void register(TinyModel model, String... languages) {
        for (String language : languages) {
            if (MODELS.put(language, model) != null) throw new IllegalStateException(language);
        }
    }

    static Set<String> languages() { return Collections.unmodifiableSet(MODELS.keySet()); }

    static TinyModel forLanguage(String language) {
        TinyModel model = MODELS.get(language);
        if (model == null) throw new IllegalArgumentException("Unsupported TinyASR language");
        return model;
    }

    boolean bundled() { return this == VAD || this == MODELS.get("en"); }
}
