// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { Editor } from "@tiptap/react";
// Native host suites assert their actual exports against these same literal fixtures.
// @boundaries-ignore Shared test-only HTML contract; Swift/Kotlin read the same literal fixture file.
import fixtures from "../../../../android/core/src/test/resources/richtext/fixtures.json";
import { richTextExtensions } from "./rich-text-extensions";

it.each([
	["highlight", "#ffff00"],
	["web-custom-highlight", "#123456"],
	["web-light-highlight", "#abcdef"],
	["rgba-highlight", "rgba(18, 52, 86, 0.5)"],
])("retains native-exported %s as an editable web highlight", (name, color) => {
	const fixture = fixtures.find((row) => row.name === name);
	if (!fixture) throw new Error(`Missing native fixture: ${name}`);
	const editor = new Editor({ extensions: richTextExtensions, content: fixture.normalized });
	try {
		const text = editor.getJSON().content?.[0]?.content?.[0];
		expect(text?.marks).toContainEqual({ type: "highlight", attrs: { color } });
		expect(editor.getHTML()).toContain("<mark");
	} finally {
		editor.destroy();
	}
});
