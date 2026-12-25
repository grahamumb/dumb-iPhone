import type { AppStore, StoreApp } from "./types.ts";

/** Apple's public search API: real apps with real bundle IDs, so nobody has to guess one. */
export class AppleAppStore implements AppStore {
  #country: string;
  #fetch: typeof fetch;
  constructor(country: string, fetcher: typeof fetch = (...a) => fetch(...a)) {
    this.#country = country;
    this.#fetch = fetcher;
  }

  search(query: string) {
    return this.#get("search", { term: query, entity: "software", limit: "8" });
  }
  async lookup(bundleId: string) {
    return (await this.#get("lookup", { bundleId }))[0] ?? null;
  }

  async #get(path: string, params: Record<string, string>): Promise<StoreApp[]> {
    const query = new URLSearchParams({ ...params, country: this.#country });
    const response = await this.#fetch(`https://itunes.apple.com/${path}?${query}`, {
      signal: AbortSignal.timeout(15_000),
    });
    if (!response.ok) throw new Error(`App Store search failed (${response.status})`);
    const { results } = (await response.json()) as { results?: Record<string, unknown>[] };
    return (results ?? [])
      .filter((r) => typeof r.bundleId === "string" && typeof r.trackId === "number")
      .map((r) => ({
        bundleId: r.bundleId as string,
        trackId: r.trackId as number,
        name: String(r.trackName ?? r.bundleId),
        developer: String(r.sellerName ?? ""),
        category: Array.isArray(r.genres) ? r.genres.join(", ") : "",
        summary: String(r.description ?? ""),
        price: String(r.formattedPrice ?? ""),
        icon: String(r.artworkUrl100 ?? ""),
      }));
  }
}
