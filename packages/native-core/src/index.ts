// core.js: the JSON-in/JSON-out API the native apps call through the Rust core (see README.md for the method list).
// Each method is a thin wrapper over the package function the web app runs, so native output matches the web.
import "./polyfills";
import type { CheckInput, PdfInput } from "./ats-pdf";
import type { FormeEngine, RenderResumePdfOptions } from "@reactive-resume/pdf/native";
import type { RawExtraction } from "@reactive-resume/resume/ats-pdf";
import type { LetterWords } from "@reactive-resume/resume/cover-letter";
import type { Proposal } from "@reactive-resume/resume/proposals";
import type { CoverLetter } from "@reactive-resume/schema/cover-letter/data";
import type { ResumeData } from "@reactive-resume/schema/resume/data";
import type { DateFormatOptions, ResumeDates } from "@reactive-resume/schema/resume/dates";
import { configureFontReader, renderResumePdf } from "@reactive-resume/pdf/native";
import { getResumeSectionTitle } from "@reactive-resume/pdf/section-title";
import { buildSemanticTree, shouldShowResumeHeader } from "@reactive-resume/pdf/semantic-tree";
import { lintResumeForAts } from "@reactive-resume/resume/ats";
import {
	buildExtractedDocument,
	buildResumeSemantics,
	matchJobDescription,
	surfaceFormsOf,
} from "@reactive-resume/resume/ats-pdf";
import {
	composeCoverLetter,
	createCoverLetterResumeData,
	defaultCoverLetterSignOff,
	formatLetterDate,
	greetingName,
} from "@reactive-resume/resume/cover-letter";
import { getResumeExportData } from "@reactive-resume/resume/export-sections";
import letterWordCatalog from "@reactive-resume/resume/letter-words";
import { buildMarkdown } from "@reactive-resume/resume/markdown";
import {
	applyProposal,
	applyTo,
	collectPassages,
	getProposalState,
	getStateIn,
	replaceBlockText,
	splitBlocks,
} from "@reactive-resume/resume/proposals";
import { sortSectionItemsByPeriod } from "@reactive-resume/resume/section-sort";
import { compileStylesheet, isFatalStylesheetDiagnostic } from "@reactive-resume/resume/stylesheet";
import { parseResumeData } from "@reactive-resume/schema/resume/data";
import {
	formatResumeDates,
	formatYearMonth,
	getPresentLabel,
	syncResumeDates,
} from "@reactive-resume/schema/resume/dates";
import { defaultResumeData } from "@reactive-resume/schema/resume/default";
import { readSingleDate } from "@reactive-resume/schema/resume/period";

type Blobs = Record<string, Uint8Array>;
export type CallResult = { json: string; blobs: Blobs };

/** Installed by the Rust core before this module evaluates. */
type NativeHost = {
	renderWithLayout(json: string): { pdf: Uint8Array; layout: string; warnings: string };
	/** The font cut to `text` (or whole, when HarfBuzz can't cut it) as a `data:font/ttf;base64,` URI. */
	prepareFont(bytes: Uint8Array, text: string): string;
};
declare const __native: NativeHost;

// Same characters and caching as the browser's preparer (`packages/pdf/src/forme/font-subset.ts`), so native fonts
// are cut exactly as the web's: digits, hyphens at breaks, Forme's "?" and "…".
const ALWAYS_KEPT = `${Array.from({ length: 95 }, (_, index) => String.fromCharCode(32 + index)).join("")} ­‐‑…`;
const prepared = new WeakMap<Uint8Array, { text: string; src: string }>();

const engine: FormeEngine = {
	renderSerializedDocWithLayout(document) {
		const result = __native.renderWithLayout(JSON.stringify(document));
		return Promise.resolve({
			pdf: result.pdf,
			layout: JSON.parse(result.layout),
			warnings: JSON.parse(result.warnings),
		});
	},
	prepareFont(bytes, text) {
		const cached = prepared.get(bytes);
		if (cached?.text === text) return cached.src;
		const src = __native.prepareFont(bytes, text + ALWAYS_KEPT);
		prepared.set(bytes, { text, src });
		return src;
	},
};

// Fonts are read once per core and kept by `packages/pdf` for its life, so later renders need no font blobs.
let fontBlobs: Blobs = {};
const missingFonts = new Set<string>();
configureFontReader((src) => {
	const bytes = fontBlobs[src];
	if (bytes) return Promise.resolve(bytes);
	missingFonts.add(src);
	return Promise.reject(new Error(`Font ${src} was not supplied`));
});

