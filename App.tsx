/**
 * BioMini fingerprint demo — React Native + BioMini SDK for Android v3.0.3.16
 *
 * @format
 */

import React, { useCallback, useEffect, useState } from 'react';
import {
  ActivityIndicator,
  Image,
  Pressable,
  ScrollView,
  StatusBar,
  StyleSheet,
  Switch,
  Text,
  TextInput,
  View,
} from 'react-native';
import {
  SafeAreaProvider,
  SafeAreaView,
} from 'react-native-safe-area-context';
import BioMini, { CaptureResult, DeviceInfo, ImageFormat } from './src/BioMini';
import { uploadFingerprint } from './src/api';

// Địa chỉ FingerprintServer trên VPS
const DEFAULT_SERVER = 'http://206.189.156.218:3000';

function App() {
  return (
    <SafeAreaProvider>
      <StatusBar barStyle="dark-content" />
      <FingerprintScreen />
    </SafeAreaProvider>
  );
}

function FingerprintScreen() {
  const [device, setDevice] = useState<DeviceInfo | null>(null);
  const [image, setImage] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [previewing, setPreviewing] = useState(false);
  // true: máy quét gắn sẵn trong máy (Urovo, giống code mẫu); false: máy quét cắm ngoài qua OTG
  const [builtIn, setBuiltIn] = useState(true);
  const [logs, setLogs] = useState<string[]>([]);
  const [lastCapture, setLastCapture] = useState<CaptureResult | null>(null);
  const [serverUrl, setServerUrl] = useState(DEFAULT_SERVER);
  const [autoUpload, setAutoUpload] = useState(false);

  const log = useCallback((msg: string) => {
    const t = new Date().toLocaleTimeString();
    setLogs(prev => [`[${t}] ${msg}`, ...prev].slice(0, 50));
  }, []);

  useEffect(() => {
    const s1 = BioMini.onDeviceChange(e => {
      log(`Thiết bị: ${e.event}`);
      if (e.event === 'DEVICE_DETACHED') {
        setDevice(null);
        setPreviewing(false);
      }
    });
    const s2 = BioMini.onPreview(e => {
      if (e.imageBase64) setImage(e.imageBase64);
      else if (e.error) log(`Preview lỗi: ${e.error}`);
    });
    return () => {
      s1?.remove();
      s2?.remove();
      BioMini.disconnect().catch(() => {});
    };
  }, [log]);

  const run = async (label: string, fn: () => Promise<void>) => {
    setBusy(true);
    try {
      await fn();
    } catch (e: any) {
      log(`${label} lỗi: ${e?.code ?? ''} ${e?.message ?? e}`);
    } finally {
      setBusy(false);
    }
  };

  const onConnect = () =>
    run('Kết nối', async () => {
      log(builtIn ? 'Đang bật nguồn máy quét gắn trong...' : 'Đang tìm máy quét USB...');
      const info = await BioMini.connect({ builtInSensor: builtIn, lowCpuMode: true });
      setDevice(info);
      log(`Đã kết nối ${info.deviceName} (SN ${info.serialNumber})`);
    });

  // Tự kết nối khi mở app (giống code mẫu bật nguồn máy quét trong onCreate)
  useEffect(() => {
    onConnect();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const onDisconnect = () =>
    run('Ngắt kết nối', async () => {
      await BioMini.disconnect();
      setDevice(null);
      setPreviewing(false);
      log('Đã ngắt kết nối');
    });

  const onCapture = () =>
    run('Chụp', async () => {
      log('Đặt ngón tay lên máy quét...');
      const r = await BioMini.captureSingle({ timeoutSec: 10, extractTemplate: true });
      setImage(r.imageBase64);
      setLastCapture(r);
      log(
        `Chụp OK ${r.width}x${r.height} (${r.imageSource}, bitmap ${r.bitmapWidth}x${r.bitmapHeight}), quality=${r.quality}` +
          (r.templateBase64 ? `, template ${r.templateType}` : ''),
      );
      if (autoUpload) await doUpload(r);
    });

  const doUpload = async (r: CaptureResult) => {
    log(`Đang gửi lên ${serverUrl}...`);
    const saved = await uploadFingerprint(serverUrl, r, device);
    log(`Đã gửi lên server (id ${saved.id})`);
  };

  const onUpload = () =>
    run('Gửi server', async () => {
      if (!lastCapture) throw new Error('Chưa có ảnh, hãy chụp trước');
      await doUpload(lastCapture);
    });

  const onTogglePreview = () =>
    run('Preview', async () => {
      if (previewing) {
        await BioMini.stopCapture();
        setPreviewing(false);
        log('Dừng preview');
      } else {
        await BioMini.startPreview();
        setPreviewing(true);
        log('Bắt đầu preview');
      }
    });

  const onExport = (fmt: ImageFormat) =>
    run(`Xuất ${fmt}`, async () => {
      const r = await BioMini.exportImage(fmt, true);
      log(`Đã lưu ${fmt.toUpperCase()}: ${r.filePath}`);
    });

  const connected = !!device;

  return (
    <SafeAreaView style={styles.root}>
      <ScrollView contentContainerStyle={styles.content}>
        <Text style={styles.title}>BioMini – Lấy ảnh vân tay</Text>

        <View style={styles.card}>
          <Text style={styles.status}>
            {connected
              ? `● ${device!.deviceName ?? 'BioMini'} · ${device!.imageWidth}x${device!.imageHeight}`
              : '○ Chưa kết nối'}
          </Text>
          {connected && (
            <Text style={styles.sub}>
              SN {device!.serialNumber} · FW {device!.firmwareVersion}
            </Text>
          )}
          <View style={styles.row}>
            <Text style={styles.sub}>Máy quét gắn trong máy (Urovo)</Text>
            <Switch value={builtIn} onValueChange={setBuiltIn} disabled={connected || busy} />
          </View>
          <Btn
            label={connected ? 'Ngắt kết nối' : 'Kết nối máy quét'}
            onPress={connected ? onDisconnect : onConnect}
            disabled={busy}
          />
        </View>

        <View style={styles.imageBox}>
          {image ? (
            <Image
              source={{ uri: `data:image/png;base64,${image}` }}
              style={styles.image}
              resizeMode="contain"
            />
          ) : (
            <Text style={styles.sub}>Chưa có ảnh</Text>
          )}
          {busy && <ActivityIndicator style={StyleSheet.absoluteFill} size="large" />}
        </View>

        <View style={styles.row}>
          <Btn label="Chụp 1 lần" onPress={onCapture} disabled={!connected || busy || previewing} />
          <Btn
            label={previewing ? 'Dừng preview' : 'Preview'}
            onPress={onTogglePreview}
            disabled={!connected || busy}
          />
        </View>

        <Text style={styles.section}>Gửi ảnh lên server</Text>
        <View style={styles.card}>
          <TextInput
            value={serverUrl}
            onChangeText={setServerUrl}
            autoCapitalize="none"
            autoCorrect={false}
            keyboardType="url"
            placeholder="http://192.168.x.x:3000"
            style={styles.input}
          />
          <View style={styles.row}>
            <Text style={styles.sub}>Tự gửi sau mỗi lần chụp</Text>
            <Switch value={autoUpload} onValueChange={setAutoUpload} />
          </View>
          <Btn label="Gửi lên server" onPress={onUpload} disabled={!lastCapture || busy} />
        </View>

        <Text style={styles.section}>Lưu ảnh vừa chụp</Text>
        <View style={styles.row}>
          {(['bmp', 'wsq', 'raw', 'iso19794_4'] as ImageFormat[]).map(f => (
            <Btn
              key={f}
              small
              label={f.toUpperCase()}
              onPress={() => onExport(f)}
              disabled={!connected || busy}
            />
          ))}
        </View>

        <Text style={styles.section}>Log</Text>
        <View style={styles.logBox}>
          {logs.map((l, i) => (
            <Text key={i} style={styles.log}>
              {l}
            </Text>
          ))}
        </View>
      </ScrollView>
    </SafeAreaView>
  );
}

function Btn(props: { label: string; onPress: () => void; disabled?: boolean; small?: boolean }) {
  return (
    <Pressable
      onPress={props.onPress}
      disabled={props.disabled}
      style={({ pressed }) => [
        styles.btn,
        props.small && styles.btnSmall,
        props.disabled && styles.btnDisabled,
        pressed && styles.btnPressed,
      ]}>
      <Text style={styles.btnText}>{props.label}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: '#f4f5f7' },
  content: { padding: 16, gap: 12 },
  title: { fontSize: 20, fontWeight: '700', color: '#111' },
  card: { backgroundColor: '#fff', borderRadius: 12, padding: 14, gap: 8 },
  status: { fontSize: 16, fontWeight: '600', color: '#111' },
  sub: { fontSize: 13, color: '#555' },
  row: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' },
  imageBox: {
    height: 320,
    backgroundColor: '#fff',
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
  image: { width: '100%', height: '100%' },
  input: {
    borderWidth: 1,
    borderColor: '#d0d5dd',
    borderRadius: 8,
    paddingHorizontal: 10,
    paddingVertical: 8,
    color: '#111',
  },
  section: { fontSize: 14, fontWeight: '600', color: '#333', marginTop: 4 },
  btn: {
    flexGrow: 1,
    backgroundColor: '#1f6feb',
    paddingVertical: 12,
    paddingHorizontal: 16,
    borderRadius: 10,
    alignItems: 'center',
  },
  btnSmall: { paddingVertical: 10, paddingHorizontal: 10 },
  btnDisabled: { backgroundColor: '#9bb7e6' },
  btnPressed: { opacity: 0.8 },
  btnText: { color: '#fff', fontWeight: '600' },
  logBox: { backgroundColor: '#111', borderRadius: 10, padding: 10, minHeight: 80 },
  log: { color: '#cfe3ff', fontFamily: 'monospace', fontSize: 12 },
});

export default App;
