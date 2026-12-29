import registry from './registry/neronos-tools.json' with { type: 'json' };
import cloudTools from './registry/cloud-tools.json' with { type: 'json' };
import storeCatalog from './registry/neronos-stores.json' with { type: 'json' };
import { previewSettings } from './settings.mjs';

const tools = new Map();
if (registry.version !== 1) throw new TypeError('Unsupported phone registry version');
for (const entry of structuredClone(registry.tools)) {
  if (tools.has(entry.name) || !['read', 'proposal', 'preview', 'control'].includes(entry.mode)) {
    throw new TypeError('Invalid phone registry entry');
  }
  tools.set(entry.name, entry);
}

export function listPhoneTools() {
  return structuredClone([...tools.values()].map(({ name, capability, mode, description, inputSchema }) =>
    ({ name, capability, mode, description, inputSchema })));
}

function parse(schema, args) {
  if (!args || typeof args !== 'object' || Array.isArray(args)) return null;
  const input = Object.fromEntries(Object.entries(args));
  if (Object.keys(input).length < (schema.minProperties ?? 0) ||
      schema.required?.some((key) => !Object.hasOwn(input, key))) return null;
  for (const [key, value] of Object.entries(input)) {
    if (!Object.hasOwn(schema.properties, key)) return null;
    const field = schema.properties[key];
    if (field.type === 'array') {
      if (!Array.isArray(value) || value.length < (field.minItems ?? 0) || value.length > field.maxItems ||
          new Set(value).size !== value.length || !Array.from(value).every(item => field.items.enum.includes(item))) return null;
      input[key] = [...value];
      continue;
    }
    if (field.type === 'integer' ? !Number.isSafeInteger(value) || value < field.minimum || value > field.maximum : typeof value !== field.type) return null;
    if (field.pattern && (!new RegExp(field.pattern, 'u').test(value) || (field !== schema.properties.text && value.trim() !== value) ||
        !value.isWellFormed() || [...value].length > field.maxLength)) return null;
    if (field.enum && !field.enum.includes(value)) return null;
  }
  return input;
}

const validId = value => typeof value === 'string' && /^[a-zA-Z0-9_-]{1,64}$/.test(value);
const storeIds = new Set(storeCatalog.stores.map(store => store.id));
const programs = tools.get('nos_exec').inputSchema.properties.program.enum;
const sources = tools.get('nos_store_search').inputSchema.properties.source.enum.slice(2);
const storeId = value => typeof value === 'string' && /^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(value);
const packageName = value => typeof value === 'string' && value.length <= 255 && /^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$/.test(value);

function hotspotMetrics(data, result) {
  if (typeof data.wifi_tethered !== 'boolean') return;
  const count = data.connected_clients;
  if (Number.isSafeInteger(count) && count >= 0 && count <= 255 && (data.wifi_tethered || count === 0)) {
    result.connected_clients = count;
  }
  if (data.wifi_tethered && [data.from_clients_bytes,data.to_clients_bytes].every(value => Number.isSafeInteger(value) && value >= 0)) {
    result.from_clients_bytes = data.from_clients_bytes;
    result.to_clients_bytes = data.to_clients_bytes;
  }
}

const journalTools = new Set([...tools.keys(), ...cloudTools.map(tool => tool.name), 'nos_hands_open', 'unknown']);
const journalSources = new Set(['LAN', 'PEER', 'BACKGROUND', 'WORKER', 'LOCAL_CHAT', 'LOCAL_VOICE', 'AGENT_CHAT', 'SCHEDULED']);
const journalStatuses = new Set(`done ok completed reported listed created observed active closed verified reset
  already_connected already_set already_installed connected disconnected started saved forgotten_locally installed
  applied sent updated unchanged validated renamed pending_confirmation pending_execution awaiting_local_input submitted
  dispatched downloading waiting_store waiting_appgallery external_search queued running starting stopping consent_required
  exception failed blocked denied unavailable busy cancelled timeout expired not_found invalid_input unsupported not_ready
  permission_denied wifi_disabled network_not_visible save_failed unsupported_security invalid_config probe_failed
  engine_unavailable update_failed stale_frame stale_state no_unique_target no_unique_field accessibility_required
  window_unavailable frame_too_large isolation_unavailable scenario_missing schedule_failed stopped unknown start_failed
  network_unavailable other_vpn_active not_running probe_required nodes_failed pinned_routes kept_previous test_required
  source_unavailable registration_rate_limited no_new_nodes no_healthy_nodes
  secret_unavailable unclassified`.split(/\s+/));

