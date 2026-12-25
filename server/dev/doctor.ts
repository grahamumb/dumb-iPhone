/** Check the setup without changing anything: `npm run doctor`. Reads .dev.vars. */
import { existsSync } from "node:fs";
import Anthropic from "@anthropic-ai/sdk";
import { DEFAULT_MODEL, WISEPHONE_BUNDLE_ID } from "../src/config.ts";
import { allowlistProblem, type Config, makeMdm } from "../src/setup.ts";

if (existsSync(".dev.vars")) process.loadEnvFile(".dev.vars");
const env = process.env as Config;
let failed = false;

async function check(name: string, run: () => Promise<string>) {
  try {
    console.log(`ok    ${name}: ${await run()}`);
  } catch (e) {
    failed = true;
    console.log(`FIX   ${name}: ${e instanceof Error ? e.message : e}`);
  }
}

async function mdmGet(path: string): Promise<Response> {
  const r = await fetch(`https://a.simplemdm.com/api/v1${path}`, {
    headers: { authorization: `Basic ${btoa(`${env.SIMPLEMDM_API_KEY}:`)}` },
  });
  if (!r.ok) throw new Error(`SimpleMDM answered ${r.status}`);
  return r;
}
async function mdm<T>(path: string): Promise<T> {
  return ((await (await mdmGet(path)).json()) as { data: T }).data;
}
type Item = { id: number; attributes: Record<string, unknown> };

await check("Phone token", async () => {
  if ((env.PHONE_TOKEN ?? "").length < 32) throw new Error("PHONE_TOKEN is missing or under 32 characters");
  return "set";
});
await check("Claude", async () => {
  if (!env.ANTHROPIC_API_KEY) throw new Error("ANTHROPIC_API_KEY is missing");
  const client = new Anthropic({
    apiKey: env.ANTHROPIC_API_KEY,
    authToken: null,
    baseURL: "https://api.anthropic.com",
  });
  return `key works, ${(await client.models.retrieve(DEFAULT_MODEL)).display_name} available`;
});

if (!env.SIMPLEMDM_API_KEY) {
  console.log("skip  SimpleMDM: not connected yet, so approved apps are added by hand");
} else {
  await check("SimpleMDM devices", async () => {
    const devices = await mdm<Item[]>("/devices");
    const lines = devices.map(
      ({ id, attributes: a }) => `${a.name} (id ${id}, iOS ${a.os_version}, supervised: ${a.is_supervised})`,
    );
    return lines.join("; ") || "none enrolled yet";
  });
  await check("SimpleMDM allowlist", async () => {
    makeMdm(env); // refuses two lists at once
    if (!env.SIMPLEMDM_PROFILE_ID && !env.SIMPLEMDM_DECLARATION_ID)
      throw new Error("set SIMPLEMDM_PROFILE_ID (iOS 26 and earlier) or SIMPLEMDM_DECLARATION_ID (iOS 27+)");
    const kind = env.SIMPLEMDM_PROFILE_ID ? "profile" : "declaration";
    for (const { attributes } of await mdm<Item[]>("/devices")) {
      const problem = allowlistProblem(kind, String(attributes.os_version));
      if (problem) throw new Error(problem);
    }
    const [path, name] =
      kind === "profile"
        ? ["/custom_configuration_profiles", "SIMPLEMDM_PROFILE_ID"]
        : ["/custom_declarations", "SIMPLEMDM_DECLARATION_ID"];
    const all = await mdm<Item[]>(path);
    const hit = all.find((p) => String(p.id) === env[name as keyof Config]);
    if (!hit)
      throw new Error(
        `set ${name} to one of: ${all.map((p) => `${p.id} (${p.attributes.name})`).join(", ") || "none yet"}`,
      );
    const content = await (await mdmGet(`${path}/${hit.id}/download`)).text();
    if (!content.includes(WISEPHONE_BUNDLE_ID)) throw new Error("this list doesn't include Wisephone itself");
    return String(hit.attributes.name);
  });
  await check("SimpleMDM assignment group", async () => {
    const all = await mdm<Item[]>("/assignment_groups");
    const hit = all.find((g) => String(g.id) === env.SIMPLEMDM_GROUP_ID);
    if (!hit)
      throw new Error(
        `set SIMPLEMDM_GROUP_ID to one of: ${all.map((g) => `${g.id} (${g.attributes.name})`).join(", ") || "none yet"}`,
      );
    return String(hit.attributes.name);
  });
}
process.exitCode = failed ? 1 : 0;
