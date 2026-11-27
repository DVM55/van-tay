package com.biominirnapp.biomini;

import com.biominiseries.enums.DeviceDataHandler;

/**
 * Gọi từ Java vì companion object của DeviceDataHandler trong AAR bị obfuscate,
 * Kotlin không resolve được DeviceDataHandler.getInstance().
 */
public final class SdkCompat {
  private SdkCompat() {}

  /** Giống code mẫu: DeviceDataHandler.getInstance().setSupportLowCpuDeviceMode(true) */
  public static void setLowCpuMode(boolean enabled) {
    DeviceDataHandler.getInstance().setSupportLowCpuDeviceMode(enabled);
  }
}