function journalMetrics(log) {
  const unsigned = value => Number.isSafeInteger(value) && value >= 0;
  if (!unsigned(log?.count) || log.count > 512 || (log.count && !unsigned(log.since_ms))
      || !Array.isArray(log.tools) || log.tools.length > 160 || !Array.isArray(log.recent)
      || log.recent.length !== Math.min(24, log.count)) return null;
  const report = {count:log.count, tools:[], recent:[]};
  if (log.count) report.since_ms = log.since_ms;
  const seen = new Set();
  let total = 0;
  for (const row of log.tools) {
    if (!journalTools.has(row?.tool) || seen.has(row.tool)) return null;
    const {tool,count,succeeded,failed,pending,unclassified,avg_ms,p95_ms,max_ms} = row;
    if (![count,succeeded,failed,pending,unclassified,avg_ms,p95_ms,max_ms].every(unsigned)
        || !count || succeeded + failed + pending + unclassified !== count || avg_ms > max_ms || p95_ms > max_ms) return null;
    const summary = {tool,count,succeeded,failed,pending,unclassified,avg_ms,p95_ms,max_ms};
    if (failed && journalStatuses.has(row.last_error)) summary.last_error = row.last_error;
    report.tools.push(summary);
    seen.add(tool);
    total += count;
  }
  if (total !== log.count) return null;
  for (const row of log.recent) {
    if (!seen.has(row?.tool) || !journalSources.has(row.source) || !unsigned(row.time_ms) || !unsigned(row.duration_ms)) return null;
    const {tool,source,time_ms,duration_ms} = row;
    const event = {tool,source,time_ms,duration_ms};
    if (typeof row.caller === 'string' && /^[a-zA-Z0-9_-]{12}$/.test(row.caller)) event.caller = row.caller;
    if (typeof row.success === 'boolean') event.success = row.success;
    if (journalStatuses.has(row.status)) event.status = row.status;
    report.recent.push(event);
  }
  return report;
}

