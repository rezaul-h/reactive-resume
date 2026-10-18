// Web APIs QuickJS-ng 0.16 lacks and the bundled packages use. It already has atob/btoa, queueMicrotask and
// performance. Imported first by index.ts, so these exist before any package module evaluates.
import { DateTimeFormat } from "./intl";

const globals = globalThis as Record<string, unknown>;

/** Timers run in virtual time: the host drains them in due order whenever no promise job is pending. */
type Timer = { id: number; due: number; seq: number; run: () => void };
const timers = new Map<number, Timer>();
let now = 0;
let nextId = 1;

function setTimeout(callback: (...args: unknown[]) => void, delay = 0, ...args: unknown[]) {
	const id = nextId++;
	timers.set(id, { id, due: now + Math.max(0, Number(delay) || 0), seq: id, run: () => callback(...args) });
	return id;
}
const clearTimeout = (id: number | undefined) => {
	if (id !== undefined) timers.delete(id);
};

/** Called by the Rust host; runs the earliest timer and reports whether one ran. */
globals.__runTimer = () => {
	let first: Timer | undefined;
	for (const timer of timers.values())
		if (!first || timer.due < first.due || (timer.due === first.due && timer.seq < first.seq)) first = timer;
	if (!first) return false;
	timers.delete(first.id);
	now = first.due;
	first.run();
	return true;
};

const utf8 = {
	encode(text = ""): Uint8Array {
		const bytes: number[] = [];
		for (const character of text) {
			let code = character.codePointAt(0) ?? 0;
			// Lone surrogates encode as U+FFFD, as TextEncoder does.
			if (code >= 0xd800 && code <= 0xdfff) code = 0xfffd;
			if (code < 0x80) bytes.push(code);
			else if (code < 0x800) bytes.push(0xc0 | (code >> 6), 0x80 | (code & 63));
			else if (code < 0x10000) bytes.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63));
			else bytes.push(0xf0 | (code >> 18), 0x80 | ((code >> 12) & 63), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63));
		}
		return new Uint8Array(bytes);
	},
	decode(input?: ArrayBuffer | ArrayBufferView): string {
		if (!input) return "";
		const bytes = ArrayBuffer.isView(input)
			? new Uint8Array(input.buffer, input.byteOffset, input.byteLength)
			: new Uint8Array(input);
		let text = "";
		for (let at = 0; at < bytes.length;) {
			const first = bytes[at] ?? 0;
			const size = first < 0x80 ? 1 : first >= 0xf0 ? 4 : first >= 0xe0 ? 3 : first >= 0xc0 ? 2 : 0;
			let code = size === 1 ? first : size ? first & (0xff >> (size + 1)) : -1;
			for (let index = 1; index < size && code >= 0; index++) {
				const next = bytes[at + index];
				code = next !== undefined && (next & 0xc0) === 0x80 ? (code << 6) | (next & 63) : -1;
			}
			// ponytail: malformed sequences decode to one U+FFFD each; WHATWG's maximal-subpart rule only matters for
			// broken input, which the packages never decode.
			text += code < 0 ? "�" : String.fromCodePoint(code);
			at += Math.max(size, 1);
		}
		return text;
	},
};

class TextEncoder {
	readonly encoding = "utf-8";
	encode(text?: string) {
		return utf8.encode(text);
	}
}
class TextDecoder {
	readonly encoding = "utf-8";
	decode(input?: ArrayBuffer | ArrayBufferView) {
		return utf8.decode(input);
	}
}

type UrlParts = Record<
	| "href"
	| "origin"
	| "protocol"
	| "username"
	| "password"
	| "host"
	| "hostname"
	| "port"
	| "pathname"
	| "search"
	| "hash",
	string
>;
declare const __native: { parseUrl(input: string, base?: string): UrlParts | null };

// An explicit `undefined` base isn't an absent argument to the Rust side (it fails to convert and
// throws), so the base is passed only when there is one.
const parseUrl = (input: unknown, base?: unknown) =>
	base === undefined ? __native.parseUrl(String(input)) : __native.parseUrl(String(input), String(base));

/** WHATWG URL parsing by the Rust `url` crate (as Node's ada parses it); read-only, no searchParams. */
class URL {
	readonly #parts: UrlParts;
	constructor(input: string | URL, base?: string | URL) {
		const parts = parseUrl(input, base);
		if (!parts) throw new TypeError(`Invalid URL: ${String(input)}`);
		this.#parts = parts;
	}
	static canParse(input: string, base?: string) {
		return parseUrl(input, base) !== null;
	}
	static parse(input: string, base?: string) {
		return URL.canParse(input, base) ? new URL(input, base) : null;
	}
	get href() {
		return this.#parts.href;
	}
	get origin() {
		return this.#parts.origin;
	}
	get protocol() {
		return this.#parts.protocol;
	}
	get username() {
		return this.#parts.username;
	}
	get password() {
		return this.#parts.password;
	}
	get host() {
		return this.#parts.host;
	}
	get hostname() {
		return this.#parts.hostname;
	}
	get port() {
		return this.#parts.port;
	}
	get pathname() {
		return this.#parts.pathname;
	}
	get search() {
		return this.#parts.search;
	}
	get hash() {
		return this.#parts.hash;
	}
	toString() {
		return this.#parts.href;
	}
	toJSON() {
		return this.#parts.href;
	}
}

