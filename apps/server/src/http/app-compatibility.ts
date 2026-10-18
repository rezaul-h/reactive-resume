import { createMiddleware } from "hono/factory";
import { minimumAppBuild } from "@reactive-resume/api/compatibility";

// Accept SemVer marketing versions, including prerelease/build metadata. Only the build gates access.
const clientHeader =
	/^(ios|android)\/(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-(?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*)(?:\.(?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*))*)?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)? \(([1-9]\d*)\)$/;

/** Runs before either API transport, including staged body recovery and procedure authentication. */
export const appCompatibility = createMiddleware(async (c, next) => {
	const path = c.req.path;
	const api =
		path === "/api/rpc" || path.startsWith("/api/rpc/") || path === "/api/openapi" || path.startsWith("/api/openapi/");
	const discovery = [
		"/api/openapi/flags",
		"/api/rpc/flags/get",
		"/api/openapi/spec",
		"/api/openapi/spec.json",
	].includes(path);
	if (!api || discovery || c.req.method === "OPTIONS") return await next();

	const match = clientHeader.exec(c.req.header("X-Client") ?? "");
	if (!match) return await next();
	const platform = match[1] as "ios" | "android";
	const build = Number(match[2]);
	if (!Number.isSafeInteger(build) || build >= minimumAppBuild[platform]) return await next();

	c.header("Cache-Control", "no-store");
	c.header("X-Content-Type-Options", "nosniff");
	return c.json(
		{
			defined: true,
			code: "APP_UPDATE_REQUIRED",
			status: 426,
			message: "Update the app to continue using this server.",
			data: { minimumBuild: minimumAppBuild[platform], platform },
		},
		426,
	);
});
