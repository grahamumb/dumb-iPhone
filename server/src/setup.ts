import { AppleAppStore } from "./appstore.ts";
import { Brain } from "./brain.ts";
import { ClaudeJudge } from "./claude.ts";
import { APP_STORE_COUNTRY, BASE_APPS, DEFAULT_MODEL } from "./config.ts";
import { ManualMdm, SimpleMdm } from "./mdm.ts";
import { fetchPageInfo } from "./pageinfo.ts";
import type { Mdm, Store } from "./types.ts";

/** Secrets and options, from `wrangler secret put` in production or `.dev.vars` locally. */
export interface Config {
  PHONE_TOKEN?: string;
  ANTHROPIC_API_KEY?: string;
  FILTER_MODEL?: string;
  SIMPLEMDM_API_KEY?: string;
  /** The allowlist as a declaration, for iOS 27 and later. */
  SIMPLEMDM_DECLARATION_ID?: string;
  /** The allowlist as a profile, for iOS 26 and earlier. Set this or the declaration, never both. */
  SIMPLEMDM_PROFILE_ID?: string;
  SIMPLEMDM_GROUP_ID?: string;
}

/** What's wrong with using this kind of allowlist on this iOS version, or "" if it's right. */
export function allowlistProblem(kind: "declaration" | "profile", iosVersion: string): string {
  const isNew = Number.parseInt(iosVersion, 10) >= 27;
  if (kind === "declaration" && !isNew)
    return `iOS ${iosVersion} ignores the declaration, so NO apps are blocked: use SIMPLEMDM_PROFILE_ID`;
  if (kind === "profile" && isNew)
    return `the profile's setting is deprecated on iOS ${iosVersion}: switch to SIMPLEMDM_DECLARATION_ID`;
  return "";
}

export function makeMdm(config: Config): Mdm {
  const { SIMPLEMDM_API_KEY: apiKey, SIMPLEMDM_GROUP_ID: groupId } = config;
  const { SIMPLEMDM_DECLARATION_ID: declaration, SIMPLEMDM_PROFILE_ID: profile } = config;
  // iOS allows only apps on both lists, and only one would be kept up to date.
  if (declaration && profile)
    throw new Error("Set only one of SIMPLEMDM_DECLARATION_ID and SIMPLEMDM_PROFILE_ID");
  const id = declaration || profile;
  if (!apiKey || !groupId || !id) return new ManualMdm();
  return new SimpleMdm({ apiKey, groupId, allowlist: { kind: declaration ? "declaration" : "profile", id } });
}

export function makeBrain(config: Config, store: Store): Brain {
  return new Brain({
    store,
    judge: new ClaudeJudge(config.ANTHROPIC_API_KEY ?? "", {
      main: DEFAULT_MODEL,
      filter: config.FILTER_MODEL || DEFAULT_MODEL,
    }),
    mdm: makeMdm(config),
    appStore: new AppleAppStore(APP_STORE_COUNTRY),
    pageInfo: fetchPageInfo,
    now: Date.now,
    baseApps: BASE_APPS,
  });
}
