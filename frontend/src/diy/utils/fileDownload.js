/**
 * Cross-platform file download helper supporting standard browsers and the
 * Android APK WebView bridge (`window.RKAndroid.saveBase64File`).
 */

function bytesToBase64(bytes) {
  let binary = '';
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const slice = bytes.subarray(i, i + chunkSize);
    binary += String.fromCharCode(...slice);
  }
  return btoa(binary);
}

export async function downloadBlobFile(blob, filename, mimeTypeOverride) {
  const mimeType = mimeTypeOverride || blob.type || 'application/octet-stream';

  if (typeof window !== 'undefined' && typeof window.RKAndroid?.saveBase64File === 'function') {
    const buffer = await blob.arrayBuffer();
    const base64 = bytesToBase64(new Uint8Array(buffer));
    const saved = window.RKAndroid.saveBase64File(filename, mimeType, base64);
    if (saved) {
      return;
    }
  }

  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
