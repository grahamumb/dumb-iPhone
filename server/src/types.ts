/** Shared shapes. Anything the phone sees is JSON of one of these. Times are epoch milliseconds. */

export interface PageResult {
  allow: boolean;
  reason: string;
  /** Which rule decided: scheme, blocklist, allowlist, search, cache, allowance, claude, appeal, error. */
  source: string;
  /** Feed-style site: an off-task page here ends the browsing session. */
  restricted: boolean;
  canAppeal: boolean;
}

export interface Settings {
  browsingPolicy: string;
  appPolicy: string;
  allowlist: string[];
  blocklist: string[];
  cooldownHours: number;
  cacheDays: number;
  /** New pages on restricted sites per rolling 24 hours. */
  dailyRestrictedPages: number;
}

export type ChangeType =
  | "browsingPolicy"
  | "appPolicy"
  | "allowlistAdd"
  | "allowlistRemove"
  | "blocklistAdd"
  | "blocklistRemove"
  | "cooldownHours"
  | "cacheDays"
  | "dailyRestrictedPages";

export interface PendingChange {
  id: string;
  type: ChangeType;
  value: string;
  effectiveAt: number;
}

export interface StoreApp {
  bundleId: string;
  trackId: number;
  name: string;
  developer: string;
  category: string;
  summary: string;
  price: string;
  icon: string;
}

export type RequestStatus =
  "denied" | "asking" | "cooldown" | "installing" | "active" | "expired" | "removed" | "cancelled";

export interface AppRequest {
  id: string;
  app: StoreApp;
  query: string;
  reason: string;
  /** The user's answer to Claude's one question, if it asked. */
  answer?: string;
  question?: string;
  status: RequestStatus;
  decisionReason: string;
  riskNotes: string;
  /** A website that would do the job without installing anything. */
  webAlternative?: string;
  /** When a cooldown can be confirmed. */
  eligibleAt?: number;
  /** When a temporary pass ends. */
  expiresAt?: number;
  /** Why the install hasn't finished, if it hasn't. */
  problem?: string;
  timezone: string;
  createdAt: number;
}

export interface LogEvent {
  at: number;
  kind: "blocked" | "restrictedPage" | "denied" | "appeal" | "circumvention";
  /** URL or bundle ID. */
  subject: string;
  detail: string;
}

export interface JudgeCall {
  task: "filter" | "route" | "review";
  system: string;
  user: string;
  schema: Record<string, unknown>;
}

export interface Turn {
  question: string;
  answer: string;
}

export interface Answer {
  text: string;
  sources: { url: string; title: string }[];
}

/** The only thing that talks to Claude. Throws if there is no usable reply. */
export interface Judge {
  json(call: JudgeCall): Promise<Record<string, unknown>>;
  answer(query: string, history: Turn[], timezone: string): Promise<Answer>;
}

export interface Mdm {
  mode: "simplemdm" | "manual";
  setAllowedApps(bundleIds: string[]): Promise<void>;
  installApp(app: StoreApp): Promise<void>;
}

export interface AppStore {
  search(query: string): Promise<StoreApp[]>;
  lookup(bundleId: string): Promise<StoreApp | null>;
}

export interface Store {
  get<T>(key: string): Promise<T | undefined>;
  put(key: string, value: unknown): Promise<void>;
  delete(key: string): Promise<void>;
  /** Values under a prefix, in key order. */
  list<T>(prefix: string): Promise<Map<string, T>>;
}

/** An error whose message is safe and useful to show on the phone. */
export class UserError extends Error {}
