// Native/Node PDF parity: every case renders through Node (the web's engine: @formepdf/core WASM with the
// browser's harfbuzzjs font preparer) and through the native core's C ABI (`rust/examples/parity.rs`), with the same
// font and picture bytes; the PDFs must be byte-identical. Run with `pnpm --filter @reactive-resume/native-core
// test:parity`, which builds core.js and the release runner first.
import type { FormeEngine } from "@reactive-resume/pdf/native";
import type { CoverLetter } from "@reactive-resume/schema/cover-letter/data";
import type { ResumeData } from "@reactive-resume/schema/resume/data";
import type { Template } from "@reactive-resume/schema/templates";
import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createRequire } from "node:module";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import * as forme from "@formepdf/core";
import { getDocument } from "pdfjs-dist/legacy/build/pdf.mjs";
import { fontList } from "@reactive-resume/fonts";
import { createFontPreparer, createFontSubsetter } from "@reactive-resume/pdf/font-subset";
import { configureFontReader, renderResumePdf } from "@reactive-resume/pdf/native";
import { analyzePdfResume, buildExtractedDocument, harvestPdfDocument } from "@reactive-resume/resume/ats-pdf";
import {
	composeCoverLetter,
	copyCoverLetterStyle,
	createCoverLetterResumeData,
} from "@reactive-resume/resume/cover-letter";
import { sampleResumeData } from "@reactive-resume/schema/resume/sample";
import { templateSchema } from "@reactive-resume/schema/templates";

const packageRoot = fileURLToPath(new URL("../", import.meta.url));
const repoRoot = join(packageRoot, "../../");
const casesDir = join(packageRoot, "rust/target/parity");
const atsCasesDir = join(packageRoot, "rust/target/parity-ats");
const runner = join(packageRoot, "rust/target/release/examples/parity");
const publicDir = join(repoRoot, "apps/web/public");

// Fonts on disk (no network): the repo's own copies, by family and weight. A face the repo doesn't ship gets the
// family's nearest copy, else IBM Plex Serif 400; both engines get the same bytes, which is all parity needs.
const LOCAL_FONTS = [
	{ family: "IBM Plex Serif", weight: 400, file: "fonts/ibm-plex-serif-400.ttf" },
	{ family: "IBM Plex Serif", weight: 600, file: "fonts/ibm-plex-serif-600.ttf" },
	{ family: "Fira Sans Condensed", weight: 500, file: "fonts/fira-sans-condensed-500.ttf" },
];
const sources = new Map<string, { family: string; weight: number }>();
for (const font of fontList)
	if (font.type === "web")
		for (const [key, url] of Object.entries(font.files))
			sources.set(url, { family: font.family, weight: Number.parseInt(key, 10) || 400 });

function localFont(src: string): Uint8Array {
	const face = sources.get(src);
	const candidates = LOCAL_FONTS.filter((font) => font.family === face?.family);
	const pick =
		candidates.sort(
			(a, b) => Math.abs(a.weight - (face?.weight ?? 400)) - Math.abs(b.weight - (face?.weight ?? 400)),
		)[0] ?? LOCAL_FONTS[0];
	if (!pick) throw new Error("No local fonts");
	return readFileSync(join(publicDir, pick.file));
}

const PICTURE = "/photos/sample-picture.jpg";
const picture = readFileSync(join(publicDir, "photos/sample-picture.jpg"));

// The same harfbuzzjs build the web loads, resolved through the PDF package that depends on it.
const harfbuzz = readFileSync(
	createRequire(import.meta.resolve("@reactive-resume/pdf/font-subset")).resolve(
		"harfbuzzjs/dist/harfbuzz-subset.wasm",
	),
);
const engine: FormeEngine = {
	renderSerializedDocWithLayout: (document) => forme.renderSerializedDocWithLayout(document),
	prepareFont: createFontPreparer(await createFontSubsetter(harfbuzz)),
};

const variant = (name: string, edit: (data: ResumeData) => void): [string, ResumeData] => {
	const data = structuredClone(sampleResumeData);
	edit(data);
	return [name, data];
};
const resumes: [string, ResumeData][] = [
	variant("sample", () => undefined),
	variant("german", (data) => {
		data.metadata.page.locale = "de-DE";
		data.metadata.page.format = "letter";
		data.metadata.page.dateFormat = "long";
		data.metadata.typography.hyphenation = true;
		data.metadata.typography.body.fontFamily = "Fira Sans Condensed";
		data.picture.hidden = true;
		data.summary.content = `<p>Spieleentwickler für Echtzeitgrafik – Straße, Größe, “Zitat”, 5 € und 🚀.</p>${data.summary.content}`;
	}),
	variant("persian", (data) => {
		data.metadata.page.locale = "fa-IR";
		data.metadata.page.dateFormat = "long";
		data.basics.website.url = "https://Example.COM/a b?q=1#x";
	}),
];

