package net.sunnysmp.proxy.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.CrumpleTestSupport;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.network.BackendChannelInitializer;
import com.velocitypowered.proxy.network.Connections;
import com.velocitypowered.proxy.network.ServerChannelInitializer;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.netty.MinecraftVarintFrameDecoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.EventExecutor;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.zip.Deflater;
import javax.management.JMException;
import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import javax.management.openmbean.TabularData;
import net.sunnysmp.proxy.stats.SideStats.Counter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Checks what the MBeans report for packets sent through the real pipelines.
 */
class NetworkStatsTest {

  private static final int THRESHOLD = 256;
  private static final int SAMPLE_RATE = 16;
  // MinecraftDecoder passes packets with an unknown ID through.
  private static final int UNKNOWN_PACKET_ID = 0x3fff;

  private final MBeanServer server = MBeanServerFactory.newMBeanServer();
  private EmbeddedChannel channel;

  @BeforeAll
  static void setUpCrumple() {
    CrumpleTestSupport.load();
  }

  @AfterEach
  void closeChannel() {
    if (channel != null) {
      channel.finishAndReleaseAll();
    }
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void compressionOff(final Side side) throws Exception {
    final MinecraftConnection connection = connect(side);

    receive(frame(packet(100)));
    receive(frame(packet(5000)));
    send(connection, packet(300));

    assertTotals(side, Counter.BYTES_IN, (1 + 100) + (2 + 5000), Counter.UNCOMPRESSED_BYTES_IN, 5100,
        Counter.BYTES_OUT, 2 + 300, Counter.UNCOMPRESSED_BYTES_OUT, 300,
        Counter.FLUSHES, 1);
    assertEquals(Map.of(128L, 1L, 6144L, 1L), bySize(side, "PacketsInBySize"));
    assertEquals(Map.of(384L, 1L), bySize(side, "PacketsOutBySize"));
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void belowThreshold(final Side side) throws Exception {
    final MinecraftConnection connection = connect(side);
    connection.setCompressionThreshold(THRESHOLD);

    receive(frame(uncompressed(packet(THRESHOLD - 1))));
    send(connection, packet(THRESHOLD - 1));

    // Frame length (2) and uncompressed length (1).
    assertTotals(side, Counter.BYTES_IN, 2 + 1 + 255, Counter.UNCOMPRESSED_BYTES_IN, 255,
        Counter.BYTES_OUT, 2 + 1 + 255, Counter.UNCOMPRESSED_BYTES_OUT, 255,
        Counter.INFLATE_SKIPPED, 1, Counter.DEFLATE_SKIPPED, 1,
        Counter.FLUSHES, 1);
    assertEquals(Map.of(256L, 1L), bySize(side, "PacketsInBySize"));
    assertEquals(Map.of(256L, 1L), bySize(side, "PacketsOutBySize"));
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void aboveThreshold(final Side side) throws Exception {
    final MinecraftConnection connection = connect(side);
    connection.setCompressionThreshold(THRESHOLD);

    final ByteBuf received = compressed(packet(THRESHOLD));
    final int receivedCompressed = received.readableBytes() - 2;
    final ByteBuf receivedFrame = frame(received);
    final int receivedWire = receivedFrame.readableBytes();
    receive(receivedFrame);
    final int sentWire = send(connection, packet(4096));

    assertTotals(side, Counter.BYTES_IN, receivedWire, Counter.UNCOMPRESSED_BYTES_IN, THRESHOLD,
        Counter.INFLATE_PACKETS, 1, Counter.INFLATE_UNCOMPRESSED_BYTES, THRESHOLD,
        Counter.INFLATE_COMPRESSED_BYTES, receivedCompressed, Counter.INFLATE_SAMPLES, 1,
        Counter.BYTES_OUT, sentWire, Counter.UNCOMPRESSED_BYTES_OUT, 4096,
        Counter.DEFLATE_PACKETS, 1, Counter.DEFLATE_UNCOMPRESSED_BYTES, 4096,
        // Frame length (3) and uncompressed length (2).
        Counter.DEFLATE_COMPRESSED_BYTES, sentWire - 3 - 2, Counter.DEFLATE_SAMPLES, 1,
        Counter.FLUSHES, 1);
    assertEquals(Map.of(384L, 1L), bySize(side, "PacketsInBySize"));
    assertEquals(Map.of(6144L, 1L), bySize(side, "PacketsOutBySize"));
    assertTrue(total(side, Counter.DEFLATE_COMPRESSED_BYTES) < 4096);
    assertTrue(total(side, Counter.DEFLATE_SAMPLED_NANOS) > 0);
    assertTrue(total(side, Counter.INFLATE_SAMPLED_NANOS) > 0);
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void incompressibleData(final Side side) throws Exception {
    final MinecraftConnection connection = connect(side);
    connection.setCompressionThreshold(THRESHOLD);

    final byte[] random = new byte[1025];
    new Random(1).nextBytes(random);
    final int sentWire = send(connection, Unpooled.wrappedBuffer(random));

    assertTotals(side, Counter.BYTES_OUT, sentWire, Counter.UNCOMPRESSED_BYTES_OUT, 1025,
        Counter.DEFLATE_PACKETS, 1, Counter.DEFLATE_UNCOMPRESSED_BYTES, 1025,
        Counter.DEFLATE_COMPRESSED_BYTES, sentWire - 3 - 2, Counter.DEFLATE_SAMPLES, 1, Counter.DEFLATE_NOT_SMALLER, 1,
        Counter.FLUSHES, 1);
    assertEquals(Map.of(1536L, 1L), bySize(side, "PacketsOutBySize"));
    assertTrue(total(side, Counter.DEFLATE_COMPRESSED_BYTES) >= 1025);
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void togglingCompressionCountsEveryPacketOnce(final Side side) throws Exception {
    final MinecraftConnection connection = connect(side);

    receive(frame(packet(500)));
    send(connection, packet(500));
    connection.setCompressionThreshold(THRESHOLD);
    receive(frame(compressed(packet(500))));
    send(connection, packet(500));
    connection.setCompressionThreshold(-1);
    receive(frame(packet(500)));
    send(connection, packet(500));

    assertEquals(Map.of(512L, 3L), bySize(side, "PacketsInBySize"));
    assertEquals(1, total(side, Counter.INFLATE_PACKETS));
    assertEquals(Map.of(512L, 3L), bySize(side, "PacketsOutBySize"));
    assertEquals(1, total(side, Counter.DEFLATE_PACKETS));
    assertEquals(3, total(side, Counter.FLUSHES));
  }

  @Test
  void framesInOneReadAndSplitAcrossReadsCountOnce() throws Exception {
    connect(Side.CLIENT);

    final ByteBuf all = Unpooled.wrappedBuffer(frame(packet(10)), frame(packet(20)), frame(packet(30)));
    receive(all.readRetainedSlice(all.readableBytes() - 5));
    assertEquals(11 + 21, total(Side.CLIENT, Counter.BYTES_IN));
    receive(all);

    assertTotals(Side.CLIENT, Counter.BYTES_IN, 11 + 21 + 31, Counter.UNCOMPRESSED_BYTES_IN, 10 + 20 + 30);
    assertEquals(Map.of(12L, 1L, 24L, 1L, 32L, 1L), bySize(Side.CLIENT, "PacketsInBySize"));
  }

  @Test
  void onlyFlushesWithPacketsCount() throws Exception {
    final MinecraftConnection connection = connect(Side.CLIENT);

    connection.flush();
    connection.delayedWrite(packet(10));
    connection.delayedWrite(packet(10));
    connection.flush();
    connection.flush();

    assertEquals(Map.of(12L, 2L), bySize(Side.CLIENT, "PacketsOutBySize"));
    assertEquals(1, total(Side.CLIENT, Counter.FLUSHES));
  }

  @Test
  void oneInSixteenIsTimed() throws Exception {
    final MinecraftConnection connection = connect(Side.CLIENT);
    connection.setCompressionThreshold(THRESHOLD);

    for (int i = 0; i < 2 * SAMPLE_RATE + 1; i++) {
      send(connection, packet(300));
      receive(frame(compressed(packet(300))));
    }

    assertEquals(2 * SAMPLE_RATE + 1, total(Side.CLIENT, Counter.DEFLATE_PACKETS));
    assertEquals(3, total(Side.CLIENT, Counter.DEFLATE_SAMPLES));
    assertEquals(3, total(Side.CLIENT, Counter.INFLATE_SAMPLES));
  }

  @Test
  void sizeBuckets() {
    assertEquals(384, SideStats.sizeLimit(SideStats.sizeBucket(256)));
    assertEquals(0, SideStats.sizeBucket(0));
    for (int bucket = 0; bucket < SideStats.SIZE_BUCKETS; bucket++) {
      final long limit = SideStats.sizeLimit(bucket);
      assertEquals(bucket, SideStats.sizeBucket((int) (limit - 1)));
      if (bucket < SideStats.SIZE_BUCKETS - 1) {
        assertEquals(bucket + 1, SideStats.sizeBucket((int) limit));
      }
    }
  }

  @Test
  void packetLimiterKickIsNotDecodeError() throws Exception {
    connect(Side.CLIENT);
    channel.pipeline().get(MinecraftVarintFrameDecoder.class).setPacketLimiter(bytes -> bytes < 50);

    receive(frame(packet(10)));
    receive(frame(packet(100)));

    assertFalse(channel.isActive());
    assertTotals(Side.CLIENT, Counter.BYTES_IN, 11, Counter.UNCOMPRESSED_BYTES_IN, 10, Counter.PACKET_LIMITER_KICKS, 1);
  }

  @Test
  void packetLimiterKickAfterDecompression() throws Exception {
    final MinecraftConnection connection = connect(Side.CLIENT);
    connection.setCompressionThreshold(THRESHOLD);

    receive(frame(compressed(packet(20000))));

    assertFalse(channel.isActive());
    assertEquals(1, total(Side.CLIENT, Counter.PACKET_LIMITER_KICKS));
    assertEquals(0, total(Side.CLIENT, Counter.DECODE_ERRORS));
    assertEquals(Map.of(), bySize(Side.CLIENT, "PacketsInBySize"));
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void corruptFrameIsDecodeError(final Side side) throws Exception {
    connect(side);

    receive(Unpooled.wrappedBuffer(new byte[] {-1, -1, -1, -1}));

    assertFalse(channel.isActive());
    assertTotals(side, Counter.DECODE_ERRORS, 1);
  }

  @Test
  void undecodablePacketIsDecodeError() throws Exception {
    final MinecraftConnection connection = connect(Side.CLIENT);
    connection.setState(StateRegistry.HANDSHAKE);

    receive(frame(packet(10)));

    assertFalse(channel.isActive());
    assertEquals(1, total(Side.CLIENT, Counter.DECODE_ERRORS));
  }

  @Test
  void backpressure() throws Exception {
    final MinecraftConnection connection = connect(Side.BACKEND);
    channel.config().setWriteBufferWaterMark(new WriteBufferWaterMark(100, 200));

    connection.delayedWrite(packet(1000));
    assertEquals(1, total(Side.BACKEND, Counter.UNWRITABLE_EVENTS));

    advance(1000);
    assertTrue(pendingOutboundBytes() >= 1000);

    connection.flush();
    advance(1000);
    assertEquals(0, pendingOutboundBytes());
    assertEquals(1, total(Side.BACKEND, Counter.UNWRITABLE_EVENTS));
  }

  @Test
  void eventLoop() throws Exception {
    connect(Side.BACKEND);
    final ObjectName worker = new ObjectName("net.sunnysmp.proxy:type=EventLoopStats,worker=0");
    assertEquals(1, server.getAttribute(worker, "Channels"));

    advance(100);
    assertEquals(1L, server.getAttribute(worker, "LagSamples"));

    // Advancing the embedded clock doesn't advance nanoTime, so the lag has to be real.
    server.invoke(worker, "takeMaxLagNanos", null, null);
    Thread.sleep(150);
    assertTrue((long) server.invoke(worker, "takeMaxLagNanos", null, null)
        >= TimeUnit.MILLISECONDS.toNanos(40));
    advance(100);
    final long total = (long) server.getAttribute(worker, "LagNanos");
    assertTrue(total >= TimeUnit.MILLISECONDS.toNanos(40));
    assertTrue((long) server.invoke(worker, "takeMaxLagNanos", null, null) >= total);
    assertTrue((long) server.invoke(worker, "takeMaxLagNanos", null, null) < total);

    channel.close();
    channel.runPendingTasks();
    assertEquals(0, server.getAttribute(worker, "Channels"));
  }

  @Test
  void natives() throws Exception {
    connect(Side.CLIENT);
    final ObjectName natives = new ObjectName("net.sunnysmp.proxy:type=Natives");
    assertNotNull(server.getAttribute(natives, "CompressionName"));
    assertNotNull(server.getAttribute(natives, "CipherName"));
  }

  @Test
  void failedRegistrationDoesNotBreakConnections() throws Exception {
    final MBeanServer broken = mock(MBeanServer.class);
    when(broken.registerMBean(any(), any())).thenThrow(new SecurityException("no"));

    final MinecraftConnection connection = connect(Side.CLIENT, broken);
    receive(frame(packet(10)));
    send(connection, packet(10));

    assertTrue(channel.isActive());
    assertThrows(JMException.class, () -> totals(Side.CLIENT));
  }

  @Test
  void channelThatIsNotAttachedStillWorks() {
    channel = new EmbeddedChannel(new MinecraftVarintFrameDecoder(ProtocolUtils.Direction.CLIENTBOUND));
    channel.writeInbound(frame(packet(10)));
    assertEquals(10, channel.<ByteBuf>readInbound().readableBytes());
  }

  private MinecraftConnection connect(final Side side) throws Exception {
    return connect(side, server);
  }

  private MinecraftConnection connect(final Side side, final MBeanServer beans) {
    final VelocityConfiguration.PacketLimiterConfig limiter =
        new VelocityConfiguration.PacketLimiterConfig(1, -1, -1, 10000);
    final VelocityConfiguration configuration = mock(VelocityConfiguration.class);
    when(configuration.getPacketLimiterConfig()).thenReturn(limiter);
    when(configuration.getReadTimeout()).thenReturn(30000);
    when(configuration.getCompressionLevel()).thenReturn(-1);
    final VelocityServer proxy = mock(VelocityServer.class);
    when(proxy.getConfiguration()).thenReturn(configuration);

    channel = new EmbeddedChannel();
    channel.freezeTime();
    ProxyStats.start(groupOf(channel.eventLoop()), beans);

    final MinecraftConnection connection;
    if (side == Side.CLIENT) {
      channel.pipeline().addLast(new ServerChannelInitializer(proxy));
      connection = channel.pipeline().get(MinecraftConnection.class);
      channel.pipeline().remove(Connections.LEGACY_PING_DECODER);
    } else {
      channel.pipeline().addLast(new BackendChannelInitializer(proxy));
      connection = new MinecraftConnection(channel, proxy);
      channel.pipeline().addLast(Connections.HANDLER, connection);
    }
    connection.setProtocolVersion(ProtocolVersion.MINECRAFT_1_21_9);
    connection.setActiveSessionHandler(StateRegistry.PLAY, new MinecraftSessionHandler() {
    });
    return connection;
  }

  private void receive(final ByteBuf data) {
    channel.writeInbound(data);
  }

  /**
   * Returns the number of bytes on the wire.
   */
  private int send(final MinecraftConnection connection, final ByteBuf packet) {
    connection.write(packet);
    connection.flush();
    int bytes = 0;
    for (ByteBuf out = channel.readOutbound(); out != null; out = channel.readOutbound()) {
      bytes += out.readableBytes();
      out.release();
    }
    return bytes;
  }

  private void advance(final long millis) {
    for (long passed = 0; passed < millis; passed += 100) {
      channel.advanceTimeBy(100, TimeUnit.MILLISECONDS);
      channel.runScheduledPendingTasks();
    }
  }

  private long total(final Side side, final Counter counter) throws JMException {
    return totals(side).get(counter.name());
  }

  private Map<String, Long> totals(final Side side) throws JMException {
    final Map<String, Long> totals = new HashMap<>();
    for (final Object row : ((TabularData) server.getAttribute(name(side), "Totals")).values()) {
      totals.put((String) ((CompositeData) row).get("key"), (Long) ((CompositeData) row).get("value"));
    }
    return totals;
  }

  private long pendingOutboundBytes() throws JMException {
    return (long) server.getAttribute(name(Side.BACKEND), "PendingOutboundBytes");
  }

  /**
   * Returns the packets per size limit, without the empty buckets.
   */
  private Map<Long, Long> bySize(final Side side, final String attribute) throws JMException {
    final long[] limits = (long[]) server.getAttribute(name(side), "PacketSizeLimits");
    final long[] packets = (long[]) server.getAttribute(name(side), attribute);
    final Map<Long, Long> result = new HashMap<>();
    for (int i = 0; i < limits.length; i++) {
      if (packets[i] != 0) {
        result.put(limits[i], packets[i]);
      }
    }
    return result;
  }

  private static ObjectName name(final Side side) throws JMException {
    return new ObjectName(
        "net.sunnysmp.proxy:type=NetworkStats,side=" + (side == Side.CLIENT ? "client" : "backend"));
  }

  /**
   * Checks the given counters, and that all others on both sides are zero. Ignores the timings.
   */
  private void assertTotals(final Side side, final Object... expected) throws JMException {
    final Map<String, Long> expectedTotals = new HashMap<>();
    for (int i = 0; i < expected.length; i += 2) {
      expectedTotals.put(((Counter) expected[i]).name(), ((Number) expected[i + 1]).longValue());
    }
    for (final Side checked : Side.values()) {
      final Map<String, Long> totals = totals(checked);
      totals.values().removeIf(total -> total == 0);
      totals.keySet().removeIf(name -> name.endsWith("NANOS"));
      assertEquals(checked == side ? expectedTotals : Map.of(), totals, checked.name());
    }
  }

  private static ByteBuf packet(final int size) {
    final ByteBuf packet = Unpooled.buffer(size);
    ProtocolUtils.writeVarInt(packet, UNKNOWN_PACKET_ID);
    return packet.writeZero(size - packet.readableBytes());
  }

  private static ByteBuf frame(final ByteBuf content) {
    final ByteBuf length = Unpooled.buffer();
    ProtocolUtils.writeVarInt(length, content.readableBytes());
    return Unpooled.wrappedBuffer(length, content);
  }

  private static ByteBuf uncompressed(final ByteBuf packet) {
    return Unpooled.wrappedBuffer(Unpooled.wrappedBuffer(new byte[1]), packet);
  }

  private static ByteBuf compressed(final ByteBuf packet) {
    final byte[] input = new byte[packet.readableBytes()];
    packet.readBytes(input);
    final Deflater deflater = new Deflater();
    deflater.setInput(input);
    deflater.finish();
    final byte[] output = new byte[input.length + 100];
    final int size = deflater.deflate(output);
    deflater.end();

    final ByteBuf result = Unpooled.buffer();
    ProtocolUtils.writeVarInt(result, input.length);
    return result.writeBytes(output, 0, size);
  }

  private static EventLoopGroup groupOf(final EventLoop loop) {
    final EventLoopGroup group = mock(EventLoopGroup.class);
    when(group.iterator()).thenReturn(List.<EventExecutor>of(loop).iterator());
    return group;
  }
}
