package net.skynes.neronos;

import android.content.Context;
import com.f2p.neron.classes.device.AgentJobs;
import com.google.gson.JsonObject;
import java.util.regex.Pattern;

record LocalSchedule(String name, JsonObject args) {
    private static final Pattern AGENT = Pattern.compile("(?iu)(?:запусти|запускай) +(локального|облачного) +агента");
    private static final Pattern TASK = Pattern.compile("\\[([^\\]]{1,80})\\] *+: *+(.++)");
    private static final Pattern ASK = Pattern.compile("(?iu)(?:спроси|спрашивай) +(локальную|облачную) +(модель|нейронку|нейросеть)");
    private static final Pattern TIME = Pattern.compile("(?:^| )(?:(через|каждые|каждый|каждую) (?:(\\d{1,5}) )?(минуту|минуты|минут|час|часа|часов)|(?:ежедневно|каждый день) в (\\d{1,2}:\\d{2}))(?= |$)");
    private static final Pattern MANAGE = Pattern.compile("(отмени|удали|приостанови|возобнови) задачу ([a-f0-9]{8})");

    static LocalSchedule parse(String raw) {
        var agent = AGENT.matcher(raw);
        if (agent.find()) {
            var time = TIME.matcher(LocalCommand.normalizeCommand(raw.substring(0, agent.start())));
            var task = TASK.matcher(raw.substring(agent.end()).strip());
            var args = new JsonObject();
            if (!time.matches() || !task.matches() || task.group(1).contains(":")) return new LocalSchedule("invalid_agent", args);
            var tools = new java.util.ArrayList<String>();
            for (String label : task.group(1).split(",", -1)) {
                String name = label.strip().toLowerCase(java.util.Locale.ROOT);
                tools.add(switch (name) {
                    case "заряд", "батарея" -> "battery";
                    case "память", "хранилище" -> "storage";
                    case "время" -> "time";
                    case "дата" -> "date";
                    case "статус vpn", "статус впн" -> "vpn_status";
                    case "ремонт vpn", "ремонт впн" -> "vpn_repair";
                    default -> name;
                });
            }
            String action = (agent.group(1).equalsIgnoreCase("локального") ? "agent_local:" : "agent_cloud_free:")
                    + String.join(",", tools) + ":" + task.group(2).strip();
            if (!ScheduledAi.valid(action)) return new LocalSchedule("invalid_agent", args);
            args.addProperty("action", action);
            args.addProperty("schedule", schedule(time));
            return new LocalSchedule("nos_schedule_create", args);
        }
        var ask = ASK.matcher(raw);
        if (ask.find()) {
            String prefix = LocalCommand.normalizeCommand(raw.substring(0, ask.start()));
            String suffix = raw.substring(ask.end()).strip();
            int colon = suffix.startsWith(":") ? 0 : -1;
            if (prefix.isEmpty()) {
                for (int index = suffix.indexOf(':'); index >= 0; index = suffix.indexOf(':', index + 1)) {
                    String candidate = LocalCommand.normalizeCommand(suffix.substring(0, index));
                    if (!TIME.matcher(candidate).matches()) continue;
                    prefix = candidate;
                    colon = index;
                    break;
                }
            }
            var time = TIME.matcher(prefix);
            String action = (ask.group(1).equalsIgnoreCase("локальную") ? "ai_local:" : "ai_cloud_free:")
                    + suffix.substring(colon + 1).strip();
            if (colon < 0 || !time.matches() || !ScheduledAi.valid(action)) return new LocalSchedule("invalid_ai", new JsonObject());
            var args = new JsonObject();
            args.addProperty("schedule", schedule(time));
            args.addProperty("action", action);
            return new LocalSchedule("nos_schedule_create", args);
        }
        if (raw.length() > 300 || raw.contains("://") || raw.stripTrailing().endsWith("?")) return null;
        String text = LocalCommand.normalizeCommand(raw);
        var args = new JsonObject();
        if (text.equals("список задач") || text.equals("покажи задачи агента") || text.equals("покажи расписание агента"))
            return new LocalSchedule("nos_schedule_list", args);
        var manage = MANAGE.matcher(text);
        if (manage.matches()) {
            args.addProperty("id", manage.group(2));
            args.addProperty("operation", switch (manage.group(1)) {
                case "приостанови" -> "pause";
                case "возобнови" -> "resume";
                default -> "cancel";
            });
            return new LocalSchedule("nos_schedule_manage", args);
        }
        var time = TIME.matcher(text);
        if (!time.find()) return null;
        String when = schedule(time);
        String request = (text.substring(0, time.start()) + " " + text.substring(time.end())).strip().replaceAll(" +", " ");
        String action = switch (request) {
            case "проверь батарею", "проверяй батарею", "проверь заряд", "проверяй заряд" -> "battery";
            case "проверь память", "проверяй память", "проверь хранилище" -> "storage";
            case "проверь статус vpn", "проверяй статус vpn", "проверяй статус впн", "проверь статус впн" -> "vpn_status";
            case "обнови серверы vpn", "обновляй серверы vpn", "обновляй серверы впн", "обнови серверы впн",
                    "почини vpn", "почини впн", "обновляй серверы xray", "обнови серверы xray" -> "vpn_repair";
            default -> request.startsWith("напомни ") ? "remind:" + request.substring(8).strip() : null;
        };
        if (action == null) return null;
        if (action.startsWith("remind:")) {
            String original = raw.strip().replaceAll(" +", " ").replaceFirst("(?iu)^нерон,? ", "");
            if (original.length() < time.end()) return null;
            String message = (original.substring(0, time.start()) + " " + original.substring(time.end())).strip();
            action = "remind:" + message.replaceFirst("(?iu)^напомни +", "");
        }
        args.addProperty("schedule", when);
        args.addProperty("action", action);
        return new LocalSchedule("nos_schedule_create", args);
    }

