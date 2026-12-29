package net.skynes.neronos.lanmcp;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;

final class LanCode {
    static final int SIZE = 720;

    static String payload(String code) {
        return "neronos-mcp:v1:" + code.replace('\n', ':');
    }

    static int[] pixels(String code) throws WriterException {
        var matrix = new QRCodeWriter().encode(payload(code), BarcodeFormat.QR_CODE, SIZE, SIZE);
        var pixels = new int[SIZE * SIZE];
        for (int row = 0; row < SIZE; row++) {
            for (int column = 0; column < SIZE; column++) {
                pixels[row * SIZE + column] = matrix.get(column, row) ? 0xff000000 : 0xffffffff;
            }
        }
        return pixels;
    }
}