export function readResult(capability, data, input = {}) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) return null;
  switch (capability) {
    case 'vpn.status': {
      if (!['running','starting','stopping','stopped','start_failed','engine_unavailable'].includes(data.status)) return null;
      const result = {status:data.status};
      if (['best','leastPing','random'].includes(data.strategy)) result.strategy = data.strategy;
      return result;
    }
    case 'hotspot.status': {
      const result = {};
      hotspotMetrics(data, result);
      for (const key of ['wifi_tethered','vpn','tethering_vpn_allowed']) {
        if (typeof data[key] === 'boolean') result[key] = data[key];
      }
      return Object.keys(result).length ? result : null;
    }
    case 'device.diagnose': {
      if (data.scope !== input.scope) return null;
      const result = {scope:input.scope};
      if (['neron','all'].includes(input.scope)) {
        const journal = journalMetrics(data.mcp);
        if (journal) result.mcp = journal;
      }
      if (['all','battery'].includes(input.scope) && Number.isSafeInteger(data.cycle_count) && data.cycle_count >= 0)
        result.cycle_count = data.cycle_count;
      for (const key of ['cpu_count','ram_available_mb','ram_total_mb','thermal_status','battery_percent',
        'battery_health','battery_temp_deci_c','storage_free_mb','storage_total_mb','stale_apks','stale_bytes','uptime_ms']) {
        if (Number.isSafeInteger(data[key])) result[key] = data[key];
      }
      if (['network','all'].includes(input.scope)) {
        hotspotMetrics(data, result);
        for (const key of ['wifi_tethered','tethering_vpn_allowed']) {
          if (typeof data[key] === 'boolean') result[key] = data[key];
        }
      }
      for (const key of ['low_ram','charging','saver','connected','validated','metered','wifi','vpn','bridge','termux_trusted']) {
        if (typeof data[key] === 'boolean') result[key] = data[key];
      }
      return Object.keys(result).length > 1 ? result : null;
    }
    case 'exec.list': {
      if (!Array.isArray(data.sessions) || data.sessions.length > 8) return null;
      const sessions = data.sessions.map(item => readResult('exec.status',item,{request_id:item?.request_id}));
      return sessions.every(Boolean) ? {sessions} : null;
    }
    case 'exec.session': case 'exec.write': case 'exec.status': case 'exec.read': case 'exec.stop': {
      const {request_id,program,phase} = data;
      if (!validId(request_id) || !/^exec-[a-f0-9-]{36}$/.test(request_id) ||
          (input.request_id && request_id !== input.request_id) || (input.program && program !== input.program) ||
          !parse(tools.get('nos_exec_session').inputSchema,{program}) || !['waiting','done','closed'].includes(phase)) return null;
      const result = {request_id,program,phase};
      if (capability === 'exec.read' && phase === 'done') {
        if (typeof data.stdout !== 'string' || typeof data.truncated !== 'boolean') return null;
        result.stdout = data.stdout.slice(0,4096);
        result.truncated = data.truncated || data.stdout.length > 4096;
      }
      return result;
    }
    case 'app.info': {
      const strings = ['package','label','version_name'];
      if (!packageName(data.package) || data.package !== input.package ||
          !strings.every(key => typeof data[key] === 'string' && data[key].length <= 512) ||
          !(data.launch_activity === null || typeof data.launch_activity === 'string' && data.launch_activity.length <= 512) ||
          !Number.isSafeInteger(data.version_code) || data.version_code < 0 ||
          !Number.isSafeInteger(data.first_install_time_ms) || data.first_install_time_ms < 0 ||
          !Number.isSafeInteger(data.last_update_time_ms) || data.last_update_time_ms < 0 ||
          ![data.enabled, data.system, data.launchable, data.usage_access].every(value => typeof value === 'boolean') ||
          !Number.isSafeInteger(data.uid) || data.uid < 0 ||
          !Number.isSafeInteger(data.target_sdk) || data.target_sdk < 0 ||
          ![data.installer_package, data.last_used_time_ms, data.foreground_time_ms_30d]
            .every(value => value === null || typeof value === 'string' || Number.isSafeInteger(value) && value >= 0)) return null;
      return {
        package: data.package, label: data.label, version_name: data.version_name, version_code: data.version_code,
        first_install_time_ms: data.first_install_time_ms, last_update_time_ms: data.last_update_time_ms,
        enabled: data.enabled, system: data.system, uid: data.uid, target_sdk: data.target_sdk,
        launchable: data.launchable, launch_activity: data.launch_activity, installer_package: data.installer_package,
        usage_access: data.usage_access, last_used_time_ms: data.last_used_time_ms,
        foreground_time_ms_30d: data.foreground_time_ms_30d
      };
    }
    case 'store.sources':
      if (Array.isArray(data.sources)) return { sources: sources.filter(source => data.sources.includes(source)) };
      break;
    case 'store.search': {
      if (!Array.isArray(data.items) || data.items.length > 54 || !Array.isArray(data.unavailable)) return null;
      const items = [];
      for (const row of data.items) {
        if (!storeId(row?.candidate_ref) || !sources.includes(row.source) ||
            !['auto','all',row.source].includes(input.source) || typeof row.title !== 'string' || !row.title ||
            row.title.length > 96 || /[\p{Cc}\p{Cf}]/u.test(row.title) ||
            !['web','store','apk','github','whatsapp','fdroid'].includes(row.route)) return null;
        const { candidate_ref, source, title, route } = row;
        const item = { candidate_ref, source, title, route };
        if (row.package !== undefined) {
          if (!packageName(row.package)) return null;
          item.package = row.package;
        }
        if (route === 'github') {
          if (typeof row.repository !== 'string' || !/^[\w-]{1,60}\/[\w.-]{1,128}$/.test(row.repository)) return null;
          item.repository = row.repository;
        }
        items.push(item);
      }
      return { items, unavailable: sources.filter(source => data.unavailable.includes(source)) };
    }
    case 'store.status':
    case 'store.app_install': {
      if (!storeId(data.request_id) || capability === 'store.status' && input.request_id !== data.request_id) return null;
      if (!['submitted','pending_confirmation','waiting_store','waiting_appgallery','external_search','already_installed','installed',
        'cancelled','failed','expired','unverified'].includes(data.state)) return null;
      if (!packageName(data.package) && !(data.package === '' && ['external_search','failed'].includes(data.state))) return null;
      return { request_id: data.request_id, state: data.state, package: data.package };
    }
    case 'power.gestures_get': {
      const schema = tools.get('nos_power_gestures_set').inputSchema;
      if (!['double', 'triple'].every(gesture => parse(schema, { gesture, action: data[gesture] }))) return null;
      return { double: data.double, triple: data.triple };
    }
    case 'aod.read': {
      const { available, enabled, customize_ui, profile, night_hours } = data;
      if (![available, enabled, customize_ui].every(value => typeof value === 'boolean') ||
          !['auto','normal','night','charging','stock'].includes(profile) ||
          !parse(tools.get('nos_aod_schedule').inputSchema, { hours: night_hours })) return null;
      const result = { available, enabled, customize_ui, profile, night_hours };
      for (const name of ['normal','night','charging']) {
        if (!parse(tools.get('nos_aod_layout').inputSchema, { profile: name, rows: data[name] })) return null;
        result[name] = data[name];
      }
      for (const key of ['double_line','notifications','pickup','tap','double_tap','pulse']) {
        result[key] = typeof data[key] === 'boolean' ? data[key] : null;
      }
      return result;
    }
    case 'store.list': {
      if (!Array.isArray(data.stores) || data.stores.length !== storeCatalog.stores.length) break;
      const expected = storeCatalog.stores.map(store => store.id);
      const result = [];
      for (let i = 0; i < data.stores.length; i++) {
        const store = data.stores[i];
        if (!store || store.id !== expected[i] || !storeIds.has(store.id) ||
            ![store.name, store.package, store.homepage, store.source_url, store.apk_url]
              .every(value => typeof value === 'string' && value.length <= 2048) ||
            typeof store.installable !== 'boolean' ||
            (store.reason !== undefined && (typeof store.reason !== 'string' || store.reason.length > 512))) break;
        result.push({ id: store.id, name: store.name, package: store.package, homepage: store.homepage,
          source_url: store.source_url, apk_url: store.apk_url, installable: store.installable,
          ...(store.reason === undefined ? {} : { reason: store.reason }) });
      }
      if (result.length === data.stores.length) return { stores: result };
      break;
    }
    case 'device.name':
      if (parse(tools.get('nos_device_rename').inputSchema, { name: data.name })) return { name: data.name };
      break;
    case 'device.info': {
      const { model, release, sdk, build } = data;
      if ([model, release, build].every(value => typeof value === 'string' && value.length <= 128) &&
          Number.isSafeInteger(sdk) && sdk > 0) return { model, release, sdk, build };
      break;
    }
    case 'worker.status': {
      const { system_service, remote_access, connected } = data;
      if ([system_service, remote_access, connected].every(value => value === null || typeof value === 'boolean')) {
        const result = { system_service, remote_access, connected };
        for (const key of ['netbird_available','netbird_connected']) {
          if (typeof data[key] === 'boolean') result[key] = data[key];
        }
        return result;
      }
      break;
    }
    case 'settings.read': {
      if (!Number.isSafeInteger(data.timestamp_ms) || !data.values) break;
      const values = {};
      for (const key of input.keys) {
        const value = data.values[key];
        const numeric = ['brightness', 'screen_timeout_ms'].includes(key);
        values[key] = (numeric ? Number.isSafeInteger(value) && value >= 0 : typeof value === 'boolean') ? value : null;
      }
      return { timestamp_ms: data.timestamp_ms, values };
    }
    case 'exec.programs':
      if (Array.isArray(data.programs)) return { programs: programs.filter(name => data.programs.includes(name)), args: [] };
      break;
    case 'exec.run': {
      const { request_id, exit_code, stdout, stderr, timed_out, truncated } = data;
      if (validId(request_id) && (Number.isInteger(exit_code) || (timed_out && exit_code === null)) &&
          typeof stdout === 'string' && typeof stderr === 'string' && typeof timed_out === 'boolean' && typeof truncated === 'boolean') {
        return { request_id, exit_code, stdout: stdout.slice(0,4096), stderr: stderr.slice(0,4096), timed_out,
          truncated: truncated || stdout.length > 4096 || stderr.length > 4096 };
      }
      break;
    }
    case 'action.status':
    case 'action.cancel':
      if (input.request_id === data.request_id && ['pending_confirmation','executing','done','cancelled','expired','denied','failed','unknown'].includes(data.phase)) {
        return { request_id: input.request_id, phase: data.phase };
      }
      break;
    case 'device.battery_usage': {
      if (data.status === 'unavailable') return {status:'unavailable'};
      const {start_ms,end_ms,discharge_percent,discharge_ms,capacity_mah,total_mah,uid_count,offset,consumers} = data;
      const count = value => Number.isSafeInteger(value) && value >= 0;
      if (![start_ms,end_ms,discharge_percent,discharge_ms,uid_count,offset].every(count) || start_ms >= end_ms ||
          !Number.isFinite(capacity_mah) || !Number.isFinite(total_mah) || offset !== input.offset ||
          !Array.isArray(consumers) || consumers.length !== Math.min(8, Math.max(0,uid_count-offset))) return null;
      const parts = rows => {
        if (!Array.isArray(rows) || rows.length > 128 || !rows.every(row => typeof row?.component === 'string' &&
            /^[a-zA-Z0-9_.: -]{1,96}$/.test(row.component) && Number.isFinite(row.mah) && count(row.duration_ms))) return null;
        return rows.map(({component,mah,duration_ms}) => ({component,mah,duration_ms}));
      };
      const components = parts(data.components);
      if (!components) return null;
      const result = {start_ms,end_ms,discharge_percent,discharge_ms,capacity_mah,total_mah,uid_count,offset,components,consumers:[]};
      for (const row of consumers) {
        const detail = parts(row?.components);
        if (!detail || !count(row.uid) || !Number.isFinite(row.mah) || !Array.isArray(row.packages) ||
            row.packages.length > 256 || !row.packages.every(pkg => pkg === 'android' || packageName(pkg))) return null;
        result.consumers.push({uid:row.uid,mah:row.mah,packages:[...row.packages],components:detail});
      }
      return result;
    }
    case 'device.battery_health': {
      if (typeof data.charging !== 'boolean') return null;
      const result = {charging:data.charging};
      for (const [key, minimum, maximum = 2147483647] of [
        ['level_percent',0,100], ['cycle_count',0], ['remaining_uah',0], ['full_capacity_uah',1],
        ['design_capacity_uah',1], ['voltage_mv',1], ['current_ua',-2147483647], ['average_current_ua',-2147483647]
      ]) {
        if (!(key in data)) continue;
        if (!Number.isInteger(data[key]) || data[key] < minimum || data[key] > maximum) return null;
        result[key] = data[key];
      }
      if (Number.isFinite(data.temperature_c)) result.temperature_c = data.temperature_c;
      if (['ac','usb','wireless','dock','unplugged','unknown'].includes(data.source)) result.source = data.source;
      if (['good','overheat','dead','over_voltage','failure','cold','unknown'].includes(data.health)) result.health = data.health;
      if (result.full_capacity_uah && result.design_capacity_uah)
        result.full_to_design_percent = Math.round(1000 * result.full_capacity_uah / result.design_capacity_uah) / 10;
      return result;
    }
    case 'device.battery': {
      const { level_percent, charging } = data;
      if (Number.isInteger(level_percent) && level_percent >= 0 && level_percent <= 100 &&
          typeof charging === 'boolean') return { level_percent, charging };
      break;
    }
    case 'device.storage': {
      const { available_bytes, total_bytes } = data;
      if (Number.isSafeInteger(available_bytes) && Number.isSafeInteger(total_bytes) &&
          available_bytes >= 0 && available_bytes <= total_bytes) return { available_bytes, total_bytes };
      break;
    }
    case 'device.time': {
      const { time, utc_offset_minutes } = data;
      if (typeof time === 'string' && /^(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d$/.test(time) &&
          Number.isInteger(utc_offset_minutes) && Math.abs(utc_offset_minutes) <= 840) return { time, utc_offset_minutes };
      break;
    }
    case 'device.date': {
      const { date } = data;
      if (typeof date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(date) && Number.isFinite(Date.parse(date)) &&
          new Date(date).toISOString().slice(0, 10) === date) return { date };
    }
  }
  return null;
}

