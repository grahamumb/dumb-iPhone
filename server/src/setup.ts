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
  /** The allowlist, as an iOS 27 declaration. */
  SIMPLEMDM_DECLARATION_ID?: string;
  /** Fallback instead of the declaration: the older kind of allowlist profile. */
  SIMPLEMDM_PROFILE_ID?: string;
  SIMPLEMDM_GROUP_ID?: string;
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