type Case = { name: string; method: string; input: unknown };
const cases: Case[] = resumes.flatMap(([name, data]) =>
	templateSchema.options.map((template: Template) => ({
		name: `${name}-${template}`,
		method: "pdf.render",
		input: { data, template },
	})),
);

const letter = {
	name: "Application",
	layout: "structured",
	recipient: "",
	content: "<p>I build tools that make game teams faster, and I'd like to bring that to your studio.</p>",
	recipientName: "Dr. Dana Reyes",
	recipientCompany: "Studio Kettle",
	letterDate: "2026-10-18",
	style: copyCoverLetterStyle(sampleResumeData),
} satisfies Parameters<typeof composeCoverLetter>[0] & Pick<CoverLetter, "name" | "style">;
const words = {
	greeting: "Dear {name},",
	teamGreeting: "Dear hiring team,",
	hiringTeam: "Hiring team",
	signOff: "Kind regards,",
	date: "18 October 2026",
};
cases.push({ name: "letter", method: "letter.render", input: { letter, words: { date: words.date } } });
const germanLetter = structuredClone(letter);
germanLetter.style.metadata.page.locale = "de-DE";
cases.push({
	name: "letter-german",
	method: "letter.render",
	input: { letter: germanLetter, words: { date: "18. Oktober 2026" } },
});

// A two-page resume for the timing budget (`parity bench rust/target/parity/two-page`).
const twoPage = structuredClone(sampleResumeData);
twoPage.metadata.layout.pages = twoPage.metadata.layout.pages.slice(0, 2);
cases.push({ name: "two-page", method: "pdf.render", input: { data: twoPage, template: "azurill" } });

async function renderNode({ method, input }: Case) {
	const selectedLetter = method === "letter.render" ? (input as { letter: typeof letter }).letter : letter;
	// Literal Lingui reference values; the native side gets only locale and formatted date.
	const selectedWords =
		selectedLetter.style.metadata.page.locale === "de-DE"
			? {
					greeting: "Lieber {name},",
					teamGreeting: "Liebes Einstellungsteam,",
					hiringTeam: "Einstellungsteam",
					signOff: "Mit freundlichen Grüßen",
					date: "18. Oktober 2026",
				}
			: words;
	const blobs = new Map<string, Uint8Array>();
	configureFontReader(async (src) => {
		const bytes = localFont(src);
		blobs.set(src, bytes);
		return bytes;
	});
	const readImage = async (source: string) => {
		if (source !== PICTURE) throw new Error("Unknown picture");
		blobs.set(source, picture);
		return picture;
	};
	let pageMap: unknown;
	const options =
		method === "letter.render"
			? {
					data: createCoverLetterResumeData({
						...selectedLetter,
						...composeCoverLetter(selectedLetter, {
							...selectedWords,
							greeting: (name) => selectedWords.greeting.replace("{name}", name),
							formatDate: () => selectedWords.date,
						}),
					}),
					renderOptions: { includeCoverLetterHeader: true },
				}
			: (input as { data: ResumeData; template: Template });
	const pdf = await renderResumePdf(engine, { ...options, readImage, onPageMap: (map) => (pageMap = map) });
	return { pdf, pageMap, blobs };
}

describe("native core PDF parity", () => {
	it(`renders ${cases.length} cases byte-identically to Node`, { timeout: 600_000 }, async () => {
		rmSync(casesDir, { recursive: true, force: true });
		const expected = new Map<string, { pdf: Uint8Array; pageMap: unknown }>();
		for (const testCase of cases) {
			const { pdf, pageMap, blobs } = await renderNode(testCase);
			expected.set(testCase.name, { pdf, pageMap });
			const dir = join(casesDir, testCase.name);
			mkdirSync(join(dir, "blobs"), { recursive: true });
			const names = [...blobs.keys()];
			names.forEach((name, index) =>
				writeFileSync(join(dir, "blobs", String(index)), blobs.get(name) ?? new Uint8Array()),
			);
			writeFileSync(
				join(dir, "case.json"),
				JSON.stringify({ method: testCase.method, input: testCase.input, blobs: names }),
			);
		}

		console.log(execFileSync(runner, [casesDir], { encoding: "utf8", maxBuffer: 64 * 1024 * 1024 }));

		const mismatched: string[] = [];
		for (const testCase of cases) {
			const dir = join(casesDir, testCase.name);
			const native = readFileSync(join(dir, "native.pdf"));
			const reference = expected.get(testCase.name);
			const nativeJson = JSON.parse(readFileSync(join(dir, "native.json"), "utf8")) as { pageMap: unknown };
			const assets = JSON.parse(readFileSync(join(dir, "assets.json"), "utf8")) as {
				fonts: string[];
				images: string[];
			};
			const caseFile = JSON.parse(readFileSync(join(dir, "case.json"), "utf8")) as { blobs: string[] };
			if (!reference || Buffer.compare(native, reference.pdf) !== 0) mismatched.push(`${testCase.name} (bytes)`);
			else if (JSON.stringify(nativeJson.pageMap) !== JSON.stringify(reference.pageMap))
				mismatched.push(`${testCase.name} (page map)`);
			// `pdf.assets` must name exactly what the render read.
			else if ([...assets.fonts, ...assets.images].sort().join("\n") !== [...caseFile.blobs].sort().join("\n"))
				mismatched.push(`${testCase.name} (assets)`);
		}
		console.log(`Parity: ${cases.length - mismatched.length}/${cases.length} identical`);
		expect(mismatched).toEqual([]);
	});
});

