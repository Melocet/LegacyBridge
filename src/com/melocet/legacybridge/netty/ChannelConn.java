package com.melocet.legacybridge.netty;

import com.melocet.legacybridge.Conn;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A Netty channel as blocking streams, for the bridge's threads. Bytes the channel reads queue up
 * here (the channel stops reading while more than 1 MB waits); writes go straight to the channel
 * and wait while it is not writable.
 */
public final class ChannelConn extends ChannelInboundHandlerAdapter implements Conn {

    private static final byte[] EOF = new byte[0];
    private static final int HIGH = 1 << 20, LOW = 256 << 10;

    private final String ip;
    private final int port;
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final Object writable = new Object();
    private volatile Channel channel;
    private volatile int timeout;

    private final InputStream in = new In();
    private final OutputStream out = new Out();

    public ChannelConn(String ip) {
        this.ip = ip;
        this.port = 0;
    }

    /** For a channel that is already active (the gate): bytes read so far go first. */
    public ChannelConn(Channel channel, String ip, int port) {
        this.ip = ip;
        this.port = port;
        this.channel = channel;
    }

    /** Bytes the channel read before this handler took over. */
    public void offer(ByteBuf b) {
        byte[] bytes = new byte[b.readableBytes()];
        b.readBytes(bytes);
        if (bytes.length > 0) { queue.add(bytes); queued.addAndGet(bytes.length); }
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        channel = ctx.channel();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof ByteBuf b)) { io.netty.util.ReferenceCountUtil.release(msg); return; }
        try {
            offer(b);
        } finally {
            b.release();
        }
        if (queued.get() > HIGH) ctx.channel().config().setAutoRead(false);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        queue.add(EOF);
        synchronized (writable) { writable.notifyAll(); }
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        synchronized (writable) { writable.notifyAll(); }
        ctx.fireChannelWritabilityChanged();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        ctx.close();
    }

    @Override public InputStream in() { return in; }
    @Override public OutputStream out() { return out; }
    @Override public String ip() { return ip; }
    @Override public int port() { return port; }
    @Override public void readTimeout(int millis) { timeout = millis; }

    @Override
    public void close() {
        Channel c = channel;
        if (c != null) c.close();
        queue.add(EOF);
    }

    private final class In extends InputStream {
        private byte[] cur;
        private int pos;
        private boolean eof;

        /** Makes sure cur has bytes; false at the end of the stream. */
        private boolean fill() throws IOException {
            if (eof) return false;
            if (cur != null && pos < cur.length) return true;
            byte[] next;
            try {
                int t = timeout;
                next = t > 0 ? queue.poll(t, TimeUnit.MILLISECONDS) : queue.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
            if (next == null) throw new SocketTimeoutException("read timed out");
            if (next == EOF) { eof = true; queue.add(EOF); return false; }
            cur = next;
            pos = 0;
            if (queued.addAndGet(-next.length) < LOW) {
                Channel c = channel;
                if (c != null && !c.config().isAutoRead()) c.config().setAutoRead(true);
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            if (!fill()) return -1;
            return cur[pos++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (!fill()) return -1;
            int n = Math.min(len, cur.length - pos);
            System.arraycopy(cur, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public int available() {
            return cur == null ? 0 : cur.length - pos;
        }
    }

    private final class Out extends OutputStream {
        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            Channel c = channel;
            if (c == null || !c.isActive()) throw new IOException("connection closed");
            if (!c.isWritable()) {
                synchronized (writable) {
                    long until = System.currentTimeMillis() + 30_000;
                    while (c.isActive() && !c.isWritable()) {
                        long left = until - System.currentTimeMillis();
                        if (left <= 0) throw new IOException("write timed out");
                        try { writable.wait(Math.min(left, 500)); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new InterruptedIOException(); }
                    }
                }
                if (!c.isActive()) throw new IOException("connection closed");
            }
            c.write(Unpooled.copiedBuffer(b, off, len), c.voidPromise());
        }

        @Override
        public void flush() {
            Channel c = channel;
            if (c != null) c.flush();
        }
    }
}
