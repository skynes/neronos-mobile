// The Neron host owns authentication, session isolation and MCP transport.
import { callTool as callInstall, tools as installTools } from '../neronos-install/tools.mjs';
import { phoneTool } from './registry.mjs';
export { listPhoneTools, readResult as validatePhoneRead } from './registry.mjs';

const blocked = (reason) => ({ status: 'blocked', reason });

async function callPhone(tool, args, currentPhone, context, enabled) {
  const input = tool.parse(args);
  if (!input) return blocked('invalid_request');
  // Resolve the authorized handset afresh, independently of the installer client.
  const capability = tool.capability === 'exec.run' && input.program.startsWith('root_') ? 'exec.root' : tool.capability;
  const phone = await currentPhone(context, capability);
  if (!phone) return blocked('phone_unavailable');
  if (!Array.isArray(phone.capabilities) || !phone.capabilities.includes(capability)) {
    return blocked('unsupported');
  }
  return tool.run(phone, input, enabled, capability);
}

export function createNeronOsMcp(currentClient, { currentPhone, enabledPhoneTools = [], workshop } = {}) {
  if (typeof currentClient !== 'function') throw new TypeError('A current-client resolver is required');
  return createCatalog(currentClient, currentPhone, enabledPhoneTools, workshop);
}

export function createPhoneMcp(currentPhone, enabledPhoneTools = []) {
  return createCatalog(null, currentPhone, enabledPhoneTools);
}

function createCatalog(currentClient, currentPhone, enabledPhoneTools, workshop) {
  if (!Array.isArray(enabledPhoneTools)) throw new TypeError('Expected a list of phone tools');
  if (enabledPhoneTools.length && typeof currentPhone !== 'function') {
    throw new TypeError('A current-phone resolver is required');
  }
  const catalog = new Map((currentClient ? installTools : []).map((spec) => [spec.name, {
    spec, call: async (args, context) => callInstall(await currentClient(context), spec.name, args),
  }]));
  if (workshop !== undefined) {
    if (workshop?.spec?.name !== 'nos_workshop_request' || typeof workshop.call !== 'function') {
      throw new TypeError('Expected a Workshop capability request tool');
    }
    catalog.set(workshop.spec.name, workshop);
  }
  for (const name of enabledPhoneTools) {
    const tool = phoneTool(name);
    if (!tool || catalog.has(name)) throw new TypeError('Unknown or duplicate phone tool');
    catalog.set(name, {
      spec: tool.spec, call: (args, context) => callPhone(tool, args, currentPhone, context, catalog),
    });
  }

  return {
    'tools/list'() {
      return { tools: structuredClone(Array.from(catalog.values(), ({ spec }) => spec)) };
    },
    async 'tools/call'(params, context) {
      const tool = catalog.get(params?.name);
      if (!tool) throw Object.assign(new Error('Unknown NeronOS tool'), { code: -32602 });
      let result;
      try {
        result = await tool.call(params.arguments === undefined ? {} : params.arguments, context);
      } catch {
        // Don't expose transport errors or replay calls with uncertain outcomes.
        result = { status: 'unknown' };
      }
      return {
        content: [{ type: 'text', text: JSON.stringify(result) }],
        structuredContent: result,
        isError: result.status === 'unknown' || result.status === 'blocked',
      };
    },
  };
}
