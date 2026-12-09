package savemap.unr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Shared bounds-checked primitives for native export-body readers. */
final class UnrNative {
    private UnrNative() {
    }

    static final class Range {
        final String field;
        final int start;
        final int end;

        Range(String field, int start, int end) {
            this.field = field;
            this.start = start;
            this.end = end;
        }
    }

    /** Return gaps not owned by a sorted, non-overlapping list of native ranges. */
    static List<Range> unknownRanges(List<Range> ranges, int tailAt, int bodySize) {
        List<Range> unknown = new ArrayList<>();
        int cursor = tailAt;
        for (Range range : ranges) {
            if (range.start < cursor || range.end < range.start || range.end > bodySize) {
                throw new IllegalArgumentException("invalid/overlapping native range " + range.field
                        + " " + range.start + ".." + range.end + ", cursor=" + cursor);
            }
            if (range.start > cursor) {
                unknown.add(new Range("UNKNOWN", cursor, range.start));
            }
            cursor = range.end;
        }
        if (cursor < bodySize) {
            unknown.add(new Range("UNKNOWN", cursor, bodySize));
        }
        return unknown;
    }

    static int rangeBytes(List<Range> ranges) {
        int bytes = 0;
        for (Range range : ranges) {
            bytes += range.end - range.start;
        }
        return bytes;
    }

    static final class Cursor {
        private final byte[] data;
        private final int limit;
        int pos;

        Cursor(byte[] data, int pos, int limit) {
            if (pos < 0 || limit < pos || limit > data.length) {
                throw new IllegalArgumentException("invalid cursor " + pos + ".." + limit
                        + " for " + data.length + " bytes");
            }
            this.data = data;
            this.pos = pos;
            this.limit = limit;
        }

        int remaining() {
            return limit - pos;
        }

        int u8() {
            require(1);
            return data[pos++] & 0xFF;
        }

        int i32() {
            return u8() | u8() << 8 | u8() << 16 | u8() << 24;
        }

        byte[] take(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("negative byte count " + count);
            }
            require(count);
            byte[] result = Arrays.copyOfRange(data, pos, pos + count);
            pos += count;
            return result;
        }

        int compact() {
            int output = 0;
            boolean negative = false;
            for (int i = 0; i < 5; i++) {
                int x = u8();
                if (i == 0) {
                    negative = (x & 0x80) != 0;
                    output = x & 0x3F;
                    if ((x & 0x40) == 0) {
                        return negative ? output == 0 ? Integer.MIN_VALUE : -output : output;
                    }
                } else if (i == 4) {
                    output |= (x & 0x1F) << 27;
                    return negative ? output == 0 ? Integer.MIN_VALUE : -output : output;
                } else {
                    output |= (x & 0x7F) << (6 + (i - 1) * 7);
                    if ((x & 0x80) == 0) {
                        return negative ? output == 0 ? Integer.MIN_VALUE : -output : output;
                    }
                }
            }
            throw new IllegalArgumentException("unterminated CompactIndex");
        }

        void requireCount(int count, int minimumElementBytes, int reserveBytes, String field) {
            if (count < 0) {
                throw new IllegalArgumentException(field + ": negative count " + count + " at " + pos);
            }
            if (minimumElementBytes > 0
                    && (long) count * minimumElementBytes > remaining() - (long) reserveBytes) {
                throw new IllegalArgumentException(field + ": count " + count + " exceeds remaining "
                        + remaining() + " with reserve " + reserveBytes + " at " + pos);
            }
        }

        private void require(int count) {
            if (count < 0 || pos < 0 || count > limit - pos) {
                throw new IllegalArgumentException("read past limit at " + pos + ", count=" + count
                        + ", limit=" + limit);
            }
        }
    }
}
