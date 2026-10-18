import type { OpenAPI } from "@orpc/openapi";
import { createHash } from "node:crypto";

type JsonObject = Record<string, unknown>;

function isObject(value: unknown): value is JsonObject {
	return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** Code-generation projection only; the public 3.1 document and runtime validators stay authoritative. */
export function createAppSpec(document: OpenAPI.Document) {
	const spec = structuredClone(document);
	spec.openapi = "3.0.3";
	delete spec.jsonSchemaDialect;
	const schemas: Record<string, unknown> = { ...spec.components?.schemas };
	const schemaMappings: Record<string, string> = {};

	const normalize = (input: unknown): unknown => {
		if (!isObject(input)) return input;
		if (Object.keys(input).length === 0) return { $ref: "#/components/schemas/JsonValue" };
		let schema = { ...input };
		// Object/array defaults are server behavior, not client constructor expressions.
		if (isObject(schema.default) || Array.isArray(schema.default)) {
			schema["x-server-default"] = schema.default;
			delete schema.default;
		}
		if ("const" in schema) {
			schema.enum = [schema.const];
			delete schema.const;
		}
		if (Array.isArray(schema.anyOf)) {
			const branches = schema.anyOf.filter(
				(branch) =>
					!(
						isObject(branch) &&
						(branch.type === "null" ||
							(Array.isArray(branch.enum) && branch.enum.length === 1 && branch.enum[0] === null))
					),
			);
			if (branches.length === 1 && schema.anyOf.length === 2 && isObject(branches[0])) {
				delete schema.anyOf;
				schema = { ...branches[0], ...schema, nullable: true };
			}
		}
		if (isObject(schema.properties)) {
			schema.properties = Object.fromEntries(
				Object.entries(schema.properties).flatMap(([key, value]) => {
					// Undefined-only optional Zod fields have no JSON representation.
					if (isObject(value) && isObject(value.not) && Object.keys(value.not).length === 0) {
						if (Array.isArray(schema.required) && schema.required.includes(key)) {
							throw new Error(`Required property ${key} has no JSON representation`);
						}
						return [];
					}
					return [[key, normalize(value)]];
				}),
			);
		}
		for (const key of ["anyOf", "oneOf", "allOf"]) {
			if (Array.isArray(schema[key])) schema[key] = schema[key].map(normalize);
		}
		for (const key of ["items", "additionalProperties"]) {
			if (isObject(schema[key])) schema[key] = normalize(schema[key]);
		}
		if (schema.additionalProperties === true) {
			schema.additionalProperties = { $ref: "#/components/schemas/JsonValue" };
		}
		if (schema.type === "number" && !schema.format) schema.format = "double";
		if (
			Array.isArray(schema.enum) &&
			schema.enum.every((value) => typeof value === "number" && Number.isInteger(value))
		) {
			schema.type = "integer";
		}
		for (const bound of ["Minimum", "Maximum"]) {
			const key = `exclusive${bound}`;
			if (typeof schema[key] === "number") {
				schema[bound.toLowerCase()] = schema[key];
				schema[key] = true;
			}
		}
		if ("propertyNames" in schema) {
			schema["x-json-schema-propertyNames"] = schema.propertyNames;
			delete schema.propertyNames;
		}
		if ("contentMediaType" in schema) {
			schema.format = schema.contentEncoding === "base64" ? "byte" : "binary";
		}
		delete schema.contentMediaType;
		delete schema.contentEncoding;
		delete schema.$schema;
		// Kotlin's kotlinx generator cannot serialize mixed fixed/open objects. Retain their
		// complete schema, but map these named types to lossless JsonObject on that platform.
		if (schema.properties && schema.additionalProperties !== undefined && schema.additionalProperties !== false) {
			const name = `NativeJson${createHash("sha256").update(JSON.stringify(schema)).digest("hex").slice(0, 12)}`;
			schemas[name] = schema;
			schemaMappings[name] = "kotlinx.serialization.json.JsonObject";
			return { $ref: `#/components/schemas/${name}` };
		}
		return schema;
	};

	for (const [name, schema] of Object.entries(schemas)) schemas[name] = normalize(schema);
	schemas.JsonValue = {};
	schemaMappings.JsonValue = "kotlinx.serialization.json.JsonElement";
	for (const item of Object.values(spec.paths ?? {})) {
		for (const method of ["get", "post", "put", "patch", "delete"] as const) {
			const operation = item?.[method];
			if (!operation) continue;
			const body = operation.requestBody;
			if (body && !("$ref" in body)) {
				// Native applications upload files separately, then send returned URLs in JSON.
				// Avoid generator bugs for complex multipart unions; public multipart support remains.
				if (body.content["application/json"]) delete body.content["multipart/form-data"];
				for (const content of Object.values(body.content)) {
					if (content.schema) Object.assign(content, { schema: normalize(content.schema) });
				}
			}
			for (const response of Object.values(operation.responses ?? {})) {
				if ("$ref" in response) continue;
				for (const content of Object.values(response.content ?? {})) {
					if (content.schema) Object.assign(content, { schema: normalize(content.schema) });
				}
			}
			for (const parameter of operation.parameters ?? []) {
				if (!("$ref" in parameter) && parameter.schema) {
					Object.assign(parameter, { schema: normalize(parameter.schema) });
				}
			}
			Reflect.deleteProperty(operation, "x-codeSamples");
		}
	}
	spec.components = { ...spec.components, schemas: schemas as Record<string, OpenAPI.SchemaObject> };
	return {
		spec,
		kotlinConfig: {
			schemaMappings,
			additionalProperties: { serializationLibrary: "kotlinx_serialization", enumPropertyNaming: "UPPERCASE" },
		},
	};
}
