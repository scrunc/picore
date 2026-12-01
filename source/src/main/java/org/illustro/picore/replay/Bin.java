package org.illustro.picore.replay;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Compact binary primitives for the Spy v2 stream: LEB128 varints, zig-zag signed varints, fixed-point
 * coordinates and length-prefixed UTF-8 strings. One growable buffer per writer — never shared across
 * threads.
 */
public final class Bin {

    private Bin() { }

    /** A reusable, growable output buffer. */
    public static final class Out extends ByteArrayOutputStream {
        public Out(int size) { super(size); }

        public Out u8(int v) { write(v & 0xFF); return this; }

        public Out bool(boolean v) { write(v ? 1 : 0); return this; }

        public Out varint(int v) {
            while ((v & ~0x7F) != 0) { write((v & 0x7F) | 0x80); v >>>= 7; }
            write(v);
            return this;
        }

        public Out varlong(long v) {
            while ((v & ~0x7FL) != 0) { write((int) ((v & 0x7F) | 0x80)); v >>>= 7; }
            write((int) v);
            return this;
        }

        /** Signed varint (zig-zag) — small negatives stay small. */
        public Out svarint(int v) { return varint((v << 1) ^ (v >> 31)); }

        public Out svarlong(long v) { return varlong((v << 1) ^ (v >> 63)); }

        /** A world coordinate at 1/1000 block precision (enough for movement analysis). */
        public Out coord(double v) { return svarlong(Math.round(v * 1000.0)); }

        /** An angle at 1/100 degree precision. */
        public Out angle(float v) { return svarint(Math.round(v * 100f)); }

        public Out f32(float v) { int b = Float.floatToIntBits(v); write(b >>> 24); write(b >>> 16); write(b >>> 8); write(b); return this; }

        public Out str(String s) {
            if (s == null) { varint(0); return this; }
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            varint(b.length + 1);   // 0 = null, n+1 = length n
            write(b, 0, b.length);
            return this;
        }

        public Out bytes(byte[] b) {
            if (b == null) { varint(0); return this; }
            varint(b.length + 1);
            write(b, 0, b.length);
            return this;
        }

        public byte[] array() { return buf; }
    }

    /** Reader over a record payload or a whole segment stream. */
    public static final class In {
        private final DataInputStream in;

        public In(InputStream in) { this.in = in instanceof DataInputStream d ? d : new DataInputStream(in); }

        public int u8() throws IOException { int b = in.read(); if (b < 0) throw new EOFException(); return b; }

        /** Like {@link #u8()} but returns -1 at a clean end of stream (between records). */
        public int u8OrEnd() throws IOException { return in.read(); }

        public boolean bool() throws IOException { return u8() != 0; }

        public int varint() throws IOException {
            int v = 0, shift = 0, b;
            do {
                b = u8();
                v |= (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0 && shift < 35);
            return v;
        }

        public long varlong() throws IOException {
            long v = 0; int shift = 0, b;
            do {
                b = u8();
                v |= (long) (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0 && shift < 70);
            return v;
        }

        public int svarint() throws IOException { int v = varint(); return (v >>> 1) ^ -(v & 1); }

        public long svarlong() throws IOException { long v = varlong(); return (v >>> 1) ^ -(v & 1); }

        public double coord() throws IOException { return svarlong() / 1000.0; }

        public float angle() throws IOException { return svarint() / 100f; }

        public float f32() throws IOException { return in.readFloat(); }

        public String str() throws IOException {
            int n = varint();
            if (n == 0) return null;
            byte[] b = new byte[n - 1];
            in.readFully(b);
            return new String(b, StandardCharsets.UTF_8);
        }

        public byte[] bytes() throws IOException {
            int n = varint();
            if (n == 0) return null;
            byte[] b = new byte[n - 1];
            in.readFully(b);
            return b;
        }

        public void skip(int n) throws IOException { in.skipNBytes(n); }

        public void readFully(byte[] b) throws IOException { in.readFully(b); }
    }
}
