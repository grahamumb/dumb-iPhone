import type { Store } from "./types.ts";

/** In-memory store for tests and local development. Copies values, as real storage does. */
export class MemoryStore implements Store {
  data: Map<string, unknown>;
  onChange: () => void;
  constructor(initial: [string, unknown][] = [], onChange: () => void = () => {}) {
    this.data = new Map(initial);
    this.onChange = onChange;
  }
  async get<T>(key: string) {
    return structuredClone(this.data.get(key)) as T | undefined;
  }
  async put(key: string, value: unknown) {
    this.data.set(key, structuredClone(value));
    this.onChange();
  }
  async delete(key: string) {
    this.data.delete(key);
    this.onChange();
  }
  async list<T>(prefix: string) {
    const hits = [...this.data].filter(([k]) => k.startsWith(prefix)).sort(([a], [b]) => (a < b ? -1 : 1));
    return new Map(structuredClone(hits) as [string, T][]);
  }
}
