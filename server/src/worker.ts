import { DurableObject } from "cloudflare:workers";
import { handle } from "./api.ts";
import type { Brain } from "./brain.ts";
import { type Config, makeBrain } from "./setup.ts";
import type { Store } from "./types.ts";

interface Env extends Config {
  PHONE: DurableObjectNamespace<Phone>;
}

/** One object holds the whole phone: its storage is consistent, and its alarm ends temporary passes. */
export class Phone extends DurableObject<Env> {
  #brain: Brain;
  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.#brain = makeBrain(env, new DurableStore(ctx.storage));
  }

  override async fetch(request: Request): Promise<Response> {
    const response = await handle(request, this.#brain, this.env.PHONE_TOKEN);
    // Any POST may have started or ended a pass. Reads can't have.
    if (request.method === "POST" && response.ok && new URL(request.url).pathname.startsWith("/v1/apps/"))
      await this.alarm().catch((e) => console.error("tick failed", e));
    return response;
  }

  override async alarm() {
    const next = await this.#brain.tick();
    if (next === null) await this.ctx.storage.deleteAlarm();
    else await this.ctx.storage.setAlarm(next);
  }
}

class DurableStore implements Store {
  #storage: DurableObjectStorage;
  constructor(storage: DurableObjectStorage) {
    this.#storage = storage;
  }
  get<T>(key: string) {
    return this.#storage.get<T>(key);
  }
  put(key: string, value: unknown) {
    return this.#storage.put(key, value);
  }
  async delete(key: string) {
    await this.#storage.delete(key);
  }
  list<T>(prefix: string) {
    return this.#storage.list<T>({ prefix });
  }
}

export default {
  fetch: (request, env) => env.PHONE.get(env.PHONE.idFromName("phone")).fetch(request),
} satisfies ExportedHandler<Env>;
