/**
 * Client-side WebCrypto per-user E2EE vault key wrapper (600k PBKDF2 + AES-256-GCM).
 */

const KDF_ITERATIONS = 600_000;

function bytesToBase64(bytes: Uint8Array): string {
  let binary = '';
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

async function deriveWrappingKey(passphrase: string, salt: Uint8Array, iterations: number): Promise<CryptoKey> {
  const enc = new TextEncoder();
  const baseKey = await crypto.subtle.importKey('raw', enc.encode(passphrase), 'PBKDF2', false, ['deriveKey']);
  return crypto.subtle.deriveKey(
    { name: 'PBKDF2', salt: salt as BufferSource, iterations, hash: 'SHA-256' },
    baseKey,
    { name: 'AES-GCM', length: 256 },
    false,
    ['wrapKey', 'unwrapKey']
  );
}

export async function generateWrappedUserDataKey(passphrase: string): Promise<{ wrappedKey: string; kdfParams: string }> {
  const salt = crypto.getRandomValues(new Uint8Array(16));
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const dek = await crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, true, ['encrypt', 'decrypt']);
  const wrappingKey = await deriveWrappingKey(passphrase, salt, KDF_ITERATIONS);
  const wrapped = await crypto.subtle.wrapKey('raw', dek, wrappingKey, { name: 'AES-GCM', iv: iv as BufferSource });

  const kdfParams = JSON.stringify({
    alg: 'PBKDF2-HMAC-SHA256',
    iterations: KDF_ITERATIONS,
    salt: bytesToBase64(salt),
    iv: bytesToBase64(iv),
    cipher: 'AES-256-GCM',
    v: 1,
  });

  return {
    wrappedKey: bytesToBase64(new Uint8Array(wrapped)),
    kdfParams,
  };
}
