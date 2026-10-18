// Native/Node PDF parity: every case renders through Node (the web's engine: @formepdf/core WASM with the
// browser's harfbuzzjs font preparer) and through the native core's C ABI (`rust/examples/parity.rs`), with the same
// font and picture bytes; the PDFs must be byte-identical. Run with `pnpm --filter @reactive-resume/native-core
// test:parity`, which builds core.js and the release runner first.
import type { FormeEngine } from "@reactive-resume/pdf/native";
import type { CoverLetter } from "@reactive-resume/schema/cover-letter/data";
import type { ResumeData } from "@reactive-resume/schema/resume/data";
import type { Template } from "@reactive-resume/schema/templates";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, linkSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createRequire } from "node:module";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { isDeepStrictEqual } from "node:util";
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
import { localeSchema } from "@reactive-resume/utils/locale";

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

// Complex-script cases use the real fonts the web resolves (Noto script fallbacks, Devanagari and Tamil faces),
// downloaded once into an ignored cache and checked against these SHA-256 sums.
const fontCache = join(packageRoot, "rust/target/parity-fonts");
const FONT_SHA256: Record<string, string> = {
	"https://fonts.gstatic.com/s/firasanscondensed/v11/wEOsEADFm8hSaQTFG18FErVhsC9x-tarWQXOiMN-cxZblY4.ttf":
		"899c12db7904829a21db1dee1c674176e829d4823c6d5dd14086efacf8c0d1b6",
	"https://fonts.gstatic.com/s/firasanscondensed/v11/wEOsEADFm8hSaQTFG18FErVhsC9x-tarWU3IiMN-cxZblY4.ttf":
		"382ee5d7a8f4d969c2c64d973fccda4f8a4a47da038cdd0c6eea477e0e5dd24a",
	"https://fonts.gstatic.com/s/ibmplexserif/v20/jizAREVNn1dOx-zrZ2X3pZvkTi2k_hIzoVrBicOg.ttf":
		"b8d294e9b5c5a0940f167c3ced0f7ef2e3f57082ca3ff096ef30e86e26c1c159",
	"https://fonts.gstatic.com/s/ibmplexserif/v20/jizAREVNn1dOx-zrZ2X3pZvkTi3A_xIzoVrBicOg.ttf":
		"aff7a672484c44b51bef2e6804a796265fa1e7f8c4e3b0117e658f78ac4c2f4e",
	"https://fonts.gstatic.com/s/ibmplexserif/v20/jizDREVNn1dOx-zrZ2X3pZvkThUY0TY7ikbI.ttf":
		"77cd233a2af8dc6b1022faea3bb3b01f3c75af68bcf530cb6aeb15982ff3dbb7",
	"https://fonts.gstatic.com/s/notoemoji/v62/bMrnmSyK7YY-MEu6aWjPDs-ar6uWaGWuob-r0jwvS-dGJQ.ttf":
		"3c4aea565060fa91575a851e2718a5b14b9fe8856ead696b374c5a7e672179cb",
	"https://fonts.gstatic.com/s/notoemoji/v62/bMrnmSyK7YY-MEu6aWjPDs-ar6uWaGWuob9M1TwvS-dGJQ.ttf":
		"9667665537b04fbddbc35918f5f2272f79e27f78bf77f39d615c44109d1e9b1a",
	"https://fonts.gstatic.com/s/notonaskharabic/v44/RrQ5bpV-9Dd1b1OAGA6M9PkyDuVBePeKNaxcsss0Y7bwvc5krK0z9_Mnuw.ttf":
		"706b4580c025f6c75ec1c06013e17f00a23ec1780091b77a5a5b339469bda94d",
	"https://fonts.gstatic.com/s/notonaskharabic/v44/RrQ5bpV-9Dd1b1OAGA6M9PkyDuVBePeKNaxcsss0Y7bwWslkrK0z9_Mnuw.ttf":
		"35418f91100645a36e4d72d75866b61c5da14dc5ebbade64db434d2c9e76234c",
	"https://fonts.gstatic.com/s/notosans/v42/o-0mIpQlx3QUlC5A4PNB6Ryti20_6n1iPHjcz6L1SoM-jCpoiyAaBN9d41P6zHtY.ttf":
		"13a813c49624ae3ba3c5c6e72c5ebffc4b9e1e6ea32f421c04069b037c6ad431",
	"https://fonts.gstatic.com/s/notosans/v42/o-0mIpQlx3QUlC5A4PNB6Ryti20_6n1iPHjcz6L1SoM-jCpoiyD9A99d41P6zHtY.ttf":
		"fe8c022f48d8dd29f17b744d16f9346f4357e16f7d4f7be58b000ae7c291b614",
	"https://fonts.gstatic.com/s/notosansarabic/v33/nwpxtLGrOAZMl5nJ_wfgRg3DrWFZWsnVBJ_sS6tlqHHFlhQ5l3sQWIHPqzCfL2uvu3CBFQLaig.ttf":
		"a86a704ff8b315082f4859b04c2f8f746f4cefb14553ef10505f143e0d4829d3",
	"https://fonts.gstatic.com/s/notosansarabic/v33/nwpxtLGrOAZMl5nJ_wfgRg3DrWFZWsnVBJ_sS6tlqHHFlhQ5l3sQWIHPqzCfyGyvu3CBFQLaig.ttf":
		"252629ca0e87b6233851249b8cbf7b43445211a8caf199f1b306a19202251508",
	"https://fonts.gstatic.com/s/notosansdevanagari/v30/TuGoUUFzXI5FBtUq5a8bjKYTZjtRU6Sgv3NaV_SNmI0b8QQCQmHn6B2OHjbL_08Alaoiy-AzoFoW4Ow.ttf":
		"5f8764f341ed1badfd382540277386c97b2a711399cb273c4854c3097588287b",
	"https://fonts.gstatic.com/s/notosansdevanagari/v30/TuGoUUFzXI5FBtUq5a8bjKYTZjtRU6Sgv3NaV_SNmI0b8QQCQmHn6B2OHjbL_08AlUYly-AzoFoW4Ow.ttf":
		"1d354befc7dfcd303539cd9033a6887407a788c3ef18aca11460fb6dc7027f29",
	"https://fonts.gstatic.com/s/notosansdevanagari/v30/TuGoUUFzXI5FBtUq5a8bjKYTZjtRU6Sgv3NaV_SNmI0b8QQCQmHn6B2OHjbL_08AlXQly-AzoFoW4Ow.ttf":
		"084a94d89eb54aafb93a056e15425c34fd859f6342875165d304837b3bcfc2d2",
	"https://fonts.gstatic.com/s/notosansdevanagari/v30/TuGoUUFzXI5FBtUq5a8bjKYTZjtRU6Sgv3NaV_SNmI0b8QQCQmHn6B2OHjbL_08AlZMiy-AzoFoW4Ow.ttf":
		"67f1ec9e2ac30b261090e32953b2df0adf6c942ab26ac47efb490fa7315bddab",
	"https://fonts.gstatic.com/s/notosanshebrew/v50/or3HQ7v33eiDljA1IufXTtVf7V6RvEEdhQlk0LlGxCyaeNKYZC0sqk3xXGiXd4qtoiJltutR2g.ttf":
		"e0ee753f09733337b9236221018d4bf71fd6d06c87dd76bbc83120514bc55911",
	"https://fonts.gstatic.com/s/notosanshebrew/v50/or3HQ7v33eiDljA1IufXTtVf7V6RvEEdhQlk0LlGxCyaeNKYZC0sqk3xXGiXkI2toiJltutR2g.ttf":
		"8010b087f33f152e25aef020e68cb5568d6f8deebb6dde8f60d655196e59ebde",
	"https://fonts.gstatic.com/s/notosansjp/v56/-F6jfjtqLzI2JPCgQBnw7HFyzSD-AsregP8VFBEj75vY0rw-oME.ttf":
		"d930d5d52d15231c283089760f84584272ad5e37e14607ba0d19c798e7a9caec",
	"https://fonts.gstatic.com/s/notosansjp/v56/-F6jfjtqLzI2JPCgQBnw7HFyzSD-AsregP8VFPYk75vY0rw-oME.ttf":
		"c5b7b9d6a6eb682b0d4e6bbb38509575fd2759a28f147daa74714d1359a7909e",
	"https://fonts.gstatic.com/s/notosanskr/v39/PbyxFmXiEBPT4ITbgNA5Cgms3VYcOA-vvnIzzg01eLTq8H4hfeE.ttf":
		"4ffa20c272ae6d689f7c8d34ff9c8039a326e9c334d9fc8852b2a7396227d077",
	"https://fonts.gstatic.com/s/notosanskr/v39/PbyxFmXiEBPT4ITbgNA5Cgms3VYcOA-vvnIzzuoyeLTq8H4hfeE.ttf":
		"8cbc9b353bb9ce848fd69bb6a507319dfacc659cf5fd643db5d88f3c4970e1dd",
	"https://fonts.gstatic.com/s/notosanssc/v40/k3kCo84MPvpLmixcA63oeAL7Iqp5IZJF9bmaG9_FnYxNbPzS5HE.ttf":
		"d45f67f0a7c0ca3f256950777ce6a61cc7ce5f9696d02900cbbaac25f8aa7d16",
	"https://fonts.gstatic.com/s/notosanssc/v40/k3kCo84MPvpLmixcA63oeAL7Iqp5IZJF9bmaGzjCnYxNbPzS5HE.ttf":
		"9a38ae0ab28cd5a256f9ea8e00dedc688aac17f7915fcb000572990afa956b96",
	"https://fonts.gstatic.com/s/notosanssymbols/v47/rP2up3q65FkAtHfwd-eIS2brbDN6gxP34F9jRRCe4W3gfQ8gavVFRkzrbQ.ttf":
		"aedeec1cd0514930aeeafc4a88a6deff83cda1e6b58086f0b9bb9c7dd0157578",
	"https://fonts.gstatic.com/s/notosanssymbols/v47/rP2up3q65FkAtHfwd-eIS2brbDN6gxP34F9jRRCe4W3gmgggavVFRkzrbQ.ttf":
		"5682f6c88d6199623edf026f67a8722697e8c5f409e5249477594e409d657eb0",
	"https://fonts.gstatic.com/s/notosanssymbols2/v25/I_uyMoGduATTei9eI8daxVHDyfisHr71ypM.ttf":
		"f56f4b90e7653ee69d88593c337bd9bb3cad6e4c0d1b4ef55bf0424ec8cc7c95",
	"https://fonts.gstatic.com/s/notosanstamil/v31/ieVc2YdFI3GCY6SyQy1KfStzYKZgzN1z4LKDbeZce-0429tBManUktuex7shpL0RqKDt_EvT.ttf":
		"c4abfe6f1291568247afb568fe6a666584f9bf7c91f7e163fd628abb368af316",
	"https://fonts.gstatic.com/s/notosanstamil/v31/ieVc2YdFI3GCY6SyQy1KfStzYKZgzN1z4LKDbeZce-0429tBManUktuex7sYpL0RqKDt_EvT.ttf":
		"4b9fe16bb719d439d9c6935e6e1ffe502ad5c3d58363f113f73dd5f3e7e1f6ab",
	"https://fonts.gstatic.com/s/notosanstamil/v31/ieVc2YdFI3GCY6SyQy1KfStzYKZgzN1z4LKDbeZce-0429tBManUktuex7v0o70RqKDt_EvT.ttf":
		"f487adb6475e71720fc18bdc55b293941ac249bc8849cb4e01dd995955d46149",
	"https://fonts.gstatic.com/s/notosanstamil/v31/ieVc2YdFI3GCY6SyQy1KfStzYKZgzN1z4LKDbeZce-0429tBManUktuex7vGo70RqKDt_EvT.ttf":
		"f26d8b66bf6f38dd9af6326a52188fa1a8a0b9b2905c4bd7e07c865f65a85d79",
	"https://fonts.gstatic.com/s/notosansthai/v29/iJWnBXeUZi_OHPqn4wq6hQ2_hbJ1xyN9wd43SofNWcd1MKVQt_So_9CdU3NqpzF-QRvzzXg.ttf":
		"0be544f347b3ab6382bdc2b555a783727a4858a3dc140670406924670967d916",
	"https://fonts.gstatic.com/s/notosansthai/v29/iJWnBXeUZi_OHPqn4wq6hQ2_hbJ1xyN9wd43SofNWcd1MKVQt_So_9CdU5RtpzF-QRvzzXg.ttf":
		"9acb585d8662ca4ed1b1cf5889dfa1393f8555103b3986e1ea1e3af4faef70bd",
	"https://fonts.gstatic.com/s/notoserif/v33/ga6iaw1J5X9T9RW6j9bNVls-hfgvz8JcMofYTa32J4wsL2JAlAhZqFCjwM0Lhq_Szw.ttf":
		"a7e8ea1ab7e7d368b001c892d6148325fffc849a46e030e55e1bdc597bbe939d",
	"https://fonts.gstatic.com/s/notoserif/v33/ga6iaw1J5X9T9RW6j9bNVls-hfgvz8JcMofYTa32J4wsL2JAlAhZT1ejwM0Lhq_Szw.ttf":
		"1b941681106aae26ead3a24c6f15b51f994b1b26adce8742a37ce96648f0fe0a",
	"https://fonts.gstatic.com/s/notoserifjp/v33/xn71YHs72GKoTvER4Gn3b5eMRtWGkp6o7MjQ2bwxOubAILO5wBCU.ttf":
		"5a04846a0e23acefae825f2f459205036a166f5a63462019ce3492d07bd20e92",
	"https://fonts.gstatic.com/s/notoserifjp/v33/xn71YHs72GKoTvER4Gn3b5eMRtWGkp6o7MjQ2bzWPebAILO5wBCU.ttf":
		"370341f60a5a33dff0dd66e9fb04ddb7523846d4800e4e2cd8fba0bf715d44ea",
	"https://fonts.gstatic.com/s/notoserifkr/v31/3JnoSDn90Gmq2mr3blnHaTZXbOtLJDvui3JOncgBf8524ZvTePRu.ttf":
		"a73b9f92a4f18ec965695d80653d3e2b760343bd8f8169682bc0c9d26cfaeffd",
	"https://fonts.gstatic.com/s/notoserifkr/v31/3JnoSDn90Gmq2mr3blnHaTZXbOtLJDvui3JOncjmeM524ZvTePRu.ttf":
		"c8c5922208f207214ce01791290621c28fda4ff788bd4dddc511aaebf61f4a74",
	"https://fonts.gstatic.com/s/notoserifsc/v35/H4cyBXePl9DZ0Xe7gG9cyOj7uK2-n-D2rd4FY7RlrCWv847hdDWC.ttf":
		"9c6a2ba736e4b499c84f65ce366bd3625c0401885fd3e585ace50fb738b96ff6",
	"https://fonts.gstatic.com/s/notoserifsc/v35/H4cyBXePl9DZ0Xe7gG9cyOj7uK2-n-D2rd4FY7SCqyWv847hdDWC.ttf":
		"c358a69de3df5f423a8946a7b03e3126fb6ba116f1130a463455b4e39e1f0742",
};
const fontPaths = new WeakMap<Uint8Array, string>();
const missingSums = new Set<string>();

