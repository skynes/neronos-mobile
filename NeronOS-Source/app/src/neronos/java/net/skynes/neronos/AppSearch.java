package net.skynes.neronos;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

final class AppSearch {
    static final List<String> SOURCES = List.of("official", "fdroid", "rustore", "repostore", "obtainium",
            "komi", "aptoide", "appgallery", "apkmirror");
    private static final Pattern PACKAGE = Pattern.compile("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+");
    private static final Pattern REPO = Pattern.compile("[a-zA-Z0-9_-]+/[a-zA-Z0-9_][a-zA-Z0-9_.-]*");
    private static final Pattern EXCLUDED_APK = Pattern.compile("debug|unsigned|x86|armeabi|armv7|split|testonly");
    private static final Pattern ARM64 = Pattern.compile("arm64|aarch64", Pattern.CASE_INSENSITIVE);
    private static final Pattern FDROID = Pattern.compile("href=\"https://f-droid\\.org/(?:[a-zA-Z_-]{1,32}/)?packages/([\\w.]{1,255})/?\"[^<>]{0,2048}>.{0,2048}?<h4 class=\"package-name\">([^<]{1,512})", Pattern.DOTALL);
    private static final Pattern RUSTORE = Pattern.compile("href=\"/catalog/app/([\\w.]{1,255})\"[^<>]{0,2048}>.{0,2048}?<p[^<>]{0,2048}>([^<]{1,512})", Pattern.DOTALL);
    private static final Pattern WHATSAPP = Pattern.compile("https://[a-z0-9.-]{1,240}\\.whatsapp\\.net/[^\\s\"<>?]{1,2048}/WhatsApp\\.apk\\?[^\\s\"<>]++", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMAND = Pattern.compile("(?iu)(установи|мне нужно установить|поставь|install|найди|find|search) (?:мне )?(приложение )?(.+?)(?: (?:через|из|в|во|via|on|in|from) (RuStore|рустор|F-?Droid|Komi(?: Store)?|RepoStore|Obtainium|Aptoide|AppGallery|APKMirror|всех магазинах|all))?");

    record Query(String text, String source, boolean install) {
        static Query parse(String raw) {
            if (raw == null || raw.length() > 176) return null;
            var match = COMMAND.matcher(raw.strip());
            if (!match.matches()) return null;
            boolean install = !match.group(1).matches("(?iu)найди|find|search");
            String query = match.group(3).strip();
            if (!valid(query) || !install && match.group(4) == null && match.group(2) == null) return null;
            if (match.group(2) == null && match.group(4) == null
                    && query.matches("(?iu)(будильник|таймер|напоминание|громкость|яркость|музыку|песню|на паузу|alarm|timer)( .*)?")) return null;
            String source = match.group(4) == null ? "auto" : match.group(4).toLowerCase(Locale.ROOT)
                    .replace("рустор", "rustore").replace("f-droid", "fdroid").replace("komi store", "komi")
                    .replace("всех магазинах", "all");
            return new Query(query, source, install);
        }
    }

    enum Route { APK, FDROID, GITHUB, STORE, WEB, WHATSAPP, GALLERY_SEARCH }
    static boolean gallerySearch(String store, String target) {
        return ApkRequest.GALLERY.equals(store) && !PACKAGE.matcher(target).matches();
    }
    record Item(String source, String title, String packageName, Route route, String location) {
        boolean backgroundApk() {
            return packageName != null && PACKAGE.matcher(packageName).matches() && requiredStore() == null
                    && switch (route) {
                        case APK -> location == null ? ApkRequest.STORE.equals(packageName) : ApkRequest.secure(location);
                        case FDROID, WHATSAPP -> true;
                        default -> false;
                    };
        }

        String subject() { return packageName == null ? title : packageName; }
        String label() {
            String detail = route == Route.GITHUB ? location : packageName;
            return title + " · " + source + (detail == null ? "" : "\n" + detail);
        }
        String requiredStore() {
            if (route == Route.STORE) return ApkRequest.STORE;
            return source.equals("appgallery") && (packageName != null || route == Route.GALLERY_SEARCH) ? ApkRequest.GALLERY : null;
        }
        boolean exact(String text) {
            return text.equals(packageName) || text.equalsIgnoreCase(title) || route == Route.GITHUB && text.equalsIgnoreCase(location);
        }
    }
    record Results(List<Item> items, List<String> unavailable) {}
    interface Fetch { String get(String url) throws IOException; }
    private final Fetch fetch;

    AppSearch(Fetch fetch) { this.fetch = fetch; }

    private static boolean valid(String text) {
        return text != null && text.matches("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} ._+()/-]{0,95}") && text.equals(text.strip());
    }

    static String read(String url) throws IOException {
        for (int count = 0; count < 4 && ApkRequest.secure(url); count++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            var uri = URI.create(url);
            var connection = (HttpsURLConnection) uri.toURL().openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(8000);
            connection.setRequestProperty("User-Agent", "NeronOS/1.0 Android");
            connection.setInstanceFollowRedirects(false);
            try {
                int code = connection.getResponseCode();
                if (code >= 300 && code < 400 && connection.getHeaderField("Location") != null) {
                    url = uri.resolve(connection.getHeaderField("Location")).toString();
                    continue;
                }
                if (code != 200) throw new IOException("Catalog HTTP " + code);
                try (var input = connection.getInputStream()) {
                    byte[] data = input.readNBytes(6 * 1024 * 1024 + 1);
                    if (data.length > 6 * 1024 * 1024) throw new IOException("Catalog too large");
                    return new String(data, StandardCharsets.UTF_8);
                }
            } finally { connection.disconnect(); }
        }
        throw new IOException("Catalog redirect");
    }

    Results search(Query query) throws InterruptedException {
        return search(query, 15000);
    }

    Results search(Query query, long timeoutMillis) throws InterruptedException {
        if (!valid(query.text())) throw new IllegalArgumentException();
        if (query.install() && query.source().equals("appgallery") && gallerySearch(ApkRequest.GALLERY, query.text())) {
            return new Results(List.of(new Item("appgallery", query.text(), null, Route.GALLERY_SEARCH, query.text())), List.of());
        }
        var sources = switch (query.source()) {
            case "all" -> SOURCES;
            case "auto" -> List.of("official", "fdroid", "repostore", "obtainium", "rustore", "komi");
            default -> List.of(query.source());
        };
        if (!SOURCES.containsAll(sources)) throw new IllegalArgumentException();
        if (query.source().equals("auto")) {
            var direct = official(query.text());
            if (direct != null) return new Results(List.of(direct), List.of());
        }
        var jobs = new ArrayList<Callable<List<Item>>>();
        for (String source : sources) jobs.add(() -> lookup(source, query.text()));
        var pool = Executors.newFixedThreadPool(Math.min(5, jobs.size()));
        var found = new LinkedHashMap<String, Item>();
        var failed = new ArrayList<String>();
        try {
            var responses = pool.invokeAll(jobs, timeoutMillis, TimeUnit.MILLISECONDS);
            for (int index = 0; index < responses.size(); index++) {
                try {
                    for (var item : responses.get(index).get()) found.putIfAbsent(item.source() + ":" + item.location(), item);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException error) {
                    failed.add(sources.get(index));
                }
            }
        } finally { pool.shutdownNow(); }
        var items = new ArrayList<>(found.values());
        items.sort(Comparator.comparingInt(item -> item.route() == Route.WEB ? 2 : item.exact(query.text()) ? 0 : 1));
        return new Results(List.copyOf(items), List.copyOf(failed));
    }

    static Item automatic(Query query, Results results) {
        if (!query.install()) return null;
        var matches = results.items().stream().filter(item -> (item.route() != Route.WEB
                || query.source().equals("appgallery") && item.requiredStore() != null) && item.exact(query.text())).toList();
        if (matches.size() != 1) return null;
        var item = matches.get(0);
        if (item.source().equals("aptoide") && !query.text().equals(item.packageName())) return null;
        if (item.route() == Route.GITHUB && !query.text().equalsIgnoreCase(item.location())) return null;
        return item;
    }

    private static Item official(String query) {
        if (query.matches("(?iu)meituan ?waimai|美团外卖|com[.]sankuai[.]meituan[.]takeoutnew")) {
            return new Item("official", "美团外卖", "com.sankuai.meituan.takeoutnew", Route.APK,
                    "https://api.mobile.meituan.com/appupdate/download/simple/waimai?channel=1013&scheme=null");
        }
        if (query.matches("(?iu)whatsapp|ватсап|вотсап|вацап|ватсапп")) {
            return new Item("official", query, "com.whatsapp", Route.WHATSAPP, "https://www.whatsapp.com/download/android");
        }
        var request = ApkRequest.parse("install " + query);
        if (request != null && request.expected() != null && request.target() == null) {
            return new Item("official", query, request.expected(), Route.APK, request.address());
        }
        for (var source : SOURCES) {
            if (source.equals("official") || !source.equals(query.toLowerCase(Locale.ROOT).replace(" ", "").replace("komistore", "komi"))) continue;
            var store = StoreCatalog.get(source);
            if (store != null && store.installable() && ApkRequest.secure(store.apkUrl())) {
                return new Item("official", query, store.packageName(), Route.APK, store.apkUrl());
            }
        }
        return null;
    }

    private JsonObject json(String url) throws IOException {
        return JsonParser.parseString(fetch.get(url)).getAsJsonObject();
    }

    private static String field(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    private static String clean(String text) {
        String result = text.replace("&amp;", "&").replaceAll("[\\p{Cc}\\p{Cf}]", "").strip();
        return result.substring(0, Math.min(96, result.length()));
    }

    List<Item> lookup(String source, String text) throws IOException {
        String encoded = URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
        var items = new ArrayList<Item>();
        switch (source) {
            case "official" -> {
                var item = official(text);
                if (item != null) items.add(item);
            }
            case "fdroid", "rustore" -> {
                boolean fdroid = source.equals("fdroid");
                var route = fdroid ? Route.FDROID : Route.STORE;
                if (PACKAGE.matcher(text).matches()) return List.of(new Item(source, text, text, route, text));
                String html = fetch.get(fdroid ? "https://search.f-droid.org/?q=" + encoded + "&lang=en"
                        : "https://www.rustore.ru/catalog/search?query=" + encoded);
                var matches = (fdroid ? FDROID : RUSTORE).matcher(html);
                while (matches.find() && items.size() < 6) {
                    String name = matches.group(1);
                    if (PACKAGE.matcher(name).matches()) items.add(new Item(source, clean(matches.group(2)), name, route, name));
                }
            }
            case "aptoide" -> {
                var data = json("https://ws75.aptoide.com/api/7/apps/search?query=" + encoded + "&limit=6&aab=false");
                for (var entry : data.getAsJsonObject("datalist").getAsJsonArray("list")) {
                    var app = entry.getAsJsonObject();
                    var file = app.getAsJsonObject("file");
                    if (file == null || !file.has("malware") || !file.get("malware").isJsonObject()
                            || !"TRUSTED".equals(field(file.getAsJsonObject("malware"), "rank"))) continue;
                    String path = field(file, "path");
                    String name = field(app, "package");
                    if (path.startsWith("https://pool.apk.aptoide.com/") && path.endsWith(".apk") && PACKAGE.matcher(name).matches()) {
                        items.add(new Item(source, clean(field(app, "name")), name, Route.APK, path));
                    }
                }
            }
            case "komi", "repostore" -> {
                boolean komi = source.equals("komi");
                if (komi && REPO.matcher(text).matches()) return List.of(new Item(source, text, null, Route.GITHUB, text));
                var data = json(komi ? "https://api.github.com/search/repositories?q=" + encoded + "+in:name+topic:android&per_page=6"
                        : "https://raw.githubusercontent.com/samyak2403/awesome-repostore/main/catalog/categories/all.json");
                for (var entry : data.getAsJsonArray(komi ? "items" : "repositories")) {
                    var app = entry.getAsJsonObject();
                    String repo = field(app, komi ? "full_name" : "fullName");
                    if (!REPO.matcher(repo).matches() || !repo.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT))) continue;
                    var item = new Item(source, clean(field(app, "name")), null, Route.GITHUB, repo);
                    if (item.exact(text)) items.add(0, item);
                    else if (items.size() < 6) items.add(item);
                }
            }
            case "obtainium" -> {
                for (var entry : json("https://apps.obtainium.imranr.dev/api/apps?q=" + encoded + "&limit=6").getAsJsonArray("apps")) {
                    var app = entry.getAsJsonObject();
                    var configs = new ArrayList<JsonObject>();
                    if (app.has("config")) configs.add(app.getAsJsonObject("config"));
                    if (app.has("configs")) for (var config : app.getAsJsonArray("configs")) configs.add(config.getAsJsonObject());
                    for (var config : configs) {
                        String name = field(config, "id");
                        String url = field(config, "url");
                        String repo = url.replaceFirst("^https://github\\.com/", "");
                        if (!url.equals(repo) && REPO.matcher(repo).matches() && PACKAGE.matcher(name).matches()) {
                            items.add(new Item(source, clean(field(config, "name")), name, Route.GITHUB, repo));
                        }
                    }
                }
            }
            case "appgallery", "apkmirror" -> {
                boolean huawei = source.equals("appgallery");
                String url = huawei ? "https://appgallery.huawei.com/search/" + encoded
                        : "https://www.apkmirror.com/?post_type=app_release&searchtype=apk&s=" + encoded;
                items.add(new Item(source, text, PACKAGE.matcher(text).matches() ? text : null, Route.WEB, url));
            }
            default -> throw new IOException();
        }
        return items.stream().limit(6).toList();
    }

