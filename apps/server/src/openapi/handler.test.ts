import { beforeEach, describe, expect, it, vi } from "vitest";
import { getStorageService } from "@reactive-resume/api/features/storage";
import { verifyOAuthToken } from "@reactive-resume/auth/config";

const { selectUser } = vi.hoisted(() => ({ selectUser: vi.fn() }));
vi.mock("@reactive-resume/db/client", () => ({ db: { select: selectUser } }));

vi.mock("@reactive-resume/auth/config", () => ({
	auth: {
		api: { getSession: vi.fn().mockResolvedValue(null), verifyApiKey: vi.fn().mockResolvedValue({ valid: false }) },
	},
	verifyOAuthToken: vi.fn().mockRejectedValue(new Error("invalid token")),
	isCustomOAuthProviderEnabled: () => false,
}));
const { handleOpenApi } = await import("./handler");
const request = (path: string, init?: RequestInit) =>
	handleOpenApi(new Request(`http://localhost:3000/api/openapi${path}`, init), "127.0.0.1");

beforeEach(() => {
	vi.spyOn(console, "error").mockImplementation(() => {});
});

describe("REST boundary", () => {
	it("exposes Internal storage through its bearer-safe alias while retaining scope, ownership and route guards", async () => {
		vi.mocked(verifyOAuthToken).mockResolvedValue({ sub: "native-owner", scope: "api:delete" });
		const deletion = vi.spyOn(getStorageService(), "delete").mockResolvedValue(true);
		selectUser.mockReturnValue({
			from: () => ({ where: () => ({ limit: async () => [{ id: "native-owner" }] }) }),
		});
		const remove = (filename: string) =>
			request("/files", {
				method: "DELETE",
				headers: { authorization: "Bearer native-token", "Content-Type": "application/json" },
				body: JSON.stringify({ filename }),
			});
		try {
			expect((await remove("uploads/native-owner/pictures/photo.jpg")).status).toBe(200);
			const forbidden = await remove("uploads/another-owner/pictures/photo.jpg");
			expect(forbidden.status).toBe(403);
			expect(await forbidden.json()).toMatchObject({ defined: true, code: "FORBIDDEN" });
			vi.mocked(verifyOAuthToken).mockResolvedValue({ sub: "native-owner", scope: "api:read" });
			const scoped = await remove("uploads/native-owner/pictures/photo.jpg");
			expect(scoped.status).toBe(403);
			expect(scoped.headers.get("WWW-Authenticate")).toContain('scope="api:delete"');
			for (const path of ["/resume/getRoot", "/storage/uploadFile", "/storage/deleteFile"]) {
				expect(
					(await request(path, { method: "POST", headers: { authorization: "Bearer native-token" } })).status,
				).toBe(404);
			}
		} finally {
			deletion.mockRestore();
			vi.mocked(verifyOAuthToken).mockRejectedValue(new Error("invalid token"));
		}
	});
	it("serves public configuration without authentication and marks it uncacheable", async () => {
		const response = await request("/flags");
		expect(response.status).toBe(200);
		expect(await response.json()).toHaveProperty("disableSignups");
		expect(response.headers.get("Cache-Control")).toBe("no-store");
	});
	it.each(["/resume/getRoot", "/storage/uploadFile", "/storage/deleteFile", "/missing"])(
		"does not expose internal or unknown routes: %s",
		async (path) => {
			const response = await request(path, {
				method: "POST",
				headers: { "Content-Type": "application/json" },
				body: "{}",
			});
			expect(response.status).toBe(404);
			expect(await response.json()).toMatchObject({ code: "NOT_FOUND", status: 404 });
		},
	);
	it.each([
		"/resumes",
		"/applications",
		"/documents",
		"/ai-providers",
		"/agent/threads",
		"/cover-letters",
		"/resumes/private/exports/json",
		"/cover-letters/private/exports/pdf",
	])("rejects unauthenticated private reads: %s", async (path) => {
		const response = await request(path);
		expect(response.status).toBe(401);
		expect(await response.json()).toMatchObject({ code: "UNAUTHORIZED", status: 401 });
	});
	it("decodes multipart public checks and returns structured errors for invalid PDF content", async () => {
		const form = new FormData();
		form.set("file", new File(["not a PDF"], "resume.pdf", { type: "application/pdf" }));
		const response = await request("/pdf-checks", { method: "POST", body: form });
		expect(response.status).toBe(400);
		expect(await response.json()).toMatchObject({
			code: "BAD_REQUEST",
			message: "Provide a PDF no larger than 25 MB.",
		});
	});
	it("returns the same JSON error envelope for malformed JSON", async () => {
		const response = await request("/resumes", {
			method: "POST",
			headers: { "Content-Type": "application/json" },
			body: "{",
		});
		expect(response.status).toBe(400);
		expect(await response.json()).toMatchObject({ code: "BAD_REQUEST", status: 400 });
	});
});
