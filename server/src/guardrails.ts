import type { StoreApp } from "./types.ts";

/** Hard rules no reviewer can override. Changing them takes a server deploy from the Mac, on purpose. */

export const BROWSERS_AND_STORES = [
  "com.apple.mobilesafari",
  "com.apple.AppStore",
  "com.google.chrome.ios",
  "com.google.GoogleMobile",
  "org.mozilla.ios.Firefox",
  "org.mozilla.ios.Focus",
  "com.microsoft.msedge",
  "com.brave.ios.browser",
  "com.opera.OperaTouch",
  "com.duckduckgo.mobile.ios",
  "company.thebrowser.ArcMobile2",
  "com.kagi.kagiOS",
  "com.apple.TestFlight",
];

const DENIED_PREFIXES = [
  "org.mozilla.",
  "com.opera.",
  "com.brave.",
  "com.nordvpn.",
  "com.expressvpn.",
  "com.surfshark.",
];

const DENIED_WORDS =
  /\b(browser|vpn|proxy|tor|app ?stores?|app marketplace|alt ?store|sideload\w*|mdm|device management|jailbreak|private vault|remote desktop)\b/i;

/** Why the app is permanently forbidden, or null. `category` may be Apple's or Claude's own label. */
export function violation(app: StoreApp, category = app.category): string | null {
  const denied =
    BROWSERS_AND_STORES.includes(app.bundleId) ||
    DENIED_PREFIXES.some((p) => app.bundleId.startsWith(p)) ||
    DENIED_WORDS.test(`${app.name} | ${category}`);
  return denied
    ? "Other browsers, app stores, VPNs and tools that hide apps or change device management are never allowed."
    : null;
}