    ApkRequest resolve(Item item) throws IOException {
        String path = item.location();
        switch (item.route()) {
            case STORE -> { return new ApkRequest(null, ApkRequest.STORE, item.packageName(), null, item.title()); }
            case WEB, GALLERY_SEARCH -> {
                if (!ApkRequest.GALLERY.equals(item.requiredStore())) throw new IOException("External search required");
                var store = StoreCatalog.get("appgallery");
                if (store == null || !store.installable() || !ApkRequest.GALLERY.equals(store.packageName())
                        || !ApkRequest.secure(store.apkUrl())) throw new IOException();
                return new ApkRequest(store.apkUrl(), ApkRequest.GALLERY, item.subject(), null, item.title());
            }
            case WHATSAPP -> {
                var match = WHATSAPP.matcher(fetch.get(path));
                if (!match.find()) throw new IOException("WhatsApp APK unavailable");
                path = match.group().replace("&amp;", "&");
            }
            case FDROID -> {
                var info = json("https://f-droid.org/api/v1/packages/" + path);
                String code = field(info, "suggestedVersionCode");
                if (!path.equals(field(info, "packageName")) || !code.matches("[1-9][0-9]{0,17}")) throw new IOException();
                path = "https://f-droid.org/repo/" + path + "_" + code + ".apk";
            }
            case GITHUB -> { return release(item); }
            case APK -> { }
        }
        return new ApkRequest(path, item.packageName(), null);
    }

