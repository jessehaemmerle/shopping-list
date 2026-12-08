import { readFileSync } from "node:fs";
import Ajv2020, { type ValidateFunction } from "ajv/dist/2020";
import addFormats from "ajv-formats";
import { parse } from "yaml";

/**
 * Validates backend responses against openapi/openapi.yaml (SPEC §9
 * "Backend-Antworten in Tests gegen das Schema validiert").
 */
type Doc = {
  paths: Record<string, Record<string, { responses: Record<string, { $ref?: string; content?: Record<string, { schema?: unknown }> }> }>>;
  components: { responses: Record<string, { content?: Record<string, { schema?: unknown }> }> };
};

const DOC_ID = "https://einkauf.local/openapi.yaml";
const doc = parse(readFileSync(new URL("../../openapi/openapi.yaml", import.meta.url), "utf8")) as Doc;
const ajv = new Ajv2020({ strict: false, allErrors: true });
addFormats(ajv);
ajv.addSchema({ ...doc, $id: DOC_ID });

const cache = new Map<string, ValidateFunction | null>();

function templateFor(path: string): string | null {
  const clean = path.split("?")[0]!;
  for (const template of Object.keys(doc.paths)) {
    const re = new RegExp(`^${template.replace(/\{[^}]+\}/g, "[^/]+")}$`);
    if (re.test(clean)) return template;
  }
  return null;
}

function rewriteRefs(schema: unknown): unknown {
  if (Array.isArray(schema)) return schema.map(rewriteRefs);
  if (schema && typeof schema === "object") {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(schema)) out[k] = k === "$ref" && typeof v === "string" && v.startsWith("#") ? DOC_ID + v : rewriteRefs(v);
    return out;
  }
  return schema;
}

export function validateResponse(method: string, path: string, status: number, body: unknown): void {
  const template = templateFor(path);
  if (!template) throw new Error(`No OpenAPI path for ${path}`);
  const operation = doc.paths[template]![method.toLowerCase()];
  if (!operation) throw new Error(`No OpenAPI operation ${method} ${template}`);
  let response = operation.responses[String(status)];
  if (!response) throw new Error(`Status ${status} is not documented for ${method} ${template}`);
  if (response.$ref) response = doc.components.responses[response.$ref.split("/").pop()!]!;

  const content = response.content;
  if (!content) {
    if (body !== undefined && body !== null && body !== "") throw new Error(`${method} ${template} ${status} must have no body`);
    return;
  }
  const media = content["application/json"];
  if (!media?.schema) return;
  const key = `${method} ${template} ${status}`;
  if (!cache.has(key)) cache.set(key, ajv.compile(rewriteRefs(media.schema) as object));
  const validate = cache.get(key)!;
  if (validate && !validate(body)) {
    throw new Error(`Response of ${key} violates openapi.yaml: ${ajv.errorsText(validate.errors, { separator: "\n" })}\n${JSON.stringify(body, null, 2).slice(0, 2000)}`);
  }
}
