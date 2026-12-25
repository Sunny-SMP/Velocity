package net.sunnysmp.proxy.stats;

import io.papermc.crumple.Crumple;

/**
 * The implementations that Crumple loaded.
 */
final class Natives implements NativesBean {

  @Override
  public String getCompressionName() {
    return Crumple.compress().name();
  }

  @Override
  public String getCipherName() {
    return Crumple.cipher().name();
  }
}
