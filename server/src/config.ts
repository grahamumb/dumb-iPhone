/** What this phone starts with. Edit on the Mac and deploy; the phone can't change any of it. */

/** Must match PRODUCT_BUNDLE_IDENTIFIER in the Xcode project. */
export const WISEPHONE_BUNDLE_ID = "app.wisephone.ios";

/** Always allowed. iOS itself also keeps Phone and Settings available whatever this says. */
export const BASE_APPS = [
  WISEPHONE_BUNDLE_ID,
  "com.apple.mobilephone",
  "com.apple.Preferences",
  "com.apple.MobileSMS",
  "com.apple.facetime",
  "com.apple.MobileAddressBook",
  "com.apple.camera",
  "com.apple.mobileslideshow", // Photos
  "com.apple.Maps",
  "com.apple.mobilecal",
  "com.apple.mobiletimer", // Clock
  "com.apple.mobilemail",
  "com.apple.mobilenotes",
  "com.apple.reminders",
  "com.apple.weather",
  "com.apple.calculator",
  "com.apple.compass",
  "com.apple.VoiceMemos",
  "com.apple.Passbook", // Wallet
  "com.apple.Passwords",
  "com.apple.Health",
  "com.apple.findmy",
  "com.apple.DocumentsApp", // Files
  "com.apple.Translate",
];

/** App Store country for app lookups. */
export const APP_STORE_COUNTRY = "us";

/** Used for everything unless FILTER_MODEL is set. Compare models with `npm run eval -- --model <id>`. */
export const DEFAULT_MODEL = "claude-opus-5-6";
