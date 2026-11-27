import { NativeEventEmitter, NativeModules, Platform } from 'react-native';

export type DeviceInfo = {
  deviceName?: string;
  serialNumber?: string;
  firmwareVersion?: string;
  sdkVersion?: string;
  imageWidth: number;
  imageHeight: number;
};

export type CaptureResult = {
  /** Ảnh PNG base64 — hiển thị bằng `data:image/png;base64,${imageBase64}` */
  imageBase64: string | null;
  /** Kích thước thật của ảnh trong imageBase64 */
  width: number;
  height: number;
  /** "raw8" = dựng từ RAW full size của SDK, "bitmap" = Bitmap callback (dự phòng) */
  imageSource?: 'raw8' | 'bitmap';
  /** Kích thước Bitmap SDK trả trong callback (để so sánh) */
  bitmapWidth?: number;
  bitmapHeight?: number;
  /** Điểm chất lượng NFIQ/NQS (-1 nếu không tính được) */
  quality: number;
  templateBase64?: string;
  templateType?: string;
  templateQuality?: number;
};

export type ConnectOptions = {
  /** Máy quét gắn sẵn trong máy cầm tay (Urovo): bật nguồn trước khi tìm. Mặc định true */
  builtInSensor?: boolean;
  /** DeviceDataHandler.setSupportLowCpuDeviceMode (như APK mẫu "withLowCPU"). Mặc định true */
  lowCpuMode?: boolean;
  /** TransferMode.MODE2 — chỉ dùng cho BioMini Slim 2 cắm ngoài. Mặc định false */
  nativeUsbMode?: boolean;
  /** Thời gian chờ máy quét xuất hiện sau khi bật nguồn (ms). Mặc định 5000 */
  waitMs?: number;
};

export type ImageFormat ='bmp' | 'wsq' | 'raw' | 'iso19794_4';

type NativeBioMini = {
  connect(options?: ConnectOptions): Promise<DeviceInfo>;
  setSensorPower(on: boolean): Promise<boolean>;
  disconnect(): Promise<boolean>;
  getDeviceInfo(): Promise<DeviceInfo>;
  captureSingle(options?: {
    timeoutSec?: number;
    extractTemplate?: boolean;
  }): Promise<CaptureResult>;
  startPreview(): Promise<number>;
  stopCapture(): Promise<number>;
  exportImage(
    format: ImageFormat,
    saveToFile: boolean,
  ): Promise<{ base64: string; filePath?: string }>;
};

const Native: NativeBioMini | undefined = NativeModules.BioMini;

if (!Native && Platform.OS === 'android') {
  console.warn('BioMini native module chưa được link. Hãy build lại app Android.');
}

const emitter = Native ? new NativeEventEmitter(NativeModules.BioMini) : null;

export const BioMini = {
  connect: (opts?: ConnectOptions) => Native!.connect(opts ?? {}),
  /** Bật/tắt nguồn máy quét gắn trong (Urovo DeviceManager). */
  setSensorPower: (on: boolean) => Native!.setSensorPower(on),
  disconnect: () => Native!.disconnect(),
  getDeviceInfo: () => Native!.getDeviceInfo(),
  captureSingle: (opts?: { timeoutSec?: number; extractTemplate?: boolean }) =>
    Native!.captureSingle(opts ?? {}),
  startPreview: () => Native!.startPreview(),
  stopCapture: () => Native!.stopCapture(),
  exportImage: (format: ImageFormat, saveToFile = true) =>
    Native!.exportImage(format, saveToFile),

  onDeviceChange(cb: (e: { event: string }) => void) {
    return emitter?.addListener('BioMiniDeviceChange', cb as (e: any) => void);
  },
  onPreview(
    cb: (e: { imageBase64?: string; errorCode?: number; error?: string }) => void,
  ) {
    return emitter?.addListener('BioMiniPreview', cb as (e: any) => void);
  },
};

export default BioMini;
