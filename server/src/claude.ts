import Anthropic from "@anthropic-ai/sdk";
import { ANSWER } from "./prompts.ts";
import type { Answer, Judge, JudgeCall, Turn } from "./types.ts";
import { UserError } from "./types.ts";

type Params = Anthropic.Beta.Messages.MessageCreateParamsNonStreaming;

/** If a safety classifier declines, the API retries on another model within the same request. */
const FALLBACK = {
  betas: ["server-side-fallback-2026-07-01"],
  fallbacks: "default",
} satisfies Partial<Params>;

/** Filtering and routing hold up a page load, so they stay light. Reviews are rare and worth more thought. */
const EFFORT = { filter: "low", route: "low", review: "medium" } as const;

export class ClaudeJudge implements Judge {
  #client: Anthropic;
  #models: { main: string; filter: string };

  constructor(apiKey: string, models: { main: string; filter: string }) {
    this.#client = new Anthropic({
      apiKey: apiKey || "missing",
      authToken: null,
      baseURL: "https://api.anthropic.com",
      maxRetries: 1,
    });
    this.#models = models;
  }

  /** One request, with failures worded for the phone's screen. */
  async #send(params: Params, timeout: number) {
    try {
      return await this.#client.beta.messages.create(params, { timeout });
    } catch (e) {
      if (e instanceof Anthropic.AuthenticationError)
        throw new Error("the server's Anthropic API key was rejected");
      if (e instanceof Anthropic.RateLimitError)
        throw new Error("Claude is rate limited, try again in a minute");
      if (e instanceof Anthropic.APIConnectionError) throw new Error("Claude couldn't be reached");
      if (e instanceof Anthropic.APIError) throw new Error(`Claude returned an error (${e.status})`);
      throw e;
    }
  }

  async json(call: JudgeCall): Promise<Record<string, unknown>> {
    const reply = await this.#send(
      {
        model: call.task === "review" ? this.#models.main : this.#models.filter,
        max_tokens: 8000,
        system: call.system,
        messages: [{ role: "user", content: call.user }],
        output_config: { effort: EFFORT[call.task], format: { type: "json_schema", schema: call.schema } },
        ...FALLBACK,
      },
      call.task === "review" ? 90_000 : 25_000,
    );
    // Anything but a finished reply (refusal, cut off, schema failure) is not a verdict.
    if (reply.stop_reason !== "end_turn") throw new Error(`Claude stopped early: ${reply.stop_reason}`);
    return JSON.parse(textOf(reply)) as Record<string, unknown>;
  }

  async answer(query: string, history: Turn[], timezone: string): Promise<Answer> {
    const messages: Params["messages"] = history.flatMap((t) => [
      { role: "user" as const, content: t.question },
      { role: "assistant" as const, content: t.answer },
    ]);
    const today = new Date().toLocaleString("en-US", {
      timeZone: timezone,
      dateStyle: "full",
      timeStyle: "short",
    });
    messages.push({ role: "user", content: `${query}\n\n(Local time: ${today}, ${timezone})` });

    let text = "";
    const sources = new Map<string, string>();
    // A long search can pause; sending the reply back lets Claude carry on.
    for (let turn = 0; turn < 4; turn++) {
      const reply = await this.#send(
        {
          model: this.#models.main,
          max_tokens: 16_000,
          system: ANSWER,
          messages,
          tools: [{ type: "web_search_20260318", name: "web_search", max_uses: 5 }],
          output_config: { effort: "low" },
          ...FALLBACK,
        },
        150_000,
      );
      text += textOf(reply);
      for (const block of reply.content)
        if (block.type === "text")
          for (const c of block.citations ?? [])
            if (c.type === "web_search_result_location") sources.set(c.url, c.title ?? c.url);
      if (reply.stop_reason === "refusal") throw new UserError("Claude declined to answer that.");
      if (reply.stop_reason !== "pause_turn") break;
      messages.push({ role: "assistant", content: reply.content });
    }
    if (!text.trim()) throw new Error("Claude's answer was empty");
    return { text: text.trim(), sources: [...sources].map(([url, title]) => ({ url, title })) };
  }
}

function textOf(message: Anthropic.Beta.Messages.BetaMessage): string {
  return message.content.map((b) => (b.type === "text" ? b.text : "")).join("");
}
