/** Pure URL rules. No network, no storage. */

/** Feed-style sites that are always restricted, whatever Claude says. */
export const RESTRICTED_DOMAINS = [
  "youtube.com",
  "youtu.be",
  "youtube-nocookie.com",
  "reddit.com",
  "redd.it",
  "facebook.com",
  "fb.com",
  "fb.watch",
  "instagram.com",
  "tiktok.com",
  "x.com",
  "twitter.com",
  "threads.net",
  "threads.com",
  "bsky.app",
  "mastodon.social",
  "snapchat.com",
  "pinterest.com",
  "tumblr.com",
  "linkedin.com",
  "twitch.tv",
  "kick.com",
  "vimeo.com",
  "dailymotion.com",
  "rumble.com",
  "9gag.com",
  "imgur.com",
  "netflix.com",
  "hulu.com",
  "disneyplus.com",
  "primevideo.com",
  "max.com",
  "hbomax.com",
  "peacocktv.com",
  "news.google.com",
  "news.ycombinator.com",
]; // prettier-ignore

/** Sites whose search page is a plain list of links. TikTok's or X's search is another feed. */
const LINK_LIST_SEARCH = ["youtube.com", "reddit.com", "vimeo.com"];

/** Services that exist to show one site through another. */
export const PROXY_DOMAINS = [
  "translate.goog",
  "croxyproxy.com",
  "proxysite.com",
  "hide.me",
  "kproxy.com",
  "12ft.io",
];

export function parseWebUrl(input: string): URL | null {
  const url = URL.parse(input);
  return url && (url.protocol === "https:" || url.protocol === "http:") && url.hostname ? url : null;
}

export function normalizeHost(host: string): string {
  return host
    .toLowerCase()
    .replace(/\.$/, "")
    .replace(/^(www|m)\./, "");
}

/** Turn "https://www.example.com/x" or "Example.com" into "example.com", or null if it isn't a domain. */
export function normalizeDomain(input: string): string | null {
  const text = input.trim();
  const host = URL.parse(text.includes("://") ? text : `https://${text}`)?.hostname;
  const domain = host ? normalizeHost(host) : "";
  return /^[a-z0-9-]+(\.[a-z0-9-]+)+$/.test(domain) ? domain : null;
}

export function hostMatches(host: string, entry: string): boolean {
  const domain = normalizeDomain(entry);
  const h = normalizeHost(host);
  return domain !== null && (h === domain || h.endsWith(`.${domain}`));
}

const IGNORED_PARAMS = new Set(["t", "si", "feature", "pp", "start", "fbclid", "gclid", "ref", "ab_channel"]);

/** Identity of a page: host, path and meaningful query, so a timestamped link reuses the same decision. */
export function pageKey(url: URL): string {
  const params = [...url.searchParams]
    .filter(([k]) => !IGNORED_PARAMS.has(k) && !k.startsWith("utm_"))
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`)
    .sort();
  const query = params.length ? `?${params.join("&")}` : "";
  return normalizeHost(url.hostname) + url.pathname.replace(/\/+$/, "") + query;
}

/** If the text is obviously an address, the URL to open; otherwise null and Claude routes it. */
export function asDirectUrl(input: string): string | null {
  const text = input.trim();
  if (/\s/.test(text)) return null;
  if (/^https?:\/\//i.test(text)) return parseWebUrl(text) ? text : null;
  return /^([a-z0-9-]+\.)+[a-z]{2,}(:\d+)?(\/\S*)?$/i.test(text) ? `https://${text}` : null;
}

export function isSearchResults(url: URL): boolean {
  if (!LINK_LIST_SEARCH.some((d) => hostMatches(url.hostname, d))) return false;
  if (!/(^|\/)(results|search)\/?$/i.test(url.pathname)) return false;
  return ["search_query", "q", "query"].some((p) => url.searchParams.get(p)?.trim());
}

/** The page carried inside an archive or redirect link, if there is one. */
export function unwrap(url: URL): URL | null {
  const host = normalizeHost(url.hostname);
  if (hostMatches(host, "archive.org") || /^archive\.(ph|is|today|md|fo|li|vn)$/.test(host)) {
    const inner = (url.pathname + url.search)
      .match(/https?:\/\/?.+$/i)?.[0]
      .replace(/^(https?:)\/+/i, "$1//");
    return inner ? parseWebUrl(inner) : null;
  }
  if (/^google\.[a-z.]+$/.test(host) && url.pathname === "/url")
    return parseWebUrl(url.searchParams.get("q") ?? url.searchParams.get("url") ?? "");
  return null;
}

/** Addresses the server must never fetch, and the phone has no reason to browse. */
export function isPrivateHost(hostname: string): boolean {
  const h = hostname.toLowerCase();
  if (h.startsWith("[") || h === "localhost" || /\.(localhost|local|internal|home\.arpa)$/.test(h))
    return true;
  const ip = h.match(/^(\d+)\.(\d+)\.\d+\.\d+$/);
  if (!ip) return false;
  const [a, b] = [Number(ip[1]), Number(ip[2])];
  return (
    a === 0 ||
    a === 10 ||
    a === 127 ||
    (a === 169 && b === 254) ||
    (a === 172 && b >= 16 && b <= 31) ||
    (a === 192 && b === 168) ||
    (a === 100 && b >= 64 && b <= 127)
  );
}
