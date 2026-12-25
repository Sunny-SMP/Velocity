package net.sunnysmp.proxy.stats;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.ToLongBiFunction;
import java.util.function.ToLongFunction;
import java.util.stream.IntStream;
import net.sunnysmp.proxy.stats.SideStats.Counter;

/**
 * Adds up one side over all workers.
 */
final class NetworkStats implements NetworkStatsBean {

  private final List<SideStats> workers;

  NetworkStats(final List<EventLoopStats> workers, final Side side) {
    this.workers = workers.stream().map(worker -> worker.side(side)).toList();
  }

  @Override
  public Map<String, Long> getTotals() {
    final Map<String, Long> totals = new TreeMap<>();
    for (final Counter counter : Counter.values()) {
      totals.put(counter.name(), sum(worker -> worker.get(counter)));
    }
    return totals;
  }

  @Override
  public long[] getPacketSizeLimits() {
    return IntStream.range(0, SideStats.SIZE_BUCKETS).mapToLong(SideStats::sizeLimit).toArray();
  }

  @Override
  public long[] getPacketsInBySize() {
    return bySize(SideStats::packetsIn);
  }

  @Override
  public long[] getPacketsOutBySize() {
    return bySize(SideStats::packetsOut);
  }

  @Override
  public long getPendingOutboundBytes() {
    return sum(SideStats::pendingOutboundBytes);
  }

  private long[] bySize(final ToLongBiFunction<SideStats, Integer> packets) {
    return IntStream.range(0, SideStats.SIZE_BUCKETS)
        .mapToLong(bucket -> sum(worker -> packets.applyAsLong(worker, bucket)))
        .toArray();
  }

  private long sum(final ToLongFunction<SideStats> value) {
    return workers.stream().mapToLong(value).sum();
  }
}