type BlobPart = ArrayBuffer | ArrayBufferView | string | Blob;

/** In-memory Blob for the DOCX/ODT builders, which return one. */
class Blob {
	readonly #bytes: Uint8Array;
	readonly type: string;
	constructor(parts: BlobPart[] = [], options: { type?: string } = {}) {
		const chunks = parts.map((part) =>
			typeof part === "string"
				? utf8.encode(part)
				: part instanceof Blob
					? part.#bytes
					: ArrayBuffer.isView(part)
						? new Uint8Array(part.buffer, part.byteOffset, part.byteLength)
						: new Uint8Array(part),
		);
		this.#bytes = new Uint8Array(chunks.reduce((size, chunk) => size + chunk.byteLength, 0));
		let offset = 0;
		for (const chunk of chunks) {
			this.#bytes.set(chunk, offset);
			offset += chunk.byteLength;
		}
		this.type = options.type ?? "";
	}
	get size() {
		return this.#bytes.byteLength;
	}
	arrayBuffer() {
		return Promise.resolve(this.#bytes.slice().buffer);
	}
	bytes() {
		return Promise.resolve(this.#bytes.slice());
	}
	text() {
		return Promise.resolve(utf8.decode(this.#bytes));
	}
	slice(start?: number, end?: number, type?: string) {
		return new Blob([this.#bytes.slice(start, end)], { type: type ?? "" });
	}
}

const ERROR_NAMES = new Set([
	"Error",
	"EvalError",
	"RangeError",
	"ReferenceError",
	"SyntaxError",
	"TypeError",
	"URIError",
]);

/**
 * The structured clone algorithm for what the packages and pdf.js's message port send: plain objects and arrays,
 * typed arrays and buffers (a transferred buffer is handed over as is), Map, Set, Date, RegExp and errors.
 * Like the browser's, it keeps own enumerable properties only, drops prototypes and keeps shared references.
 */
function structuredClone<T>(value: T, options?: { transfer?: unknown[] } | null): T {
	const transfer = new Set(options?.transfer ?? []);
	const seen = new Map<object, unknown>();
	const copy = (input: unknown): unknown => {
		if (typeof input === "function" || typeof input === "symbol")
			throw new DOMException(`${String(input)} could not be cloned.`, "DataCloneError");
		if (typeof input !== "object" || input === null) return input;
		const known = seen.get(input);
		if (known !== undefined) return known;
		const keep = <V>(output: V) => {
			seen.set(input, output);
			return output;
		};
		if (input instanceof ArrayBuffer) return keep(transfer.has(input) ? input : input.slice(0));
		if (ArrayBuffer.isView(input)) {
			const buffer = copy(input.buffer) as ArrayBuffer;
			if (input instanceof DataView) return keep(new DataView(buffer, input.byteOffset, input.byteLength));
			const View = input.constructor as new (buffer: ArrayBuffer, offset: number, length: number) => unknown;
			return keep(new View(buffer, input.byteOffset, (input as unknown as ArrayLike<unknown>).length));
		}
		if (input instanceof Date) return keep(new Date(input.getTime()));
		if (input instanceof RegExp) return keep(new RegExp(input.source, input.flags));
		if (input instanceof Map) {
			const output = keep(new Map());
			for (const [key, entry] of input) output.set(copy(key), copy(entry));
			return output;
		}
		if (input instanceof Set) {
			const output = keep(new Set());
			for (const entry of input) output.add(copy(entry));
			return output;
		}
		if (Object.prototype.toString.call(input) === "[object Error]") {
			const error = input as Error;
			const output = keep(new Error(error.message));
			output.name = ERROR_NAMES.has(error.name) ? error.name : "Error";
			if (error.stack !== undefined) output.stack = error.stack;
			return output;
		}
		const output = keep(Array.isArray(input) ? new Array(input.length) : {}) as Record<string, unknown>;
		for (const key of Object.keys(input)) output[key] = copy((input as Record<string, unknown>)[key]);
		return output;
	};
	return copy(value) as T;
}

class DOMException extends Error {
	constructor(message = "", name = "Error") {
		super(message);
		this.name = name;
	}
}

const install = (name: string, value: unknown) => {
	if (globals[name] === undefined) globals[name] = value;
};
install("setTimeout", setTimeout);
install("clearTimeout", clearTimeout);
install("TextEncoder", TextEncoder);
install("TextDecoder", TextDecoder);
install("structuredClone", structuredClone);
install("Intl", { DateTimeFormat });
install("URL", URL);
install("Blob", Blob);
install("DOMException", DOMException);
