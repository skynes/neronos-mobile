import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createNeronOsMcp, createPhoneMcp } from '../neronos-mcp/mcp.mjs';

test('environment inspection never prompts; declining USB access stops preflight', async () => {
  const calls = [];
  const api = createNeronOsMcp(() => ({
    channel: 'webusb',
    environment() { calls.push('inspect'); return { access: 'prompt' }; },
    requestAccess() { calls.push('prompt'); return { access: 'denied' }; },
    check() { calls.push('check'); },
  }));
  const inspection = await api['tools/call']({ name: 'nos_environment' });
  assert.deepEqual(inspection.structuredContent, { status: 'permission_required' });
  assert.deepEqual(calls, ['inspect']);
  const result = await api['tools/call']({ name: 'nos_check', arguments: { intent: 'install' } });
  assert.deepEqual(result.structuredContent, { status: 'blocked', reason: 'owner_declined' });
  assert.deepEqual(calls, ['inspect', 'inspect', 'prompt']);
});

test('phone reads require explicit enablement and a currently authorized phone', async () => {
  const request = { name: 'nos_device_battery' };
  let reads = 0;
  let phone = {
    capabilities: ['device.battery'],
    readDevice() { reads++; return { level_percent: 72, charging: false, extra: 'omit' }; },
  };
  const resolve = () => phone;
  const disabled = createPhoneMcp(resolve);
  assert.deepEqual(disabled['tools/list']().tools, []);
  await assert.rejects(disabled['tools/call'](request), { code: -32602 });
  const api = createPhoneMcp(resolve, [request.name]);
  const result = await api['tools/call'](request);
  assert.deepEqual(result.structuredContent, { status: 'done', data: { level_percent: 72, charging: false } });
  phone = null;
  const revoked = await api['tools/call'](request);
  assert.deepEqual(revoked.structuredContent, { status: 'blocked', reason: 'phone_unavailable' });
  assert.equal(reads, 1);
});

test('a failed read is not replayed and its transport error stays private', async () => {
  let attempts = 0;
  const api = createPhoneMcp(() => ({
    capabilities: ['device.battery'],
    readDevice() { attempts++; throw new Error('synthetic transport detail'); },
  }), ['nos_device_battery']);
  const result = await api['tools/call']({ name: 'nos_device_battery' });
  assert.equal(attempts, 1);
  assert.equal(result.isError, true);
  assert.deepEqual(result.structuredContent, { status: 'unknown' });
  assert.doesNotMatch(JSON.stringify(result), /synthetic transport detail/);
});