function decodeDataUri(source: string): Uint8Array {
	const comma = source.indexOf(",");
	if (comma < 0) throw new Error("Invalid image data URI");
	const payload = source.slice(comma + 1);
	const binary = /;base64$/i.test(source.slice(0, comma))
		? atob(decodeURIComponent(payload))
		: decodeURIComponent(payload);
	return Uint8Array.from(binary, (character) => character.charCodeAt(0));
}

type RenderInput = Pick<RenderResumePdfOptions, "data" | "template" | "renderOptions">;
type LetterInput = {
	letter: Parameters<typeof composeCoverLetter>[0] & Pick<CoverLetter, "name" | "style">;
	/** `greeting` holds `{name}`; `date` overrides the letter date as it prints (the core formats it otherwise). */
	words?: Partial<Omit<LetterWords, "greeting" | "formatDate"> & { greeting: string; date: string }>;
};

const readImage = (blobs: Blobs) => (source: string) => {
	if (source.startsWith("data:")) return Promise.resolve(decodeDataUri(source));
	const bytes = blobs[source];
	return bytes ? Promise.resolve(bytes) : Promise.reject(new Error("Image was not supplied"));
};

const STOP = new Error("assets listed");

/** The font sources this core hasn't read yet and the pictures (other than data URIs) the document draws. */
async function assets(input: RenderInput) {
	missingFonts.clear();
	fontBlobs = {};
	const images = new Set<string>();
	const stop: FormeEngine = { renderSerializedDocWithLayout: () => Promise.reject(STOP) };
	try {
		await renderResumePdf(stop, {
			...input,
			readImage: (source) => {
				if (!source.startsWith("data:")) images.add(source);
				return Promise.reject(STOP);
			},
		});
	} catch (error) {
		if (error !== STOP) throw error;
	}
	return { json: { fonts: [...missingFonts], images: [...images] }, blobs: {} };
}

async function render(input: RenderInput, blobs: Blobs) {
	fontBlobs = blobs;
	let pageMap: unknown = { pages: [], nodes: [] };
	let lostCharacters: string[] | null = null;
	try {
		const pdf = await renderResumePdf(engine, {
			...input,
			readImage: readImage(blobs),
			onPageMap: (map) => {
				pageMap = map;
			},
			onLostCharacters: (characters) => {
				lostCharacters = characters;
			},
		});
		return { json: { pageMap, lostCharacters }, blobs: { pdf } };
	} finally {
		fontBlobs = {};
	}
}

/** Lingui document catalog: exact locale, first same-language catalog, English. */
const letterWords = (locale: string) => {
	const catalogs: Record<string, (typeof letterWordCatalog)["en-US"]> = letterWordCatalog;
	const tags = Object.keys(catalogs);
	const lower = locale.toLowerCase();
	const language = lower.split("-")[0];
	const tag =
		tags.find((tag) => tag.toLowerCase() === lower) ??
		tags.find((tag) => tag.toLowerCase().split("-")[0] === language) ??
		"en-US";
	const messages = catalogs[tag] ?? letterWordCatalog["en-US"];
	return {
		greeting: messages["Dear {name},"],
		teamGreeting: messages["Dear hiring team,"],
		hiringTeam: messages["Hiring team"],
		signOff: messages["Kind regards,"],
	};
};
const compositionWords = ({ letter, words }: LetterInput): LetterWords => {
	const localized = { ...letterWords(letter.style.metadata.page.locale), ...words };
	return {
		...localized,
		greeting: (name) => localized.greeting.replace("{name}", name),
		formatDate: (date) => words?.date ?? formatLetterDate(date, letter.style.metadata.page.locale),
	};
};
const letterData = (input: LetterInput): ResumeData =>
	createCoverLetterResumeData({
		...input.letter,
		...composeCoverLetter(input.letter, compositionWords(input)),
	});
const letterRender = (input: LetterInput): RenderInput => ({
	data: letterData(input),
	renderOptions: { includeCoverLetterHeader: true },
});

type Method = (input: never, blobs: Blobs) => unknown;
const json = <T>(value: T) => ({ json: value, blobs: {} });
const file = async (blob: Blob) => ({ json: null, blobs: { file: new Uint8Array(await blob.arrayBuffer()) } });
// Section titles as the server's exports resolve them (`packages/api/src/features/documents/exports.ts`).
const titles = (data: ResumeData) => (sectionId: string) => getResumeSectionTitle(data, sectionId);

