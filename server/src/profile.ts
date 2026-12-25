import { BROWSERS_AND_STORES } from "./guardrails.ts";

/**
 * What locks the phone.
 *
 * - The floor is installed once from the Mac with Apple Configurator. It closes the ways around Wisephone
 *   and stays even if the MDM goes away.
 * - The allowlist lives in the MDM. The server replaces it whole each time an app comes or goes. On iOS 27
 *   it's a declaration; iOS 26 and earlier need the profile, whose key Apple deprecated in 27.
 */

type Plist = string | number | boolean | Plist[] | { [key: string]: Plist };

const escapeXml = (s: string) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");

function plist(v: Plist): string {
  if (typeof v === "string") return `<string>${escapeXml(v)}</string>`;
  if (typeof v === "number") return `<integer>${v}</integer>`;
  if (typeof v === "boolean") return v ? "<true/>" : "<false/>";
  if (Array.isArray(v)) return `<array>${v.map(plist).join("")}</array>`;
  return `<dict>${Object.entries(v)
    .map(([k, x]) => `<key>${escapeXml(k)}</key>${plist(x)}`)
    .join("\n")}</dict>`;
}

/** Fixed UUIDs: iOS then treats a new version as an update, not a second profile. */
function profile(
  id: string,
  name: string,
  uuid: string,
  locked: boolean,
  restrictions: { [key: string]: Plist },
) {
  return `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">${plist({
    PayloadType: "Configuration",
    PayloadVersion: 1,
    PayloadIdentifier: id,
    PayloadUUID: `${uuid}0`,
    PayloadDisplayName: name,
    PayloadRemovalDisallowed: locked,
    PayloadContent: [
      {
        PayloadType: "com.apple.applicationaccess",
        PayloadVersion: 1,
        PayloadIdentifier: `${id}.restrictions`,
        PayloadUUID: `${uuid}1`,
        PayloadDisplayName: "Restrictions",
        ...restrictions,
      },
    ],
  })}</plist>
`;
}

function assertAllowlist(bundleIds: string[]) {
  if (!bundleIds.length) throw new Error("The allowlist can't be empty");
  const bad = bundleIds.find((id) => !/^[A-Za-z0-9.-]+$/.test(id));
  if (bad) throw new Error(`Not a bundle ID: ${bad}`);
}

/** Choose this type for the custom declaration in the MDM. Needs iOS 27 and supervision. */
export const ALLOWLIST_DECLARATION_TYPE = "com.apple.configuration.app.settings";

/** Only the declaration's payload: SimpleMDM adds the type and identifiers itself. */
export function allowlistDeclaration(bundleIds: string[]): string {
  assertAllowlist(bundleIds);
  return JSON.stringify(
    { Allowed: { AllowedApps: bundleIds.map((AppIdentifier) => ({ AppIdentifier })) } },
    null,
    2,
  );
}

/** The older form of the same list (iOS 15 and later, deprecated in 27). */
export function allowlistProfile(bundleIds: string[]): string {
  assertAllowlist(bundleIds);
  return profile(
    "app.wisephone.allowlist",
    "Wisephone allowed apps",
    "6B1F6C1E-52B4-4F0B-9C1D-0A5E3C7D910",
    true,
    {
      allowListedAppBundleIDs: bundleIds,
    },
  );
}

/** `locked: false` is the trial version: same rules, but you can still delete it in Settings. */
export function floorProfile({ locked }: { locked: boolean }): string {
  return profile("app.wisephone.floor", "Wisephone lock", "2D9A7E44-8C35-4B1A-A6F2-7E1B0D4C580", locked, {
    allowSafari: false,
    // Hides the App Store but still lets the MDM and Xcode install. allowAppInstallation would block Xcode too.
    allowUIAppInstallation: false,
    allowMarketplaceAppInstallation: false,
    allowWebDistributionAppInstallation: false,
    allowAppClips: false,
    allowVPNCreation: false,
    // The server has its own clock, but other apps' limits rely on the phone's.
    forceAutomaticDateAndTime: true,
    // Backstop for when the MDM allowlist is missing.
    blockedAppBundleIDs: BROWSERS_AND_STORES,
    // Only once the setup is proven: these remove your own ways out.
    ...(locked
      ? { allowEraseContentAndSettings: false, allowUIConfigurationProfileInstallation: false }
      : {}),
  });
}
