import type { CaptureResult, DeviceInfo } from './BioMini';

export type UploadedFingerprint = {
  id: string;
  createdAt: string;
  width: number;
  height: number;
};

/** Gửi ảnh vân tay (PNG base64) lên FingerprintServer: POST /api/fingerprints */
export async function uploadFingerprint(
  serverUrl: string,
  capture: CaptureResult,
  device?: DeviceInfo | null,
  note?: string,
): Promise<UploadedFingerprint> {
  if (!capture.imageBase64) throw new Error('Không có ảnh để gửi');

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 15000);
  try {
    const res = await fetch(`${serverUrl.replace(/\/+$/, '')}/api/fingerprints`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      signal: controller.signal,
      body: JSON.stringify({
        imageBase64: capture.imageBase64,
        width: capture.width,
        height: capture.height,
        quality: capture.quality,
        templateBase64: capture.templateBase64,
        templateType: capture.templateType,
        deviceName: device?.deviceName,
        serialNumber: device?.serialNumber,
        note,
      }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || `HTTP ${res.status}`);
    return data as UploadedFingerprint;
  } catch (e: any) {
    if (e?.name === 'AbortError') throw new Error('Hết thời gian chờ server (15s)');
    throw e;
  } finally {
    clearTimeout(timer);
  }
}
