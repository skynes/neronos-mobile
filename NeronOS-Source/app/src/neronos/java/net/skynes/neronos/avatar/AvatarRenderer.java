package net.skynes.neronos.avatar;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

import androidx.core.graphics.PathParser;

import static android.graphics.Shader.TileMode.CLAMP;

/** Original vector artwork in model coordinates. Paired joints share the same geometry. */
final class AvatarRenderer {
    private static final int INK = 0xff0c102f, ICE = 0xffa5faff, AQUA = 0xff44e7ff;
    private static final int BLUE = 0xff3963d9, LILAC = 0xffbd9dff, PINK = 0xffff88df;
    private static final int WHITE = 0xfff1ffff;
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);

    private record Part(Path path, Paint paint) {}
    private static Part fill(String data, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        return new Part(PathParser.createPathFromPathData(data), p);
    }
    private static Part fill(String data, Shader color) {
        Part part = fill(data, WHITE);
        part.paint.setShader(color);
        return part;
    }
    private static Part line(String data, int color, float thickness) {
        Part part = fill(data, color);
        part.paint.setStyle(Paint.Style.STROKE);
        part.paint.setStrokeWidth(thickness);
        part.paint.setStrokeCap(Paint.Cap.ROUND);
        return part;
    }
    private static Shader gradient(float top, float bottom, int... colors) {
        return new LinearGradient(0, top, 0, bottom, colors, null, CLAMP);
    }
    private static void draw(Canvas c, Part[] parts) {
        for (Part part : parts) c.drawPath(part.path, part.paint);
    }
    private void oval(Canvas c, float x, float y, float rx, float ry, int color) {
        brush.setColor(color);
        c.drawOval(x - rx, y - ry, x + rx, y + ry, brush);
    }

    // Soft edges merge into the launcher's existing dark background, even in a narrow column.
    private final Shader nebula = new RadialGradient(0, 0, 117,
            new int[]{0xe07446f2, 0x90432aa3, 0x00341a83}, null, CLAMP);
    private final Part[] sky = {
            line("M-145 46 C-115 22 73 -52 141 -47 C166 -45 110 -16 79 -5", 0x706e91ff, 0.8f),
            line("M-107 -54 C-56 -53 56 -10 130 50", 0x55e684ff, 0.7f),
            fill("M-100 -66 Q-99 -58 -94 -58 Q-99 -58 -100 -50 Q-101 -58 -106 -58 Q-101 -58 -100 -66"
                    + " M83 -84 Q84 -73 91 -73 Q84 -73 83 -62 Q82 -73 75 -73 Q82 -73 83 -84", WHITE),
            fill("M121 12 L123 19 L128 21 L123 23 L121 30 L119 23 L114 21 L119 19 Z"
                    + " M-80 14 L-78 19 L-74 20 L-78 22 L-80 27 L-82 22 L-86 20 L-82 19 Z", PINK),
            line("M-64 96 C-91 81 67 80 72 93 C77 104 -46 110 -64 96Z", 0x907269ed, 1),
            line("M-48 97 Q-15 104 40 98", 0xaa66d5ff, 1.6f)
    };
    private void space(Canvas c) {
        c.save();
        c.scale(1.39f, 0.95f);
        brush.setShader(nebula);
        c.drawCircle(0, 0, 117, brush);
        brush.setShader(null);
        c.restore();
        for (int i = 1; i <= 57; i++) {
            int x = (i * 107 % 313) - 156;
            int y = (i * i * 43 % 167) - 83;
            float size = 0.55f + (i % 4) * 0.29f;
            oval(c, x, y, size, size, i % 5 == 0 ? ICE : 0x99bcacff);
        }
        draw(c, sky);
        oval(c, 0, 92, 51, 6, 0x990b0a25);
    }

    private final Part[] wing = {
            fill("M21 40 Q66 -12 115 -10 Q85 17 107 57 Q78 40 68 65 Q48 51 28 69Z",
                    gradient(-10, 65, 0xff648aff, 0xff4726a4, 0xff22164c)),
            fill("M32 46 Q70 5 103 -4 Q80 13 70 54 Q60 43 32 52Z", 0xff9872fa),
            fill("M76 44 Q78 18 103 -4 Q90 15 98 45 Q86 39 76 44Z", 0xffd570dd),
            fill("M28 43 Q57 -9 115 -10 Q72 0 32 52Z", AQUA),
            line("M115 -10 Q85 17 107 57 Q78 40 68 65 Q48 51 28 69", LILAC, 1.6f)
    };
    private final Part[] tail = {
            fill("M3 59 C-58 78 -101 99 -95 56 C-123 115 -34 101 12 85Z",
                    gradient(55, 102, BLUE, 0xff432b9f, 0xff150f4c)),
            line("M-95 56 C-114 93 -85 106 -24 90", 0xff9186ff, 2),
            fill("M-94 70 Q-88 52 -80 49 Q-96 51 -110 32 Q-108 57 -94 70Z",
                    gradient(32, 70, WHITE, AQUA, BLUE)),
            fill("M-110 32 L-94 70 L-92 51Z", 0xff9571ff)
    };
    private final Part[] torso = {
            fill("M0 -3 C-49 0 -52 84 -26 88 Q0 95 26 88 C52 84 49 0 0 -3Z",
                    gradient(4, 90, INK, 0xff314ea8, 0xff171442)),
            fill("M0 12 C-24 21 -32 76 -13 85 Q0 90 13 85 C32 76 24 21 0 12Z",
                    gradient(14, 88, 0xff67a0ec, ICE, 0xff6586ef)),
            line("M-22 51 Q0 65 22 51 M-21 66 Q0 78 21 66", 0x889887f9, 2),
            fill("M0 24 L12 34 L0 48 L-12 34Z", 0xff354796),
            fill("M0 26 L9 34 L0 44 L-9 34Z", gradient(26, 44, WHITE, AQUA, BLUE))
    };
    private final Part[] foot = {
            fill("M14 82 C18 68 44 66 48 85 C51 98 16 96 14 88Z",
                    gradient(72, 95, 0xff6289f7, 0xff2d307b, INK)),
            line("M16 80 Q27 66 40 77", 0xff73d9ff, 1.7f),
            fill("M21 93 Q22 82 27 93 M31 94 Q32 82 37 93 M40 92 Q41 83 45 90", ICE)
    };
    // The shoulder is (0,0) in this joint's local space.
    private final Part[] arm = {
            fill("M-6 -3 Q8 -11 13 3 Q25 29 14 40 C-6 50 -7 31 -10 12 Q-10 2 -6 -3Z",
                    gradient(-5, 43, 0xff597df7, 0xff303384, INK)),
            line("M7 -4 Q19 3 18 27", AQUA, 2),
            fill("M-7 12 L3 17 L14 11 L4 23Z", 0xff7b8ffc),
            fill("M-2 35 Q-2 42 3 45 L4 35 Q4 32 -2 35 M6 36 L10 46 L12 35 Q9 32 6 36"
                    + " M14 34 L17 41 L19 32Z", ICE)
    };

    private final Part[] crown = {
            fill("M22 -58 C39 -64 47 -80 55 -99 Q62 -57 41 -40Z",
                    gradient(-99, -44, WHITE, 0xff8ceeff, BLUE)),
            fill("M55 -99 Q62 -57 41 -40 L37 -52 Q53 -68 55 -99", 0xff7171ff),
            line("M32 -62 L47 -55 M42 -72 L53 -67", 0xcc2d4492, 2),
            fill("M37 -37 Q48 -52 83 -54 Q74 -17 45 -14Z",
                    gradient(-54, -14, 0xff91ddff, BLUE, INK)),
            fill("M43 -33 Q57 -45 76 -48 Q63 -24 47 -21Z",
                    gradient(-46, -20, PINK, 0xff592398)),
            fill("M44 -18 L67 -23 L56 -7 L67 -6 Q55 10 35 5Z",
                    gradient(-20, 6, AQUA, BLUE, 0xff33257d))
    };
    private final Part[] skull = {
            fill("M-50 -15 C-52 -47 -31 -66 0 -66 C31 -66 52 -47 50 -15"
                    + " Q52 19 0 22 Q-52 19 -50 -15Z", gradient(-67, 22, 0xff85eaff, BLUE, 0xff312681, INK)),
            fill("M-48 -20 Q-40 -63 0 -61 Q40 -63 48 -20 C43 -33 14 -35 0 -17 C-14 -35 -43 -33 -48 -20Z",
                    gradient(-61, -17, 0xff5d75f4, 0xff30358e, 0xff172754)),
            fill("M0 -32 Q-4 -54 -17 -61 Q-4 -67 0 -83 Q4 -67 17 -61 Q4 -54 0 -32Z",
                    gradient(-83, -32, WHITE, AQUA, 0xff6563ff)),
            fill("M0 -83 L0 -32 Q2 -49 17 -61 Q5 -67 0 -83", 0x788d5ce9),
            fill("M0 -42 L6 -35 L0 -26 L-6 -35Z", WHITE)
    };
    private final Part[] cheek = {
            fill("M8 -21 Q26 -38 49 -28 Q44 -23 44 -15 Q43 6 16 0Z", INK),
            fill("M11 -33 Q33 -49 43 -34 Q27 -39 11 -28Z", ICE),
            fill("M31 0 L50 -7 L46 -1 L53 -1 Q39 11 22 10Z", 0xff7682f8),
            line("M32 3 L40 1", PINK, 2.6f)
    };
    private final Part[] closedEye = { line("M13 -11 Q25 -23 39 -13", ICE, 3.6f) };
    private final Part[] muzzle = {
            fill("M-25 5 Q-31 -5 -13 -7 Q0 -10 13 -7 Q31 -5 25 5 Q23 20 0 20 Q-23 20 -25 5Z",
                    gradient(-9, 21, 0xfff1fbff, 0xffa9deff, 0xff7597e7)),
            fill("M-12 -3 Q-6 -4 -6 1 Q-11 1 -12 -3 M12 -3 Q6 -4 6 1 Q11 1 12 -3", 0xff353487),
            line("M-16 5 Q-9 10 0 6 Q9 10 16 5", 0xff29205f, 1.8f)
    };
    private final Part[] smile = {
            fill("M-15 6 Q-7 9 0 6 Q7 9 15 6 Q13 19 0 19 Q-13 19 -15 6Z", 0xff260f3d),
            fill("M-9 16 Q0 10 9 16 Q0 22 -9 16Z", PINK),
            fill("M-13 7 L-7 8 L-10 13Z M13 7 L7 8 L10 13Z", WHITE)
    };
    private final Part[] headphones = {
            line("M-54 -14 C-56 -91 56 -91 54 -14", INK, 11),
            line("M-54 -14 C-56 -91 56 -91 54 -14", LILAC, 5)
    };

    private void eye(Canvas c, int side, AvatarState.Pose p) {
        if (p.eyes() < 0.17f) {
            draw(c, closedEye);
            return;
        }
        c.save();
        c.translate(26, -15);
        c.scale(1, p.eyes());
        oval(c, 0, 0, 14, 15, WHITE);
        c.translate(-1.5f + side * 3 * p.gazeX(), 2.5f * p.gazeY());
        oval(c, 0, 0, 11.5f, 14, 0xff152255);
        oval(c, 0, 2, 10.4f, 11, AQUA);
        oval(c, 0, -2, 8.4f, 11, 0xff111440);
        oval(c, 0, 0, 4, 9, 0xff050725);
        oval(c, -side * 4, -6, 4.2f, 4.2f, WHITE);
        oval(c, side * 4, 6, 1.9f, 1.9f, WHITE);
        c.restore();
    }

    private void face(Canvas c, AvatarState.Pose p) {
        c.save();
        c.translate(0, -p.lift() - p.breath());
        c.rotate(p.tilt(), 0, 3);
        draw(c, crown);
        c.scale(-1, 1);
        draw(c, crown);
        c.scale(-1, 1);
        draw(c, skull);
        for (int side = -1; side <= 1; side += 2) {
            c.save();
            c.scale(side, 1);
            draw(c, cheek);
            eye(c, side, p);
            c.restore();
        }
        c.save();
        c.translate(0, p.jaw() * 2);
        draw(c, muzzle);
        if (p.jaw() > 0.04f) {
            c.translate(0, 6);
            c.scale(p.round() ? 0.46f : 1, p.jaw());
            c.translate(0, -6);
            draw(c, smile);
        }
        c.restore();
        if (p.paused()) {
            draw(c, headphones);
            for (int side = -1; side <= 1; side += 2) {
                oval(c, 52 * side, -13, 12, 19, INK);
                oval(c, 54 * side, -13, 9, 16, 0xff7260db);
                oval(c, 55 * side, -13, 6, 11, 0xffffbe96);
                oval(c, 55 * side, -13, 3, 7, 0xff352077);
            }
        }
        c.restore();
    }

    void draw(Canvas c, int width, int height, AvatarState.Pose p) {
        draw(c, width, height, p, null);
    }

    // The handset follows the wrist in arm coordinates, then its grip compensates for the elbow.
    private void handset(Canvas c, float armAngle, MirrorPlayback.Phone phone) {
        c.translate(6, 32);
        c.rotate(-armAngle + 12 * phone.raised());
        brush.setColor(ICE);
        c.drawRoundRect(-12, -34, 12, 7, 5, 5, brush);
        brush.setColor(INK);
        c.drawRoundRect(-11, -33, 11, 6, 4, 4, brush);
        brush.setColor(0xff553eac);
        c.drawRoundRect(-9, -31, 9, 4, 3, 3, brush);
        oval(c, -5, -26, 3, 3, INK);
        oval(c, -5, -26, 1.6f, 1.6f, AQUA);
        oval(c, 2, -26, 1.3f, 1.3f, WHITE);
        oval(c, 0, -13, 3, 4, LILAC);
        oval(c, 9, -4, 6, 8, BLUE);
        oval(c, 7, -7, 4, 3, ICE);
        oval(c, -10, -4 - 10 * phone.swipe(), 4, 5, AQUA);
    }

    void draw(Canvas c, int width, int height, AvatarState.Pose p, MirrorPlayback.Phone phone) {
        draw(c, width, height, p, phone, false, 0);
    }

    void draw(Canvas c, int width, int height, AvatarState.Pose p, MirrorPlayback.Phone phone, boolean flying, float flap) {
        if (phone != null && !p.paused()) {
            float t = phone.raised();
            p = new AvatarState.Pose(p.breath(), p.eyes(), t, 1.3f * t, p.tilt() + 8 * t,
                    p.lift() - 3 * t, p.wave(), p.laugh(), p.jaw(), p.round(), false);
        } else phone = null;
        float scale = Math.min(width / 250f, height / 232f);
        c.save();
        c.translate(width / 2f, height / 2f + 5 * scale);
        c.scale(scale, scale);
        if (!flying) space(c);
        c.translate(0, -2.4f * p.breath() - 2 * p.laugh());
        for (int side = -1; side <= 1; side += 2) {
            c.save();
            c.scale(side, 1);
            c.rotate(-3 * p.breath() - 8 * p.laugh() + flap, 26, 38);
            draw(c, wing);
            c.restore();
        }
        draw(c, tail);
        draw(c, torso);
        for (int side = -1; side <= 1; side += 2) {
            c.save();
            c.scale(side, 1);
            draw(c, foot);
            float wave = side < 0 ? p.wave() : 0;
            c.translate(32 + 0.035f * wave, 26 - 0.026f * wave);
            boolean holding = side > 0 && phone != null;
            float angle = holding ? -15 - 68 * phone.raised() : -7 - 9 * p.laugh() - wave;
            c.rotate(angle);
            draw(c, arm);
            if (holding) handset(c, angle, phone);
            c.restore();
        }
        face(c, p);
        c.restore();
    }
}
