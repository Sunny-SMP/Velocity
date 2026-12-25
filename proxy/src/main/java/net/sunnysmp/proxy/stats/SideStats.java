package net.sunnysmp.proxy.stats;

import com.velocitypowered.proxy.protocol.netty.MinecraftDecoder;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.handler.codec.DecoderException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Totals for one side of the proxy on one worker event loop.
 *
 * <p>Only that event loop may record, which is why {@link #add} doesn't need an atomic add. Any
 * thread may read.</p>
 */
public final class SideStats {

  /**
   * "In" is what the proxy receives. Bytes are Minecraft frames without TCP/IP overhead.
   *
   * <p>Only one in 16 deflates and inflates is timed, so the time for all of them is
   * {@code SAMPLED_NANOS / SAMPLES * PACKETS}. Skipped packets were under the compression threshold.
   * Crumple compresses the {@code NOT_SMALLER} ones twice, because its first buffer is too small.</p>
   */
  enum Counter {
    BYTES_IN, UNCOMPRESSED_BYTES_IN, BYTES_OUT, UNCOMPRESSED_BYTES_OUT, FLUSHES,
    DEFLATE_PACKETS, DEFLATE_UNCOMPRESSED_BYTES, DEFLATE_COMPRESSED_BYTES, DEFLATE_SKIPPED,
    DEFLATE_NOT_SMALLER, DEFLATE_SAMPLED_NANOS, DEFLATE_SAMPLES,
    INFLATE_PACKETS, INFLATE_UNCOMPRESSED_BYTES, INFLATE_COMPRESSED_BYTES, INFLATE_SKIPPED,
    INFLATE_SAMPLED_NANOS, INFLATE_SAMPLES,
    UNWRITABLE_EVENTS, PACKET_LIMITER_KICKS, DECODE_ERRORS
  }

  static final int SIZE_BUCKETS = sizeBucket(Integer.MAX_VALUE) + 1;

  // The counters come first, then the packets per size. No packet is big enough for the last buckets,
  // and that gap keeps two workers from writing to the same cache line.
  private static final int PACKETS_IN = Counter.values().length;
  private static final int PACKETS_OUT = PACKETS_IN + SIZE_BUCKETS;
  private static final int SAMPLE_RATE = 16;
  private static final long NOT_SAMPLED = Long.MIN_VALUE;

  private final AtomicLongArray counters = new AtomicLongArray(PACKETS_OUT + SIZE_BUCKETS);

  // Only the event loop touches the set. Other threads read the two fields below it.
  private final Set<Channel> channels = new HashSet<>();
  private volatile int channelCount;
  private volatile long pendingOutboundBytes;

  /**
   * Records an accepted packet. {@code wireBytes} is the whole frame.
   */
  public void packetIn(final int uncompressedBytes, final int wireBytes) {
    add(PACKETS_IN + sizeBucket(uncompressedBytes), 1);
    add(Counter.BYTES_IN, wireBytes);
    add(Counter.UNCOMPRESSED_BYTES_IN, uncompressedBytes);
  }

  /**
   * Records an encoded packet. {@code wireBytes} is the whole frame.
   */
  public void packetOut(final int uncompressedBytes, final int wireBytes) {
    add(PACKETS_OUT + sizeBucket(uncompressedBytes), 1);
    add(Counter.BYTES_OUT, wireBytes);
    add(Counter.UNCOMPRESSED_BYTES_OUT, uncompressedBytes);
  }

  public void flushed() {
    add(Counter.FLUSHES, 1);
  }

  /**
   * Returns the start time to pass to {@link #deflated}.
   */
  public long beforeDeflate() {
    return sampleStart(Counter.DEFLATE_PACKETS);
  }

  /**
   * Records a deflated packet. Call this right after the deflate.
   */
  public void deflated(final long start, final int uncompressedBytes, final int compressedBytes) {
    if (start != NOT_SAMPLED) {
      add(Counter.DEFLATE_SAMPLED_NANOS, System.nanoTime() - start);
      add(Counter.DEFLATE_SAMPLES, 1);
    }
    add(Counter.DEFLATE_PACKETS, 1);
    add(Counter.DEFLATE_UNCOMPRESSED_BYTES, uncompressedBytes);
    add(Counter.DEFLATE_COMPRESSED_BYTES, compressedBytes);
    if (compressedBytes >= uncompressedBytes) {
      add(Counter.DEFLATE_NOT_SMALLER, 1);
    }
  }

  public void deflateSkipped() {
    add(Counter.DEFLATE_SKIPPED, 1);
  }

  /**
   * Returns the start time to pass to {@link #inflated}.
   */
  public long beforeInflate() {
    return sampleStart(Counter.INFLATE_PACKETS);
  }

  /**
   * Records an inflated packet. Call this right after the inflate.
   */
  public void inflated(final long start, final int uncompressedBytes, final int compressedBytes) {
    if (start != NOT_SAMPLED) {
      add(Counter.INFLATE_SAMPLED_NANOS, System.nanoTime() - start);
      add(Counter.INFLATE_SAMPLES, 1);
    }
    add(Counter.INFLATE_PACKETS, 1);
    add(Counter.INFLATE_UNCOMPRESSED_BYTES, uncompressedBytes);
    add(Counter.INFLATE_COMPRESSED_BYTES, compressedBytes);
  }

  public void inflateSkipped() {
    add(Counter.INFLATE_SKIPPED, 1);
  }

  public void becameUnwritable() {
    add(Counter.UNWRITABLE_EVENTS, 1);
  }

  /**
   * Records a limiter kick or decode error. Ignores other exceptions.
   */
  public void exceptionCaught(final Throwable cause) {
    if (cause instanceof PacketLimitExceededException) {
      add(Counter.PACKET_LIMITER_KICKS, 1);
    } else if (cause instanceof DecoderException || cause == MinecraftDecoder.DECODE_FAILED) {
      add(Counter.DECODE_ERRORS, 1);
    }
  }

  void track(final Channel channel) {
    channels.add(channel);
    channelCount = channels.size();
    channel.closeFuture().addListener(future -> {
      channels.remove(channel);
      channelCount = channels.size();
    });
  }

  void updatePendingOutboundBytes() {
    long total = 0;
    for (final Channel channel : channels) {
      final ChannelOutboundBuffer buffer = channel.unsafe().outboundBuffer();
      if (buffer != null) {
        total += buffer.totalPendingWriteBytes();
      }
    }
    pendingOutboundBytes = total;
  }

  int channelCount() {
    return channelCount;
  }

  long pendingOutboundBytes() {
    return pendingOutboundBytes;
  }

  long get(final Counter counter) {
    return counters.get(counter.ordinal());
  }

  long packetsIn(final int sizeBucket) {
    return counters.get(PACKETS_IN + sizeBucket);
  }

  long packetsOut(final int sizeBucket) {
    return counters.get(PACKETS_OUT + sizeBucket);
  }

  private void add(final Counter counter, final long amount) {
    add(counter.ordinal(), amount);
  }

  private void add(final int index, final long amount) {
    counters.lazySet(index, counters.getPlain(index) + amount);
  }

  private long sampleStart(final Counter packets) {
    return counters.getPlain(packets.ordinal()) % SAMPLE_RATE == 0
        ? System.nanoTime() : NOT_SAMPLED;
  }

  /**
   * Two buckets per power of two, such as 256 to 383 and 384 to 511 bytes.
   */
  static int sizeBucket(final int bytes) {
    if (bytes < 2) {
      return 0;
    }
    final int log2 = 31 - Integer.numberOfLeadingZeros(bytes);
    final int upperHalf = bytes >>> (log2 - 1) & 1;
    return 2 * log2 + upperHalf - 1;
  }

  /**
   * Returns the size that packets in the bucket stay under.
   */
  static long sizeLimit(final int bucket) {
    return (2L + (bucket & 1)) << (bucket / 2);
  }
}