    private ApkRequest release(Item item) throws IOException {
        String repo = item.location();
        var latest = json("https://api.github.com/repos/" + repo + "/releases/latest");
        var unique = new LinkedHashMap<String, JsonObject>();
        String prefix = "https://github.com/" + repo + "/releases/download/";
        for (var entry : latest.getAsJsonArray("assets")) {
            var asset = entry.getAsJsonObject();
            String file = field(asset, "name").toLowerCase(Locale.ROOT);
            if (!file.endsWith(".apk") || EXCLUDED_APK.matcher(file).find()) continue;
            String url = field(asset, "browser_download_url");
            if (!url.regionMatches(true, 0, prefix, 0, prefix.length()) || !ApkRequest.secure(url)) continue;
            String hash = field(asset, "digest");
            if (!hash.isEmpty() && !hash.matches("sha256:[a-f0-9]{64}")) continue;
            if (hash.isEmpty() && item.packageName() == null) continue;
            unique.putIfAbsent(hash.isEmpty() ? url : hash, asset);
        }
        var options = List.copyOf(unique.values());
        var arm64 = options.stream().filter(asset -> ARM64.matcher(field(asset, "name")).find()).toList();
        if (arm64.size() == 1) options = arm64;
        if (options.size() != 1) throw new IOException("No unique compatible APK");
        var asset = options.get(0);
        String hash = field(asset, "digest");
        return new ApkRequest(field(asset, "browser_download_url"), item.packageName(), null, hash.isEmpty() ? null : hash.substring(7));
    }
}
