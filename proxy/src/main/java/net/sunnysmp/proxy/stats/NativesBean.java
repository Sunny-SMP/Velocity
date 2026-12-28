package net.sunnysmp.proxy.stats;

import javax.management.MXBean;

/**
 * The implementations that Crumple loaded.
 */
@MXBean
public interface NativesBean {

  String getCompressionName();

  String getCipherName();
}
