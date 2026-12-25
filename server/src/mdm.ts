import { allowlistProfile } from "./profile.ts";
import type { Mdm, StoreApp } from "./types.ts";

/** Used until an MDM is connected: approvals wait for the owner to install the app by hand. */
export class ManualMdm implements Mdm {
  mode = "manual" as const;
  async setAllowedApps() {}
  async installApp() {}
}

export interface SimpleMdmConfig {
  apiKey: string;
  /** The custom configuration profile that holds the allowlist, and nothing else. */
  profileId: string;
  /** The assignment group containing just this phone. */
  groupId: string;
}

interface AppPage {
  data: { id: number; attributes: { bundle_identifier?: string } }[];
  has_more: boolean;
}

/** https://api.simplemdm.com/v1 */
export class SimpleMdm implements Mdm {
  mode = "simplemdm" as const;
  #config: SimpleMdmConfig;
  #fetch: typeof fetch;
  constructor(config: SimpleMdmConfig, fetcher: typeof fetch = (...a) => fetch(...a)) {
    this.#config = config;
    this.#fetch = fetcher;
  }

  async setAllowedApps(bundleIds: string[]) {
    const form = new FormData();
    form.set(
      "mobileconfig",
      new Blob([allowlistProfile(bundleIds)], { type: "application/x-apple-aspen-config" }),
      "allowlist.mobileconfig",
    );
    await this.#call("PATCH", `/custom_configuration_profiles/${this.#config.profileId}`, form);
  }

  async installApp(app: StoreApp) {
    const id = (await this.#catalogId(app.bundleId)) ?? (await this.#addToCatalog(app));
    await this.#call("POST", `/assignment_groups/${this.#config.groupId}/apps/${id}`);
    await this.#call("POST", `/assignment_groups/${this.#config.groupId}/push_apps`);
  }

  async #catalogId(bundleId: string): Promise<number | undefined> {
    let after = "";
    for (;;) {
      const page = (await (await this.#call("GET", `/apps?limit=100${after}`)).json()) as AppPage;
      const hit = page.data.find((a) => a.attributes?.bundle_identifier === bundleId);
      const last = page.data.at(-1);
      if (hit || !page.has_more || !last) return hit?.id;
      after = `&starting_after=${last.id}`;
    }
  }

  async #addToCatalog(app: StoreApp): Promise<number> {
    const body = new URLSearchParams({ app_store_id: String(app.trackId) });
    const added = (await (await this.#call("POST", "/apps", body)).json()) as { data: { id: number } };
    return added.data.id;
  }

  async #call(method: string, path: string, body?: BodyInit): Promise<Response> {
    const response = await this.#fetch(`https://a.simplemdm.com/api/v1${path}`, {
      method,
      headers: { authorization: `Basic ${btoa(`${this.#config.apiKey}:`)}` },
      signal: AbortSignal.timeout(20_000),
      ...(body ? { body } : {}),
    });
    if (!response.ok) throw new Error(`SimpleMDM error ${response.status}`);
    return response;
  }
}