export function phoneTool(name) {
  const entry = tools.get(name);
  if (!entry) return null;
  const { capability, mode, description, inputSchema } = entry;
  const note = mode === 'proposal' ? ' Requires owner confirmation unless the phone policy explicitly authorizes automatic completion. Never infer completion.' : '';
  return {
    capability,
    spec: { name, description: description + note, inputSchema: structuredClone(inputSchema) },
    parse(args) {
      const input = parse(inputSchema, args);
      if (input && capability === 'device.battery_usage' && (input.hours + input.end_hours_ago > 168 ||
          input.hours === 0 && input.end_hours_ago !== 0)) return null;
      if (input && capability === 'hotspot.rename' && new TextEncoder().encode(input.name).length > 32) return null;
      if (input && capability === 'exec.run') {
        const options = {df:['','-h'], uname:['','-m','-r'], id:['-u'], getconf:['PAGE_SIZE','_NPROCESSORS_ONLN']};
        if (!(options[input.program] ?? ['']).includes(input.args[0] ?? '')) return null;
      }
      if (input && capability === 'aod.layout') {
        const kinds = input.rows.split(';').map(row => row.split(':')[0]);
        if (new Set(kinds).size !== kinds.length) return null;
      }
      return input;
    },
    async run(phone, input, enabled, authorized = capability) {
      if (capability === 'exec.run' && input.program.startsWith('root_')) {
        const diagnostic = ['root_uid', 'root_selinux'].includes(input.program);
        const method = diagnostic ? 'rootDiagnostic' : 'rootAction';
        if (authorized !== 'exec.root' || typeof phone[method] !== 'function') {
          return { status: 'blocked', reason: 'unsupported' };
        }
        const result = await phone[method](input.program, input.timeout_ms);
        if (result?.status === 'blocked') return { status: 'blocked', reason: 'denied' };
        if (!validId(result?.request_id)) return { status: 'unknown' };
        if (result.status === 'pending_confirmation') return { status: result.status, request_id: result.request_id };
        const expected = {root_uid:'0', root_selinux:'Enforcing', root_saver_on:'on', root_saver_off:'off'}[input.program];
        if (!expected) return { status: 'unknown' };
        if (result.status !== 'done' || result.value !== expected) return { status: 'unknown' };
        return { status: 'done', data: { request_id: result.request_id, stdout: expected, stderr: '',
          exit_code: 0, timed_out: false, truncated: false } };
      }
      if (capability === 'phone.capabilities') {
        const available = [...tools.values()].filter(entry => enabled.has(entry.name) && phone.capabilities.includes(entry.capability));
        return { status: 'done', data: { tools: available.map(({name, mode}) => ({ name, mode })) } };
      }
      if (mode === 'preview') return previewSettings(phone, input, inputSchema.properties);
      if (mode === 'proposal') {
        if (typeof phone.proposeAction !== 'function') return { status: 'blocked', reason: 'unsupported' };
        const result = await phone.proposeAction(capability, input);
        if (result?.status === 'pending_confirmation') return { status: 'pending_confirmation',
          ...(validId(result.request_id) ? { request_id: result.request_id } : {}) };
        if (result?.status === 'blocked') return { status: 'blocked', reason: 'denied' };
        if (result?.status === 'done' && ['app.start', 'app.stop'].includes(capability) &&
            result.data && typeof result.data === 'object' && !Array.isArray(result.data)) {
          return { status: 'done', data: structuredClone(result.data) };
        }
        return { status: 'unknown' };
      }
      const method = mode === 'control' ? 'controlDevice' : 'readDevice';
      if (typeof phone[method] !== 'function') return { status: 'blocked', reason: 'unsupported' };
      const data = readResult(capability, await phone[method](capability, input), input);
      if (data && ['store.app_install','store.status'].includes(capability)) {
        return { status: data.state === 'installed' ? 'done' : data.state, data };
      }
      if (data && capability === 'exec.programs') data.programs = data.programs.filter(name => {
        if (!name.startsWith('root_')) return true;
        const method = ['root_uid', 'root_selinux'].includes(name) ? 'rootDiagnostic' : 'rootAction';
        return phone.capabilities.includes('exec.root') && typeof phone[method] === 'function';
      });
      return data ? { status: 'done', data } : { status: 'unknown' };
    },
  };
}
