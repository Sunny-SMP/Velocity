package net.sunnysmp.proxy.stats;

import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.EventExecutor;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import javax.management.MBeanServer;
import javax.management.ObjectName;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Collects network, compression and event loop stats and registers them as MBeans.
 *
 * <p>Firefly's {@code NetworkStatsAppender} looks the MBeans and their attributes up by name, so
 * rename them in both places.</p>
 */
public final class ProxyStats {

  private static final Logger logger = LogManager.getLogger(ProxyStats.class);

  private static final AttributeKey<SideStats> SIDE_STATS =
      AttributeKey.valueOf(ProxyStats.class, "side-stats");

  private static volatile Map<EventLoop, EventLoopStats> workers = Map.of();

  private ProxyStats() {
    throw new AssertionError();
  }

  /**
   * Starts collecting. Failures are logged and never thrown, because the proxy works without stats.
   */
  public static void start(final EventLoopGroup workerGroup) {
    try {
      start(workerGroup, ManagementFactory.getPlatformMBeanServer());
    } catch (final Exception e) {
      logger.error("Unable to start the proxy stats", e);
    }
  }

  static void start(final EventLoopGroup workerGroup, final MBeanServer server) {
    final Map<EventLoop, EventLoopStats> byLoop = new IdentityHashMap<>();
    final List<EventLoopStats> all = new ArrayList<>();
    for (final EventExecutor executor : workerGroup) {
      final EventLoopStats stats = new EventLoopStats((EventLoop) executor);
      byLoop.put((EventLoop) executor, stats);
      all.add(stats);
    }
    workers = byLoop;

    for (int i = 0; i < all.size(); i++) {
      all.get(i).start();
      register(server, all.get(i), "type=EventLoopStats,worker=" + i);
    }
    register(server, new NetworkStats(all, Side.CLIENT), "type=NetworkStats,side=client");
    register(server, new NetworkStats(all, Side.BACKEND), "type=NetworkStats,side=backend");
    register(server, new Natives(), "type=Natives");
  }

  private static void register(final MBeanServer server, final Object bean, final String keys) {
    try {
      server.registerMBean(bean, new ObjectName("net.sunnysmp.proxy:" + keys));
    } catch (final Exception e) {
      logger.error("Unable to register the {} MBean", keys, e);
    }
  }

  /**
   * Sets the side of a channel. Call this on its event loop, before adding the Minecraft handlers.
   */
  public static void attach(final Channel channel, final Side side) {
    final EventLoopStats worker = workers.get(channel.eventLoop());
    if (worker != null) {
      final SideStats stats = worker.side(side);
      channel.attr(SIDE_STATS).set(stats);
      stats.track(channel);
    }
  }

  /**
   * Returns the stats to record a channel's traffic in. For a channel that isn't on one of our
   * workers, these are stats that no MBean reads.
   */
  public static SideStats of(final Channel channel) {
    final Attribute<SideStats> attribute = channel.attr(SIDE_STATS);
    SideStats stats = attribute.get();
    if (stats == null) {
      stats = new SideStats();
      attribute.set(stats);
    }
    return stats;
  }
}
