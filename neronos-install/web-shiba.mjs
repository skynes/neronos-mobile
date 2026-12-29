// SPDX-License-Identifier: Apache-2.0
import { createWebUsbAccess } from './webusb.mjs';
import { createShibaClient, readShiba } from './shiba-client.mjs';

async function boundedText(stream) {
  const reader = stream.getReader();
  const decoder = new TextDecoder('utf-8', { fatal: true });
  let text = '', size = 0;
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) return text + decoder.decode();
      size += value.byteLength;
      if (size > 8192) throw new Error('Oversized ADB response');
      text += decoder.decode(value, { stream: true });
    }
  } finally {
    reader.releaseLock();
  }
}

// The phone must authorize ADB itself. Never persist a private key or share it with another tab.
async function probeUsb(raw, signal, usb) {
  const [{ Adb, AdbDaemonTransport }, { AdbDaemonWebUsbDevice, AdbDefaultInterfaceFilter, findUsbInterface }] =
    await Promise.all([import('@yume-chan/adb'), import('@yume-chan/adb-daemon-webusb')]);
  signal.throwIfAborted();
  const iface = findUsbInterface(raw, AdbDefaultInterfaceFilter);
  if (!iface) throw new DOMException('No ADB interface', 'NotSupportedError');
  if (raw.opened) throw new DOMException('Device in use', 'InvalidStateError');
  let adb, key;
  const credentialStore = {
    iterateKeys: () => [],
    async generateKey() {
      const pair = await crypto.subtle.generateKey({ name: 'RSASSA-PKCS1-v1_5', modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-1' }, true, ['sign', 'verify']);
      key = new Uint8Array(await crypto.subtle.exportKey('pkcs8', pair.privateKey));
      return { buffer: key, name: 'NeronOS USB check' };
    },
  };
  const close = () => raw.close().catch(() => {});
  signal.addEventListener('abort', close, { once: true });
  try {
    const device = new AdbDaemonWebUsbDevice(raw, iface, usb);
    const connection = await device.connect();
    signal.throwIfAborted();
    adb = new Adb(await AdbDaemonTransport.authenticate({ serial: device.serial, connection, credentialStore }));
    const shell = adb.subprocess.shellProtocol;
    if (!shell) throw new DOMException('No shell v2', 'NotSupportedError');
    return await readShiba(async args => {
      const task = await shell.spawn(args, signal);
      const [stdout, stderr, exit] = await Promise.all([boundedText(task.stdout), boundedText(task.stderr), task.exited]);
      if (exit !== 0 || stderr) throw new Error('ADB read unavailable');
      return stdout;
    }, signal);
  } finally {
    key?.fill(0);
    signal.removeEventListener('abort', close);
    if (adb) await adb.close().catch(() => {});
    if (raw.opened) await close();
  }
}

export function createWebShiba({ filters, showPrompt, onChange, getHost, timeoutMs, scope = globalThis }) {
  const access = createWebUsbAccess({ filters, showPrompt, onChange, scope });
  return createShibaClient({ channel: 'webusb', access, getHost, timeoutMs,
    probe: (phone, signal) => probeUsb(phone, signal, scope.navigator.usb) });
}
