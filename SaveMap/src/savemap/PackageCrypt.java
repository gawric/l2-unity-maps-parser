package savemap;

import java.nio.charset.StandardCharsets;

/**
 * Lineage wraps the package in 28 bytes of UTF-16 text "Lineage2Ver###"
 * and XORs every following byte.
 * Ver111 uses the constant key 0xAC. Ver121 uses the sum of the file name.
 * The Java model is the decoded package. The writer puts the wrapper back
 * so the High Elf client can open the file.
 */
public final class PackageCrypt {
    public String header;
    public int version;
    public int xorKey;

    private PackageCrypt() {
    }

    public static PackageCrypt open(byte[] file, String fileName) {
        PackageCrypt crypt = new PackageCrypt();
        if (file.length >= 28) {
            String text = new String(file, 0, 28, StandardCharsets.UTF_16LE);
            if (text.startsWith("Lineage2Ver")) {
                crypt.header = text;
                crypt.version = Integer.parseInt(text.substring(11));
                crypt.xorKey = key(crypt.version, fileName);
                return crypt;
            }
        }
        crypt.header = "";
        crypt.version = 0;
        crypt.xorKey = 0;
        return crypt;
    }

    public byte[] decode(byte[] file) {
        if (version == 0) {
            return file;
        }
        byte[] out = new byte[file.length - 28];
        int mask = xorKey & 0xFF;
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) (file[i + 28] ^ mask);
        }
        return out;
    }

    public byte[] encode(byte[] decoded) {
        if (version == 0) {
            return decoded;
        }
        byte[] headerBytes = header.getBytes(StandardCharsets.UTF_16LE);
        if (headerBytes.length != 28) {
            throw new IllegalStateException("crypt header must be 28 bytes, got " + headerBytes.length);
        }
        byte[] out = new byte[28 + decoded.length];
        System.arraycopy(headerBytes, 0, out, 0, 28);
        int mask = xorKey & 0xFF;
        for (int i = 0; i < decoded.length; i++) {
            out[28 + i] = (byte) (decoded[i] ^ mask);
        }
        return out;
    }

    private static int key(int version, String fileName) {
        if (version == 111) {
            return 0xAC;
        }
        if (version == 121) {
            int sum = 0;
            String lower = fileName.toLowerCase();
            for (int i = 0; i < lower.length(); i++) {
                sum += lower.charAt(i);
            }
            return sum & 0xFF;
        }
        throw new IllegalArgumentException("crypt Lineage2Ver" + version + " is not supported");
    }
}
