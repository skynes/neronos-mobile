package com.f2p.neron.classes.device;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.util.*;
import java.util.function.BooleanSupplier;

final class TvWire {
    static final Map<String, Integer> KEYS = Map.ofEntries(
            Map.entry("up", 19), Map.entry("down", 20), Map.entry("left", 21), Map.entry("right", 22),
            Map.entry("ok", 23), Map.entry("back", 4), Map.entry("home", 3), Map.entry("menu", 82),
            Map.entry("volume_up", 24), Map.entry("volume_down", 25), Map.entry("mute_toggle", 164),
            Map.entry("channel_up", 166), Map.entry("channel_down", 167), Map.entry("input", 178),
            Map.entry("play", 126), Map.entry("pause", 127), Map.entry("stop", 86),
            Map.entry("rewind", 89), Map.entry("fast_forward", 90), Map.entry("power_on", 26), Map.entry("power_off", 26));
    private final InputStream input;
    private final OutputStream output;

    TvWire(InputStream input, OutputStream output) {
        this.input = input;
        this.output = output;
    }

    private static void number(ByteArrayOutputStream out, long value) {
        while (value >= 128) {
            out.write((int) value | 128);
            value >>>= 7;
        }
        out.write((int) value);
    }

    static byte[] message(Object... pairs) {
        var out = new ByteArrayOutputStream();
        for (int index = 0; index < pairs.length; index += 2) {
            int tag = (int) pairs[index] << 3;
            Object value = pairs[index + 1];
            if (value instanceof Number numeric) {
                number(out, tag);
                number(out, numeric.longValue());
            } else {
                byte[] bytes = value instanceof byte[] data ? data : value.toString().getBytes(StandardCharsets.UTF_8);
                number(out, tag | 2);
                number(out, bytes.length);
                out.writeBytes(bytes);
            }
        }
        return out.toByteArray();
    }

    private static long number(InputStream stream) throws IOException {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int next = stream.read();
            if (next < 0) throw new EOFException();
            if (shift == 63 && next > 1) throw new IOException();
            value |= (long) (next & 127) << shift;
            if (next < 128) return value;
        }
        throw new IOException();
    }

    private static byte[] bytes(InputStream stream) throws IOException {
        long length = number(stream);
        if (length < 0 || length > 65536) throw new IOException();
        byte[] value = stream.readNBytes((int) length);
        if (value.length != length) throw new EOFException();
        return value;
    }

    private static Map<Integer, Object> fields(byte[] frame) throws IOException {
        var stream = new ByteArrayInputStream(frame);
        var result = new HashMap<Integer, Object>();
        for (int count = 0; stream.available() > 0; count++) {
            long tag = number(stream);
            if (count >= 128 || tag < 8 || tag > Integer.MAX_VALUE) throw new IOException();
            int field = (int) (tag >>> 3);
            switch ((int) tag & 7) {
                case 0 -> result.put(field, number(stream));
                case 2 -> result.put(field, bytes(stream));
                case 1 -> stream.skipNBytes(8);
                case 5 -> stream.skipNBytes(4);
                default -> throw new IOException();
            }
        }
        return result;
    }

    void send(byte[] data) throws IOException {
        var size = new ByteArrayOutputStream();
        number(size, data.length);
        output.write(size.toByteArray());
        output.write(data);
        output.flush();
    }

    private void exchange(int tag, byte[] data, int expected) throws IOException {
        send(message(1, 2, 2, 200, tag, data));
        var reply = fields(bytes(input));
        if (!Long.valueOf(200).equals(reply.get(2)) || !(reply.get(expected) instanceof byte[])) throw new IOException();
    }

    void begin() throws IOException {
        byte[] encoding = message(1, 3, 2, 6);
        exchange(10, message(1, "atvremote", 2, "NeronOS"), 11);
        exchange(20, message(1, encoding, 3, 1), 20);
        exchange(30, message(1, encoding, 2, 1), 31);
    }

    void confirm(RSAPublicKey client, RSAPublicKey server, String code) throws GeneralSecurityException, IOException {
        if (!code.matches("[0-9A-Fa-f]{6}")) throw new IllegalArgumentException();
        var digest = MessageDigest.getInstance("SHA-256");
        for (var key : List.of(client, server)) {
            for (var part : List.of(key.getModulus(), key.getPublicExponent())) {
                byte[] data = part.toByteArray();
                int offset = data[0] == 0 ? 1 : 0;
                digest.update(data, offset, data.length - offset);
            }
        }
        digest.update((byte) Integer.parseInt(code.substring(2, 4), 16));
        digest.update((byte) Integer.parseInt(code.substring(4), 16));
        byte[] proof = digest.digest();
        if ((proof[0] & 255) != Integer.parseInt(code.substring(0, 2), 16)) throw new IllegalArgumentException();
        exchange(40, message(1, proof), 41);
    }

    record Reply(String status, Boolean on) {}

    Reply control(String action, BooleanSupplier allowed) throws IOException {
        int features = 0;
        boolean ready = false;
        for (int count = 0; count < 48; count++) {
            var frame = fields(bytes(input));
            if (!allowed.getAsBoolean()) return new Reply("blocked", null);
            if (frame.containsKey(3)) throw new IOException();
            if (frame.get(1) instanceof byte[] configure) {
                features = ((Long) fields(configure).getOrDefault(1, 0L)).intValue() & 99;
                if ((features & 34) != 34) return new Reply("unsupported", null);
                send(message(1, message(1, features, 2, message(3, 1, 4, "1", 5, "net.skynes.neronos", 6, "1.0"))));
            }
            if (frame.containsKey(2) && features != 0) {
                send(message(2, message(1, features)));
                ready = true;
            }
            if (frame.get(8) instanceof byte[] ping) send(message(9, message(1, fields(ping).getOrDefault(1, 0L))));
            if (ready && frame.get(40) instanceof byte[] start) {
                boolean on = !Long.valueOf(0).equals(fields(start).getOrDefault(1, 0L));
                if (action.equals("status")) return new Reply("reported", on);
                if ((on && action.equals("power_on")) || (!on && action.equals("power_off"))) return new Reply("unchanged", on);
                if (!on && !action.equals("power_on")) return new Reply("standby", false);
                if (!allowed.getAsBoolean()) return new Reply("blocked", null);
                if (KEYS.containsKey(action)) {
                    send(message(10, message(1, KEYS.get(action), 2, 3)));
                } else if (action.matches("[0-9]{1,4}")) {
                    for (char digit : action.toCharArray()) {
                        if (!allowed.getAsBoolean()) return new Reply("blocked", null);
                        send(message(10, message(1, 7 + digit - '0', 2, 3)));
                    }
                } else return new Reply("blocked", null);
                return new Reply("sent", null);
            }
        }
        throw new IOException();
    }
}
