// SPDX-License-Identifier: Apache-2.0
import { execFile } from 'node:child_process';
import { isAbsolute } from 'node:path';
import { promisify } from 'node:util';
import { createShibaClient, readShiba } from './shiba-client.mjs';

const exec = promisify(execFile);

// Construct in the foreground Desktop worker. The absolute SDK path and local consent UI
// belong to the host. Never accept an executable, command or device ID from the chat.
export function createDesktopShiba({ adbPath, showPrompt, onChange, getHost, timeoutMs, execute = exec }) {
  if (!isAbsolute(adbPath) || typeof showPrompt !== 'function') throw new TypeError('Missing local ADB or approval UI');
  let state = { access: 'prompt' };
  let selected;
  const lifetime = new AbortController();
  async function adb(args, signal = lifetime.signal) {
    // Force a local daemon even if the parent has an ADB_SERVER_SOCKET override.
    const { stdout } = await execute(adbPath, ['-H', '127.0.0.1', '-P', '5037', ...args],
      { signal, timeout: 8000, maxBuffer: 16384, windowsHide: true, shell: false, encoding: 'utf8' });
    return stdout.trim();
  }
  async function identify(signal = lifetime.signal) {
    // -d rejects multiple USB phones. -t pins subsequent reads to this connection,
    // including when another phone with the same model appears mid-check.
    const serial = await adb(['-d', 'get-serialno'], signal);
    if (!serial || serial === 'unknown' || /\s/.test(serial)) return null;
    const devices = (await adb(['devices', '-l'], signal)).split(/\r?\n/).map(line => line.trim().split(/\s+/));
    const match = devices.filter(row => row[0] === serial && row[1] === 'device');
    if (match.length !== 1) return null;
    const id = match[0].find(field => /^transport_id:[1-9]\d*$/.test(field));
    return id ? { serial, transport: id.slice('transport_id:'.length) } : null;
  }
  function publish(info) {
    if (lifetime.signal.aborted) return;
    state = info;
    onChange?.({ ...state });
  }
  const access = {
    environment() { return { ...state }; },
    requestAccess() {
      if (state.access !== 'prompt') return { ...state };
      state = { access: 'pending' };
      let choosing = false;
      const cancel = () => {
        if (state.access === 'pending') publish({ access: 'denied' });
      };
      async function choose() {
        if (choosing || state.access !== 'pending') return;
        choosing = true;
        let phone;
        try { phone = await identify(); } catch { /* Local errors may contain private IDs. */ }
        if (state.access !== 'pending') return;
        selected = phone;
        publish(selected ? { access: 'granted' } : { access: 'unavailable', reason: 'usb_unavailable' });
      }
      try { showPrompt({ choose, cancel }); } catch { cancel(); }
      return { ...state };
    },
    async selectedDevice(signal) {
      if (state.access !== 'granted') return null;
      const current = await identify(signal);
      if (!current || current.serial !== selected?.serial || current.transport !== selected?.transport) {
        publish({ access: 'unavailable', reason: 'phone_disconnected' });
        return null;
      }
      return selected;
    },
    dispose() {
      state = { access: 'unavailable', reason: 'session_unavailable' };
      selected = null;
      lifetime.abort();
    },
  };
  return createShibaClient({ channel: 'desktop', access, getHost, timeoutMs,
    probe: (phone, signal) => readShiba(args => adb(['-t', phone.transport, 'shell', ...args], signal), signal) });
}
