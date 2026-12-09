package com.melocet.legacybridge.netty;

import com.melocet.legacybridge.Conn;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalServerChannel;
import io.netty.util.concurrent.DefaultThreadFactory;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * The bridge's in-memory way into the server's own login. A private Netty LocalServerChannel whose
 * connections get the server's own child handler: the same pipeline a TCP player gets, including
 * ViaVersion's handlers. Nothing outside this JVM can open one of these connections, and Paper
 * treats a LocalChannel as a "memory connection": it never asks one for encryption. (Velocity
 * doesn't need this and opens its backend sockets on the player's event loop, which can't be a local
 * one on Netty 4.2, so there the bridge logs in over loopback TCP instead.)
 */
public final class LocalLink {

    private final ChannelHandler childHandler;
    private final BiConsumer<Channel, InetSocketAddress> setAddress;
    @SuppressWarnings("deprecation") // DefaultEventLoopGroup: the one LocalChannel group that works on Netty 4.1 and 4.2
    private final EventLoopGroup group = new DefaultEventLoopGroup(2, new DefaultThreadFactory("LegacyBridge link", true));
    private final Channel server;
    private final LocalAddress address;

    /**
     * @param childHandler the server's child handler (the ChannelInitializer it gives every TCP connection)
     * @param setAddress   puts the player's real address into the server's own connection object, so
     *                     bans, logs, rate limits and IP forwarding see the player, not "local:..."
     */
    public LocalLink(ChannelHandler childHandler, BiConsumer<Channel, InetSocketAddress> setAddress) throws IOException {
        this.childHandler = childHandler;
        this.setAddress = setAddress;
        ChannelFuture f = new ServerBootstrap()
                .group(group)
                .channelFactory(LinkServer::new)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel ch) {
                        InetSocketAddress player = ch instanceof LinkChild c ? c.player : new InetSocketAddress("127.0.0.1", 0);
                        ch.pipeline().addLast(LocalLink.this.childHandler);
                        // a HAProxy decoder (proxy-protocol servers) would wait for a header that never comes
                        for (String n : new ArrayList<>(ch.pipeline().names())) {
                            ChannelHandler h = ch.pipeline().get(n);
                            if (h != null && h.getClass().getName().contains("HAProxyMessageDecoder")) ch.pipeline().remove(n);
                        }
                        setAddress.accept(ch, player);
                        ch.pipeline().addFirst("legacybridge-address", new ChannelInboundHandlerAdapter() {
                            @Override
                            public void channelActive(ChannelHandlerContext ctx) throws Exception {
                                ctx.fireChannelActive();
                                setAddress.accept(ctx.channel(), player);
                                ctx.pipeline().remove(this);
                            }
                        });
                    }
                })
                .bind(LocalAddress.ANY)
                .syncUninterruptibly();
        if (!f.isSuccess()) throw new IOException("in-memory link failed", f.cause());
        server = f.channel();
        address = (LocalAddress) server.localAddress();
    }

    /** A new connection to the server, which sees it as coming from {@code player}. */
    public Conn connect(InetSocketAddress player) throws IOException {
        String ip = player.getAddress() != null ? player.getAddress().getHostAddress() : player.getHostString();
        ChannelConn conn = new ChannelConn(ip);
        ChannelFuture f = new Bootstrap()
                .group(group)
                .channelFactory(() -> new LinkClient(player))
                .handler(conn)
                .connect(address)
                .awaitUninterruptibly();
        if (!f.isSuccess()) throw new IOException("in-memory connect failed", f.cause());
        return conn;
    }

    public void close() {
        server.close().awaitUninterruptibly();
        group.shutdownGracefully();
    }

    /**
     * The child handler of a server's listening channel: the ChannelInitializer its ServerBootstrap
     * gives every accepted connection. Netty keeps it in the ServerBootstrapAcceptor at the end of
     * the listening channel's pipeline.
     */
    public static ChannelHandler childHandlerOf(Channel listening) throws ReflectiveOperationException {
        for (String n : listening.pipeline().names()) {
            ChannelHandler h = listening.pipeline().get(n);
            if (h == null || !h.getClass().getName().endsWith("ServerBootstrapAcceptor")) continue;
            Field f = h.getClass().getDeclaredField("childHandler");
            f.setAccessible(true);
            return (ChannelHandler) f.get(h);
        }
        throw new NoSuchFieldException("no ServerBootstrapAcceptor in " + listening);
    }

    /** Every field in a class and its superclasses whose type is {@code type}. */
    public static List<Field> fieldsOf(Class<?> cls, Class<?> type) {
        List<Field> out = new ArrayList<>();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass())
            for (Field f : c.getDeclaredFields()) if (type.isAssignableFrom(f.getType())) out.add(f);
        return out;
    }

    /** The bridge's end. */
    static final class LinkClient extends LocalChannel {
        final InetSocketAddress player;
        LinkClient(InetSocketAddress player) { this.player = player; }
    }

    /** The server's end: knows which player the bridge connected for. */
    static final class LinkChild extends LocalChannel {
        final InetSocketAddress player;
        LinkChild(LocalServerChannel parent, LocalChannel peer) {
            super(parent, peer);
            player = peer instanceof LinkClient c ? c.player : new InetSocketAddress("127.0.0.1", 0);
        }
    }

    static final class LinkServer extends LocalServerChannel {
        @Override
        protected LocalChannel newLocalChannel(LocalChannel peer) {
            return new LinkChild(this, peer);
        }
    }
}
