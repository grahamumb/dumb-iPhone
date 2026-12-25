import { AppleAppStore } from "./appstore.ts";
import { Brain } from "./brain.ts";
import { ClaudeJudge } from "./claude.ts";
import { APP_STORE_COUNTRY, BASE_APPS, DEFAULT_MODEL } from "./config.ts";
import { ManualMdm, SimpleMdm } from "./mdm.ts";
import { fetchPageInfo } from "./pageinfo.ts";
import type { Store } from "./types.ts";

/** Secrets and options, from `wrangler secret put` in production or `.dev.vars` locally. */
export interface Config {
  PHONE_TOKEN?: string;
  ANTHROPIC_API_KEY?: string;
  FILTER_MODEL?: string;
  SIMPLEMDM_API_KEY?: string;
  SIMPLEMDM_PROFILE_ID?: string;
  SIMPLEMDM_GROUP_ID?: string;
}

export function makeBrain(config: Config, store: Store): Brain {
  const { SIMPLEMDM_API_KEY: apiKey, SIMPLEMDM_PROFILE_ID: profileId, SIMPLEMDM_GROUP_ID: groupId } = config;
  return new Brain({
    store,
    judge: new ClaudeJudge(config.ANTHROPIC_API_KEY ?? "", {
      main: DEFAULT_MODEL,
      filter: config.FILTER_MODEL || DEFAULT_MODEL,
    }),
    mdm: apiKey && profileId && groupId ? new SimpleMdm({ apiKey, profileId, groupId }) : new ManualMdm(),
    appStore: new AppleAppStore(APP_STORE_COUNTRY),
    pageInfo: fetchPageInfo,
    now: Date.now,
    baseApps: BASE_APPS,
  });
}
