package com.melocet.legacybridge.paper;

import com.destroystokyo.paper.event.player.PlayerHandshakeEvent;
import com.melocet.legacybridge.Config;
import com.melocet.legacybridge.Conn;
import com.melocet.legacybridge.Handoff;
import com.melocet.legacybridge.LegacyBridge;
import com.melocet.legacybridge.Platform;
import com.melocet.legacybridge.netty.Gate;
import com.melocet.legacybridge.netty.LocalLink;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.local.LocalChannel;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * LegacyBridge on a plain Paper server (no proxy). The gate goes in through Paper's channel
 * initialize listeners, so old clients on the server port reach the bridge. The bridge logs in to
 * the server over an in-memory LocalChannel that gets the server's own pipeline (ViaVersion
 * included). Paper never asks a LocalChannel ("memory connection") for encryption, which is what
 * lets the bridge's login skip Paper's own Mojang check; every TCP player still gets it. The
 * handshake event then gives that login the player's real UUID, skin and IP, but only when its
 * host carries a valid one-time bridge token.
 */
public final class PaperPlugin extends JavaPlugin implements Listener, Platform {

    /** Joins chests old players place side by side, as their game shows them. */
    private final Chests chests = new Chests();
    /** The server's block shapes around old players, for the bridge. */
    private final Shapes shapes = new Shapes(chests.old);


    private static final Key GATE = Key.key("legacybridge", "gate");

    private volatile LegacyBridge bridge;
    private volatile LocalLink link;
    /** The server's listening channel, seen through the first old client. */
    private volatile Channel listening;
    private boolean gateInstalled;

    @Override
    public void onEnable() {
        LegacyBridge.LOG = getLogger();
        Config config;
        try {
            config = Config.load(getDataFolder().toPath().resolve("config.yml"));
        } catch (IOException e) {
            getLogger().severe("LegacyBridge is off: couldn't read config.yml: " + e);
            return;
        }
        String proxy = proxyMode();
        if (proxy != null) {
            getLogger().warning("LegacyBridge is off: this server is behind a proxy (" + proxy + "). Install LegacyBridge on the proxy instead.");
            return;
        }
        List<String> missing = new ArrayList<>();
        for (String p : List.of("ViaVersion", "ViaBackwards", "ViaRewind")) if (!Bukkit.getPluginManager().isPluginEnabled(p)) missing.add(p);
        if (!missing.isEmpty()) {
            getLogger().severe("==========================================================");
            getLogger().severe(" LegacyBridge is OFF: missing " + String.join(", ", missing) + ".");
            getLogger().severe(" Old clients reach this server as Minecraft 1.7.2, which only");
            getLogger().severe(" ViaVersion + ViaBackwards + ViaRewind can bring up to " + Bukkit.getMinecraftVersion() + ".");
            getLogger().severe(" Install all three, then restart.");
            getLogger().severe("==========================================================");
            return;
        }
        LegacyBridge b = new LegacyBridge(config, this);
        try {
            ChannelInitializeListenerHolder.addListener(GATE, ch -> {
                if (!(ch instanceof LocalChannel) && bridge != null) ch.pipeline().addFirst(Gate.NAME, new Gate(() -> bridge, this::seen));
            });
            gateInstalled = true;
        } catch (Throwable t) {
            getLogger().severe("LegacyBridge is off: couldn't hook the server's connections (" + t + "). This Paper version may not be supported.");
            return;
        }
        bridge = b;
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(chests, this);
        Bukkit.getScheduler().runTaskTimer(this, shapes, 1, 1);
        b.start();
        getLogger().info("Old clients (" + b.versions() + ") can join on the server port");
        new org.bstats.bukkit.Metrics(this, 35977);   // bStats: anonymous usage numbers, off in plugins/bStats/config.yml
    }

    @Override
    public void onDisable() {
        LegacyBridge b = bridge;
        bridge = null;
        if (gateInstalled) try { ChannelInitializeListenerHolder.removeListener(GATE); } catch (Throwable ignored) {}
        if (b != null) b.stop();
        LocalLink l = link;
        link = null;
        if (l != null) l.close();
    }

    private void seen(Channel ch) {
        if (listening == null && ch.parent() != null) listening = ch.parent();
    }

