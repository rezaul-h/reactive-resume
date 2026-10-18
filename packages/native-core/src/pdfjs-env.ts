// Web APIs pdf.js's text and operator path needs that QuickJS lacks (structuredClone lives in polyfills.ts).
// Loaded with ats-pdf.ts, before pdf.js evaluates. Nothing here draws: pdf.js never gets a canvas.
import { ReadableStream } from "web-streams-polyfill";

type Listener = (event: { type: string }) => void;

/** Just enough for pdf.js's message ports: `aborted`, `abort` listeners, `reason`. */
class AbortSignal {
	aborted = false;
	reason: unknown = undefined;
	readonly #listeners = new Set<Listener>();
	addEventListener(type: string, listener: Listener) {
		if (type === "abort") this.#listeners.add(listener);
	}
	removeEventListener(type: string, listener: Listener) {
		if (type === "abort") this.#listeners.delete(listener);
	}
	throwIfAborted() {
		if (this.aborted) throw this.reason;
	}
	/** Called by AbortController only. */
	_abort(reason: unknown) {
		if (this.aborted) return;
		this.aborted = true;
		this.reason = reason ?? new Error("This operation was aborted");
		for (const listener of this.#listeners) listener({ type: "abort" });
		this.#listeners.clear();
	}
}

class AbortController {
	readonly signal = new AbortSignal();
	abort(reason?: unknown) {
		this.signal._abort(reason);
	}
}

const globals = globalThis as Record<string, unknown>;
const install = (name: string, value: unknown) => {
	if (globals[name] === undefined) globals[name] = value;
};
// pdf.js logs warnings (unknown operators, font fallbacks); the apps have no JS console to show them in.
const ignore = () => undefined;
install("console", { log: ignore, info: ignore, warn: ignore, error: ignore, debug: ignore });
install("AbortSignal", AbortSignal);
install("AbortController", AbortController);
install("ReadableStream", ReadableStream);
// pdf.js patches `Response.prototype` at load; it never fetches here (the bytes are passed in).
install("Response", class Response {});
