package net.skynes.neronos;

import android.content.Context;
import com.f2p.neron.classes.device.VpnPool;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Locale;
import java.util.regex.Pattern;

final class LocalVpn {
    private static final Pattern LINK = Pattern.compile("(?i)vless://[^\\s\\p{Z}<>]+");
    private static final Pattern SUBJECT = Pattern.compile("(?iu)(?<![\\p{L}0-9])(vpn|впн|xray|иксрей|балансир|обсерватори[яю])(?![\\p{L}0-9])");

    static boolean containsLinks(String text) { return text.toLowerCase(Locale.ROOT).contains("vless://"); }

    static String direct(String text) {
        if (text.strip().matches("(?iu)^(?:создай ссылку на оплату vpnbox|vpnbox checkout) [A-Za-z0-9_.-]{1,80}$")) return "BOX:create_payment";
        if (text.strip().matches("(?i)^vpnbox report [A-Za-z0-9_-]{1,128} (?:-1|[0-9]{1,4})$")) return "BOX:report_server";
        if (text.contains("{") && (text.contains("\"outbounds\"") || text.contains("\"inbounds\"")
                || text.stripLeading().toLowerCase(Locale.ROOT).startsWith("конфиг xray"))) return "CONFIG_WRITE";
        if (containsLinks(text)) return text.stripLeading().toLowerCase(Locale.ROOT).matches("(?s)^обнови (vpn|xray|впн)\\s+.*") ? "REPAIR" : "PROBE";
        return switch (LocalCommand.normalizeCommand(text)) {
            case "мой ip", "какой у меня ip", "какой у меня айпи", "мой айпи", "покажи ip", "проверь ip", "проверь айпи",
                    "покажи страну и ip", "покажи страну и айпи", "внешний ip", "my ip", "check ip" -> "IP";
            case "проверь ip vpn", "проверь айпи впн", "покажи ip vpn", "ip vpn", "ip впн", "vpn ip" -> "VPN_IP";
            case "тарифы vpnbox", "покажи тарифы vpnbox", "vpnbox plans" -> "BOX:list_plans";
            case "профиль vpnbox", "vpnbox profile" -> "BOX:get_profile";
            case "подписка vpnbox", "статус подписки vpnbox", "vpnbox access" -> "BOX:get_access";
            case "зарегистрируй vpnbox", "vpnbox register" -> "BOX:register";
            case "поделись доступом vpnbox" -> "BOX:share_access";
            case "личный сервер vpnbox" -> "BOX:order_personal_server";
            case "серверы vpnbox", "vpnbox servers" -> "BOX:find_servers";
            case "конфиг vpnbox" -> "BOX:get_config";
            case "плохо работает vpn", "vpn плохо работает", "плохо работает впн", "впн плохо работает",
                    "vpn тормозит", "впн тормозит", "медленный vpn", "почини vpn", "почини впн", "почини xray",
                    "обнови серверы vpn", "обнови серверы xray", "vpn repair", "у меня плохо работает vpn",
                    "у меня плохо впн работает", "у меня плохо vpn работает", "у меня плохо работает впн",
                    "vpn не работает", "впн не работает", "плохо впн работает", "плохо vpn работает" -> "REPAIR";
            case "подключи бесплатный vpnbox", "включи бесплатный vpnbox", "подключи бесплатный впн через vpnbox",
                    "подключи бесплатный vpn через vpnbox", "connect free vpnbox", "vpnbox free" -> "FREE";
            case "покажи конфиг xray", "покажи конфиг vpn" -> "CONFIG_READ";
            case "проверь конфиг xray", "проверь конфиг vpn" -> "CONFIG_TEST";
            case "запусти конфиг xray", "запусти конфиг vpn" -> "CONFIG_START";
            case "измени балансир xray на случайный" -> "EDIT:random";
            case "измени балансир xray на самый быстрый" -> "EDIT:leastPing";
            case "проверь vpn", "проверь впн", "проверь xray", "перепроверь vpn", "пропингуй vpn", "vpn probe" -> "RECHECK";
            case "подключи лучший", "подключи лучший vpn", "подключи самый быстрый", "включи xray", "vpn best" -> "BEST";
            case "запусти балансир", "включи балансир", "включи балансир vpn", "vpn leastping" -> "LEAST_PING";
            case "случайный балансир", "включи случайный балансир", "vpn random" -> "RANDOM";
            case "статус vpn", "статус впн", "статус xray", "статус балансира", "vpn status" -> "STATUS";
            case "выключи xray", "отключи xray", "отключи встроенный vpn", "останови балансир", "vpn disconnect" -> "STOP";
            case "выключи vpn", "выключи впн", "vpn off" -> com.f2p.neron.classes.device.NeronVpnService.inUse() ? "STOP" : null;
            default -> null;
        };
    }

