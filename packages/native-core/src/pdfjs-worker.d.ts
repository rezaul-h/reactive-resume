// pdfjs-dist ships no types for its worker entry; core.js only hands its handler to pdf.js.
declare module "pdfjs-dist/legacy/build/pdf.worker.mjs" {
	export const WorkerMessageHandler: unknown;
}
