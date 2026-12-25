package net.sunnysmp.proxy.stats;

import javax.management.MXBean;

/**
 * Stats of one worker event loop. Lag and CPU time are totals since the proxy started.
 */
@MXBean
public interface EventLoopStatsBean {

  /**
   * Returns the number of client and backend connections, without listeners.
   */
  int getChannels();

  int getPendingTasks();

  /**
   * Returns the sum of how late each lag check ran.
   */
  long getLagNanos();

  long getLagSamples();

  /**
   * Returns the CPU time of the worker's thread, or -1 if the JVM can't tell.
   */
  long getCpuNanos();

  /**
   * Returns the highest lag since the last call. This is an operation because reading it resets it,
   * and JConsole reads every attribute.
   */
  long takeMaxLagNanos();
}
