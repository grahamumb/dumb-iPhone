/** Check the setup without changing anything: `npm run doctor`. Reads .dev.vars. */
import { existsSync } from "node:fs";
import Anthropic from "@anthropic-ai/sdk";
import { DEFAULT_MODEL } from "../src/config.ts";
import type { Config } from "../src/setup.ts";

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

async function mdm<T>(path: string): Promise<T> {
  const r = await fetch(`https://a.simplemdm.com/api/v1${path}`, {
    headers: { authorization: `Basic ${btoa(`${env.SIMPLEMDM_API_KEY}:`)}` },
  });
  if (!r.ok) throw new Error(`SimpleMDM answered ${r.status}`);
  return ((await r.json()) as { data: T }).data;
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
  await check("SimpleMDM allowlist profile", async () => {
    const all = await mdm<Item[]>("/custom_configuration_profiles");
    const hit = all.find((p) => String(p.id) === env.SIMPLEMDM_PROFILE_ID);
    if (!hit)
      throw new Error(
        `set SIMPLEMDM_PROFILE_ID to one of: ${all.map((p) => `${p.id} (${p.attributes.name})`).join(", ") || "none yet"}`,
      );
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
