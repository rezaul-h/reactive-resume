import type { ResumeData } from "@reactive-resume/schema/resume/data";
import { describe, expect, it } from "vitest";
import { defaultResumeData } from "@reactive-resume/schema/resume/default";
import { collectResumeSourceLines, htmlToLines, verifyTailoredBullets } from "./tailor";

const website = { url: "", label: "", inlineLink: false };

function resumeFixture(): ResumeData {
	const data = structuredClone(defaultResumeData);
	data.summary.content = "<p>Backend engineer who ships reliable payment systems.</p>";
	data.sections.experience.items = [
		{
			id: "exp-1",
			hidden: false,
			company: "Acme Pay",
			position: "Senior Engineer",
			location: "Berlin",
			period: "2021 - Present",
			website,
			roles: [],
			description:
				"<ul><li><p>Built Go services that process card payments for 2 million customers</p></li><li><p>Cut checkout latency by 35% by moving reads to PostgreSQL replicas</p></li><li><p>Packaged services with Docker and deployed them on AWS</p></li></ul>",
		},
		{
			id: "exp-hidden",
			hidden: true,
			company: "Secret Co",
			position: "Contractor",
			location: "",
			period: "",
			website,
			roles: [],
			description: "<p>Hidden work that must never be cited</p>",
		},
	];
	data.sections.skills.items = [
		{
			id: "skill-1",
			hidden: false,
			icon: "",
			iconColor: "",
			name: "Languages",
			proficiency: "",
			level: 0,
			keywords: ["Go", "SQL"],
		},
	];
	return data;
}

const JOB_DESCRIPTION = `Platform Engineer
Requirements
- 5+ years building backend services in Go
- Strong Kubernetes and Terraform experience
- Stakeholder management across product teams
- PostgreSQL performance tuning`;

describe("htmlToLines", () => {
	it("splits rich text into one line per paragraph, list item and break, and decodes entities", () => {
		expect(htmlToLines("<ul><li><p>One &amp; two</p></li><li>Three<br>Four</li></ul><p></p>")).toEqual([
			"One & two",
			"Three",
			"Four",
		]);
	});
});

describe("collectResumeSourceLines", () => {
	it("numbers every visible line with a pointer back to its field and skips hidden items", () => {
		const lines = collectResumeSourceLines(resumeFixture());

		expect(lines.map((line) => line.id)).toEqual(["S1", "S2", "S3", "S4", "S5", "S6"]);
		expect(lines[0]).toMatchObject({ pointer: "/summary/content", text: expect.stringContaining("payment systems") });
		expect(lines[1]).toMatchObject({ pointer: "/sections/experience/items/0", text: "Senior Engineer at Acme Pay" });
		expect(lines[3]).toMatchObject({
			pointer: "/sections/experience/items/0/description",
			text: "Cut checkout latency by 35% by moving reads to PostgreSQL replicas",
		});
		expect(lines[5]).toMatchObject({ pointer: "/sections/skills/items/0", text: "Languages: Go, SQL" });
		expect(lines.some((line) => line.text.includes("Hidden work"))).toBe(false);
	});
});

