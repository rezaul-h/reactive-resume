// The part of Intl.DateTimeFormat the packages use, in UTC: month names, with or without the year, and full dates
// (day, long month, year) for letters. QuickJS has no Intl, so `scripts/build.mjs` freezes Node's ICU output per
// resume locale into `__MONTHS__` (and checks this formatter against ICU for every month 1900–2100 and every day of the
// full-date range); dates on the page then print exactly as on the web and server.

type Pattern = [pattern: string, yearOffset: number];

/**
 * Per locale: for each style, 12 entries of `[pattern with {y}, year offset]`; `day`, 12 entries of `[pattern with {d}
 * and {y}, year offset]` per month of the locale's calendar; and the locale's digits.
 */
type MonthData = Record<
	string,
	{
		digits: string;
		calendar: "gregory" | "persian";
		short: Pattern[];
		long: Pattern[];
		day: Pattern[];
		monthShort: string[];
		monthLong: string[];
	}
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

const PERSIAN_CUMULATIVE_DAYS = [0, 31, 62, 93, 124, 155, 186, 216, 246, 276, 306, 336];

/** ICU's arithmetic Persian calendar (`PersianCalendar::handleComputeFields`): `[year, month (0-based), day]`. */
export function persianDate(time: number): [number, number, number] {
	const julianDay = 2440588 + Math.floor(time / 86_400_000);
	const daysSinceEpoch = julianDay - 1948320;
	const year = 1 + Math.floor((33 * daysSinceEpoch + 3) / 12053);
	const dayOfYear = daysSinceEpoch - (365 * (year - 1) + Math.floor((8 * year + 21) / 33));
	const month = dayOfYear < 216 ? Math.floor(dayOfYear / 31) : Math.floor((dayOfYear - 6) / 30);
	return [year, month, dayOfYear - (PERSIAN_CUMULATIVE_DAYS[month] ?? 0) + 1];
}

type Options = { day?: "numeric"; year?: "numeric"; month?: "short" | "long"; timeZone?: string };

export class DateTimeFormat {
	readonly #locale: string;
	readonly #options: Options;

	constructor(locale?: string | string[], options: Options = {}) {
		if (options.timeZone !== undefined && options.timeZone.toUpperCase() !== "UTC")
			throw new RangeError(`Only UTC is available in the native core: ${options.timeZone}`);
		if (options.month !== "short" && options.month !== "long")
			throw new TypeError("The native core formats month names only");
		if (options.day !== undefined && (options.day !== "numeric" || options.month !== "long" || !options.year))
			throw new TypeError("The native core formats full dates with a long month and the year only");
		this.#locale = resolveLocale(Array.isArray(locale) ? locale[0] : locale);
		this.#options = options;
	}

	resolvedOptions() {
		return { locale: this.#locale, calendar: "gregory", numberingSystem: "latn", timeZone: "UTC", ...this.#options };
	}

	format(date: number | Date = Date.now()): string {
		const time = new Date(date);
		const data = __MONTHS__[this.#locale] ?? __MONTHS__["en-US"];
		if (!data) throw new Error("Month data missing");
		const digits = (value: number) => String(value).replace(/\d/g, (digit) => data.digits[Number(digit)] ?? digit);
		const { month: style, year, day } = this.#options;
		if (day === "numeric") {
			const [y, m, d] =
				data.calendar === "persian"
					? persianDate(time.getTime())
					: [time.getUTCFullYear(), time.getUTCMonth(), time.getUTCDate()];
			const [pattern, offset] = data.day[m] ?? ["", 0];
			return pattern.replace("{y}", digits(y + offset)).replace("{d}", digits(d));
		}
		const month = time.getUTCMonth();
		if (year !== "numeric") return (style === "long" ? data.monthLong : data.monthShort)[month] ?? "";
		const [pattern, offset] = (style === "long" ? data.long : data.short)[month] ?? ["", 0];
		return pattern.replace("{y}", digits(time.getUTCFullYear() + offset));
	}
}
