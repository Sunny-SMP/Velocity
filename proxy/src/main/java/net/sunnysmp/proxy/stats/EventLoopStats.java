package net.sunnysmp.proxy.stats;

import io.netty.channel.EventLoop;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Measures one worker event loop.
 */
final class EventLoopStats implements EventLoopStatsBean {

  private static final ThreadMXBean threads = ManagementFactory.getThreadMXBean();

  private static final long LAG_CHECK_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

  private final EventLoop loop;
  private final SideStats client = new SideStats();
  private final SideStats backend = new SideStats();

  // Only written by the event loop.
  private volatile long lagNanos;
  private volatile long lagSamples;
  private volatile long nextLagCheck;
  private final AtomicLong maxLagNanos = new AtomicLong();

  EventLoopStats(final EventLoop loop) {
    this.loop = loop;
  }

  void start() {
    nextLagCheck = System.nanoTime() + LAG_CHECK_NANOS;
    loop.scheduleWithFixedDelay(this::checkLag, LAG_CHECK_NANOS, LAG_CHECK_NANOS, TimeUnit.NANOSECONDS);
  }

  SideStats side(final Side side) {
    return side == Side.CLIENT ? client : backend;
  }

  private void checkLag() {
    final long lag = overdueNanos();
    lagNanos += lag;
    lagSamples++;
    maxLagNanos.accumulateAndGet(lag, Math::max);

    if (lagSamples % 10 == 0) {
      client.updatePendingOutboundBytes();
      backend.updatePendingOutboundBytes();
    }
    nextLagCheck = System.nanoTime() + LAG_CHECK_NANOS;
  }

  private long overdueNanos() {
    return Math.max(0, System.nanoTime() - nextLagCheck);
  }

  @Override
  public int getChannels() {
    return client.channelCount() + backend.channelCount();
  }

  @Override
  public int getPendingTasks() {
    return loop instanceof SingleThreadEventExecutor executor ? executor.pendingTasks() : 0;
  }

  @Override
  public long getLagNanos() {
    return lagNanos;
  }

  @Override
  public long getLagSamples() {
    return lagSamples;
  }

  @Override
  public long getCpuNanos() {
    if (!threads.isThreadCpuTimeSupported() || !(loop instanceof SingleThreadEventExecutor executor)) {
      return -1;
    }
    return threads.getThreadCpuTime(executor.threadProperties().id());
  }

  @Override
  public long takeMaxLagNanos() {
    // The overdue time covers a worker that is still stuck.
    return Math.max(maxLagNanos.getAndSet(0), overdueNanos());
  }
}
