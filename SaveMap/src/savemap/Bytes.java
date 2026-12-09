package savemap;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/** Little-endian cursor over one package file. */
final class Bytes {
    final byte[] data;
    int pos;

    Bytes(byte[] data) {
        this.data = data;
    }

    int remaining() {
        return data.length - pos;
    }

    int u8() {
        return data[pos++] & 0xFF;
    }

    int u16() {
        int value = u8() | (u8() << 8);
        return value;
    }

    int i32() {
        return u8() | (u8() << 8) | (u8() << 16) | (u8() << 24);
    }

    byte[] take(int count) {
        byte[] out = new byte[count];
        System.arraycopy(data, pos, out, 0, count);
        pos += count;
        return out;
    }

    /**
     * Unreal compact int. Same layout as l2io ByteUtil.compactIntFromBytes.
     * Negative values set the high bit of the first byte.
     */
    int compact() {
        int output = 0;
        boolean signed = false;
        for (int i = 0; i < 5; i++) {
            int x = u8();
            if (i == 0) {
                signed = (x & 0x80) != 0;
                output |= x & 0x3F;
                if ((x & 0x40) == 0) {
                    break;
                }
            } else if (i == 4) {
                output |= (x & 0x1F) << (6 + 3 * 7);
            } else {
                output |= (x & 0x7F) << (6 + (i - 1) * 7);
                if ((x & 0x80) == 0) {
                    break;
                }
            }
        }
        if (!signed) {
            return output;
        }
        return output == 0 ? Integer.MIN_VALUE : -output;
    }

    /**
     * Name string. Positive length is a charset byte string plus a trailing 0.
     * Negative length is UTF-16LE, and the stored count is the byte length negated.
     */
    String text(Charset charset) {
        int len = compact();
        if (len == 0) {
            return "";
        }
        byte[] raw = take(len > 0 ? len : -2 * len);
        int drop = len > 0 ? 1 : 2;
        Charset used = len > 0 && charset != null ? charset : StandardCharsets.UTF_16LE;
        return new String(raw, 0, raw.length - drop, used);
    }

    static void putU16(byte[] out, int at, int value) {
        out[at] = (byte) value;
        out[at + 1] = (byte) (value >> 8);
    }

    static void putI32(byte[] out, int at, int value) {
        out[at] = (byte) value;
        out[at + 1] = (byte) (value >> 8);
        out[at + 2] = (byte) (value >> 16);
        out[at + 3] = (byte) (value >> 24);
    }

    static void copy(byte[] out, int at, byte[] raw) {
        System.arraycopy(raw, 0, out, at, raw.length);
    }
}