describe("verifyTailoredBullets", () => {
	const data = resumeFixture();
	const sourceLines = collectResumeSourceLines(data);
	const verify = (proposals: { text: string; sources: string[] }[]) =>
		verifyTailoredBullets({ proposals, sourceLines, jobDescription: JOB_DESCRIPTION });

	it("returns every accepted bullet with a citation to a real source line", () => {
		const result = verify([
			{ text: "Built Go services processing card payments for 2 million customers", sources: ["S3"] },
			{ text: "Cut checkout latency by 35% by moving PostgreSQL reads onto replicas", sources: ["s4"] },
		]);

		expect(result.rejected).toEqual([]);
		expect(result.accepted).toHaveLength(2);
		for (const bullet of result.accepted) {
			expect(bullet.citations.length).toBeGreaterThan(0);
			for (const citation of bullet.citations) {
				expect(sourceLines).toContainEqual(citation);
			}
		}
		expect(result.accepted[1]?.citations[0]).toMatchObject({
			id: "S4",
			pointer: "/sections/experience/items/0/description",
		});
	});

	it("produces no bullet for a skill the posting asks for but the resume does not list", () => {
		const result = verify([
			// Cites a real line, but the line says Docker and AWS, not Kubernetes.
			{ text: "Deployed services on Kubernetes with Docker on AWS", sources: ["S5"] },
			// The alias is caught too: K8s is Kubernetes.
			{ text: "Ran K8s clusters for payment services", sources: ["S3"] },
			// A skill from the posting with no citation at all.
			{ text: "Managed infrastructure as code with Terraform", sources: [] },
			// A citation that points at nothing.
			{ text: "Expert in Terraform", sources: ["S99"] },
		]);

		expect(result.accepted).toEqual([]);
		expect(result.rejected.map((bullet) => bullet.reason)).toEqual([
			"unsupported-claim",
			"unsupported-claim",
			"no-citation",
			"unknown-citation",
		]);
		expect(result.rejected[0]?.details).toContain("kubernetes");
		expect(result.rejected[1]?.details).toContain("kubernetes");
		expect(result.rejected[3]?.details).toEqual(["S99"]);
	});

	it("rejects numbers and posting vocabulary that the cited lines don't contain", () => {
		const result = verify([
			{ text: "Cut checkout latency by 50% using PostgreSQL replicas", sources: ["S4"] },
			{ text: "Led stakeholder management for payment services", sources: ["S3"] },
			{ text: "Built Go services for 5+ years", sources: ["S3"] },
		]);

		expect(result.accepted).toEqual([]);
		expect(result.rejected[0]?.details).toEqual(["50"]);
		expect(result.rejected[1]?.details).toEqual(expect.arrayContaining(["stakeholder", "management"]));
		expect(result.rejected[2]?.details).toEqual(["5+"]);
	});

	it("checks spelled-out numbers and respelled skills like any other claim", () => {
		const result = verify([
			// "two million" is what S3 says as "2 million", so it stands.
			{ text: "Built Go services that process card payments for two million customers", sources: ["S3"] },
			{ text: "Built Go services for twenty-five million customers", sources: ["S3"] },
			{ text: "Led five engineers building Go services", sources: ["S3"] },
			// A hyphen doesn't hide a skill the cited line doesn't name.
			{ text: "Deployed services on Kuber-netes with Docker on AWS", sources: ["S5"] },
		]);

		expect(result.accepted.map((bullet) => bullet.text)).toEqual([
			"Built Go services that process card payments for two million customers",
		]);
		expect(result.rejected.map((bullet) => bullet.reason)).toEqual([
			"unsupported-claim",
			"unsupported-claim",
			"unsupported-claim",
		]);
		expect(result.rejected[0]?.details).toEqual(["twenty-five million"]);
		expect(result.rejected[1]?.details).toContain("five");
		expect(result.rejected[2]?.details).toEqual(["kubernetes"]);
	});

	it("checks number words inside compounds and across words", () => {
		const result = verify([
			{ text: "Headed a twelve-person group building Go services", sources: ["S3"] },
			{ text: "Built Go services over a five-year period", sources: ["S3"] },
			{ text: "Built Go services for two hundred customers", sources: ["S3"] },
		]);

		expect(result.accepted).toEqual([]);
		expect(result.rejected.map((bullet) => bullet.details)).toEqual([
			expect.arrayContaining(["twelve"]),
			expect.arrayContaining(["five"]),
			["two hundred"],
		]);
	});

	it("does not reject quantities the cited lines state in another form", () => {
		const lines = [
			{ id: "S1", pointer: "/summary/content", where: "Summary", text: "Led 5+ engineers on 25 Go services" },
			{ id: "S2", pointer: "/summary/content", where: "Summary", text: "Served 2.5 million customers" },
			{ id: "S3", pointer: "/summary/content", where: "Summary", text: "Served 1.1 million customers" },
			{ id: "S4", pointer: "/summary/content", where: "Summary", text: "Led 24 engineers" },
			{ id: "S5", pointer: "/summary/content", where: "Summary", text: "Led 14 engineers" },
			{ id: "S6", pointer: "/summary/content", where: "Summary", text: "Led 250 engineers" },
		];
		const result = verifyTailoredBullets({
			proposals: [
				{ text: "Led five engineers on Go services", sources: ["S1"] },
				{ text: "Led engineers on twenty five Go services", sources: ["S1"] },
				// "One" is a pronoun here, not a claim.
				{ text: "Led one of the Go services", sources: ["S1"] },
				{ text: "Served 2.5 million customers", sources: ["S2"] },
				// A decimal is one number: "two" is not in "2.5".
				{ text: "Served two million customers", sources: ["S2"] },
				{ text: "Served eleven hundred thousand customers", sources: ["S3"] },
				{ text: "Led two dozen engineers", sources: ["S4"] },
				{ text: "Led two dozen engineers", sources: ["S5"] },
				{ text: "Led two hundred and fifty engineers", sources: ["S6"] },
			],
			sourceLines: lines,
			jobDescription: JOB_DESCRIPTION,
		});

		expect(result.accepted.map((bullet) => bullet.text)).toEqual([
			"Led five engineers on Go services",
			"Led engineers on twenty five Go services",
			"Led one of the Go services",
			"Served 2.5 million customers",
			"Served eleven hundred thousand customers",
			"Led two dozen engineers",
			"Led two hundred and fifty engineers",
		]);
		// "Two dozen" is 24, so it overstates a line that says 14.
		expect(result.rejected.map((bullet) => [bullet.sources, bullet.details])).toEqual([
			[["S2"], ["two million"]],
			[["S5"], ["two dozen"]],
		]);
	});

	it("does not check ordinary words that are no number, skill or posting term (known limit)", () => {
		// "Veteran" overstates S1, but it is not a quantity, a known skill or a word from the posting,
		// so the lexical check lets it through. The citation is what lets a person catch it.
		const result = verify([{ text: "Veteran engineer who ships reliable payment systems", sources: ["S1"] }]);

		expect(result.rejected).toEqual([]);
		expect(result.accepted[0]?.citations.map((line) => line.id)).toEqual(["S1"]);
	});

	it("never accepts a citation to a hidden item and drops duplicates", () => {
		const result = verify([
			{ text: "Packaged services with Docker and deployed them on AWS", sources: ["S5"] },
			{ text: "Packaged services with Docker and deployed them on AWS.", sources: ["S5"] },
			{ text: "   ", sources: ["S5"] },
		]);

		expect(result.accepted).toHaveLength(1);
		expect(result.rejected.map((bullet) => bullet.reason)).toEqual(["duplicate", "empty"]);
		expect(sourceLines.map((line) => line.pointer)).not.toContain("/sections/experience/items/1/description");
	});
});
