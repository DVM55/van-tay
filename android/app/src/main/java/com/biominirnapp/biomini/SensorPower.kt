package com.biominirnapp.biomini

import android.util.Log

/**
 * Bật/tắt nguồn máy quét vân tay gắn sẵn trên máy cầm tay Urovo — giống
 * DefaultActivity.powerControl() trong code mẫu BioMini:
 *
 *   new DeviceManager().setSettingProperty("File-" + node, "1" | "0")
 *
 * android.device.DeviceManager có sẵn trong firmware Urovo (file
 * DeviceManagerNew_*.jar trong code mẫu chỉ là stub), nên gọi qua reflection:
 * không cần nhúng jar, và trên máy khác thì chỉ trả về false thay vì crash.
 */
object SensorPower {
  private const val TAG = "BioMiniRN"

  // Các node sysfs lấy từ code mẫu (DefaultActivity.FINGER_PATCH1/2)
  const val NODE_OTG_EN = "/sys/devices/platform/soc/4e00000.ssusb/pogo12_otg_en" // 12pin
  const val NODE_FP_EN = "/sys/devices/platform/soc/4e00000.ssusb/pogo12_fp_en"   // fingerprint

  /** Thứ tự giống code mẫu: FP trước, OTG sau. Trả về true nếu ghi được ít nhất 1 node. */
  fun set(on: Boolean): Boolean {
    val a = write(NODE_FP_EN, on)
    val b = write(NODE_OTG_EN, on)
    return a || b
  }

  private fun write(node: String, on: Boolean): Boolean = try {
    val cls = Class.forName("android.device.DeviceManager")
    val dm = cls.getDeclaredConstructor().newInstance()
    val m = cls.getMethod("setSettingProperty", String::class.java, String::class.java)
    val ok = m.invoke(dm, "File-$node", if (on) "1" else "0") as? Boolean ?: false
    Log.v(TAG, "setSettingProperty($node, $on) -> $ok")
    ok
  } catch (e: ClassNotFoundException) {
    Log.w(TAG, "android.device.DeviceManager không có trên máy này (không phải máy Urovo)")
    false
  } catch (e: Throwable) {
    Log.w(TAG, "setSettingProperty($node) lỗi", e)
    false
  }
}
