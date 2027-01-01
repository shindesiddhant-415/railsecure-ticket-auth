import jsQR from 'jsqr';
import QRCode from 'qrcode';

export interface QrPrintMetrics {
  moduleCount: number;
  quietZoneModules: number;
  totalModules: number;
  recommendedMinMm: number;
  profileWidthMm: number;
  dpi: number;
  dotsPerModule: number;
  warning: string | null;
}

/**
 * Estimates QR density & printer suitability for A4 Home (300/600 DPI) or 80mm Thermal (203 DPI).
 */
export function computeQrPrintMetrics(
  payload: string,
  profile: 'A4_HOME' | 'THERMAL_80'
): QrPrintMetrics {
  // Estimate version/module count directly from qrcode library segment matrix
  const qr = QRCode.create(payload, { errorCorrectionLevel: 'M' });
  const moduleCount = qr.modules.size;
  const quietZoneModules = 4;
  const totalModules = moduleCount + quietZoneModules * 2;
  const dpi = profile === 'THERMAL_80' ? 203 : 300;
  const targetMm = profile === 'THERMAL_80' ? 54 : 52;
  const dotsAvailable = Math.floor((targetMm / 25.4) * dpi);
  const rawDotsPerModule = dotsAvailable / totalModules;
  const dotsPerModule = Math.floor(rawDotsPerModule);
  const recommendedMinMm = Math.ceil(((totalModules * (profile === 'THERMAL_80' ? 3 : 3)) / dpi) * 25.4);

  let warning: string | null = null;
  if (dotsPerModule < 3) {
    warning = `High QR density (${moduleCount}×${moduleCount} modules): only ${rawDotsPerModule.toFixed(1)} printer dots/module on ${dpi} DPI. Increase print width to at least ${recommendedMinMm} mm or reduce payload.`;
  } else if (profile === 'THERMAL_80' && totalModules > 77) {
    warning = `Dense QR on 80 mm thermal (${dpi} DPI). Print at ≥ ${recommendedMinMm} mm with high darkness and test first-scan read rate.`;
  }

  return {
    moduleCount,
    quietZoneModules,
    totalModules,
    recommendedMinMm,
    profileWidthMm: targetMm,
    dpi,
    dotsPerModule,
    warning,
  };
}

/**
 * Decodes QR payload from ImageData using jsQR (works everywhere offline, including iOS/Firefox/headless).
 */
export function decodeQrFromImageData(imageData: ImageData): string | null {
  const code = jsQR(imageData.data, imageData.width, imageData.height, {
    inversionAttempts: 'attemptBoth',
  });
  return code?.data ?? null;
}

/**
 * Decodes QR code from an uploaded image file (PNG/JPEG/WebP).
 */
export async function decodeQrFromFile(file: File): Promise<string | null> {
  const url = URL.createObjectURL(file);
  try {
    const img = await new Promise<HTMLImageElement>((resolve, reject) => {
      const el = new Image();
      el.onload = () => resolve(el);
      el.onerror = () => reject(new Error('Could not decode image file.'));
      el.src = url;
    });
    const canvas = document.createElement('canvas');
    // Scale down very large phone photos to keep jsQR fast & bounded
    const maxDim = 1280;
    const scale = Math.min(1, maxDim / Math.max(img.naturalWidth, img.naturalHeight));
    canvas.width = Math.max(1, Math.round(img.naturalWidth * scale));
    canvas.height = Math.max(1, Math.round(img.naturalHeight * scale));
    const ctx = canvas.getContext('2d', { willReadFrequently: true });
    if (!ctx) return null;
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
    const data = ctx.getImageData(0, 0, canvas.width, canvas.height);
    return decodeQrFromImageData(data);
  } finally {
    URL.revokeObjectURL(url);
  }
}

export async function renderQrCanvas(canvas: HTMLCanvasElement, payload: string, pxSize = 260): Promise<void> {
  await QRCode.toCanvas(canvas, payload, {
    width: pxSize,
    margin: 4, // strict 4-module quiet zone!
    errorCorrectionLevel: 'M',
    color: { dark: '#000000', light: '#FFFFFF' },
  });
}