    // ---- logins from the bridge ----

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteractDebug(org.bukkit.event.player.PlayerInteractEntityEvent e) {
        if (LegacyBridge.DEBUG) getLogger().info("[debug] " + e.getPlayer().getName() + " right-clicked " + e.getRightClicked().getType() + " with " + e.getHand() + (e.isCancelled() ? " (cancelled)" : ""));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onHandshake(PlayerHandshakeEvent e) {
        LegacyBridge b = bridge;
        String raw = e.getOriginalHandshake();
        if (b == null || !Handoff.marked(raw)) return;
        Handoff.Ticket t = b.handoff().claim(raw);
        if (t == null) {
            e.failMessage(net.kyori.adventure.text.Component.text("Invalid bridge login"));
            e.setFailed(true);
            e.setCancelled(false);
            return;
        }
        e.setServerHostname(Handoff.cleanHost(raw));
        e.setSocketAddressHostname(t.ip());
        e.setUniqueId(t.uuid());
        chests.old.add(t.uuid());
        e.setPropertiesJson(t.propertiesJson());
        e.setCancelled(false);
    }

    // ---- Platform ----

    @Override
    public boolean onlineMode() {
        return Bukkit.getOnlineMode();
    }

    @Override
    public double[][] serverBoxes(String player, int x, int y, int z) {
        return shapes.at(player, x, y, z);
    }

    @Override
    public Conn connect(InetSocketAddress player) throws IOException {
        LocalLink l = link;
        if (l == null) {
            synchronized (this) {
                l = link;
                if (l == null) {
                    try {
                        Channel ch = listening != null ? listening : findListening();
                        link = l = new LocalLink(LocalLink.childHandlerOf(ch), PaperPlugin::setRemoteAddress);
                    } catch (ReflectiveOperationException e) {
                        throw new IOException("can't reach the server's connection handler", e);
                    }
                }
            }
        }
        return l.connect(player);
    }

    /** Paper's Connection keeps the address in a public field it copies from the channel when it becomes active. */
    private static void setRemoteAddress(Channel ch, InetSocketAddress player) {
        Object conn = ch.pipeline().get("packet_handler");
        if (conn == null) return;
        try {
            for (Field f : LocalLink.fieldsOf(conn.getClass(), SocketAddress.class)) {
                if (!f.getName().equals("address")) continue;
                f.setAccessible(true);
                f.set(conn, player);
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            LegacyBridge.LOG.warning("Couldn't give the server the player's address: " + e);
        }
    }

    /** For the extra port before any old client came through the gate: the server's listening channel. */
    private static Channel findListening() throws ReflectiveOperationException {
        Object craft = Bukkit.getServer();
        Object mc = craft.getClass().getMethod("getServer").invoke(craft);
        Object listener = mc.getClass().getMethod("getConnection").invoke(mc);
        for (Field f : LocalLink.fieldsOf(listener.getClass(), List.class)) {
            f.setAccessible(true);
            for (Object o : (List<?>) f.get(listener)) if (o instanceof ChannelFuture cf) return cf.channel();
        }
        throw new NoSuchFieldException("no listening channel");
    }

    /** Non-null when Paper is set up behind BungeeCord or Velocity. */
    private static String proxyMode() {
        try {
            Class<?> gc = Class.forName("io.papermc.paper.configuration.GlobalConfiguration");
            Method get = gc.getMethod("get");
            Object cfg = get.invoke(null);
            Object proxies = cfg.getClass().getField("proxies").get(cfg);
            Object velocity = proxies.getClass().getField("velocity").get(proxies);
            if (velocity.getClass().getField("enabled").getBoolean(velocity)) return "proxies.velocity.enabled in paper-global.yml";
            Object bungee = proxies.getClass().getField("bungeeCord").get(proxies);
            for (Field f : bungee.getClass().getFields()) if (f.getName().equals("enabled") && f.getBoolean(bungee)) return "proxies.bungee-cord.enabled in paper-global.yml";
        } catch (ReflectiveOperationException | RuntimeException e) {
            LegacyBridge.LOG.warning("Couldn't read the proxy settings from paper-global.yml (" + e + "); assuming no proxy.");
        }
        return null;
    }
}
