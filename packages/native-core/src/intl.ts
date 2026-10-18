// The part of Intl.DateTimeFormat the resume packages use: month names, with or without the year, in UTC. QuickJS has
// no Intl, so `scripts/build.mjs` freezes Node's ICU output per resume locale into `__MONTHS__` (and checks this
// formatter against ICU for every year 1900–2100); dates on the page then print exactly as on the web and server.

/** Per locale: for each style, 12 entries of `[pattern with {y}, year offset]`, plus the locale's digits. */
type MonthData = Record<
	string,
	{ digits: string; short: [string, number][]; long: [string, number][]; monthShort: string[]; monthLong: string[] }
>;

declare const __MONTHS__: MonthData;

const TAG = /^[a-z]{2,3}(?:-[a-z0-9]{2,8})*$/i;

function resolveLocale(locale: string | undefined): string {
	if (locale === undefined) return "en-US";
	if (!TAG.test(locale)) throw new RangeError(`Incorrect locale information provided: ${locale}`);
	const lower = locale.toLowerCase();
	const known = Object.keys(__MONTHS__);
	const language = lower.split("-")[0];
	return (
		known.find((tag) => tag.toLowerCase() === lower) ??
		known.find((tag) => tag.toLowerCase().split("-")[0] === language) ??
		"en-US"
	);
}

type Options = { year?: "numeric"; month?: "short" | "long"; timeZone?: string };

export class DateTimeFormat {
	readonly #locale: string;
	readonly #options: Options;

	constructor(locale?: string | string[], options: Options = {}) {
		if (options.timeZone !== undefined && options.timeZone.toUpperCase() !== "UTC")
			throw new RangeError(`Only UTC is available in the native core: ${options.timeZone}`);
		if (options.month !== "short" && options.month !== "long")
			throw new TypeError("The native core formats month names only");
		this.#locale = resolveLocale(Array.isArray(locale) ? locale[0] : locale);
		this.#options = options;
	}

	resolvedOptions() {
		return { locale: this.#locale, calendar: "gregory", numberingSystem: "latn", timeZone: "UTC", ...this.#options };
	}

	format(date: number | Date = Date.now()): string {
		const time = new Date(date);
		const month = time.getUTCMonth();
		const data = __MONTHS__[this.#locale] ?? __MONTHS__["en-US"];
		if (!data) throw new Error("Month data missing");
		const { month: style, year } = this.#options;
		if (year !== "numeric") return (style === "long" ? data.monthLong : data.monthShort)[month] ?? "";
		const [pattern, offset] = (style === "long" ? data.long : data.short)[month] ?? ["", 0];
		const digits = String(time.getUTCFullYear() + offset).replace(
			/\d/g,
			(digit) => data.digits[Number(digit)] ?? digit,
		);
		return pattern.replace("{y}", digits);
	}
}