// The web ATS checker (`runAtsCheck`) on Node's pdf.js, with the server adapter's options, against `ats.checkPdf`.
async function checkNode(bytes: Uint8Array, name: string, jobDescription: string | undefined, now: Date) {
	const task = getDocument({ data: bytes.slice(), fontExtraProperties: true, useSystemFonts: false });
	try {
		const raw = await harvestPdfDocument(await task.promise, {
			file: { name, sizeBytes: bytes.byteLength, magicBytesOk: true },
		});
		const report = analyzePdfResume(raw, { now, ...(jobDescription ? { jobDescription } : {}) });
		return { report, fullText: buildExtractedDocument(raw).fullText };
	} finally {
		await task.destroy();
	}
}

describe("native core ATS parity", () => {
	it("checks Forme and hand-made PDFs exactly as the web's pdf.js pipeline", { timeout: 300_000 }, async () => {
		const now = "2026-10-18T12:00:00.000Z";
		const jobDescription = "Senior game developer: C++, Unreal Engine, real-time rendering, team leadership.";
		const fixtures = join(repoRoot, "packages/pdf/fixtures/ats");
		const atsCases: { name: string; pdf: Uint8Array; jobDescription?: string }[] = [
			{
				name: "sample-azurill",
				pdf: (await renderNode(cases.find((c) => c.name === "sample-azurill") as Case)).pdf,
				jobDescription,
			},
			{ name: "german-onyx", pdf: (await renderNode(cases.find((c) => c.name === "german-onyx") as Case)).pdf },
			{
				name: "two-page",
				pdf: (await renderNode(cases.find((c) => c.name === "two-page") as Case)).pdf,
				jobDescription,
			},
			...["type3-font", "outlined-text", "image-only-scan"].map((name) => ({
				name,
				pdf: new Uint8Array(readFileSync(join(fixtures, `${name}.pdf`))),
			})),
		];
		rmSync(atsCasesDir, { recursive: true, force: true });
		for (const { name, pdf, jobDescription } of atsCases) {
			const dir = join(atsCasesDir, name);
			mkdirSync(join(dir, "blobs"), { recursive: true });
			writeFileSync(join(dir, "blobs", "0"), pdf);
			const input = { name: `${name}.pdf`, now, ...(jobDescription ? { jobDescription } : {}) };
			writeFileSync(join(dir, "case.json"), JSON.stringify({ method: "ats.checkPdf", input, blobs: ["pdf"] }));
		}
		console.log(execFileSync(runner, [atsCasesDir], { encoding: "utf8" }));

		const mismatched: string[] = [];
		for (const { name, pdf, jobDescription } of atsCases) {
			const reference = await checkNode(pdf, `${name}.pdf`, jobDescription, new Date(now));
			const native = readFileSync(join(atsCasesDir, name, "native.json"), "utf8");
			if (native !== JSON.stringify(reference)) mismatched.push(name);
		}
		console.log(`ATS parity: ${atsCases.length - mismatched.length}/${atsCases.length} identical`);
		expect(mismatched).toEqual([]);
	});
});

// No native host call is needed for these pure locale/framing methods.
describe("letter document words", () => {
	it("uses exact locale, language and English fallback and shared framing rules", async () => {
		const { call } = await import("./index");
		const run = async (method: string, input: unknown) =>
			JSON.parse((await call(method, JSON.stringify(input), {})).json);
		expect(await run("letter.words", { locale: "de-DE" })).toEqual({
			greeting: "Lieber {name},",
			teamGreeting: "Liebes Einstellungsteam,",
			hiringTeam: "Einstellungsteam",
			signOff: "Mit freundlichen Grüßen",
		});
		expect(await run("letter.words", { locale: "de-AT" })).toEqual(await run("letter.words", { locale: "de-DE" }));
		expect(await run("letter.words", { locale: "unknown" })).toEqual(await run("letter.words", { locale: "en-US" }));
		expect(await run("letter.framing", { letter: germanLetter })).toEqual({
			greeting: "Lieber Dr. Reyes,",
			signOff: `Mit freundlichen Grüßen\n${letter.style.basics.name}`,
		});
	});
});
