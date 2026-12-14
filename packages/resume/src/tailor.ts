import type { ResumeData } from "@reactive-resume/schema/resume/data";
import { canonicalize } from "./ats-pdf/jd/aliases";
import { isKnownSkillForm, MAX_NGRAM_LENGTH } from "./ats-pdf/jd/ngrams";
import { normalizeForMatching } from "./ats-pdf/jd/normalize";
import { stemFreeText } from "./ats-pdf/jd/stem";
import { JD_STOPWORDS } from "./ats-pdf/jd/stopwords";
import { splitIntoRuns, tokenize } from "./ats-pdf/jd/tokenize";

/**
 * Job-description tailoring that keeps every checkable claim tied to the user's own resume.
 *
 * The resume is cut into numbered source lines. A model may only propose bullets that cite those
 * lines, and every proposal passes through `verifyTailoredBullets` before anyone sees it. A bullet
 * survives only when each citation resolves and every claim it makes (a number, a named skill, or
 * a word lifted from the posting) is present in the lines it cites. Everything else is returned as
 * rejected, with the reason, so nothing is dropped silently.
 *
 * The check is lexical, not a proof. Ordinary words that are neither a number, a known skill nor
 * posting vocabulary ("veteran", "team") are not checked, so a reworded bullet can still overstate
 * what a line says. The citations are there so a person can compare the two before using it.
 *
 * Pure: no model, network or database. The posting is only ever read as vocabulary here.
 */

/** One line of the user's own resume that a tailored bullet may cite. */
export type ResumeSourceLine = {
	/** Short id the model cites, e.g. "S3". Stable for one resume snapshot only. */
	id: string;
	/** JSON Pointer to the field the text came from. */
	pointer: string;
	/** Human label for where the line sits, e.g. "Experience · Engineer at Acme". */
	where: string;
	text: string;
};

export type TailoredBulletProposal = {
	text: string;
	sources: readonly string[];
};

export type CitedBullet = {
	text: string;
	citations: ResumeSourceLine[];
};

export type RejectionReason = "empty" | "no-citation" | "unknown-citation" | "unsupported-claim" | "duplicate";

export type RejectedBullet = {
	text: string;
	sources: string[];
	reason: RejectionReason;
	/** For `unknown-citation`, the ids that don't exist; for `unsupported-claim`, the terms the citations don't support. */
	details: string[];
};

export type TailorVerification = {
	accepted: CitedBullet[];
	rejected: RejectedBullet[];
};

const MAX_SOURCE_LINES = 200;
const MAX_LINE_CHARS = 500;
const MAX_BULLET_CHARS = 400;

const ENTITIES: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', "#39": "'", apos: "'", nbsp: " " };

