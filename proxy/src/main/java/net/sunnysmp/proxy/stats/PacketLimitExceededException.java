package net.sunnysmp.proxy.stats;

import com.velocitypowered.proxy.util.except.QuietDecoderException;

/**
 * Thrown when a client goes over the packet limiter. Its own type so that it isn't counted as a
 * decode error.
 */
public final class PacketLimitExceededException extends QuietDecoderException {

  public PacketLimitExceededException(final String message) {
    super(message);
  }
}
