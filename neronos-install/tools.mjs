// Agent side only. The host binds one authenticated, foreground client per chat.
// USB, device identity and approval live behind that client's local interface.
const id = { type: 'string', pattern: '^[A-Za-z0-9_-]{16,96}$' };
const intent = { type: 'string', enum: ['install', 'restore_stock'] };

function tool(name, description, properties) {
  return {
    name, description,
    inputSchema: {
      type: 'object', properties, required: Object.keys(properties), additionalProperties: false,
    },
  };
}

export const tools = [
  tool('nos_environment', 'Read the current Neron client capabilities and USB permission without prompting. Never ask the owner to choose a client. Suggest Desktop only on desktop_required.', {}),
  tool('nos_check', 'Read neronos-install.md. Check the current environment, request missing USB access locally, then check the phone without writing. Wait on awaiting_permission. Use restore_stock only when explicitly requested.', { intent }),
  tool('nos_status', 'Read the current local installation session. After a disconnect or timeout, check status before taking action.', { session_id: id }),
  tool('nos_review', 'Show the exact checked plan in the local Neron client for owner review. Only the owner can confirm there.', { session_id: id, plan_id: id }),
  tool('nos_stop', 'Request cancellation at a safe boundary. Wait for a stopped or recovery status.', { session_id: id }),
];

const states = new Set([
  'choose_usb', 'checking', 'checked', 'blocked', 'ready', 'awaiting_owner', 'awaiting_phone',
  'writing', 'reconnecting', 'verifying', 'verified', 'stopping', 'stopped',
  'recovery_required', 'unknown',
]);
// A failed phone check, a refused permission or a timeout must never switch clients.
const transportLimits = new Set(['webusb_unavailable', 'transport_unsupported', 'permission_unavailable']);
const reasons = new Set([
  'usb_unavailable', 'device_mismatch', 'firmware_mismatch', 'low_battery', 'backup_needed',
  'unsupported', 'release_unavailable', 'signature_invalid', 'reconnect_required',
  'plan_expired', 'owner_declined', 'busy', 'session_unavailable',
  'permission_denied', 'phone_disconnected', 'check_timeout', ...transportLimits,
]);
const validId = (value) => typeof value === 'string' && /^[A-Za-z0-9_-]{16,96}$/.test(value);
const failure = (reason) => ({ status: 'blocked', reason });

function accessResult(client, info) {
  switch (info?.access) {
    case 'granted': return { status: 'available' };
    case 'prompt': return { status: 'permission_required' };
    case 'pending': return { status: 'awaiting_permission' };
    case 'denied': return failure('owner_declined');
    case 'busy': return failure('busy');
    case 'unavailable': {
      const reason = info.reason;
      if (transportLimits.has(reason)) {
        if (client.channel === 'webusb' && info.desktop_supported !== false) {
          return { status: 'desktop_required', reason };
        }
        return failure(reason);
      }
      return failure(reasons.has(reason) ? reason : 'usb_unavailable');
    }
    default: return { status: 'unknown' };
  }
}

async function preflight(client, interactive) {
  if (typeof client.environment !== 'function') return failure('client_unavailable');
  const initial = await client.environment();
  const before = accessResult(client, initial);
  if (!interactive || before.status !== 'permission_required') return before;
  if (typeof client.requestAccess !== 'function') return failure('client_unavailable');
  const requested = await client.requestAccess();
  // A completed prompt is not proof that the grant still exists.
  const after = requested?.access === 'granted' ? await client.environment() : requested;
  if (after?.access === 'prompt') return failure('permission_lost');
  const desktop_supported = [initial, requested, after].every((info) => info?.desktop_supported !== false);
  return accessResult(client, { ...after, desktop_supported });
}

function validInput(schema, args) {
  if (!args || typeof args !== 'object' || Array.isArray(args)) return false;
  return Object.keys(args).length === schema.required.length &&
    schema.required.every((key) => Object.hasOwn(args, key) &&
      (key === 'intent' ? intent.enum.includes(args[key]) : validId(args[key])));
}

// Do not send USB serials, raw logs, image paths, arbitrary client text or approvals to the LLM.
function report(value, expectedSession) {
  if (!value || !validId(value.session_id) ||
      (expectedSession && value.session_id !== expectedSession) ||
      !states.has(value.status) || !intent.enum.includes(value.intent)) {
    return { status: 'unknown' };
  }
  const { session_id, status, intent: action } = value;
  const result = { session_id, status, intent: action };
  if (status === 'ready') {
    if (!validId(value.plan_id)) return failure('plan_expired');
    result.plan_id = value.plan_id;
  }
  if (reasons.has(value.reason)) result.reason = value.reason;
  if (Number.isInteger(value.progress) && value.progress >= 0 && value.progress <= 100) {
    result.progress = value.progress;
  }
  return result;
}

function checkResult(client, value, { session_id, intent }) {
  const r = report(value, session_id);
  if (intent && (r.intent !== intent || !['choose_usb', 'checking', 'checked', 'blocked', 'ready'].includes(r.status))) {
    return { status: 'unknown' };
  }
  // The USB limitation may be discovered asynchronously, after identifying the phone.
  // Changing clients is allowed only after the original read-only check is closed.
  if (r.status === 'blocked' && transportLimits.has(r.reason) &&
      value.closed === true && value.preflight_only === true) {
    return accessResult(client, { access: 'unavailable', reason: r.reason,
      desktop_supported: value.desktop_supported });
  }
  return r;
}

// client is provided by the host, never chosen by model-supplied arguments.
// review() must atomically recheck the plan and only open the trusted local prompt.
export async function callTool(client, name, args) {
  const spec = tools.find((t) => t.name === name);
  if (!spec || !validInput(spec.inputSchema, args)) return failure('invalid_request');
  if (!client || !['webusb', 'desktop'].includes(client.channel)) return failure('client_unavailable');
  try {
    const session = args.session_id;
    if (name === 'nos_environment') return await preflight(client, false);
    if (name === 'nos_check') {
      const access = await preflight(client, true);
      if (access.status !== 'available') return access;
      return checkResult(client, await client.check(args.intent), args);
    }
    if (name === 'nos_status') return checkResult(client, await client.status(session), args);
    if (name === 'nos_stop') return report(await client.stop(session), session);

    const current = report(await client.status(session), session);
    if (current.status !== 'ready') return current;
    if (current.plan_id !== args.plan_id) return failure('plan_expired');
    const response = report(await client.review(session, args.plan_id), session);
    if (response.intent !== current.intent || !['awaiting_owner', 'blocked'].includes(response.status)) {
      return { status: 'unknown' };
    }
    return response;
  } catch {
    // An RPC timeout cannot tell us whether the client acted. Never replay it here.
    return { status: 'unknown' };
  }
}