/** Rich-text HTML to its visible lines: one per paragraph, list item or line break. */
export function htmlToLines(html: string): string[] {
	return html
		.replace(/<br\s*\/?>/gi, "\n")
		.replace(/<\/(?:p|li|div|h[1-6]|blockquote|tr)>/gi, "\n")
		.replace(/<[^>]*>/g, "")
		.replace(/&(amp|lt|gt|quot|#39|apos|nbsp);/g, (_, name: string) => ENTITIES[name] ?? "")
		.split(/\n+/)
		.map((line) => line.replace(/\s+/g, " ").trim())
		.filter(Boolean);
}

const join = (...parts: (string | undefined)[]) =>
	parts
		.map((part) => part?.trim() ?? "")
		.filter(Boolean)
		.join(" · ");

type Item = { hidden?: boolean } & Record<string, unknown>;
type Collector = (text: string, pointer: string, where: string) => void;

const str = (value: unknown) => (typeof value === "string" ? value : "");

function collectSection(
	add: Collector,
	key: keyof ResumeData["sections"],
	data: ResumeData,
	header: (item: Item) => string,
	extra?: (item: Item, base: string, where: string) => void,
) {
	const section = data.sections[key];
	if (section.hidden) return;

	(section.items as Item[]).forEach((item, index) => {
		if (item.hidden) return;
		const base = `/sections/${key}/items/${index}`;
		const title = header(item);
		const where = join(section.title || key, title);
		if (title) add(title, base, where);
		const description = str(item.description);
		for (const line of htmlToLines(description)) add(line, `${base}/description`, where);
		extra?.(item, base, where);
	});
}

/**
 * Every line of visible resume content a tailored bullet may cite, numbered S1, S2, … in reading
 * order. Hidden sections and items are left out: the user chose not to show them.
 */
export function collectResumeSourceLines(data: ResumeData): ResumeSourceLine[] {
	const lines: ResumeSourceLine[] = [];
	const add: Collector = (text, pointer, where) => {
		const trimmed = text.trim().slice(0, MAX_LINE_CHARS);
		if (!trimmed || lines.length >= MAX_SOURCE_LINES) return;
		lines.push({ id: `S${lines.length + 1}`, pointer, where, text: trimmed });
	};

	if (!data.summary.hidden) {
		for (const line of htmlToLines(data.summary.content))
			add(line, "/summary/content", data.summary.title || "Summary");
	}

	collectSection(
		add,
		"experience",
		data,
		(item) => [str(item.position), str(item.company)].filter(Boolean).join(" at "),
		(item, base, where) => {
			const roles = Array.isArray(item.roles) ? (item.roles as Item[]) : [];
			roles.forEach((role, index) => {
				const pointer = `${base}/roles/${index}`;
				const roleWhere = join(where, str(role.position));
				if (str(role.position)) add(str(role.position), pointer, roleWhere);
				for (const line of htmlToLines(str(role.description))) add(line, `${pointer}/description`, roleWhere);
			});
		},
	);
	collectSection(add, "projects", data, (item) => str(item.name));
	collectSection(add, "skills", data, (item) => {
		const keywords = Array.isArray(item.keywords) ? (item.keywords as unknown[]).map(str).filter(Boolean) : [];
		return keywords.length > 0 ? `${str(item.name)}: ${keywords.join(", ")}` : str(item.name);
	});
	collectSection(add, "education", data, (item) =>
		join([str(item.degree), str(item.area)].filter(Boolean).join(", "), str(item.school)),
	);
	collectSection(add, "certifications", data, (item) => join(str(item.title), str(item.issuer)));
	collectSection(add, "awards", data, (item) => join(str(item.title), str(item.awarder)));
	collectSection(add, "publications", data, (item) => join(str(item.title), str(item.publisher)));
	collectSection(add, "volunteer", data, (item) => str(item.organization));

	return lines;
}

// --- Grounding ---------------------------------------------------------------------------------

type Vocabulary = { runs: string[][]; tokens: Set<string>; stems: Set<string>; skills: Set<string> };

function tokensOf(text: string): string[][] {
	return splitIntoRuns(normalizeForMatching(text)).map(tokenize);
}

/** A skill written with a stray hyphen or underscore ("Kuber-netes", "machine_learning") is still that skill. */
function respelledSkills(tokens: readonly string[], skills: Set<string>) {
	for (const token of tokens) {
		if (!/[-_]/.test(token)) continue;
		for (const variant of [token.replace(/[-_]+/g, ""), token.replace(/[-_]+/g, " ")]) {
			if (isKnownSkillForm(variant)) skills.add(canonicalize(variant));
		}
	}
}

function skillsIn(runs: readonly string[][]): Set<string> {
	const skills = new Set<string>();
	for (const tokens of runs) {
		respelledSkills(tokens, skills);
		for (let size = 1; size <= MAX_NGRAM_LENGTH; size += 1) {
			for (let start = 0; start + size <= tokens.length; start += 1) {
				const phrase = tokens.slice(start, start + size).join(" ");
				if (isKnownSkillForm(phrase)) skills.add(canonicalize(phrase));
			}
		}
	}
	return skills;
}

function vocabularyOf(text: string): Vocabulary {
	const runs = tokensOf(text);
	const flat = runs.flat();
	return { runs, tokens: new Set(flat), stems: new Set(flat.map(stemFreeText)), skills: skillsIn(runs) };
}

const isNumeric = (token: string) => /\d/.test(token);

/**
 * Spelled-out quantities, so "five engineers" is checked like "5 engineers". "One" is left out:
 * it is far more often a pronoun ("one of the first") than a claim.
 */
const NUMBER_WORDS: Record<string, number> = {
	two: 2,
	three: 3,
	four: 4,
	five: 5,
	six: 6,
	seven: 7,
	eight: 8,
	nine: 9,
	ten: 10,
	eleven: 11,
	twelve: 12,
	thirteen: 13,
	fourteen: 14,
	fifteen: 15,
	sixteen: 16,
	seventeen: 17,
	eighteen: 18,
	nineteen: 19,
	twenty: 20,
	thirty: 30,
	forty: 40,
	fifty: 50,
	sixty: 60,
	seventy: 70,
	eighty: 80,
	ninety: 90,
	hundred: 100,
	thousand: 1000,
	million: 1_000_000,
	billion: 1_000_000_000,
	dozen: 12,
	dozens: 12,
	hundreds: 100,
	thousands: 1000,
	millions: 1_000_000,
	billions: 1_000_000_000,
};

const MULTIPLIERS = new Set([
	"hundred",
	"thousand",
	"million",
	"billion",
	"hundreds",
	"thousands",
	"millions",
	"billions",
	"dozen",
	"dozens",
]);

const isWholeNumberWord = (token: string | undefined) =>
	token !== undefined && token.split("-").every((part) => part in NUMBER_WORDS);

/** The value of consecutive number words: "twenty five" is 25, "two hundred" is 200, "two dozen" is 24. */
function valueOf(words: readonly string[]): number {
	let total = 0;
	let current = 0;
	for (const word of words) {
		const value = NUMBER_WORDS[word] ?? 0;
		if (MULTIPLIERS.has(word)) {
			current = (current || 1) * value;
			if (value >= 1000) {
				total += current;
				current = 0;
			}
		} else current += value;
	}
	return total + current;
}

type SpelledQuantity = { surface: string; value: number };

/**
 * Every spelled-out quantity in a text, wherever its words sit: alone ("five"), hyphenated
 * ("twenty-five"), inside a compound ("twelve-person", "five-year") or across words ("two hundred").
 */
function spelledQuantities(runs: readonly string[][]): SpelledQuantity[] {
	const found: SpelledQuantity[] = [];
	for (const tokens of runs) {
		let words: string[] = [];
		let surfaces: string[] = [];
		const flush = () => {
			if (words.length > 0) found.push({ surface: surfaces.join(" "), value: valueOf(words) });
			words = [];
			surfaces = [];
		};
		for (const [index, token] of tokens.entries()) {
			// "two hundred and fifty" is one number: "and" after a multiplier joins the words around it.
			const previous = words.at(-1);
			if (token === "and" && previous && MULTIPLIERS.has(previous) && isWholeNumberWord(tokens[index + 1])) {
				surfaces.push(token);
				continue;
			}
			const parts = token.split("-");
			const numberParts = parts.filter((part) => part in NUMBER_WORDS);
			if (numberParts.length === 0) {
				flush();
				continue;
			}
			if (numberParts.length === parts.length) {
				// The whole token is a number ("five", "twenty-five"): it may continue a phrase.
				words.push(...parts);
				surfaces.push(token);
				continue;
			}
			// A compound such as "twelve-person": its number words are a quantity of their own.
			flush();
			for (const part of parts) {
				if (part in NUMBER_WORDS) {
					words.push(part);
					surfaces.push(part);
				} else flush();
			}
			flush();
		}
		flush();
	}
	return found;
}

/** Every quantity a text states, as digits: "5+", "five" and "5" all give "5". */
function quantitiesIn(vocabulary: Vocabulary): Set<string> {
	const quantities = new Set<string>();
	for (const token of vocabulary.tokens) {
		if (isNumeric(token)) for (const digits of token.match(/\d+(?:[.,]\d+)*/g) ?? []) quantities.add(digits);
	}
	for (const { value } of spelledQuantities(vocabulary.runs)) quantities.add(String(value));
	// "2 million" states 2000000 as well as 2, so a bullet may write it "two million".
	for (const tokens of vocabulary.runs) {
		tokens.forEach((token, index) => {
			const next = tokens[index + 1];
			if (next && MULTIPLIERS.has(next) && /^\d+(?:\.\d+)?$/.test(token))
				quantities.add(String(Math.round(Number(token) * (NUMBER_WORDS[next] ?? 1))));
		});
	}
	return quantities;
}
const isContentWord = (token: string) => token.length >= 2 && !JD_STOPWORDS.has(token) && !isNumeric(token);

/**
 * The claims in `bullet` that the cited text does not support:
 * - any token with a digit (a metric, a year, a team size), and any spelled-out number ("five");
 * - any curated skill name, including its aliases ("K8s" is "Kubernetes") and hyphenated respellings;
 * - any content word the bullet shares with the job description.
 *
 * The third rule is the one that stops tailoring from becoming fabrication: words copied from the
 * posting into a bullet must be backed by the user's own lines, or the bullet does not survive.
 */
export function unsupportedClaims(bullet: string, cited: string, jobDescription: string): string[] {
	const claim = vocabularyOf(bullet);
	const evidence = vocabularyOf(cited);
	const posting = vocabularyOf(jobDescription);
	const missing = new Set<string>();

	for (const token of claim.tokens) {
		if (isNumeric(token) && !evidence.tokens.has(token)) missing.add(token);
	}

	const statedQuantities = quantitiesIn(evidence);
	for (const { surface, value } of spelledQuantities(claim.runs)) {
		if (!statedQuantities.has(String(value)) && !evidence.tokens.has(surface)) missing.add(surface);
	}

	for (const skill of claim.skills) {
		if (!evidence.skills.has(skill)) missing.add(skill);
	}

	for (const token of claim.tokens) {
		if (!isContentWord(token)) continue;
		const stem = stemFreeText(token);
		const fromPosting = posting.tokens.has(token) || posting.stems.has(stem);
		if (fromPosting && !evidence.tokens.has(token) && !evidence.stems.has(stem)) missing.add(token);
	}

	return [...missing];
}

const normalizeBullet = (text: string) =>
	htmlToLines(text)
		.join(" ")
		.replace(/^[-*•▪◦‣·]\s*/, "")
		.slice(0, MAX_BULLET_CHARS)
		.trim();

/**
 * Keeps only the proposals that are grounded in the user's resume. Pure and deterministic, so the
 * same proposals and resume always give the same answer whatever the model did.
 */
export function verifyTailoredBullets(input: {
	proposals: readonly TailoredBulletProposal[];
	sourceLines: readonly ResumeSourceLine[];
	jobDescription: string;
}): TailorVerification {
	const byId = new Map(input.sourceLines.map((line) => [line.id, line]));
	const accepted: CitedBullet[] = [];
	const rejected: RejectedBullet[] = [];
	const seen = new Set<string>();

	for (const proposal of input.proposals) {
		const text = normalizeBullet(proposal.text);
		const sources = [...new Set(proposal.sources.map((id) => id.trim().toUpperCase()).filter(Boolean))];
		const reject = (reason: RejectionReason, details: string[] = []) =>
			rejected.push({ text: text || proposal.text, sources, reason, details });

		if (!text) {
			reject("empty");
			continue;
		}
		if (sources.length === 0) {
			reject("no-citation");
			continue;
		}

		const unknown = sources.filter((id) => !byId.has(id));
		if (unknown.length > 0) {
			reject("unknown-citation", unknown);
			continue;
		}

		const citations = sources.map((id) => byId.get(id) as ResumeSourceLine);
		const missing = unsupportedClaims(text, citations.map((line) => line.text).join("\n"), input.jobDescription);
		if (missing.length > 0) {
			reject("unsupported-claim", missing);
			continue;
		}

		const key = normalizeForMatching(text).replace(/[\s.!;,]+$/, "");
		if (seen.has(key)) {
			reject("duplicate");
			continue;
		}
		seen.add(key);
		accepted.push({ text, citations });
	}

	return { accepted, rejected };
}
