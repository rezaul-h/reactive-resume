// The web ATS checker's file pipeline (apps/web/src/features/ats-checker/{extract-client,run-ats-check}.ts) on the
// same pdf.js build, with pdf.js's main-thread "fake worker". index.ts imports this module on first use only.
import "./pdfjs-env";
import type { RawExtraction } from "@reactive-resume/resume/ats-pdf";
import { getDocument } from "pdfjs-dist/legacy/build/pdf.mjs";
import * as pdfjsWorker from "pdfjs-dist/legacy/build/pdf.worker.mjs";
import {
	analyzePdfResume,
	buildExtractedDocument,
	HARVEST_DEFAULTS,
	harvestPdfDocument,
} from "@reactive-resume/resume/ats-pdf";

// pdf.js runs its worker code on this thread when it finds the handler here.
(globalThis as Record<string, unknown>).pdfjsWorker = pdfjsWorker;

/** The web's upload cap (`MAX_UPLOAD_BYTES`). */
const MAX_UPLOAD_BYTES = 25_000_000;

export type PdfInput = { name?: string; operatorBudgetMs?: number };
export type CheckInput = PdfInput & { jobDescription?: string; now?: string };
/**
 * A file that can't be checked, as a value the apps switch on (the web's typed errors): over 25 MB, not a PDF
 * ("%PDF" missing), password protected, or a PDF pdf.js could not parse.
 */
export type PdfFailure = { error: "too-large" | "unreadable" | "password" | "invalid" };

export async function extractPdf(bytes: Uint8Array | undefined, input: PdfInput): Promise<RawExtraction | PdfFailure> {
	if (!bytes) throw new Error("Blob pdf was not supplied");
	if (bytes.byteLength > MAX_UPLOAD_BYTES) return { error: "too-large" };
	const magicBytesOk = [0x25, 0x50, 0x44, 0x46].every((byte, index) => bytes[index] === byte); // "%PDF"
	if (!magicBytesOk) return { error: "unreadable" };

	// Options as the server's adapter (`packages/api/src/features/resume/pdf-analysis.ts`): there is no DOM to load
	// fonts into, and pdf.js may keep (and detach) the buffer it is given.
	const task = getDocument({
		data: bytes.slice(),
		fontExtraProperties: true,
		disableFontFace: true,
		useSystemFonts: false,
	});
	try {
		const document = await task.promise;
		return await harvestPdfDocument(document, {
			file: { name: input.name ?? "resume.pdf", sizeBytes: bytes.byteLength, magicBytesOk },
			maxPages: HARVEST_DEFAULTS.maxPages,
			...(input.operatorBudgetMs === undefined ? {} : { operatorBudgetMs: input.operatorBudgetMs }),
		});
	} catch (error) {
		const name = typeof error === "object" && error !== null && "name" in error ? error.name : null;
		if (name === "PasswordException") return { error: "password" };
		if (name === "InvalidPDFException") return { error: "invalid" };
		throw error;
	} finally {
		await task.destroy();
	}
}

/** `runAtsCheck`'s `{ report, fullText }`. */
export async function checkPdf(bytes: Uint8Array | undefined, input: CheckInput) {
	const raw = await extractPdf(bytes, input);
	if ("error" in raw) return raw;
	const report = analyzePdfResume(raw, {
		...(input.now ? { now: new Date(input.now) } : {}),
		...(input.jobDescription?.trim() ? { jobDescription: input.jobDescription } : {}),
	});
	return { report, fullText: buildExtractedDocument(raw).fullText };
}
