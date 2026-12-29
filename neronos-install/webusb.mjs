// One instance per foreground chat and user request. USBDevice objects stay in the tab.
// Only pass USB filters from a verified release profile, never from tool arguments.
export function createWebUsbAccess({ filters, showPrompt, onChange, scope = globalThis }) {
  const validId = (id) => Number.isInteger(id) && id >= 0 && id <= 65535;
  if (!Array.isArray(filters) || !filters.length ||
      !filters.every((f) => validId(f?.vendorId) && validId(f?.productId))) {
    throw new TypeError('Expected approved vendor and product IDs');
  }
  if (typeof showPrompt !== 'function') throw new TypeError('A local USB prompt is required');
  const allowed = filters.map(({ vendorId, productId }) => ({ vendorId, productId }));
  const matches = (device) => allowed.some((f) =>
    f.vendorId === device?.vendorId && f.productId === device?.productId);
  const unavailable = (reason) => ({ access: 'unavailable', reason });
  const denied = () => ({ access: 'denied' });
  const pending = () => ({ access: 'pending' });
  let selection = null;
  let prompt = null;
  let stopped = null;

  function errorState(error) {
    if (['NotFoundError', 'NotAllowedError', 'AbortError'].includes(error?.name)) return denied();
    if (error?.name === 'SecurityError') return unavailable('permission_unavailable');
    return { access: 'unknown' };
  }

  async function environment() {
    if (stopped) return stopped;
    if (prompt) return pending();
    try {
      const usb = scope.navigator?.usb;
      if (!scope.isSecureContext || typeof usb?.getDevices !== 'function' ||
          typeof usb.requestDevice !== 'function') return unavailable('webusb_unavailable');
      const phones = (await usb.getDevices()).filter(matches);
      if (stopped) return stopped;
      if (prompt) return pending();
      // Never replace a selected handset with a second phone that happens to match.
      if (selection && !phones.includes(selection)) return unavailable('phone_disconnected');
      if (!selection && phones.length === 1) selection = phones[0];
      return { access: selection ? 'granted' : 'prompt' };
    } catch (error) {
      return errorState(error);
    }
  }

  async function requestAccess() {
    const current = await environment();
    if (current.access !== 'prompt' || stopped || prompt) return stopped ?? (prompt ? pending() : current);
    const token = {};
    prompt = token;
    let choosing = false;
    function finish(state, device = null) {
      if (prompt !== token) return;
      prompt = null;
      selection = device;
      if (!device) stopped = state;
      onChange?.(state);
    }
    // The local card calls choose directly in its click handler. Do not await anything
    // before requestDevice: browsers require transient user activation.
    async function choose() {
      if (prompt !== token || choosing) return;
      choosing = true;
      let device;
      try {
        device = await scope.navigator.usb.requestDevice({ filters: allowed });
      } catch (error) {
        finish(errorState(error));
        return;
      }
      if (!matches(device)) return finish(unavailable('device_mismatch'));
      finish({ access: 'granted' }, device);
    }
    try {
      showPrompt({ choose, cancel: () => finish(denied()) });
    } catch {
      finish({ access: 'unknown' });
    }
    return stopped ?? pending();
  }

  return {
    environment, requestAccess,
    async selectedDevice() {
      return (await environment()).access === 'granted' ? selection : null;
    },
    dispose() {
      prompt = null;
      selection = null;
      stopped = unavailable('session_unavailable');
    },
  };
}
