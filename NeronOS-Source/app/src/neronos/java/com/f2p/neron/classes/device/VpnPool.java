package com.f2p.neron.classes.device;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class VpnPool {
    private static final int TTL = 300000;
    private static final AtomicBoolean probing = new AtomicBoolean();
    private static volatile Pool local, cloud;
    record Node(int index, Map<String, Object> outbound, int delay) {}
    private record Pool(String id, String scope, String grant, long expires, List<Node> nodes, XrayDraft draft) {
        Pool withDraft(XrayDraft next) { return new Pool(id, scope, grant, expires, nodes, next); }
    }

    private static JsonObject result(String status) {
        var response = new JsonObject();
        response.addProperty("status", status);
        return response;
    }

    static JsonArray observations(int[] slots, int[] delays) {
        var rows = new JsonArray();
        for (int index = 0; index < slots.length; index++) {
            var row = result(delays[index] >= 0 ? "reachable" : delays[index] == -2 ? "invalid" : "unreachable");
            row.addProperty("index", slots[index]);
            if (delays[index] >= 0) row.addProperty("delay_ms", delays[index]);
            rows.add(row);
        }
        return rows;
    }

    private static synchronized void save(Pool pool) {
        boolean onPhone = pool.scope().equals("local");
        if (onPhone) local = pool; else cloud = pool;
        String id = pool.id();
        new Handler(Looper.getMainLooper()).postDelayed(() -> clear(onPhone, id), TTL);
    }

    private static synchronized void clear(boolean onPhone, String id) {
        Pool pool = onPhone ? local : cloud;
        if (pool != null && pool.id().equals(id)) {
            if (onPhone) local = null; else cloud = null;
        }
    }

    static synchronized void forget() { local = cloud = null; VpnBoxSource.clear(); }

    static List<Node> parse(JsonArray links) {
        if (links == null || links.isEmpty() || links.size() > 8) throw new IllegalArgumentException();
        var nodes = new ArrayList<Node>();
        var seen = new java.util.HashSet<Map<String, Object>>();
        for (var item : links) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
            Map<String, Object> output = null;
            try { output = VlessProfile.outbound(item.getAsString()); }
            catch (IllegalArgumentException invalid) { }
            nodes.add(new Node(nodes.size() + 1, output != null && seen.add(output) ? output : null, -2));
        }
        return nodes;
    }

    static List<Node> healthy(List<Node> nodes, String strategy) {
        return nodes.stream().filter(node -> node.delay() >= 0).sorted(Comparator.comparingInt(Node::delay))
                .limit(strategy.equals("best") ? 1 : 8).toList();
    }

    private static Pool probe(List<Node> nodes, String scope, String grant, BooleanSupplier allowed) {
        var outputs = nodes.stream().map(Node::outbound).filter(java.util.Objects::nonNull).toList();
        int[] delays = new int[outputs.size()];
        if (!outputs.isEmpty()) {
            if (!allowed.getAsBoolean()) return null;
            if (!RustTunnel.probe(outputs, delays)) return null;
        }
        var measured = new ArrayList<Node>();
        int offset = 0;
        for (var node : nodes) measured.add(node.outbound() == null ? node : new Node(node.index(), node.outbound(), delays[offset++]));
        return new Pool(UUID.randomUUID().toString(), scope, grant, SystemClock.elapsedRealtime() + TTL, measured, null);
    }

    private static JsonObject report(Pool pool) {
        var nodes = pool.nodes();
        var result = result(nodes.stream().anyMatch(node -> node.delay() >= 0) ? "tested" : "no_healthy_nodes");
        result.addProperty("probe_id", pool.id());
        result.add("observations", observations(nodes.stream().mapToInt(Node::index).toArray(), nodes.stream().mapToInt(Node::delay).toArray()));
        return result;
    }

    private static synchronized boolean replace(Pool previous, Pool next) {
        boolean onPhone = previous.scope().equals("local");
        if ((onPhone ? local : cloud) != previous || SystemClock.elapsedRealtime() >= previous.expires()) return false;
        if (onPhone) local = next; else cloud = next;
        return true;
    }

    private static JsonObject configure(Context app, Pool pool, String name, JsonObject args, BooleanSupplier allowed) {
        var nodes = healthy(pool.nodes(), "leastPing");
        if (nodes.isEmpty()) return report(pool);
        var draft = pool.draft() == null ? XrayDraft.initial(nodes) : pool.draft();
        int[] slots = nodes.stream().mapToInt(Node::index).toArray();
        boolean onPhone = pool.scope().equals("local");
        if (name.equals("nos_vpn_config_read")) {
            var response = result("draft");
            response.addProperty("config", draft.json());
            var indexes = new JsonArray();
            for (int slot : slots) indexes.add(slot);
            response.add("node_indexes", indexes);
            return response;
        }
        if (name.equals("nos_vpn_config_start")) {
            if (draft.ticket() == null || (!onPhone && !draft.ticket().equals(args.get("ticket").getAsString()))) return result("test_required");
            if (!replace(pool, pool) || !allowed.getAsBoolean()) return result("blocked");
            var response = NeronVpnService.connect(app, draft.config(), draft.strategy(), nodes, allowed);
            if (response.get("status").getAsString().equals("starting")) clear(onPhone, pool.id());
            return response;
        }
        var pending = pool.withDraft(new XrayDraft(draft.json(), draft.strategy(), null, null));
        if (!replace(pool, pending)) return result("probe_required");
        if (name.equals("nos_vpn_config_write")) {
            try {
                String input;
                if (onPhone && args.has("edit")) {
                    String value = args.get("edit").getAsString();
                    var json = com.google.gson.JsonParser.parseString(draft.json()).getAsJsonObject();
                    if (value.endsWith("s")) json.getAsJsonObject("burstObservatory").getAsJsonObject("pingConfig").addProperty("interval", value);
                    else json.getAsJsonObject("routing").getAsJsonArray("balancers").get(0).getAsJsonObject().getAsJsonObject("strategy").addProperty("type", value);
                    input = json.toString();
                } else input = args.getAsJsonPrimitive("config").getAsString();
                var edited = XrayDraft.edit(nodes, input);
                return result(replace(pending, pool.withDraft(edited)) ? "saved" : "probe_required");
            } catch (IllegalArgumentException invalid) { return result("invalid_config"); }
        }
        if (!name.equals("nos_vpn_config_test")) return result("blocked");
        String config = draft.expand(nodes);
        if (!RustTunnel.validate(config)) return result("invalid_config");
        var tested = probe(nodes, pool.scope(), pool.grant(), allowed);
        if (tested == null) return result("probe_failed");
        if (!allowed.getAsBoolean() || !pool.grant().equals(RemoteAccess.fullGrant(app))) return result("blocked");
        boolean ok = tested.nodes().stream().allMatch(node -> node.delay() >= 0);
        var response = result(ok ? "validated" : "nodes_failed");
        response.add("observations", observations(slots, tested.nodes().stream().mapToInt(Node::delay).toArray()));
        if (ok) {
            var ready = draft.checked(config);
            if (!replace(pending, pool.withDraft(ready))) return result("probe_required");
            response.addProperty("ticket", ready.ticket());
        }
        return response;
    }

    static List<Node> candidates(List<Node> active, List<Node> incoming) {
        var all = new ArrayList<>(active);
        var seen = new java.util.HashSet<Map<String, Object>>();
        int index = 0;
        for (var node : active) {
            seen.add(node.outbound());
            index = Math.max(index, node.index());
        }
        for (var node : incoming) if (node.outbound() != null && seen.add(node.outbound()))
            all.add(new Node(++index, node.outbound(), -1));
        return all;
    }

    private static JsonObject repair(Context app, JsonArray links, String grant, BooleanSupplier allowed) {
        var active = NeronVpnService.running();
        if (active == null) return result("not_running");
        if (active.pinned()) return result("pinned_routes");
        String source = "supplied";
        if (links.isEmpty()) {
            var fetched = VpnBoxSource.fetch(grant, active.nodes());
            source = fetched.status();
            links = fetched.links();
        }
        var all = candidates(active.nodes(), links.isEmpty() ? List.of() : parse(links));
        var measured = new ArrayList<Node>();
        for (int offset = 0; offset < all.size(); offset += 8) {
            if (!allowed.getAsBoolean() || NeronVpnService.running() != active) return result("blocked");
            var batch = all.subList(offset, Math.min(offset + 8, all.size()));
            int[] delays = new int[batch.size()];
            if (!RustTunnel.probe(batch.stream().map(Node::outbound).toList(), delays)) return result("probe_failed");
            for (int index = 0; index < batch.size(); index++) {
                var node = batch.get(index);
                measured.add(new Node(node.index(), node.outbound(), delays[index]));
            }
        }
        var selected = healthy(measured, active.strategy());
        if (!allowed.getAsBoolean() || !grant.equals(RemoteAccess.fullGrant(app)) || NeronVpnService.running() != active) return result("blocked");
        var old = active.nodes().stream().map(Node::index).toList();
        var chosen = selected.stream().map(Node::index).toList();
        boolean change = !selected.isEmpty() && (!chosen.containsAll(old) || !old.containsAll(chosen));
        if (change) {
            var next = new NeronVpnService.Live(active.strategy(), selected, false);
            if (!NeronVpnService.replace(active, next, allowed)) return result("update_failed");
        }
        var response = result(selected.isEmpty() ? "kept_previous" : change ? "updated" : "unchanged");
        response.addProperty("source", source);
        response.addProperty("added", chosen.stream().filter(index -> !old.contains(index)).count());
        response.addProperty("removed", change ? old.stream().filter(index -> !chosen.contains(index)).count() : 0);
        response.addProperty("node_count", change ? chosen.size() : old.size());
        response.add("observations", observations(measured.stream().mapToInt(Node::index).toArray(), measured.stream().mapToInt(Node::delay).toArray()));
        return response;
    }

    static JsonObject call(Context app, String scope, String name, JsonObject args, BooleanSupplier allowed) {
        if (!NeronVpnService.available() || !allowed.getAsBoolean()) return result("blocked");
        if (name.equals("nos_vpn_status")) return NeronVpnService.status();
        String grant = RemoteAccess.fullGrant(app);
        if (grant == null) return result("blocked");
        if (name.equals("nos_vpn_disconnect")) return NeronVpnService.disconnect(app);
        if (name.equals("nos_vpn_ip")) return ExitIp.check(app, args, allowed);
        if (!probing.compareAndSet(false, true)) return result("busy");
        try {
            if (name.equals("nos_vpn_repair")) return repair(app, args.getAsJsonArray("links"), grant, allowed);
            if (NeronVpnService.inUse() || ShortcutRunner.switchingVpn()) return result("busy");
            boolean onPhone = scope.equals("local");
            Pool pool = onPhone ? local : cloud;
            boolean free = name.equals("nos_vpn_connect_free");
            boolean direct = free || name.equals("nos_vpn_connect");
            boolean supplied = direct || name.equals("nos_vpn_probe");
            if (supplied) {
                var links = new JsonArray();
                if (free) {
                    if (args.size() != 0) return result("invalid_input");
                    Boolean vpn = ShortcutCatalog.vpn(app);
                    if (!Boolean.FALSE.equals(vpn)) return result(vpn == null ? "network_unavailable" : "other_vpn_active");
                    var batch = VpnBoxSource.free(app, grant, allowed);
                    if (batch.links().isEmpty()) return result(batch.status());
                    links = batch.links();
                } else if (direct) links.add(args.get("link")); else links = args.getAsJsonArray("links");
                if (pool != null) clear(onPhone, pool.id());
                pool = probe(parse(links), scope, grant, allowed);
            } else {
                if (pool == null || !pool.scope().equals(scope) || !pool.grant().equals(grant)
                        || SystemClock.elapsedRealtime() >= pool.expires()
                        || (!onPhone && !pool.id().equals(args.get("probe_id").getAsString()))) return result("probe_required");
                if (name.startsWith("nos_vpn_config_")) return configure(app, pool, name, args, allowed);
                if (name.equals("nos_vpn_recheck")) pool = probe(pool.nodes(), scope, grant, allowed);
                else if (!name.equals("nos_vpn_balance")) return result("blocked");
            }
            if (!allowed.getAsBoolean() || !grant.equals(RemoteAccess.fullGrant(app))) return result("blocked");
            if (pool == null) return result("probe_failed");
            if (supplied || name.equals("nos_vpn_recheck")) save(pool);
            if (!direct && !name.equals("nos_vpn_balance")) return report(pool);
            String strategy = direct ? "best" : args.get("strategy").getAsString();
            if (!Set.of("best", "leastPing", "random").contains(strategy)) return result("blocked");
            var selected = healthy(pool.nodes(), strategy);
            if (selected.isEmpty()) return report(pool);
            String config = VlessProfile.config(selected.stream().map(Node::outbound).toList(), strategy);
            var response = NeronVpnService.connect(app, config, strategy, selected, allowed);
            if (response.get("status").getAsString().equals("starting")) clear(onPhone, pool.id());
            return response;
        } catch (IllegalArgumentException | ClassCastException | NullPointerException | UnsupportedOperationException invalid) { return result("invalid_input"); }
        catch (LinkageError unavailable) { return result("engine_unavailable"); }
        finally { probing.set(false); }
    }

    public static JsonObject local(Context app, String name, JsonObject args) {
        String grant = RemoteAccess.fullGrant(app);
        return call(app, "local", name, args, () -> !Thread.currentThread().isInterrupted()
                && grant != null && grant.equals(RemoteAccess.fullGrant(app))
                && !app.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked());
    }
}
