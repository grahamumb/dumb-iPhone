import assert from "node:assert/strict";
import { test } from "node:test";
import {
  asDirectUrl,
  hostMatches,
  isPrivateHost,
  isSearchResults,
  normalizeHost,
  pageKey,
  unwrap,
} from "../src/urls.ts";

test("hosts are normalised and matched by whole labels", () => {
  assert.equal(normalizeHost("WWW.YouTube.com"), "youtube.com");
  assert.equal(normalizeHost("m.youtube.com."), "youtube.com");
  assert.ok(hostMatches("maps.google.com", "google.com"));
  assert.ok(!hostMatches("notgoogle.com", "google.com"));
  assert.ok(hostMatches("example.com", "https://www.example.com/path"));
});

test("page keys ignore fragments, tracking and timestamps, and parameter order", () => {
  const a = pageKey(new URL("https://www.youtube.com/watch?v=abc&t=30s&utm_source=x#frag"));
  assert.equal(a, "youtube.com/watch?v=abc");
  assert.equal(pageKey(new URL("https://e.com/p?b=2&a=1")), pageKey(new URL("https://e.com/p/?a=1&b=2")));
});

test("direct URLs skip the router, questions do not", () => {
  assert.equal(asDirectUrl("wikipedia.org"), "https://wikipedia.org");
  assert.equal(asDirectUrl("https://a.com/b"), "https://a.com/b");
  assert.equal(asDirectUrl("what time does target close"), null);
  assert.equal(asDirectUrl("wikipedia"), null);
  assert.equal(asDirectUrl("javascript:alert(1)"), null);
});

test("only link-list style search pages with a real query count as search results", () => {
  assert.ok(isSearchResults(new URL("https://m.youtube.com/results?search_query=unclog+drain")));
  assert.ok(isSearchResults(new URL("https://www.reddit.com/search/?q=drain")));
  assert.ok(!isSearchResults(new URL("https://www.youtube.com/results?search_query=")));
  assert.ok(!isSearchResults(new URL("https://www.youtube.com/feed/trending?q=x")));
  // TikTok and X "search" is itself an endless autoplaying feed.
  assert.ok(!isSearchResults(new URL("https://www.tiktok.com/search?q=drain")));
});

test("archive and proxy wrappers are unwrapped to the page they carry", () => {
  assert.equal(
    unwrap(new URL("https://web.archive.org/web/2024/https://www.reddit.com/r/all"))?.hostname,
    "www.reddit.com",
  );
  assert.equal(unwrap(new URL("https://www.google.com/url?q=https://tiktok.com/x"))?.hostname, "tiktok.com");
  assert.equal(unwrap(new URL("https://example.com/")), null);
});

test("private network addresses are recognised", () => {
  for (const h of [
    "localhost",
    "127.0.0.1",
    "10.0.0.4",
    "192.168.1.1",
    "172.16.0.1",
    "169.254.169.254",
    "[::1]",
    "printer.local",
  ])
    assert.ok(isPrivateHost(h), h);
  assert.ok(!isPrivateHost("example.com"));
  assert.ok(!isPrivateHost("8.8.8.8"));
});
