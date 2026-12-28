package io.github.yestermester.simpsons;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;

/**
 * Pictures of the game's own menus, read from the player's copy of the disc. They are not ours: the APK must never
 * contain them, and every caller has to look right without them. The format comes from modkit/src (streams, refpack,
 * textures): an SToc archive of RefPack entries, whose EARS_ITXD chunks are lists of Xbox 360 textures.
 */
final class DiscPictures {
    private static final int HEADER = 2048, MAX_ENTRY = 64 << 20;

    interface Sink { void picture(String name, int width, int height, int[] argb); }

    private DiscPictures() {}

    /** Hands over every picture the filter wants. Anything unexpected in the file ends in an IOException. */
    static void read(File archive, Predicate<String> wanted, Sink sink) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(archive, "r")) {
            byte[] head = new byte[HEADER];
            in.readFully(head);
            ByteBuffer header = ByteBuffer.wrap(head);
            if (header.getInt(0) != 0x53546F63 || header.getInt(4) != 7) throw new IOException("Not an SToc archive");
            int count = head[8] & 0xff, table = header.getInt(16);
            long offset = HEADER;
            for (int i = 0; i < count; i++) {
                int size = header.getInt(table + i * 24 + 8), stored = header.getInt(table + i * 24 + 16);
                if (size < 0 || size > MAX_ENTRY || stored < 0 || stored > in.length() - offset) throw new IOException("Broken archive index");
                byte[] data = new byte[stored];
                in.seek(offset);
                in.readFully(data);
                offset += stored;
                if (stored >= 2 && (data[0] & 0x3e) == 0x10 && (data[1] & 0xff) == 0xfb) data = unpack(data, size);
                chunks(data, wanted, sink);
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException | NegativeArraySizeException error) {
            throw new IOException("Broken picture archive", error);
        }
    }

    private static byte[] unpack(byte[] in, int size) {
        byte[] out = new byte[size];
        int flags = in[0] & 0xff, width = (flags & 0x80) != 0 ? 4 : 3;
        int at = 2 + width * ((flags & 1) != 0 ? 2 : 1), to = 0;
        while (true) {
            int a = in[at++] & 0xff, plain, copy = 0, back = 0;
            if (a < 0x80) {
                int b = in[at++] & 0xff;
                plain = a & 3; copy = (a >> 2 & 7) + 3; back = ((a & 0x60) << 3) + b + 1;
            } else if (a < 0xc0) {
                int b = in[at++] & 0xff, c = in[at++] & 0xff;
                plain = b >> 6; copy = (a & 0x3f) + 4; back = ((b & 0x3f) << 8) + c + 1;
            } else if (a < 0xe0) {
                int b = in[at++] & 0xff, c = in[at++] & 0xff, d = in[at++] & 0xff;
                plain = a & 3; copy = ((a & 12) << 6) + d + 5; back = ((a & 16) << 12) + (b << 8) + c + 1;
            } else {
                plain = a < 0xfc ? ((a & 31) + 1) * 4 : a & 3;
            }
            System.arraycopy(in, at, out, to, plain);
            at += plain;
            to += plain;
            for (int i = 0; i < copy; i++, to++) out[to] = out[to - back];
            if (a >= 0xfc) return out;
        }
    }

    private static void chunks(byte[] data, Predicate<String> wanted, Sink sink) {
        ByteBuffer big = ByteBuffer.wrap(data);
        for (int at = 0; at + 24 <= data.length;) {
            int length = Integer.reverseBytes(big.getInt(at + 4));
            if (length < 0 || length > data.length - at - 12) return;  // not a list of chunks
            if (Integer.reverseBytes(big.getInt(at)) == 0x716) {
                int type = at + 40 + big.getInt(at + 16), body = at + 16 + big.getInt(at + 12);
                if (text(data, type).equals("EARS_ITXD")) dictionary(data, body, wanted, sink);
            }
            at += 12 + length;
        }
    }

    private static String text(byte[] data, int at) {
        int end = at;
        while (data[end] != 0) end++;
        return new String(data, at, end - at, StandardCharsets.ISO_8859_1);
    }

    private static void dictionary(byte[] data, int body, Predicate<String> wanted, Sink sink) {
        ByteBuffer words = ByteBuffer.wrap(data, body, data.length - body).slice();
        int counts = words.getInt(4), list = ((counts >>> 16) + (counts & 0xffff) + 1) * 8 + 8;
        int limit = 1024;
        for (int node = words.getInt(list); node != list && limit-- > 0; node = words.getInt(node)) {
            String name = text(data, body + node + 8);
            if (!wanted.test(name)) continue;
            int raster = words.getInt(node - 8), width = words.getInt(raster + 12), height = words.getInt(raster + 16);
            int pixels = words.getInt(raster + 72);
            int[] fetch = new int[6];
            for (int i = 0; i < 6; i++) fetch[i] = words.getInt(raster + 112 + i * 4);
            int format = fetch[1] & 63;
            if (width <= 0 || height <= 0 || width > 4096 || height > 4096) continue;
            if (format != 6 && format != 18 && format != 19 && format != 20) continue;
            sink.picture(name, width, height, decode(data, body + pixels + (fetch[1] & ~4095), width, height, format,
                    (fetch[0] >>> 22 & 511) * 32, fetch[1] >> 6 & 3, fetch[0] < 0));
        }
    }

    private static int[] decode(byte[] data, int base, int width, int height, int format, int pitch, int endian, boolean tiled) {
        int side = format == 6 ? 1 : 4, bytes = format == 6 ? 4 : format == 18 ? 8 : 16;
        int row = (pitch / side + 31) & ~31, swap = new int[] {0, 1, 3, 2}[endian], log = Integer.numberOfTrailingZeros(bytes);
        int[] out = new int[width * height];
        byte[] block = new byte[16];
        for (int by = 0; by < (height + side - 1) / side; by++) for (int bx = 0; bx < (width + side - 1) / side; bx++) {
            int from = base + (tiled ? tiled(bx, by, row, log) : (by * row + bx) * bytes);
            for (int i = 0; i < bytes; i++) block[i] = data[from + (i ^ swap)];
            if (format == 6) {  // red, green, blue, alpha
                out[by * width + bx] = (block[3] & 0xff) << 24 | (block[0] & 0xff) << 16 | (block[1] & 0xff) << 8 | block[2] & 0xff;
                continue;
            }
            int color = bytes - 8;
            int c0 = little(block, color, 2), c1 = little(block, color + 2, 2), bits = little(block, color + 4, 4);
            int[] colors = {rgb(c0), rgb(c1), 0, 0};
            boolean four = format != 18 || c0 > c1;
            colors[2] = four ? mix(colors[0], colors[1], 2, 1) : mix(colors[0], colors[1], 1, 1);
            colors[3] = four ? mix(colors[0], colors[1], 1, 2) : 0;
            for (int i = 0; i < 16; i++) {
                int x = bx * 4 + (i & 3), y = by * 4 + (i >> 2);
                if (x >= width || y >= height) continue;
                int index = bits >>> 2 * i & 3, argb = colors[index];
                if (format != 18) argb = argb & 0xffffff | alpha(block, format, i) << 24;
                out[y * width + x] = argb;
            }
        }
        return out;
    }

    private static int alpha(byte[] block, int format, int i) {
        if (format == 19) return (block[i >> 1] >> (i & 1) * 4 & 15) * 17;
        int a = block[0] & 0xff, b = block[1] & 0xff;
        long bits = little(block, 2, 3) | (long) little(block, 5, 3) << 24;
        int index = (int) (bits >> 3 * i & 7);
        if (index < 2) return index == 0 ? a : b;
        if (a > b) return ((8 - index) * a + (index - 1) * b) / 7;
        return index == 6 ? 0 : index == 7 ? 255 : ((6 - index) * a + (index - 1) * b) / 5;
    }

    private static int little(byte[] data, int at, int bytes) {
        int value = 0;
        for (int i = 0; i < bytes; i++) value |= (data[at + i] & 0xff) << 8 * i;
        return value;
    }

    private static int rgb(int c) {
        int r = c >> 11, g = c >> 5 & 63, b = c & 31;
        return 0xff000000 | (r << 3 | r >> 2) << 16 | (g << 2 | g >> 4) << 8 | b << 3 | b >> 2;
    }

    private static int mix(int a, int b, int parts, int others) {
        int out = 0xff000000;
        for (int shift = 0; shift < 24; shift += 8) {
            out |= ((a >> shift & 255) * parts + (b >> shift & 255) * others) / (parts + others) << shift;
        }
        return out;
    }

    /** The console's 32x32-block order. */
    private static int tiled(int x, int y, int pitch, int log) {
        int macro = (x >> 5) + (y >> 5) * (pitch >> 5) << log + 7, micro = (x & 7) + ((y & 14) << 2) << log;
        int offset = macro + ((micro & ~15) << 1) + (micro & 15) + ((y & 1) << 4);
        return ((offset & ~511) << 3) + ((y & 16) << 7) + ((offset & 448) << 2) + (((y & 8) >> 2) + (x >> 3) & 3) * 64 + (offset & 63);
    }
}
