import { mkdir, writeFile } from "node:fs/promises";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
// Bundles src/index.ts into dist/core.js for QuickJS (no Node or DOM globals); `rust/build.rs` turns it into bytecode.
// Also freezes Node's ICU month names per resume locale for the Intl shim (src/intl.ts), checked against ICU here.
import { build } from "esbuild";
import { localeSchema } from "@reactive-resume/utils/locale";

const root = fileURLToPath(new URL("../", import.meta.url));
const { DateTimeFormat, persianDate } = await import("../src/intl.ts");

const styles = ["short", "long"];
const day = 86_400_000;
const utc = { timeZone: "UTC" };
const months = {};
for (const locale of ["en-US", ...localeSchema.options.filter((tag) => tag !== "en-US")]) {
	const digits = Array.from({ length: 10 }, (_, digit) =>
		new Intl.NumberFormat(locale, { useGrouping: false }).format(digit),
	).join("");
	const latin = (text) => text.replace(/./gu, (character) => String(digits.indexOf(character)));
	const entry = { digits };
	for (const style of styles) {
		const formatter = new Intl.DateTimeFormat(locale, { ...utc, year: "numeric", month: style });
		entry[style] = Array.from({ length: 12 }, (_, month) => {
			// From format(), not formatToParts(): V8's format() prints U+202F as a plain space.
			const date = Date.UTC(2000, month, 1);
			const year = formatter.formatToParts(date).find((part) => part.type === "year")?.value ?? "";
			return [formatter.format(date).replace(year, "{y}"), Number(latin(year)) - 2000];
		});
		const names = new Intl.DateTimeFormat(locale, { ...utc, month: style });
		entry[`month${style === "short" ? "Short" : "Long"}`] = Array.from({ length: 12 }, (_, month) =>
			names.format(Date.UTC(2000, month, 1)),
		);
	}
	// Full dates (letters): one pattern per month of the locale's calendar, from that month's 15th.
	const full = new Intl.DateTimeFormat(locale, { ...utc, day: "numeric", month: "long", year: "numeric" });
	entry.calendar = full.resolvedOptions().calendar === "persian" ? "persian" : "gregory";
	entry.day = Array.from({ length: 12 }, (_, month) => {
		let date = Date.UTC(2000, month, 15);
		if (entry.calendar === "persian")
			for (date = Date.UTC(2000, 0, 1); persianDate(date)[1] !== month || persianDate(date)[2] !== 15;) date += day;
		const parts = full.formatToParts(date);
		const year = parts.find((part) => part.type === "year")?.value ?? "";
		const dayOfMonth = parts.find((part) => part.type === "day")?.value ?? "";
		const calendarYear = entry.calendar === "persian" ? persianDate(date)[0] : 2000;
		return [full.format(date).replace(year, "{y}").replace(dayOfMonth, "{d}"), Number(latin(year)) - calendarYear];
	});
	months[locale] = entry;
}

// The shim must print what ICU prints, for every locale, style and month over two centuries.
globalThis.__MONTHS__ = months;
for (const locale of Object.keys(months))
	for (const style of styles) {
		const icu = new Intl.DateTimeFormat(locale, { ...utc, year: "numeric", month: style });
		const shim = new DateTimeFormat(locale, { ...utc, year: "numeric", month: style });
		for (let year = 1900; year <= 2100; year++)
			for (let month = 0; month < 12; month++) {
				const date = Date.UTC(year, month, 1);
				if (icu.format(date) !== shim.format(date))
					throw new Error(`Intl shim differs for ${locale} ${style} ${year}-${month + 1}: ${shim.format(date)}`);
			}
	}
// Full dates: every day from 1900 to 2100.
for (const locale of Object.keys(months)) {
	const options = { ...utc, day: "numeric", month: "long", year: "numeric" };
	const icu = new Intl.DateTimeFormat(locale, options);
	const shim = new DateTimeFormat(locale, options);
	for (let date = Date.UTC(1900, 0, 1); date <= Date.UTC(2100, 11, 31); date += day)
		if (icu.format(date) !== shim.format(date))
			throw new Error(`Intl shim differs for ${locale} on ${new Date(date).toISOString()}: ${shim.format(date)}`);
}

await mkdir(`${root}dist`, { recursive: true });
const result = await build({
	entryPoints: [`${root}src/index.ts`],
	outfile: `${root}dist/core.js`,
	bundle: true,
	format: "esm",
	platform: "neutral",
	target: "es2023",
	mainFields: ["module", "main"],
	conditions: ["import", "default"],
	minify: true,
	legalComments: "none",
	metafile: true,
	// Metafile paths are relative to this package whatever the caller's directory (scripts/notices.mjs reads them).
	absWorkingDir: root,
	logLevel: "warning",
	// css-tree's ESM entry loads its data through node:module; its prebuilt bundle inlines it.
	alias: { "css-tree": createRequire(`${root}../resume/package.json`).resolve("css-tree/dist/csstree.esm") },
	define: { "process.env.NODE_ENV": '"production"', __MONTHS__: JSON.stringify(months) },
});
await writeFile(`${root}dist/meta.json`, JSON.stringify(result.metafile));