async function realFont(src: string): Promise<Uint8Array> {
	const sha = (bytes: Uint8Array) => createHash("sha256").update(bytes).digest("hex");
	const path = join(fontCache, createHash("sha256").update(src).digest("hex"));
	let bytes: Uint8Array | undefined = existsSync(path) ? new Uint8Array(readFileSync(path)) : undefined;
	if (!bytes || sha(bytes) !== FONT_SHA256[src]) {
		const response = await fetch(src);
		if (!response.ok) throw new Error(`${src}: HTTP ${response.status}`);
		bytes = new Uint8Array(await response.arrayBuffer());
		const expected = FONT_SHA256[src];
		if (!expected) missingSums.add(`\t"${src}": "${sha(bytes)}",`);
		else if (sha(bytes) !== expected) throw new Error(`${src}: checksum ${sha(bytes)}, expected ${expected}`);
		mkdirSync(fontCache, { recursive: true });
		writeFileSync(path, bytes);
	}
	fontPaths.set(bytes, path);
	return bytes;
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

type Case = { name: string; method: string; input: unknown; realFonts?: boolean };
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

// Complex scripts: CJK, RTL, Indic and Thai shaping and font fallback, and emoji, as a resume and a letter each.
const scripts: {
	locale: string;
	name: string;
	headline: string;
	text: string;
	fontFamily?: string;
}[] = [
	{
		locale: "ja-JP",
		name: "山田 花子",
		headline: "ゲーム開発者",
		text: "リアルタイムグラフィックスとツール開発を専門とするゲーム開発者です。チームの生産性を高める仕組みを作ります。",
	},
	{
		locale: "zh-CN",
		name: "李华",
		headline: "游戏开发工程师",
		text: "专注于实时图形渲染和工具开发的游戏开发者，致力于提升团队效率。",
	},
	{
		locale: "ko-KR",
		name: "김민준",
		headline: "게임 개발자",
		text: "실시간 그래픽과 도구 개발을 전문으로 하는 게임 개발자입니다. 팀의 생산성을 높이는 도구를 만듭니다.",
	},
	{
		locale: "ar-SA",
		name: "ليلى حسن",
		headline: "مطورة ألعاب",
		text: "مطورة ألعاب متخصصة في الرسومات الفورية وأدوات التطوير، أعمل مع Unreal Engine منذ عام 2015.",
	},
	{
		locale: "he-IL",
		name: "נועה כהן",
		headline: "מפתחת משחקים",
		text: "מפתחת משחקים המתמחה בגרפיקה בזמן אמת ובכלי פיתוח, עם Unreal Engine משנת 2015.",
	},
	{
		locale: "hi-IN",
		name: "अनन्या शर्मा",
		headline: "गेम डेवलपर",
		text: "रीयल-टाइम ग्राफ़िक्स और टूल विकास में विशेषज्ञ गेम डेवलपर। टीम की उत्पादकता बढ़ाने वाले उपकरण बनाती हूँ।",
		fontFamily: "Noto Sans Devanagari",
	},
	{
		locale: "ta-IN",
		name: "பிரியா ராமன்",
		headline: "விளையாட்டு உருவாக்குநர்",
		text: "நிகழ்நேர வரைகலை மற்றும் கருவி மேம்பாட்டில் நிபுணத்துவம் பெற்ற விளையாட்டு உருவாக்குநர்.",
		fontFamily: "Noto Sans Tamil",
	},
	{
		locale: "th-TH",
		name: "สมชาย ใจดี",
		headline: "นักพัฒนาเกม",
		text: "นักพัฒนาเกมที่เชี่ยวชาญด้านกราฟิกแบบเรียลไทม์และการพัฒนาเครื่องมือ ช่วยให้ทีมทำงานได้เร็วขึ้น",
	},
	{
		locale: "en-US",
		name: "Dana 🎮 Reyes",
		headline: "Game Developer ✨",
		text: "Ships fast 🚀, works remote 👩🏽‍💻 from 🇯🇵, ranked 1️⃣ ★★★ → next ☀ ✔ ⭐",
	},
];
for (const script of scripts) {
	const id = script.locale === "en-US" ? "emoji" : script.locale;
	const [, data] = variant(id, (data) => {
		data.metadata.page.locale = script.locale as ResumeData["metadata"]["page"]["locale"];
		data.basics.name = script.name;
		data.basics.headline = script.headline;
		data.summary.content = `<p>${script.text}</p>`;
		if (script.fontFamily) {
			data.metadata.typography.body.fontFamily = script.fontFamily;
			data.metadata.typography.heading.fontFamily = script.fontFamily;
		}
	});
	cases.push({ name: `script-${id}`, method: "pdf.render", input: { data, template: "azurill" }, realFonts: true });
	const scriptLetter = structuredClone(letter);
	scriptLetter.style = copyCoverLetterStyle(data);
	scriptLetter.recipientName = script.name;
	scriptLetter.content = `<p>${script.text}</p>`;
	cases.push({ name: `letter-${id}`, method: "letter.render", input: { letter: scriptLetter }, realFonts: true });
}

// A two-page resume for the timing budget (`parity bench rust/target/parity/two-page`).
const twoPage = structuredClone(sampleResumeData);
twoPage.metadata.layout.pages = twoPage.metadata.layout.pages.slice(0, 2);
cases.push({ name: "two-page", method: "pdf.render", input: { data: twoPage, template: "azurill" } });

// The core's own methods on Node: the same composition as in QuickJS, with Node's ICU instead of the Intl shim.
const { call } = await import("./index");
const runNode = async (method: string, input: unknown) =>
	(await call(method, JSON.stringify(input), {})).json as string;

async function renderNode({ method, input, realFonts }: Case) {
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
		const bytes = realFonts ? await realFont(src) : localFont(src);
		blobs.set(src, bytes);
		return bytes;
	});
	const readImage = async (source: string) => {
		if (source !== PICTURE) throw new Error("Unknown picture");
		blobs.set(source, picture);
		return picture;
	};
	let pageMap: unknown;
	const letterWords = (input as { words?: { date?: string } }).words;
	const options =
		method === "letter.render" && !letterWords?.date
			? {
					data: JSON.parse(await runNode("letter.compose", input)) as ResumeData,
					renderOptions: { includeCoverLetterHeader: true },
				}
			: method === "letter.render"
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
			names.forEach((name, index) => {
				const bytes = blobs.get(name) ?? new Uint8Array();
				const cached = fontPaths.get(bytes);
				// Cached fonts are linked, not copied: CJK faces are 10–15 MB each.
				if (cached) linkSync(cached, join(dir, "blobs", String(index)));
				else writeFileSync(join(dir, "blobs", String(index)), bytes);
			});
			writeFileSync(
				join(dir, "case.json"),
				JSON.stringify({ method: testCase.method, input: testCase.input, blobs: names }),
			);
		}

		if (missingSums.size > 0) throw new Error(`Add these font checksums:\n${[...missingSums].join("\n")}`);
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
			if (!reference || Buffer.compare(native, reference.pdf) !== 0) {
				mismatched.push(`${testCase.name} (bytes)`);
				// Kept next to native.pdf for diffing.
				if (reference) writeFileSync(join(dir, "node.pdf"), reference.pdf);
			} else if (JSON.stringify(nativeJson.pageMap) !== JSON.stringify(reference.pageMap))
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

