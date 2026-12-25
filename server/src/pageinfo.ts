import { hostMatches, isPrivateHost, parseWebUrl } from "./urls.ts";

export interface PageInfo {
  title: string;
  description: string;
}

const NOTHING: PageInfo = { title: "", description: "" };
const MAX_BYTES = 400_000;

/**
 * A page's title and description, so the filter can judge addresses like watch?v=abc123 that say
 * nothing. Never throws: the filter just has less to go on, and blocks if that isn't enough.
 */
export async function fetchPageInfo(
  url: URL,
  fetcher: typeof fetch = (...a) => fetch(...a),
): Promise<PageInfo> {
  try {
    const video = youtubeVideo(url);
    if (video) {
      const query = new URLSearchParams({ url: `https://www.youtube.com/watch?v=${video}`, format: "json" });
      const r = await fetcher(`https://www.youtube.com/oembed?${query}`, {
        signal: AbortSignal.timeout(6000),
      });
      if (!r.ok) return NOTHING;
      const o = (await r.json()) as { title?: string; author_name?: string };
      const kind = url.pathname.startsWith("/shorts/") ? "YouTube Short" : "YouTube video";
      return { title: o.title ?? "", description: `${kind} by ${o.author_name ?? "unknown"}` };
    }
    let next = url;
    for (let hop = 0; hop < 5; hop++) {
      const r = await fetcher(next, {
        redirect: "manual",
        signal: AbortSignal.timeout(6000),
        headers: {
          "user-agent":
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1",
          "accept-language": "en-US,en;q=0.8",
        },
      });
      const location = r.headers.get("location");
      if (r.status >= 300 && r.status < 400 && location) {
        const target = parseWebUrl(new URL(location, next).href);
        if (!target || isPrivateHost(target.hostname)) return NOTHING;
        next = target;
        continue;
      }
      return r.ok ? parsePageInfo(await readStart(r)) : NOTHING;
    }
  } catch {
    // Unreachable, too slow, or not HTML.
  }
  return NOTHING;
}

function youtubeVideo(url: URL): string | null {
  if (hostMatches(url.hostname, "youtu.be")) return url.pathname.slice(1) || null;
  if (!hostMatches(url.hostname, "youtube.com")) return null;
  return url.pathname === "/watch"
    ? url.searchParams.get("v")
    : (url.pathname.match(/^\/shorts\/([^/]+)/)?.[1] ?? null);
}

async function readStart(r: Response): Promise<string> {
  const decoder = new TextDecoder();
  let html = "";
  for await (const chunk of (r.body ?? []) as AsyncIterable<Uint8Array>) {
    html += decoder.decode(chunk, { stream: true });
    if (html.length > MAX_BYTES) break;
  }
  return html;
}

export function parsePageInfo(html: string): PageInfo {
  const metas = html.match(/<meta\b[^>]*>/gi) ?? [];
  const meta = (name: string) => {
    const tag = metas.find((m) => attribute(m, "property") === name || attribute(m, "name") === name);
    return tag ? attribute(tag, "content") : "";
  };
  const title = meta("og:title") || (html.match(/<title[^>]*>([^<]*)</i)?.[1] ?? "");
  return { title: clean(title), description: clean(meta("og:description") || meta("description")) };
}

function attribute(tag: string, name: string): string {
  const m = tag.match(new RegExp(`\\b${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)')`, "i"));
  return m?.[1] ?? m?.[2] ?? "";
}

const ENTITIES: Record<string, string> = { amp: "&", quot: '"', apos: "'", lt: "<", gt: ">", nbsp: " " };

function clean(s: string): string {
  return s
    .replace(/&#(x?)([0-9a-f]+);/gi, (_, x, n) => {
      const code = Number.parseInt(n, x ? 16 : 10);
      return code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : "";
    })
    .replace(/&(amp|quot|apos|lt|gt|nbsp);/g, (_, n) => ENTITIES[n] ?? "")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, 300);
}
