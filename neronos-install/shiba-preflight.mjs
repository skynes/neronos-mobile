// Local, read-only stage of client.check(). The host supplies a verified release
// and one exact compatibility row. Observations never supply trust or consent.
const blocked = (reason) => ({ status: 'blocked', reason });
const identifier = (value) => typeof value === 'string' && value.length > 0 && value.trim() === value;
const percent = (value) => Number.isInteger(value) && value >= 0 && value <= 100;

export function checkShibaStock(intent, observed, host) {
  if (intent !== 'install') return blocked('unsupported');

  const release = host?.release;
  if (release?.available !== true || release.revoked !== false) return blocked('release_unavailable');
  if (release.signatureVerified !== true) return blocked('signature_invalid');
  if (release.filesVerified !== true) return blocked('release_unavailable');

  const profile = release.profile;
  if (!identifier(profile?.sku) || !identifier(profile.firmware) || !percent(profile.minBatteryPercent)) {
    return blocked('release_unavailable');
  }
  if (profile.codename !== 'shiba' || profile.model !== 'Pixel 8' || profile.sourceOs !== 'stock' ||
      observed?.codename !== profile.codename || observed.model !== profile.model ||
      observed.sourceOs !== profile.sourceOs || observed.sku !== profile.sku) {
    return blocked('device_mismatch');
  }
  if (observed.firmware !== profile.firmware) return blocked('firmware_mismatch');
  if (!['locked', 'unlocked'].includes(profile.bootloaderState) ||
      observed.bootloaderState !== profile.bootloaderState || !percent(observed.batteryPercent)) {
    return blocked('unsupported');
  }
  if (observed.batteryPercent < profile.minBatteryPercent) return blocked('low_battery');
  if (host.stockRecoveryReady !== true) return blocked('unsupported');
  if (host.backupReady !== true) return blocked('backup_needed');

  // Only the profile check passed. The host still owns the session and any future plan.
  return { status: 'checking' };
}
