import { mkdir, readFile, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { createAppSpec } from "./app-spec";

async function generateOpenApiDocumentation(
	target = fileURLToPath(new URL("../../../../docs/spec.json", import.meta.url)),
) {
	const packageJson = JSON.parse(await readFile(new URL("../../../../package.json", import.meta.url), "utf8")) as {
		version: string;
	};
	process.env.APP_URL ??= "https://rxresu.me";
	process.env.DATABASE_URL ??= "postgresql://localhost/reactive_resume_docs";
	process.env.AUTH_SECRET ??= "documentation-generation-isolated-process-only";
	const { generateOpenApiSpec } = await import("./generator");
	const spec = await generateOpenApiSpec({ appUrl: "https://rxresu.me", version: packageJson.version });
	await writeFile(target, `${JSON.stringify(spec, null, "\t")}\n`);
	const directory = new URL("../../openapi/", import.meta.url);
	await mkdir(directory, { recursive: true });
	const app = createAppSpec(spec);
	await writeFile(new URL("app.json", directory), `${JSON.stringify(app.spec, null, "\t")}\n`);
	await writeFile(new URL("kotlin.json", directory), `${JSON.stringify(app.kotlinConfig, null, "\t")}\n`);
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
	await generateOpenApiDocumentation(process.argv[2]);
}