    static String instructions(String text, String normal) {
        if (!SUBJECT.matcher(text).find()) return normal + ReplyLanguage.instruction(text);
        return ReplyLanguage.instruction(text) + " For an explicit request about embedded Xray, return only VPN:STATUS, VPN:RECHECK (test saved pool without connecting),"
                + " VPN:BEST (pin fastest), VPN:LEAST_PING (automatic balancer), VPN:RANDOM (random balancer), or VPN:STOP. Never generate links."
                + " For a complaint about slow or broken VPN or request to refresh servers return VPN:REPAIR. Never request keys in chat."
                + " For configuration use VPN:CONFIG_READ, VPN:CONFIG_TEST, VPN:CONFIG_START or VPN:EDIT:random, VPN:EDIT:leastPing, VPN:EDIT:15s/30s/60s/120s (choose one observatory interval). Edits never connect.";
    }

    static String chatInstructions(String text) {
        String normal = AgentChat.instructions(text);
        if (SUBJECT.matcher(text).find() || normal.contains("PHONE:")) return instructions(text, normal);
        return ReplyLanguage.russian(text) ? "Отвечай кратко на русском." : "Answer briefly in the user's language.";
    }

    static String proposal(String question, String reply) {
        String command = direct(question);
        if (command != null) return command;
        if (!SUBJECT.matcher(question).find() || !reply.startsWith("VPN:") || question.contains("?")) return null;
        String text = LocalCommand.normalizeCommand(question);
        if (text.matches(".*(?:через |кажд|ежеднев|завтра|по расписанию|later|every |tomorrow).*")) return null;
        if (reply.strip().equals("VPN:REPAIR") && !text.matches(".*(?:не меняй|не трогай|не обновляй|не чини|don't|never|do not).*" )
                && text.matches(".*(?:плох|тормоз|медлен|отвалива|не работает|почини|обнови сервер|slow|broken|repair).*")) return "REPAIR";
        if (text.matches(".*(?:^| )(?:не|нет|don't|not|never)(?: |$).*")) return null;
        String action = reply.strip().substring(4);
        boolean config = text.contains("конфиг") || text.contains("config");
        boolean valid = switch (action) {
            case "CONFIG_READ" -> config && text.matches("(?:покажи|прочитай|show|read) .+");
            case "CONFIG_TEST" -> config && text.matches("(?:проверь|протестируй|test) .+");
            case "CONFIG_START" -> config && text.matches("(?:запусти|включи|start) .+");
            case "EDIT:random", "EDIT:leastPing", "EDIT:15s", "EDIT:30s", "EDIT:60s", "EDIT:120s" -> text.matches("(?:измени|выставь|поставь|установи|set|change) .+");
            case "STATUS" -> true;
            case "RECHECK" -> !config && text.matches("(?:проверь|пропингуй|перепроверь|test|probe) .+");
            case "STOP" -> text.matches("(?:отключи|выключи|останови|stop|disconnect) .+");
            case "BEST", "LEAST_PING", "RANDOM" -> !config && text.matches("(?:подключи|включи|запусти|start|connect) .+");
            default -> false;
        };
        return valid ? action : null;
    }