// Letter dates: the core's Intl shim against Node's ICU, through `letter.compose`, for every resume locale.
describe("native core letter dates", () => {
	it("prints the letter date as Node's Intl does in every locale", { timeout: 120_000 }, async () => {
		const dir = join(packageRoot, "rust/target/parity-dates");
		rmSync(dir, { recursive: true, force: true });
		// Days that cross Persian, Buddhist and two-digit boundaries.
		const days = ["2026-10-18", "2024-03-20", "2025-03-21", "1999-12-31", "2000-02-29", "2031-01-01"];
		const inputs = localeSchema.options.map((locale, index) => {
			const input = structuredClone({ letter });
			input.letter.style.metadata.page.locale = locale;
			input.letter.letterDate = days[index % days.length] ?? letter.letterDate;
			return { locale, input };
		});
		for (const { locale, input } of inputs) {
			mkdirSync(join(dir, locale, "blobs"), { recursive: true });
			writeFileSync(join(dir, locale, "case.json"), JSON.stringify({ method: "letter.compose", input, blobs: [] }));
		}
		execFileSync(runner, [dir], { encoding: "utf8" });
		const mismatched: string[] = [];
		// The runner re-serializes the input with sorted keys, so compare values, not key order.
		for (const { locale, input } of inputs) {
			const native: unknown = JSON.parse(readFileSync(join(dir, locale, "native.json"), "utf8"));
			if (!isDeepStrictEqual(native, JSON.parse(await runNode("letter.compose", input)))) mismatched.push(locale);
		}
		console.log(`Letter dates: ${inputs.length - mismatched.length}/${inputs.length} identical`);
		expect(mismatched).toEqual([]);
	});
});

// No native host call is needed for these pure locale/framing methods.
describe("letter document words", () => {
	it("uses exact locale, language and English fallback and shared framing rules", async () => {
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