/** An entry as people know it, for passage locations: its company, school or name. */
function entryTitle(entry: Record<string, unknown>) {
	for (const key of ["company", "school", "organization", "name", "title", "network", "language"]) {
		const value = entry[key];
		if (typeof value === "string" && value.trim()) return value.trim();
	}
	return "";
}

const methods: Record<string, Method> = {
	"pdf.assets": (input: RenderInput) => assets(input),
	"pdf.render": (input: RenderInput, blobs) => render(input, blobs),
	"letter.words": ({ locale }: { locale: string }) => json(letterWords(locale)),
	"letter.framing": (input: LetterInput) => {
		const words = compositionWords(input);
		const name = greetingName(input.letter.recipientName);
		return json({
			greeting: name ? words.greeting(name) : words.teamGreeting,
			signOff: defaultCoverLetterSignOff(input.letter, words),
		});
	},
	"letter.compose": (input: LetterInput) => json(letterData(input)),
	"letter.assets": (input: LetterInput) => assets(letterRender(input)),
	"letter.render": (input: LetterInput, blobs) => render(letterRender(input), blobs),
	"resume.parse": ({ data }: { data: unknown }) => json(parseResumeData(data)),
	"resume.defaults": () => json(defaultResumeData),
	"resume.exportData": ({ data, target }: { data: ResumeData; target: "resume" | "cover-letter" }) =>
		json(getResumeExportData(data, target)),
	"resume.sectionTitle": ({ data, sectionId }: { data: ResumeData; sectionId: string }) =>
		json(getResumeSectionTitle(data, sectionId)),
	"resume.sortByPeriod": ({
		items,
		locale,
	}: {
		items: Parameters<typeof sortSectionItemsByPeriod>[0];
		locale: string;
	}) => json(sortSectionItemsByPeriod(items, locale)),
	"resume.semanticTree": (input: Parameters<typeof buildSemanticTree>[0]) =>
		json({
			tree: buildSemanticTree(input),
			showHeader: shouldShowResumeHeader(input.data, (input.pageNumber ?? 1) - 1),
		}),
	"resume.markdown": ({ data }: { data: ResumeData }) => json(buildMarkdown(data, titles(data))),
	// Imported on first use: esbuild then evaluates these large modules only when an export runs, not at core start.
	"export.docx": async ({ data }: { data: ResumeData }) =>
		file(await (await import("@reactive-resume/docx")).buildDocx(data, titles(data))),
	"export.odt": async ({ data }: { data: ResumeData }) =>
		file(await (await import("@reactive-resume/odt")).buildOdt(data, titles(data))),
	"dates.format": ({ dates, options }: { dates: ResumeDates; options: DateFormatOptions }) =>
		json(formatResumeDates(dates, options)),
	"dates.formatYearMonth": ({ value, options }: { value: string; options: DateFormatOptions }) =>
		json(formatYearMonth(value as Parameters<typeof formatYearMonth>[0], options)),
	"dates.presentLabel": ({ locale }: { locale: string }) => json(getPresentLabel(locale)),
	"dates.read": ({ value, locale }: { value: string; locale?: string }) => json(readSingleDate(value, locale)),
	"dates.sync": ({ data }: { data: ResumeData }) => {
		syncResumeDates(data);
		return json(data);
	},
	"proposals.state": ({ data, proposals }: { data: ResumeData; proposals: Proposal[] }) =>
		json(proposals.map((proposal) => getProposalState(data, proposal))),
	"proposals.apply": ({ data, proposal }: { data: ResumeData; proposal: Proposal }) => {
		const applied = applyProposal(data, proposal);
		return json({ applied, data });
	},
	"proposals.splitBlocks": ({ html }: { html: string }) => json(splitBlocks(html)),
	// Writing review: the passages it may rewrite, and its suggestions as proposals (rewrites) or notes.
	"proposals.passages": ({
		data,
		summary,
		bullet,
		paragraph,
	}: {
		data: ResumeData;
		summary: string;
		bullet: string;
		paragraph: string;
	}) =>
		json(
			collectPassages(data, {
				summary,
				sectionTitle: (sectionId) => getResumeSectionTitle(data, sectionId),
				entryTitle: (_type, entry) => entryTitle(entry),
				bullet: (n) => bullet.replace("{n}", String(n)),
				paragraph: (n) => paragraph.replace("{n}", String(n)),
			}),
		),
	"proposals.fromReview": ({
		passages,
		suggestions,
	}: {
		passages: Array<{ id: string; target: Proposal["target"]; location: string; html: string; text: string }>;
		suggestions: Array<{
			section?: string | null;
			passageId?: string | null;
			issue: string;
			rewrite?: string | null;
			impact: string;
		}>;
	}) => {
		const byId = new Map(passages.map((passage) => [passage.id, passage]));
		const proposals: Proposal[] = [];
		const notes: Array<{ location: string; impact: string; quote: string; note: string }> = [];
		for (const suggestion of suggestions) {
			const passage = suggestion.passageId ? byId.get(suggestion.passageId) : undefined;
			const rewrite = suggestion.rewrite?.trim();
			if (passage && rewrite && rewrite !== passage.text) {
				proposals.push({
					id: `w${proposals.length + 1}`,
					target: passage.target,
					location: passage.location,
					before: passage.html,
					after: replaceBlockText(passage.html, rewrite),
					why: suggestion.issue,
					status: "pending",
					source: "check",
				});
				continue;
			}
			notes.push({
				location: passage?.location ?? suggestion.section ?? "",
				impact: suggestion.impact,
				quote: passage?.text ?? "",
				note: suggestion.issue,
			});
		}
		return json({ proposals, notes });
	},
	// Improve: the line's block with its text replaced, markup kept.
	"proposals.replaceBlockText": ({ block, text }: { block: string; text: string }) =>
		json(replaceBlockText(block, text)),
	// Letters: the body is one rich-text value.
	"proposals.stateIn": ({ value, proposals }: { value: string; proposals: Proposal[] }) =>
		json(proposals.map((proposal) => getStateIn(value, proposal))),
	"proposals.applyTo": ({ value, proposal }: { value: string; proposal: Proposal }) =>
		json({ value: applyTo(value, proposal) ?? null }),
	"ats.lint": ({ data, now }: { data: ResumeData; now?: string }) =>
		json(lintResumeForAts(data, now ? { now: new Date(now) } : {})),
	"ats.match": (input: Parameters<typeof matchJobDescription>[0]) => json(matchJobDescription(input)),
	"ats.surfaceForms": ({ term }: { term: string }) => json(surfaceFormsOf(term)),
	// What a parser reads from a PDF whose text the app extracted (the web's Check parser view).
	"ats.parse": ({ raw, now }: { raw: RawExtraction; now?: string }) => {
		const doc = buildExtractedDocument(raw);
		const { contact, headings, dates } = buildResumeSemantics(raw, doc, { now: now ? new Date(now) : new Date() });
		return json({
			charCount: doc.charCount,
			columns: doc.pages.some((page) => page.gutter) ? 2 : 1,
			lines: doc.lines.map((line) => line.text),
			contact: {
				nameLine: contact.nameLine,
				emails: contact.emails,
				phones: contact.phones,
				locationLine: contact.locationLine,
				links: [...new Set([...contact.textUrls, ...contact.annotationUrls])],
			},
			headings: headings.map((heading) => ({ text: heading.text, lineIndex: heading.lineIndex })),
			dates: { total: dates.length, unreadable: dates.filter((date) => !date.parsed).length },
		});
	},
	// The web ATS checker on a PDF file (blob `pdf`): pdf.js and its fake worker load on first use.
	"ats.extractPdf": async (input: PdfInput, blobs) =>
		json(await (await import("./ats-pdf")).extractPdf(blobs.pdf, input)),
	"ats.checkPdf": async (input: CheckInput, blobs) =>
		json(await (await import("./ats-pdf")).checkPdf(blobs.pdf, input)),
	"stylesheet.compile": (source: Parameters<typeof compileStylesheet>[0]) => {
		const result = compileStylesheet(source);
		return json({ ...result, fatal: result.diagnostics.some(isFatalStylesheetDiagnostic) });
	},
};

/** The one entry point the Rust core calls. Unknown methods and bad input reject with a message. */
export async function call(method: string, input: string, blobs: Blobs): Promise<CallResult> {
	const run = Object.hasOwn(methods, method) ? methods[method] : undefined;
	if (!run) throw new Error(`Unknown method: ${method}`);
	const result = (await run((input ? JSON.parse(input) : {}) as never, blobs)) as { json: unknown; blobs: Blobs };
	return { json: JSON.stringify(result.json ?? null), blobs: result.blobs };
}
