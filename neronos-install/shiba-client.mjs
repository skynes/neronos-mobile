// SPDX-License-Identifier: Apache-2.0
import { checkShibaStock } from './shiba-preflight.mjs';

// The full command surface. No command text or selectors come from the chat.
export async function readShiba(run, signal) {
  async function read(...args) {
    signal.throwIfAborted();
    const value = await run(args);
    signal.throwIfAborted();
    if (typeof value !== 'string' || value.length > 8192) throw new Error('Invalid Android reply');
    return value.trim();
  }
  const codename = await read('getprop', 'ro.product.device');
  const model = await read('getprop', 'ro.product.model');
  if (codename !== 'shiba' || model !== 'Pixel 8') return { codename, model };
  const sku = await read('getprop', 'ro.boot.hardware.sku');
  const firmware = await read('getprop', 'ro.build.fingerprint');
  const locked = await read('getprop', 'ro.boot.flash.locked');
  const battery = await read('dumpsys', 'battery');
  const field = (name) => {
    const rows = battery.split(/\r?\n/).map(line => line.trim()).filter(line => line.startsWith(name + ':'));
    if (rows.length !== 1) return NaN;
    const value = rows[0].slice(name.length + 1).trim();
    return /^\d{1,3}$/.test(value) ? Number(value) : NaN;
  };
  return {
    codename, model, sku, firmware,
    // A fingerprint is a compatibility observation, never proof of origin or release trust.
    sourceOs: /^google\/shiba\/shiba:[^:\s]+:user\/release-keys$/.test(firmware) ? 'stock' : 'unknown',
    bootloaderState: locked === '1' ? 'locked' : locked === '0' ? 'unlocked' : 'unknown',
    batteryPercent: field('scale') === 100 && !/updates stopped/i.test(battery) ? field('level') : NaN,
  };
}

// One foreground chat request and one device. This client has no way to issue a write plan.
export function createShibaClient({ channel, access, probe, getHost, timeoutMs = 60_000 }) {
  if (!['desktop', 'webusb'].includes(channel) || typeof probe !== 'function' ||
      typeof getHost !== 'function' || !Number.isInteger(timeoutMs) || timeoutMs < 1 || timeoutMs > 120_000) {
    throw new TypeError('Expected a local transport and a release resolver');
  }
  let session, timer;
  let disposed = false;
  const controller = new AbortController();
  const result = () => ({ ...session });
  const finish = (status, reason) => {
    if (session?.status !== 'checking') return;
    clearTimeout(timer);
    session = { session_id: session.session_id, intent: session.intent, status,
      ...(reason ? { reason } : {}), closed: true, preflight_only: true };
    controller.abort();
  };
  async function run() {
    try {
      controller.signal.throwIfAborted();
      const selected = await access.selectedDevice(controller.signal);
      if (!selected) return finish('blocked', 'phone_disconnected');
      controller.signal.throwIfAborted();
      const observed = await probe(selected, controller.signal);
      controller.signal.throwIfAborted();
      if (observed?.codename !== 'shiba' || observed.model !== 'Pixel 8') {
        return finish('blocked', 'device_mismatch');
      }
      const host = await getHost();
      controller.signal.throwIfAborted();
      if (await access.selectedDevice(controller.signal) !== selected) return finish('blocked', 'phone_disconnected');
      const checked = checkShibaStock('install', observed, host);
      if (checked.status === 'checking') finish('checked');
      else finish('blocked', checked.reason);
    } catch (error) {
      if (controller.signal.aborted) return;
      const reason = error?.name === 'NotSupportedError' ? 'transport_unsupported'
        : error?.name === 'NotAllowedError' ? 'permission_denied' : 'phone_disconnected';
      finish('blocked', reason);
    }
  }
  return {
    channel,
    environment: () => access.environment(),
    requestAccess: () => access.requestAccess(),
    check(intent) {
      if (session) return result();
      session = { session_id: crypto.randomUUID(), intent, status: 'checking' };
      if (disposed) finish('stopped');
      else if (intent !== 'install') finish('blocked', 'unsupported');
      else {
        timer = setTimeout(() => finish('blocked', 'check_timeout'), timeoutMs);
        void run();
      }
      return result();
    },
    status(id) {
      return session && id === session.session_id ? result() : null;
    },
    stop(id) {
      if (!session || id !== session.session_id) return null;
      finish('stopped');
      return result();
    },
    dispose() {
      disposed = true;
      controller.abort();
      finish('stopped');
      access.dispose();
    },
  };
}
