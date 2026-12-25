package net.sunnysmp.proxy.stats;

import java.util.Map;
import javax.management.MXBean;

/**
 * Traffic, compression and connection health on one side of the proxy.
 *
 * <p>Everything except the limits and {@link #getPendingOutboundBytes} counts up from the start of
 * the proxy.</p>
 */
@MXBean
public interface NetworkStatsBean {

  /**
   * Returns the total of every {@link SideStats.Counter}, by its name.
   */
  Map<String, Long> getTotals();

  /**
   * Returns the uncompressed size that the packets in each {@code BySize} bucket stay under.
   */
  long[] getPacketSizeLimits();

  long[] getPacketsInBySize();

  long[] getPacketsOutBySize();

  /**
   * Returns the bytes waiting to be sent, updated once a second.
   */
  long getPendingOutboundBytes();
}
