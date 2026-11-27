package com.biominirnapp.biomini

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Environment
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.biominiseries.BioMiniFactory
import com.biominiseries.CaptureResponder
import com.biominiseries.IBioMiniDevice
import com.biominiseries.IUsbEventHandler
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.WritableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Cầu nối React Native <-> BioMini SDK (libBioMini-v3.0.3.16.aar).
 *
 * JS gọi qua NativeModules.BioMini (xem src/BioMini.ts).
 */
class BioMiniModule(private val reactContext: ReactApplicationContext) :
  ReactContextBaseJavaModule(reactContext) {

  companion object {
    private const val TAG = "BioMiniRN"
    private const val XPERIX_VENDOR_ID = 0x16d1
    private const val ACTION_USB_PERMISSION = "com.biominirnapp.USB_PERMISSION"

    const val EVENT_DEVICE = "BioMiniDeviceChange"
    const val EVENT_PREVIEW = "BioMiniPreview"
  }

  private val usbManager: UsbManager =
    reactContext.getSystemService(Context.USB_SERVICE) as UsbManager

  private var factory: BioMiniFactory? = null
  private var device: IBioMiniDevice? = null
  private var usbDevice: UsbDevice? = null
  private var nativeUsbMode = false
  private var builtInSensor = true

  // Promise đang chờ (connect / captureSingle)
  @Volatile private var connectPromise: Promise? = null
  @Volatile private var capturePromise: Promise? = null

  private var receiverRegistered = false

  override fun getName() = "BioMini"

  // ---------------------------------------------------------------------------
  // Kết nối thiết bị
  // ---------------------------------------------------------------------------

  /**
   * Kết nối máy quét BioMini rồi khởi tạo SDK. Resolve với thông tin thiết bị.
   *
   * Máy cầm tay có máy quét gắn sẵn (Urovo…): bật nguồn máy quét qua
   * android.device.DeviceManager giống code mẫu, chờ máy quét hiện ra như
   * một thiết bị USB nội bộ, xin quyền USB rồi mở thiết bị.
   *
   * options.builtInSensor  (mặc định true)  bật nguồn máy quét gắn trong máy
   * options.lowCpuMode     (mặc định true)  DeviceDataHandler.setSupportLowCpuDeviceMode
   * options.nativeUsbMode  (mặc định false) TransferMode.MODE2 (BioMini Slim 2)
   * options.waitMs         (mặc định 5000)  thời gian chờ máy quét xuất hiện sau khi bật nguồn
   */
  @ReactMethod
  fun connect(options: ReadableMap?, promise: Promise) {
    fun bool(key: String, def: Boolean) =
      options?.takeIf { it.hasKey(key) }?.getBoolean(key) ?: def
    nativeUsbMode = bool("nativeUsbMode", false)
    builtInSensor = bool("builtInSensor", true)
    val lowCpu = bool("lowCpuMode", true)
    val waitMs = options?.takeIf { it.hasKey("waitMs") }?.getInt("waitMs") ?: 5000

    if (device != null) {
      promise.resolve(buildDeviceInfo())
      return
    }

    Thread {
      try {
        SdkCompat.setLowCpuMode(lowCpu)
      } catch (e: Throwable) {
        Log.w(TAG, "setSupportLowCpuDeviceMode", e)
      }

      var found = findScanner()
      if (found == null && builtInSensor) {
        if (!SensorPower.set(true)) {
          Log.w(TAG, "Không bật được nguồn máy quét (không phải máy Urovo?)")
        }
        val deadline = System.currentTimeMillis() + waitMs
        while (found == null && System.currentTimeMillis() < deadline) {
          Thread.sleep(200)
          found = findScanner()
        }
      }

      if (found == null) {
        promise.reject(
          "E_NO_DEVICE",
          if (builtInSensor)
            "Không tìm thấy máy quét vân tay. Máy có hỗ trợ bật nguồn máy quét gắn trong không (DeviceManager Urovo)?"
          else
            "Không tìm thấy máy quét BioMini. Kiểm tra cáp OTG/Type-C."
        )
        return@Thread
      }
      usbDevice = found

      if (usbManager.hasPermission(found)) {
        openDevice(promise)
      } else {
        connectPromise = promise
        requestUsbPermission(found)
      }
    }.start()
  }

  private fun findScanner(): UsbDevice? =
    usbManager.deviceList.values.firstOrNull { it.vendorId == XPERIX_VENDOR_ID }

  /** Bật / tắt nguồn máy quét gắn trong máy (giống powerControl() trong code mẫu). */
  @ReactMethod
  fun setSensorPower(on: Boolean, promise: Promise) {
    promise.resolve(SensorPower.set(on))
  }

  private fun requestUsbPermission(dev: UsbDevice) {
    registerPermissionReceiver()
    val flags =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
    val intent = Intent(ACTION_USB_PERMISSION).setPackage(reactContext.packageName)
    val pi = PendingIntent.getBroadcast(reactContext, 0, intent, flags)
    usbManager.requestPermission(dev, pi)
  }

  private val permissionReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.action != ACTION_USB_PERMISSION) return
      val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
      val p = connectPromise ?: return
      connectPromise = null
      if (granted) {
        openDevice(p)
      } else {
        p.reject("E_PERMISSION", "Người dùng không cấp quyền USB cho máy quét.")
      }
    }
  }

  private fun registerPermissionReceiver() {
    if (receiverRegistered) return
    ContextCompat.registerReceiver(
      reactContext,
      permissionReceiver,
      IntentFilter(ACTION_USB_PERMISSION),
      ContextCompat.RECEIVER_EXPORTED,
    )
    receiverRegistered = true
  }

  private fun openDevice(promise: Promise) {
    val dev = usbDevice ?: run {
      promise.reject("E_NO_DEVICE", "Không có thiết bị USB.")
      return
    }
    try {
      factory?.close()
      factory = object : BioMiniFactory(reactContext, usbManager) {
        override fun onDeviceChange(event: IUsbEventHandler.DeviceChangeEvent, dev: Any?) {
          Log.d(TAG, "onDeviceChange: $event")
          if (event == IUsbEventHandler.DeviceChangeEvent.DEVICE_DETACHED) {
            releaseDevice()
          }
          emit(EVENT_DEVICE, Arguments.createMap().apply { putString("event", event.name) })
        }
      }
      factory!!.setTransferMode(
        if (nativeUsbMode) IBioMiniDevice.TransferMode.MODE2 else IBioMiniDevice.TransferMode.MODE1
      )
      if (!factory!!.addDevice(dev)) {
        promise.reject("E_ADD_DEVICE", "BioMiniFactory.addDevice() thất bại.")
        return
      }
      device = factory!!.getDevice(0)
      if (device == null) {
        promise.reject("E_ADD_DEVICE", "Không lấy được IBioMiniDevice.")
        return
      }
      promise.resolve(buildDeviceInfo())
    } catch (e: Throwable) {
      Log.e(TAG, "openDevice", e)
      promise.reject("E_OPEN", e.message, e)
    }
  }

  @ReactMethod
  fun disconnect(promise: Promise) {
    try {
      device?.takeIf { it.isCapturing }?.abortCapturing()
      releaseDevice()
      if (builtInSensor) SensorPower.set(false)
      promise.resolve(true)
    } catch (e: Throwable) {
      promise.reject("E_DISCONNECT", e.message, e)
    }
  }

  private fun releaseDevice() {
    try {
      usbDevice?.let { factory?.removeDevice(it) }
      factory?.close()
    } catch (e: Throwable) {
      Log.w(TAG, "releaseDevice", e)
    }
    factory = null
    device = null
    usbDevice = null
    capturePromise?.reject("E_DETACHED", "Thiết bị đã bị ngắt kết nối.")
    capturePromise = null
  }

  @ReactMethod
  fun getDeviceInfo(promise: Promise) {
    if (device == null) promise.reject("E_NOT_CONNECTED", "Chưa kết nối thiết bị.")
    else promise.resolve(buildDeviceInfo())
  }

  private fun buildDeviceInfo(): WritableMap {
    val d = device!!
    val info = d.deviceInfo
    return Arguments.createMap().apply {
      putString("deviceName", info?.deviceName)
      putString("serialNumber", info?.deviceSN)
      putString("firmwareVersion", info?.versionFW)
      putString("sdkVersion", factory?.sdkVersionInfo)
      putInt("imageWidth", d.imageWidth)
      putInt("imageHeight", d.imageHeight)
    }
  }

  // ---------------------------------------------------------------------------
  // Chụp vân tay
  // ---------------------------------------------------------------------------

  /**
   * Chụp 1 lần: chờ đặt ngón tay -> trả về ảnh (PNG base64) + template.
   * options.timeoutSec (mặc định 10), options.extractTemplate (mặc định true)
   */
  @ReactMethod
  fun captureSingle(options: ReadableMap?, promise: Promise) {
    val d = device ?: run {
      promise.reject("E_NOT_CONNECTED", "Chưa kết nối thiết bị.")
      return
    }
    if (d.isCapturing || capturePromise != null) {
      promise.reject("E_BUSY", "Đang chụp, hãy gọi stopCapture() trước.")
      return
    }
    val timeoutSec = options?.takeIf { it.hasKey("timeoutSec") }?.getInt("timeoutSec") ?: 10
    val extract = options?.takeIf { it.hasKey("extractTemplate") }?.getBoolean("extractTemplate") ?: true

    d.setParameter(
      IBioMiniDevice.Parameter(IBioMiniDevice.ParameterType.TIMEOUT, timeoutSec * 1000L)
    )
    val opt = IBioMiniDevice.CaptureOption().apply {
      captureFuntion = IBioMiniDevice.CaptureFuntion.CAPTURE_SINGLE
      extractParam.captureTemplate = extract
      extractParam.maxTemplateSize = IBioMiniDevice.MaxTemplateSize.MAX_TEMPLATE_1024
    }
    capturePromise = promise
    val ok = d.captureSingle(opt, singleResponder, true)
    if (!ok && capturePromise === promise) {
      capturePromise = null
      promise.reject("E_CAPTURE", "captureSingle() thất bại: ${d.lastError}")
    }
  }

  private val singleResponder = object : CaptureResponder() {
    override fun onCaptureEx(
      context: Any?,
      option: IBioMiniDevice.CaptureOption?,
      capturedImage: Bitmap?,
      capturedTemplate: IBioMiniDevice.TemplateData?,
      fingerState: IBioMiniDevice.FingerState?,
    ): Boolean {
      val p = capturePromise ?: return true
      capturePromise = null
      try {
        val result = Arguments.createMap()
        // Ưu tiên ảnh RAW 8-bit full size của SDK (không bị scale/crop như Bitmap callback)
        val full = fullImagePng()
        if (full != null) {
          result.putString("imageBase64", full.first)
          result.putInt("width", full.second)
          result.putInt("height", full.third)
          result.putString("imageSource", "raw8")
        } else {
          result.putString("imageBase64", capturedImage?.let { bitmapToPngBase64(it) })
          result.putInt("width", capturedImage?.width ?: 0)
          result.putInt("height", capturedImage?.height ?: 0)
          result.putString("imageSource", "bitmap")
        }
        // Để so sánh: kích thước Bitmap SDK đưa trong callback
        result.putInt("bitmapWidth", capturedImage?.width ?: 0)
        result.putInt("bitmapHeight", capturedImage?.height ?: 0)
        Log.d(TAG, "capture: raw=${full?.second}x${full?.third} bitmap=${capturedImage?.width}x${capturedImage?.height}")
        result.putInt("quality", computeQuality())
        if (capturedTemplate?.data != null) {
          result.putString("templateBase64", Base64.encodeToString(capturedTemplate.data, Base64.NO_WRAP))
          result.putString("templateType", capturedTemplate.type?.name)
          result.putInt("templateQuality", capturedTemplate.quality)
        }
        p.resolve(result)
      } catch (e: Throwable) {
        p.reject("E_CAPTURE", e.message, e)
      }
      return true
    }

    override fun onCaptureError(context: Any?, errorCode: Int, error: String?) {
      val p = capturePromise ?: return
      capturePromise = null
      val code = when (errorCode) {
        IBioMiniDevice.ErrorCode.CTRL_ERR_FAKE_FINGER.value() -> "E_FAKE_FINGER"
        IBioMiniDevice.ErrorCode.CTRL_ERR_CAPTURE_ABORTED.value() -> "E_ABORTED"
        IBioMiniDevice.ErrorCode.CTRL_ERR_IS_CAPTURING.value() -> "E_BUSY"
        else -> "E_CAPTURE"
      }
      p.reject(code, "($errorCode) ${error ?: "Chụp thất bại"}")
    }
  }

  /** Preview liên tục: mỗi khung hình phát event "BioMiniPreview" { imageBase64 }. */
  @ReactMethod
  fun startPreview(promise: Promise) {
    val d = device ?: run {
      promise.reject("E_NOT_CONNECTED", "Chưa kết nối thiết bị.")
      return
    }
    val opt = IBioMiniDevice.CaptureOption().apply {
      captureFuntion = IBioMiniDevice.CaptureFuntion.START_CAPTURING
      extractParam.captureTemplate = false
    }
    val r = d.startCapturing(opt, previewResponder)
    if (r == IBioMiniDevice.ErrorCode.ERR_NOT_SUPPORTED.value()) {
      promise.reject("E_NOT_SUPPORTED", "Thiết bị không hỗ trợ preview.")
    } else {
      promise.resolve(r)
    }
  }

  private val previewResponder = object : CaptureResponder() {
    override fun onCaptureEx(
      context: Any?,
      option: IBioMiniDevice.CaptureOption?,
      capturedImage: Bitmap?,
      capturedTemplate: IBioMiniDevice.TemplateData?,
      fingerState: IBioMiniDevice.FingerState?,
    ): Boolean {
      if (capturedImage != null) {
        emit(EVENT_PREVIEW, Arguments.createMap().apply {
          putString("imageBase64", bitmapToPngBase64(capturedImage))
        })
      }
      return true
    }

    override fun onCaptureError(context: Any?, errorCode: Int, error: String?) {
      emit(EVENT_PREVIEW, Arguments.createMap().apply {
        putInt("errorCode", errorCode)
        putString("error", error)
      })
    }
  }

  @ReactMethod
  fun stopCapture(promise: Promise) {
    val d = device ?: run { promise.resolve(0); return }
    try {
      val r = if (d.isCapturing) d.abortCapturing() else 0
      promise.resolve(r)
    } catch (e: Throwable) {
      promise.reject("E_ABORT", e.message, e)
    }
  }

  // ---------------------------------------------------------------------------
  // Xuất ảnh lần chụp gần nhất
  // ---------------------------------------------------------------------------

  /**
   * format: "bmp" | "wsq" | "raw" | "iso19794_4"
   * Trả về { base64, filePath } — file lưu trong
   * Android/data/com.biominirnapp/files/Pictures/
   */
  @ReactMethod
  fun exportImage(format: String, saveToFile: Boolean, promise: Promise) {
    val d = device ?: run {
      promise.reject("E_NOT_CONNECTED", "Chưa kết nối thiết bị.")
      return
    }
    try {
      val (bytes, ext) = when (format.lowercase(Locale.ROOT)) {
        "bmp" -> d.captureImageAsBmp to "bmp"
        "wsq" -> d.getCaptureImageAsWsq(d.imageWidth, d.imageHeight, 2.25f, 0) to "wsq"
        "raw" -> d.captureImageAsRAW_8 to "raw"
        "iso19794_4" -> d.captureImageAs19794_4 to "dat"
        else -> {
          promise.reject("E_FORMAT", "Định dạng không hỗ trợ: $format")
          return
        }
      }
      if (bytes == null) {
        promise.reject("E_NO_IMAGE", "Chưa có ảnh. Hãy chụp trước.")
        return
      }
      val result = Arguments.createMap()
      result.putString("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
      if (saveToFile) {
        val dir = reactContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
          ?: reactContext.filesDir
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "finger_$name.$ext")
        file.writeBytes(bytes)
        result.putString("filePath", file.absolutePath)
      }
      promise.resolve(result)
    } catch (e: Throwable) {
      promise.reject("E_EXPORT", e.message, e)
    }
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  private fun computeQuality(): Int {
    val d = device ?: return -1
    return try {
      val raw = d.captureImageAsRAW_8 ?: return -1
      d.getFPQuality(raw, d.imageWidth, d.imageHeight, IBioMiniDevice.FpQualityMode.NQS_MODE_DEFAULT.value())
    } catch (e: Throwable) {
      -1
    }
  }

  /**
   * Dựng PNG từ captureImageAsRAW_8 (mỗi byte = 1 pixel xám, W*H byte, không header).
   * Trả về (base64, width, height) hoặc null nếu SDK không có RAW.
   */
  private fun fullImagePng(): Triple<String, Int, Int>? {
    val d = device ?: return null
    return try {
      val raw = d.captureImageAsRAW_8 ?: return null
      val w = d.imageWidth
      val h = d.imageHeight
      if (w <= 0 || h <= 0 || raw.size < w * h) {
        Log.w(TAG, "RAW size ${raw.size} không khớp ${w}x$h")
        return null
      }
      val pixels = IntArray(w * h) { i ->
        val g = raw[i].toInt() and 0xFF
        (0xFF shl 24) or (g shl 16) or (g shl 8) or g
      }
      val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
      val b64 = bitmapToPngBase64(bmp)
      bmp.recycle()
      Triple(b64, w, h)
    } catch (e: Throwable) {
      Log.w(TAG, "fullImagePng", e)
      null
    }
  }

  private fun bitmapToPngBase64(bmp: Bitmap): String {
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
  }

  private fun emit(event: String, data: WritableMap) {
    if (!reactContext.hasActiveReactInstance()) return
    reactContext
      .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
      .emit(event, data)
  }

  // Bắt buộc cho NativeEventEmitter
  @ReactMethod fun addListener(eventName: String) {}
  @ReactMethod fun removeListeners(count: Int) {}

  override fun invalidate() {
    try {
      device?.takeIf { it.isCapturing }?.abortCapturing()
    } catch (_: Throwable) {}
    releaseDevice()
    if (builtInSensor) SensorPower.set(false)
    if (receiverRegistered) {
      try { reactContext.unregisterReceiver(permissionReceiver) } catch (_: Throwable) {}
      receiverRegistered = false
    }
    super.invalidate()
  }
}
