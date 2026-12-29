export async function previewSettings(phone, requested, properties) {
  const current = await phone.readHomeAppearance(Object.keys(requested));
  const changes = {};
  for (const [key, after] of Object.entries(requested)) {
    const before = current?.[key];
    if (!properties[key].enum.includes(before)) return { status: 'unknown' };
    if (before !== after) changes[key] = { before, after };
  }
  return { status: 'preview', changes };
}