    static String execute(Context app, String action, String text, McpJournal.Source source, McpJournal.Session trace) {
        var args = new JsonObject();
        if (action.startsWith("BOX:")) {
            String tool = "nos_vpnbox_" + action.substring(4);
            if (action.equals("BOX:create_payment")) {
                args.addProperty("plan_id", text.strip().substring(text.strip().lastIndexOf(' ') + 1));
                args.addProperty("idempotency_key", java.util.UUID.randomUUID().toString());
            } else if (action.equals("BOX:report_server")) {
                String[] parts = text.strip().split(" ");
                args.addProperty("server_id", parts[2]);
                args.addProperty("time_ms", Integer.parseInt(parts[3]));
            }
            if (action.equals("BOX:find_servers") || action.equals("BOX:get_config")) {
                for (String field : java.util.List.of("search", "countries", "tags", "cursor")) args.addProperty(field, "");
                args.addProperty("protocols", "vless");
                args.addProperty("include_locked", false);
            }
            try (var log = new McpJournal(app, source, tool, null, trace)) {
                var reply = log.result(com.f2p.neron.classes.device.VpnBoxTools.call(app, tool, args, () -> !Thread.currentThread().isInterrupted()));
                return describeBox(reply);
            }
        }
        if (action.startsWith("EDIT:")) {
            args.addProperty("edit", action.substring(5));
            action = "CONFIG_WRITE";
        }
        String name = switch (action) {
            case "CONFIG_READ" -> "nos_vpn_config_read";
            case "CONFIG_TEST" -> "nos_vpn_config_test";
            case "CONFIG_START" -> "nos_vpn_config_start";
            case "CONFIG_WRITE" -> {
                if (!args.has("edit")) args.addProperty("config", text.substring(text.indexOf('{')));
                yield "nos_vpn_config_write";
            }
            case "PROBE", "REPAIR" -> {
                var links = new JsonArray();
                var matcher = LINK.matcher(text);
                while (matcher.find()) links.add(matcher.group());
                args.add("links", links);
                yield action.equals("REPAIR") ? "nos_vpn_repair" : "nos_vpn_probe";
            }
            case "IP", "VPN_IP" -> {
                args.addProperty("route", action.equals("VPN_IP") ? "xray" : "auto");
                yield "nos_vpn_ip";
            }
            case "FREE" -> "nos_vpn_connect_free";
            case "RECHECK" -> "nos_vpn_recheck";
            case "STATUS" -> "nos_vpn_status";
            case "STOP" -> "nos_vpn_disconnect";
            case "BEST", "LEAST_PING", "RANDOM" -> {
                args.addProperty("strategy", action.equals("BEST") ? "best" : action.equals("RANDOM") ? "random" : "leastPing");
                yield "nos_vpn_balance";
            }
            default -> throw new IllegalArgumentException();
        };
        try (var log = new McpJournal(app, source, name, null, trace)) {
            var response = log.result(VpnPool.local(app, name, args));
            if (name.equals("nos_vpn_ip")) return describeIp(response);
            return describe(response);
        }
        catch (RuntimeException unavailable) { return "Не удалось выполнить команду Xray."; }
    }

    static String describeIp(JsonObject response) {
        String status = response.get("status").getAsString();
        if (status.equals("busy")) return "Проверка IP уже идёт или VPN переключается. Попробуйте ещё раз.";
        if (status.equals("network_unavailable")) return "Не удалось проверить внешний IP и страну.";
        if (!status.equals("done")) return describe(response);
        String country = response.get("country_code").getAsString();
        String route = switch (response.get("route").getAsString()) {
            case "xray" -> "через Xray";
            case "android_vpn" -> "через VPN Android";
            default -> "сеть приложения";
        };
        return "IP: " + response.get("ip").getAsString() + " · " + new Locale("", country).getDisplayCountry(Locale.forLanguageTag("ru"))
                + " (" + country + ") · " + route;
    }

    static String describeBox(JsonObject reply) {
        if (reply.has("url")) return reply.get("url").getAsString();
        if (reply.has("items")) {
            var lines = new StringBuilder("VPNBOX: ");
            var items = reply.getAsJsonArray("items");
            lines.append(items.size());
            for (var entry : items) {
                var item = entry.getAsJsonObject();
                if (item.has("price") && item.has("currency")) lines.append("\n").append(item.get("id").getAsString())
                        .append(" · ").append(item.has("name") ? item.get("name").getAsString() : "")
                        .append(" · ").append(item.get("price").getAsString()).append(" ").append(item.get("currency").getAsString())
                        .append(item.has("period_days") ? " / " + item.get("period_days") + " дн." : "");
                else lines.append("\n").append(item);
            }
            return lines.toString();
        }
        if (reply.has("access")) {
            var access = reply.getAsJsonObject("access");
            String profile = reply.has("profile") ? "Профиль VPNBOX: " + reply.get("profile") + "\n" : "";
            return profile + (access.has("active") && access.get("active").getAsBoolean() ? "Подписка VPNBOX активна до " + access.get("until") : "Нет активной платной подписки VPNBOX.");
        }
        return switch (reply.get("status").getAsString()) {
            case "done" -> "Аккаунт VPNBOX подключён.";
            case "submitted" -> "Запрос отправлен в VPNBOX.";
            case "pending_confirmation" -> "Откройте уведомление VPNBOX на телефоне.";
            case "not_linked" -> "Сначала скажите «Зарегистрируй VPNBOX» или подключите свой источник VPNBOX.";
            default -> describe(reply);
        };
    }

