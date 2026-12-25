import assert from "node:assert/strict";
import { test } from "node:test";
import { AppleAppStore } from "../src/appstore.ts";
import { ManualMdm, SimpleMdm } from "../src/mdm.ts";
import { fetchPageInfo, parsePageInfo } from "../src/pageinfo.ts";
import { allowlistProblem, makeMdm } from "../src/setup.ts";
import { PARKING } from "./helpers.ts";

type Reply = [status: number, body: unknown];
function fakeFetch(replies: Reply[]) {
  const calls: { method: string; url: string; body: unknown }[] = [];
  const f = (async (input: string | URL | Request, init?: RequestInit) => {
    calls.push({ method: init?.method ?? "GET", url: String(input), body: init?.body });
    const [status, body] = replies.shift() ?? [500, "unexpected call"];
    return new Response(
      status === 204 || status === 202 ? null : typeof body === "string" ? body : JSON.stringify(body),
      { status },
    );
  }) as typeof fetch;
  return { f, calls };
}

test("titles and descriptions come from Open Graph first, decoded", () => {
  const info = parsePageInfo(`<head><title>Plain</title>
    <meta content="Fix a sink &amp; drain" property="og:title"><meta name='description' content='It&#39;s easy'></head>`);
  assert.deepEqual(info, { title: "Fix a sink & drain", description: "It's easy" });
  assert.deepEqual(parsePageInfo("<title> Just\n a title </title>"), {
    title: "Just a title",
    description: "",
  });
});

test("YouTube titles come from oEmbed, for every form of video link", async () => {
  for (const link of [
    "https://m.youtube.com/watch?v=abc",
    "https://youtu.be/abc",
    "https://www.youtube.com/shorts/abc",
  ]) {
    const { f, calls } = fakeFetch([[200, { title: "Unclog a drain", author_name: "This Old House" }]]);
    const info = await fetchPageInfo(new URL(link), f);
    assert.match(calls[0]!.url, /^https:\/\/www\.youtube\.com\/oembed\?/);
    assert.equal(info.title, "Unclog a drain");
    assert.match(info.description, /This Old House/);
  }
});

test("a page that can't be read gives empty details instead of failing", async () => {
  assert.deepEqual(await fetchPageInfo(new URL("https://x.example/"), fakeFetch([[500, ""]]).f), {
    title: "",
    description: "",
  });
});

test("redirects to private addresses are not followed", async () => {
  const f = (async () =>
    new Response(null, {
      status: 302,
      headers: { location: "http://169.254.169.254/" },
    })) as unknown as typeof fetch;
  assert.deepEqual(await fetchPageInfo(new URL("https://x.example/"), f), { title: "", description: "" });
});

test("App Store results keep only what we use", async () => {
  const result = {
    bundleId: "com.p",
    trackId: 7,
    trackName: "P",
    sellerName: "S",
    genres: ["Travel", "Business"],
    description: "D",
    formattedPrice: "Free",
    artworkUrl100: "https://i",
    extra: 1,
  };
  const { f, calls } = fakeFetch([[200, { results: [result, { bundleId: 5 }] }]]);
  const apps = await new AppleAppStore("us", f).search("park & ride");
  assert.match(calls[0]!.url, /term=park\+%26\+ride/);
  assert.deepEqual(apps, [
    {
      bundleId: "com.p",
      trackId: 7,
      name: "P",
      developer: "S",
      category: "Travel, Business",
      summary: "D",
      price: "Free",
      icon: "https://i",
    },
  ]);
});

const config = { apiKey: "k", allowlist: { kind: "declaration", id: "11" }, groupId: "22" } as const;

