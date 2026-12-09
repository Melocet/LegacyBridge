package com.melocet.legacybridge.netty;

import com.melocet.legacybridge.LegacyBridge;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Sits at the very front of every new connection on the server port and looks at its first bytes.
 * A pre-1.7 client starts with 0x02 (login) or 0xFE (server list ping); every 1.7+ client starts with
 * a VarInt packet length. Old clients get the server's own handlers removed and go to the bridge;
 * anything else is left alone and the gate steps out of the way.
 */
public final class Gate extends ChannelInboundHandlerAdapter {

    public static final String NAME = "legacybridge-gate";

    private final Supplier<LegacyBridge> bridge;
    private final Consumer<Channel> seen;

    /**
     * @param bridge the running bridge, or null while it is off (then the gate lets everything through)
     * @param seen   told about each old client's channel before it is taken over (the platform keeps its parent)
     */
    public Gate(Supplier<LegacyBridge> bridge, Consumer<Channel> seen) {
        this.bridge = bridge;
        this.seen = seen;
    }

    /**
     * Whether these first bytes are an old client. 0x02 is always one: a 1.7+ handshake is never
     * 2 bytes long. 0xFE is a ping from 1.3 and older alone, "FE 01" from 1.4/1.5 and "FE 01 FA" from
     * 1.6; a 1.7+ handshake of exactly 254 bytes also starts "FE 01" but goes on with 00 (its packet id).
     */
    static boolean legacy(ByteBuf b) {
        int n = b.readableBytes(), i = b.readerIndex();
        if (n == 0) return false;
        int first = b.getUnsignedByte(i);
        if (first == 0x02) return true;
        if (first != 0xFE) return false;
        if (n == 1) return true;
        if (b.getUnsignedByte(i + 1) != 0x01) return false;
        return n == 2 || b.getUnsignedByte(i + 2) == 0xFA;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        LegacyBridge lb = bridge.get();
        if (lb == null || !(msg instanceof ByteBuf b) || !legacy(b)) {
            ctx.pipeline().remove(this);
            ctx.fireChannelRead(msg);
            return;
        }
        Channel ch = ctx.channel();
        seen.accept(ch);
        // the server must not see this connection any more
        List<String> names = new ArrayList<>(ch.pipeline().names());
        for (String n : names) {
            if (n.equals(NAME) || ch.pipeline().get(n) == null) continue;
            try { ch.pipeline().remove(n); } catch (Exception ignored) {}
        }
        SocketAddress a = ch.remoteAddress();
        String ip = a instanceof InetSocketAddress ia && ia.getAddress() != null ? ia.getAddress().getHostAddress() : "127.0.0.1";
        ChannelConn conn = new ChannelConn(ch, ip, a instanceof InetSocketAddress ia ? ia.getPort() : 0);
        try {
            conn.offer(b);
        } finally {
            b.release();
        }
        ctx.pipeline().replace(this, "legacybridge", conn);
        if (!ch.config().isAutoRead()) ch.config().setAutoRead(true);
        lb.accept(conn);
    }

    /** An old-format kick (0xFF + UTF-16 string), for when the bridge can't take the client. */
    public static ByteBuf kick(String reason) {
        ByteBuf k = Unpooled.buffer(3 + reason.length() * 2).writeByte(0xFF).writeShort(reason.length());
        for (char c : reason.toCharArray()) k.writeChar(c);
        return k;
    }
}