    static String describe(JsonObject response) {
        String status = response.get("status").getAsString();
        String message = switch (status) {
            case "registration_rate_limited" -> "VPNBOX ограничил регистрацию: один бесплатный аккаунт с IP за 24 часа.";
            case "source_unavailable" -> "Не удалось получить доступ к VPNBOX. VPN не включён.";
            case "no_new_nodes" -> "VPNBOX не вернул подходящих бесплатных VLESS-серверов.";
            case "not_running" -> "Встроенный Xray не запущен. VPN другого приложения не меняю.";
            case "pinned_routes" -> "В конфиге есть правила для конкретных серверов. Автоматически переназначать их нельзя.";
            case "updated" -> "Обновил Xray без остановки VPN. Добавлено: " + response.get("added") + ", убрано: " + response.get("removed") + ". Активно: " + response.get("node_count") + ".";
            case "unchanged" -> "Проверил серверы. Состав пула оставил прежним.";
            case "kept_previous" -> "Ни один сервер не ответил. Старый пул оставил на месте.";
            case "update_failed", "probe_failed" -> "Не удалось проверить или обновить серверы. Изменения не применены.";
            case "draft" -> "Номера ссылок по порядку от node-0: " + response.get("node_indexes") + "\n" + response.get("config").getAsString();
            case "saved" -> "Черновик сохранён. Скажите «Проверь конфиг Xray».";
            case "validated" -> "Xray принял конфиг, узлы ответили. VPN не включён. Для запуска: «Запусти конфиг Xray».";
            case "test_required" -> "Сначала скажите «Проверь конфиг Xray».";
            case "invalid_config" -> "Конфиг отклонён. Проверьте правила, стратегию и интервал. Остальные поля менять нельзя.";
            case "nodes_failed" -> "Не все узлы ответили. Повторите проверку или обновите список.";
            case "tested" -> "Проверка завершена. VPN не включён.";
            case "no_healthy_nodes" -> "Нет доступных серверов. VPN не включён.";
            case "probe_required" -> "Вставьте от 1 до 8 VLESS-ссылок, каждую с новой строки. Список действует 5 минут.";
            case "invalid_input" -> "Нужно от 1 до 8 VLESS-ссылок.";
            case "consent_required" -> "Разрешите VPN через уведомление Neron VPN, затем повторите команду.";
            case "blocked" -> "Нужен Full Access и разблокированный телефон.";
            case "busy" -> "Xray занят. Перед проверкой нового списка остановите встроенный VPN.";
            case "other_vpn_active" -> "Сначала отключите другой VPN.";
            case "running" -> "Туннель Xray запущен: " + response.get("strategy").getAsString()
                    + (response.has("index") ? " №" + response.get("index").getAsInt() : "")
                    + (response.has("engine") ? " · " + response.get("engine").getAsString() : "");
            case "starting" -> "Запускаю Xray. Спросите «Статус VPN».";
            case "stopping" -> "Останавливаю Xray.";
            case "stopped" -> "Встроенный VPN выключен.";
            default -> "Xray: " + status;
        };
        var output = new StringBuilder(message);
        if (response.has("source")) output.append(switch (response.get("source").getAsString()) {
            case "not_linked" -> "\nДля новых серверов скажите в чате «Агент»: «Подключи источник VPNBOX». Ключ в чат не отправляйте.";
            case "source_unavailable" -> "\nVPNBOX недоступен. Проверены только текущие серверы.";
            case "no_new_nodes" -> "\nVPNBOX не вернул новых подходящих серверов.";
            case "vpnbox" -> "\nНовые кандидаты получены от VPNBOX.";
            default -> "";
        });
        if (response.has("observations")) for (var entry : response.getAsJsonArray("observations")) {
            var row = entry.getAsJsonObject();
            output.append("\n№").append(row.get("index").getAsInt()).append(": ");
            if (row.has("delay_ms")) output.append(row.get("delay_ms").getAsInt()).append(" мс");
            else output.append(row.get("status").getAsString().equals("invalid") ? "не поддерживается или дубликат" : "нет ответа");
        }
        if (status.equals("tested")) output.append("\n«Подключи лучший» или «Запусти балансир». Список действует 5 минут.");
        return output.toString();
    }
}