test("SimpleMDM: the allowlist replaces one declaration, sending only its payload", async () => {
  const { f, calls } = fakeFetch([[200, {}]]);
  await new SimpleMdm(config, f).setAllowedApps(["com.a", "com.b"]);
  assert.equal(
    `${calls[0]!.method} ${calls[0]!.url}`,
    "PATCH https://a.simplemdm.com/api/v1/custom_declarations/11",
  );
  const file = (calls[0]!.body as FormData).get("payload") as File;
  assert.deepEqual(JSON.parse(await file.text()), {
    Allowed: { AllowedApps: [{ AppIdentifier: "com.a" }, { AppIdentifier: "com.b" }] },
  });
});

test("SimpleMDM: the older allowlist profile still works as a fallback", async () => {
  const { f, calls } = fakeFetch([[200, {}]]);
  await new SimpleMdm({ ...config, allowlist: { kind: "profile", id: "11" } }, f).setAllowedApps(["com.a"]);
  assert.equal(
    `${calls[0]!.method} ${calls[0]!.url}`,
    "PATCH https://a.simplemdm.com/api/v1/custom_configuration_profiles/11",
  );
  const file = (calls[0]!.body as FormData).get("mobileconfig") as File;
  assert.match(await file.text(), /com\.a/);
});

test("SimpleMDM: a new app is added to the catalog, assigned and pushed", async () => {
  const { f, calls } = fakeFetch([
    [200, { data: [], has_more: false }],
    [201, { data: { id: 63 } }],
    [204, null],
    [202, null],
  ]);
  await new SimpleMdm(config, f).installApp(PARKING);
  assert.deepEqual(
    calls.map((c) => `${c.method} ${c.url.replace("https://a.simplemdm.com/api/v1", "")}`),
    [
      "GET /apps?limit=100",
      "POST /apps",
      "POST /assignment_groups/22/apps/63",
      "POST /assignment_groups/22/push_apps",
    ],
  );
});

test("SimpleMDM: an app already in the catalog is found on a later page", async () => {
  const { f, calls } = fakeFetch([
    [200, { data: [{ id: 5, attributes: { bundle_identifier: "com.other" } }], has_more: true }],
    [200, { data: [{ id: 6, attributes: { bundle_identifier: PARKING.bundleId } }], has_more: false }],
    [204, null],
    [202, null],
  ]);
  await new SimpleMdm(config, f).installApp(PARKING);
  assert.match(calls[1]!.url, /starting_after=5/);
  assert.match(calls[2]!.url, /apps\/6$/);
});

test("SimpleMDM: errors surface without the API key", async () => {
  const { f } = fakeFetch([[401, "bad key k"]]);
  await assert.rejects(
    new SimpleMdm(config, f).setAllowedApps(["com.a"]),
    (e: Error) => /401/.test(e.message) && !/bad key/.test(e.message),
  );
});

test("without an MDM, nothing is attempted", async () => {
  assert.equal(new ManualMdm().mode, "manual");
});

test("the allowlist setting comes from exactly one ID", () => {
  const base = { SIMPLEMDM_API_KEY: "k", SIMPLEMDM_GROUP_ID: "22" };
  assert.equal(makeMdm({}).mode, "manual");
  assert.equal(makeMdm(base).mode, "manual");
  assert.equal(makeMdm({ ...base, SIMPLEMDM_DECLARATION_ID: "1" }).mode, "simplemdm");
  assert.equal(makeMdm({ ...base, SIMPLEMDM_PROFILE_ID: "1" }).mode, "simplemdm");
  // Two lists would overlap: an app missing from the stale one could never open.
  assert.throws(
    () => makeMdm({ ...base, SIMPLEMDM_DECLARATION_ID: "1", SIMPLEMDM_PROFILE_ID: "2" }),
    /only one/,
  );
});

test("the allowlist kind must suit the phone's iOS version", () => {
  assert.equal(allowlistProblem("profile", "26.5"), "");
  assert.equal(allowlistProblem("declaration", "27.0"), "");
  assert.match(allowlistProblem("declaration", "26.5"), /ignores/);
  // Deprecated, not removed: worth switching, but not known to be broken.
  assert.match(allowlistProblem("profile", "27.1"), /deprecated/);
});
