/** Run the server on this Mac: `npm run dev`. State is kept in .data/state.json. */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { handle } from "../src/api.ts";
import { makeBrain } from "../src/setup.ts";
import { MemoryStore } from "../src/store.ts";

if (existsSync(".dev.vars")) process.loadEnvFile(".dev.vars");
const file = ".data/state.json";
mkdirSync(".data", { recursive: true });
const store: MemoryStore = new MemoryStore(
  existsSync(file) ? JSON.parse(readFileSync(file, "utf8")) : [],
  () => writeFileSync(file, JSON.stringify([...store.data], null, 1)),
);
const brain = makeBrain(process.env, store);
setInterval(() => brain.tick().catch(console.error), 30_000);

const port = Number(process.env.PORT ?? 8787);
createServer(async (req, res) => {
  const chunks: Buffer[] = [];
  for await (const c of req) chunks.push(c as Buffer);
  const request = new Request(`http://localhost:${port}${req.url}`, {
    method: req.method ?? "GET",
    headers: req.headers as Record<string, string>,
    ...(chunks.length ? { body: Buffer.concat(chunks) } : {}),
  });
  const response = await handle(request, brain, process.env.PHONE_TOKEN);
  res.writeHead(response.status, { "content-type": "application/json" }).end(await response.text());
}).listen(port, "127.0.0.1", () => console.log(`Wisephone server on http://localhost:${port}`));
