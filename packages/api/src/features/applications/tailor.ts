import type { ResumeSourceLine } from "@reactive-resume/resume/tailor";
import z from "zod";
import { tailorSystemPrompt, tailorUserPromptTemplate } from "@reactive-resume/ai/prompts";

/** At most this many proposals are read from a model reply; the prompt asks for 8. */
const MAX_PROPOSALS = 20;

/**
 * What the model may answer. Tolerant like the other copilot outputs: a malformed bullet becomes an
 * empty proposal, which verification then rejects, instead of failing the whole reply.
 */
export const tailorProposalsOutput = z.object({
	bullets: z
		.array(
			z
				.object({
					text: z.string().catch(""),
					sources: z
						.array(z.string())
						.catch([])
						.transform((ids) => ids.slice(0, 10)),
				})
				.catch({ text: "", sources: [] }),
		)
		.catch([])
		.transform((bullets) => bullets.slice(0, MAX_PROPOSALS)),
});

const citationOutput = z.object({ id: z.string(), pointer: z.string(), where: z.string(), text: z.string() });

export const tailorBulletsOutput = z.object({
	bullets: z.array(z.object({ text: z.string(), citations: z.array(citationOutput).min(1) })),
	rejected: z.array(
		z.object({
			text: z.string(),
			sources: z.array(z.string()),
			reason: z.enum(["empty", "no-citation", "unknown-citation", "unsupported-claim", "duplicate"]),
			details: z.array(z.string()),
		}),
	),
});

/**
 * Untrusted text can't close or open a prompt block: a run of three or more angle brackets, the
 * shape of every marker, is collapsed to one.
 */
export function neutralizeMarkers(text: string): string {
	return text.replace(/<{3,}/g, "<").replace(/>{3,}/g, ">");
}

export function buildTailorPrompt(input: {
	sourceLines: readonly ResumeSourceLine[];
	jobDescription: string;
	role: string;
}): { system: string; prompt: string } {
	const values: Record<string, string> = {
		ROLE: neutralizeMarkers(input.role.replace(/\s+/g, " ").trim()) || "Not given",
		SOURCE_LINES: input.sourceLines.map((line) => `${line.id}: ${neutralizeMarkers(line.text)}`).join("\n"),
		POSTING: neutralizeMarkers(input.jobDescription),
	};

	// One pass, so text in the posting or resume that looks like a placeholder stays as it is.
	const prompt = tailorUserPromptTemplate.replace(
		/\{\{([A-Z_]+)\}\}/g,
		(placeholder, name: string) => values[name] ?? placeholder,
	);

	return { system: tailorSystemPrompt, prompt };
}
