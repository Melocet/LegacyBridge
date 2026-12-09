package com.melocet.legacybridge;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/**
 * Byte helpers for both worlds: Netty 1.7.2 packets (VarInt, UTF-8 strings) read from a byte array,
 * and pre-Netty 1.3-1.6 fields (UTF-16 strings with a short length) read straight off a stream.
 */
final class Buf {

    // ---- reading a 1.7.2 packet body ----

    final byte[] data;
    int pos;

    Buf(byte[] data) { this.data = data; }

    int remaining() { return data.length - pos; }

    byte readByte() throws IOException { need(1); return data[pos++]; }
    int readUByte() throws IOException { return readByte() & 0xFF; }
    boolean readBool() throws IOException { return readByte() != 0; }
    short readShort() throws IOException { need(2); short v = (short) (((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF)); pos += 2; return v; }
    int readUShort() throws IOException { return readShort() & 0xFFFF; }
    int readInt() throws IOException { need(4); int v = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16) | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF); pos += 4; return v; }
    long readLong() throws IOException { return ((long) readInt() << 32) | (readInt() & 0xFFFFFFFFL); }
    float readFloat() throws IOException { return Float.intBitsToFloat(readInt()); }
    double readDouble() throws IOException { return Double.longBitsToDouble(readLong()); }

    int readVarInt() throws IOException {
        int v = 0, shift = 0;
        while (true) {
            int b = readUByte();
            v |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return v;
            shift += 7;
            if (shift > 35) throw new IOException("VarInt too long");
        }
    }

    String readString() throws IOException {
        int len = readVarInt();
        need(len);
        String s = new String(data, pos, len, StandardCharsets.UTF_8);
        pos += len;
        return s;
    }

    /** A pre-1.7 string: short length, then UTF-16 chars. */
    String readStr16() throws IOException {
        int n = readShort();
        if (n < 0) throw new IOException("negative string length");
        char[] c = new char[n];
        for (int i = 0; i < n; i++) c[i] = (char) readShort();
        return new String(c);
    }

    byte[] readBytes(int n) throws IOException { need(n); byte[] b = Arrays.copyOfRange(data, pos, pos + n); pos += n; return b; }
    byte[] readRest() { byte[] b = Arrays.copyOfRange(data, pos, data.length); pos = data.length; return b; }

    private void need(int n) throws IOException { if (pos + n > data.length) throw new EOFException("packet too short"); }

    // ---- writing either format ----

    static final class Out {
        final ByteArrayOutputStream b = new ByteArrayOutputStream(64);

        Out byt(int v) { b.write(v); return this; }
        Out bool(boolean v) { b.write(v ? 1 : 0); return this; }
        Out shrt(int v) { b.write(v >>> 8); b.write(v); return this; }
        Out int32(int v) { b.write(v >>> 24); b.write(v >>> 16); b.write(v >>> 8); b.write(v); return this; }
        Out int64(long v) { int32((int) (v >>> 32)); int32((int) v); return this; }
        Out flt(float v) { return int32(Float.floatToIntBits(v)); }
        Out dbl(double v) { return int64(Double.doubleToLongBits(v)); }
        Out bytes(byte[] v) { b.writeBytes(v); return this; }

        Out varInt(int v) {
            while ((v & ~0x7F) != 0) { b.write((v & 0x7F) | 0x80); v >>>= 7; }
            b.write(v);
            return this;
        }

        /** 1.7 string: VarInt byte length + UTF-8. */
        Out str(String s) { byte[] u = s.getBytes(StandardCharsets.UTF_8); varInt(u.length); b.writeBytes(u); return this; }

        /** Pre-Netty string: short char count + UTF-16BE. */
        Out str16(String s) { shrt(s.length()); for (int i = 0; i < s.length(); i++) shrt(s.charAt(i)); return this; }

        byte[] done() { return b.toByteArray(); }
    }

    // ---- reading pre-Netty fields off the client's stream ----

    static String readStr16(DataInputStream in, int max) throws IOException {
        int len = in.readShort();
        if (len < 0 || len > max) throw new IOException("bad string length " + len);
        char[] c = new char[len];
        for (int i = 0; i < len; i++) c[i] = in.readChar();
        return new String(c);
    }

    static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        new DataInputStream(in).readFully(b);
        return b;
    }

    static String uuidDashed(UUID u) { return u.toString(); }
}