    private static String schedule(java.util.regex.Matcher time) {
        String clock = time.group(4);
        if (clock != null) return "daily:" + (clock.length() == 4 ? "0" : "") + clock;
        int amount = time.group(2) == null ? 1 : Integer.parseInt(time.group(2));
        return (time.group(1).equals("через") ? "after:" : "every:") + amount * (time.group(3).startsWith("час") ? 60 : 1);
    }

    static String describe(JsonObject task) {
        String action = task.get("action").getAsString();
        String label = switch (action) {
            case "vpn_repair" -> "Обновление серверов Xray";
            case "vpn_status" -> "Статус VPN";
            case "battery" -> "Заряд батареи";
            case "storage" -> "Хранилище";
            default -> action.startsWith("agent_local:") ? "Локальный агент · " + action.substring(12)
                    : action.startsWith("agent_cloud_free:") ? "Агент Cloud Free (запрос и результаты → g4f.space) · " + action.substring(17)
                    : action.startsWith("ai_local:") ? "Локальная модель: " + action.substring(9)
                    : action.startsWith("ai_cloud_free:") ? "Cloud Free (g4f.space): " + action.substring(14)
                    : "Напоминание: " + action.substring(7);
        };
        String when = task.get("schedule").getAsString();
        String plan = when.startsWith("daily:") ? "ежедневно в " + when.substring(6)
                : (when.startsWith("after:") ? "через " : "каждые ") + when.substring(6) + " мин";
        String state = switch (task.get("state").getAsString()) {
            case "paused" -> "на паузе";
            case "running" -> "выполняется";
            case "finished" -> "завершено";
            default -> "следующий запуск: " + task.get("next_at").getAsString().substring(0, 16).replace('T', ' ');
        };
        return task.get("id").getAsString() + " · " + label + " · " + plan + " · " + state
                + (task.has("tool_log") ? "\nВызовы:\n" + task.get("tool_log").getAsString() : "")
                + (task.has("result") ? "\n" + task.get("result").getAsString().replaceFirst("^answer: ", "Ответ: ")
                .replaceFirst("^model_missing$", "Сначала установите выбранную локальную модель.") : "");
    }

    String execute(Context app) {
        if (name.equals("invalid_agent")) return "Пример: Каждый час запускай локального агента [батарея, память]: Проверь ресурсы. До трёх инструментов: батарея, память, время, дата, статус VPN, ремонт VPN (только со статусом). Облачный агент передаёт запрос и результаты в Cloud Free (g4f.space).";
        if (name.equals("invalid_ai")) return "Пример: Через 10 минут спроси локальную модель: Что такое VPN? До 320 символов без ссылок и ключей. Облачная модель — Cloud Free (g4f.space).";
        var response = AgentJobs.local(app, name, args);
        return switch (response.get("status").getAsString()) {
            case "created" -> "Запланировано на телефоне. Android может задержать запуск.\n" + describe(response.getAsJsonObject("task"));
            case "ok" -> {
                var rows = new java.util.ArrayList<String>();
                for (var task : response.getAsJsonArray("tasks")) rows.add(describe(task.getAsJsonObject()));
                yield rows.isEmpty() ? "Нет задач агента." : String.join("\n\n", rows);
            }
            case "paused" -> "Задача приостановлена.";
            case "resumed" -> "Задача возобновлена.";
            case "cancelled" -> "Задача удалена.";
            case "limit" -> "Лимит 24 задачи. Удалите завершённые задачи.";
            case "blocked" -> "Нужен Full Access и разблокированный телефон.";
            case "not_found" -> "Задача не найдена.";
            case "invalid_input" -> "Проверьте время: от 1 минуты разово, от 15 минут для повтора, максимум 30 дней.";
            default -> "Не удалось изменить расписание.";
        };
    }
}
