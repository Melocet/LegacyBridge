package com.melocet.legacybridge.velocity;

import com.google.inject.Inject;
import com.melocet.legacybridge.Config;
import com.melocet.legacybridge.Conn;
import com.melocet.legacybridge.Handoff;
import com.melocet.legacybridge.LegacyBridge;
import com.melocet.legacybridge.Platform;
import com.melocet.legacybridge.SocketConn;
import com.melocet.legacybridge.netty.Gate;
import com.melocet.legacybridge.netty.LocalLink;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.util.GameProfile;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.socket.SocketChannel;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LegacyBridge on Velocity. The gate goes in front of the proxy's own channel initializer, so old
 * clients on the proxy port reach the bridge. The bridge logs in to the proxy over loopback TCP; the
 * same initializer spots that socket by its local port (which no other process can hold at the same
 * time) and gives the proxy the player's real address. The pre-login and profile events then let a
 * login with a valid one-time bridge token skip the proxy's own Mojang check (the bridge already
 * checked) and give it the player's real UUID and skin.
 */
public final class VelocityPlugin implements Platform {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDir;
    private volatile LegacyBridge bridge;
    /** The bridge's own sockets to the proxy, by their local address, and the player each is for. */
    private final Map<InetSocketAddress, InetSocketAddress> ours = new ConcurrentHashMap<>();

    @Inject
    public VelocityPlugin(ProxyServer proxy, Logger logger, @DataDirectory Path dataDir) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDir = dataDir;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent e) {
        // Velocity sends java.util.logging to its own log
        LegacyBridge.LOG = java.util.logging.Logger.getLogger(logger.getName());
        Config config;
        try {
            config = Config.load(dataDir.resolve("config.yml"));
        } catch (IOException ex) {
            logger.error("LegacyBridge is off: couldn't read config.yml: {}", ex.toString());
            return;
        }
        List<String> missing = new ArrayList<>();
        for (String id : List.of("viaversion", "viabackwards", "viarewind")) if (proxy.getPluginManager().getPlugin(id).isEmpty()) missing.add(id);
        if (!missing.isEmpty()) {
            logger.error("==========================================================");
            logger.error(" LegacyBridge is OFF: missing on this proxy: {}.", String.join(", ", missing));
            logger.error(" Old clients reach the proxy as Minecraft 1.7.2. Velocity can only");
            logger.error(" take that to the backends with ViaVersion, ViaBackwards and");
            logger.error(" ViaRewind on the proxy itself. Install all three here, then restart.");
            logger.error("==========================================================");
            return;
        }
        LegacyBridge b = new LegacyBridge(config, this);
        if (!installGate()) return;
        bridge = b;
        b.start();
        logger.info("Old clients ({}) can join on the proxy port", b.versions());
    }

    // ---- logins from the bridge ----

    @Subscribe(priority = Short.MAX_VALUE)
    public void onPreLogin(PreLoginEvent e) {
        LegacyBridge b = bridge;
        String raw = e.getConnection().getRawVirtualHost().orElse(null);
        if (b == null || !Handoff.marked(raw)) return;
        Handoff.Ticket t = b.handoff().peek(raw);
        if (t == null || !t.name().equalsIgnoreCase(e.getUsername())) {
            e.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("Invalid bridge login")));
            return;
        }
        // the bridge already checked this player with Mojang
        e.setResult(PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public void onProfile(GameProfileRequestEvent e) {
        LegacyBridge b = bridge;
        String raw = e.getConnection().getRawVirtualHost().orElse(null);
        if (b == null || !Handoff.marked(raw)) return;
        Handoff.Ticket t = b.handoff().claim(raw);
        if (t == null || !t.name().equalsIgnoreCase(e.getUsername())) return;
        List<GameProfile.Property> props = t.skinValue().isEmpty() ? List.of()
                : List.of(new GameProfile.Property("textures", t.skinValue(), t.skinSignature()));
        e.setGameProfile(new GameProfile(t.uuid(), t.name(), props));
    }

    // ---- Platform ----

    @Override
    public boolean onlineMode() {
        return proxy.getConfiguration().isOnlineMode();
    }

    @Override
    public Conn connect(InetSocketAddress player) throws IOException {
        InetSocketAddress bound = proxy.getBoundAddress();
        InetAddress host = bound.getAddress() == null || bound.getAddress().isAnyLocalAddress() ? InetAddress.getLoopbackAddress() : bound.getAddress();
        Socket s = new Socket();
        InetSocketAddress local = null;
        try {
            s.bind(new InetSocketAddress(host, 0));
            local = (InetSocketAddress) s.getLocalSocketAddress();
            ours.put(local, player);
            s.connect(new InetSocketAddress(host, bound.getPort()), 5000);
            return new SocketConn(s);
        } catch (IOException ex) {
            if (local != null) ours.remove(local);
            try { s.close(); } catch (IOException ignored) {}
            throw ex;
        }
    }

    /** Velocity's MinecraftConnection reads the address from the channel once, into a private field. */
    private static void setRemoteAddress(Channel ch, InetSocketAddress player) {
        Object mc = ch.pipeline().get("handler");
        if (mc == null) return;
        try {
            for (Field f : LocalLink.fieldsOf(mc.getClass(), SocketAddress.class)) {
                if (!f.getName().equals("remoteAddress")) continue;
                f.setAccessible(true);
                f.set(mc, player);
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LegacyBridge.LOG.warning("Couldn't give the proxy the player's address: " + ex);
        }
    }

    // ---- the gate ----

    @SuppressWarnings("unchecked")
    private boolean installGate() {
        try {
            Field cmField = proxy.getClass().getDeclaredField("cm");
            cmField.setAccessible(true);
            Object cm = cmField.get(proxy);
            Object holder = cm.getClass().getField("serverChannelInitializer").get(cm);
            ChannelInitializer<Channel> original = (ChannelInitializer<Channel>) holder.getClass().getMethod("get").invoke(holder);
            Method init = ChannelInitializer.class.getDeclaredMethod("initChannel", Channel.class);
            init.setAccessible(true);
            ChannelInitializer<Channel> wrapped = new ChannelInitializer<>() {
                @Override
                protected void initChannel(Channel ch) throws Exception {
                    init.invoke(original, ch);
                    if (!(ch instanceof SocketChannel)) return;
                    InetSocketAddress player = ch.remoteAddress() instanceof InetSocketAddress ra ? ours.remove(ra) : null;
                    if (player != null) {
                        // the bridge's own login: no HAProxy header comes on it, and the proxy should see the player
                        for (String n : new ArrayList<>(ch.pipeline().names())) {
                            ChannelHandler h = ch.pipeline().get(n);
                            if (h != null && h.getClass().getName().contains("HAProxyMessageDecoder")) ch.pipeline().remove(n);
                        }
                        setRemoteAddress(ch, player);
                        return;
                    }
                    if (bridge != null) ch.pipeline().addFirst(Gate.NAME, new Gate(() -> bridge, c -> {}));
                }
            };
            holder.getClass().getMethod("set", ChannelInitializer.class).invoke(holder, wrapped);
            return true;
        } catch (Exception ex) {
            logger.error("LegacyBridge is off: couldn't hook the proxy's connections ({}). This Velocity version may not be supported.", ex.toString());
            return false;
        }
    }
}
