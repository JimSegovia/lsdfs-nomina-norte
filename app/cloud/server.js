import http from "node:http";
import { execFile } from "node:child_process";
import { createReadStream } from "node:fs";
import { mkdir, readFile } from "node:fs/promises";
import { createInterface } from "node:readline";
import { randomUUID } from "node:crypto";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import { benchmarkSchema, operationSchema, searchSchema, tableSchema } from "./search-schema.js";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const execute = promisify(execFile);
const schemas = {
  empleados: ["dni", "nombre", "edad", "area"],
  planillas: ["dni", "mes", "salario_centimos"],
  asistencias: ["dni", "fecha", "entrada", "salida"],
  areas: ["codigo", "nombre", "jefe"],
};
const files = { "/": ["index.html", "text/html"], "/style.css": ["style.css", "text/css"],
  "/demo.js": ["demo.js", "text/javascript"], "/search.bundle.js": ["search.bundle.js", "text/javascript"] };
const fieldFor = table => table === "areas" ? "codigo" : "dni";
const java = () => process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin", "java") : "java";

function json(res, status, body) {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" });
  res.end(JSON.stringify(body));
}

function parseRow(table, line) {
  const values = line.split("\t");
  if ((values[0] !== "0" && values[0] !== "1") || values.length !== schemas[table].length + 1) {
    throw new Error(`Fila TSV inválida en ${table}`);
  }
  return { ...Object.fromEntries(schemas[table].map((name, i) => [name, values[i + 1]])), eliminado: values[0] === "1" };
}

async function scan(source, table, offset = 0, limit = 0) {
  let total = 0, activos = 0;
  const records = [];
  const lines = createInterface({ input: createReadStream(source, { encoding: "utf8" }), crlfDelay: Infinity });
  for await (const line of lines) {
    const record = parseRow(table, line);
    if (total >= offset && records.length < limit) records.push(record);
    total++;
    if (!record.eliminado) activos++;
  }
  return { total, activos, eliminados: total - activos, records };
}

async function readBody(req) {
  if (!req.headers["content-type"]?.startsWith("application/json")) throw new Error("Se requiere JSON");
  let body = "";
  for await (const chunk of req) {
    body += chunk;
    if (body.length > 4096) throw new Error("Solicitud demasiado grande");
  }
  return JSON.parse(body);
}

export function createServer({ run = execute, dataDir = path.join(root, "datos", "conjunto"), outputDir = path.join(root, "datos", "salidas-web"), resultsDir = path.join(root, "resultados") } = {}) {
  let busy = false;
  let latestReport = null;
  const sourceFor = table => path.join(dataDir, `${table}.tsv`);
  const callJava = (main, args, timeout = 30000) => run(java(), ["-Dfile.encoding=UTF-8", "-cp", path.join(root, "out"), main, ...args], { timeout, maxBuffer: 1024 * 1024 });
  return http.createServer(async (req, res) => {
    const url = new URL(req.url, "http://localhost");
    try {
      if (req.method === "GET" && url.pathname === "/api/summary") {
        const entries = await Promise.all(Object.keys(schemas).map(async table => [table, await scan(sourceFor(table), table)]));
        return json(res, 200, { tables: Object.fromEntries(entries) });
      }
      if (req.method === "GET" && url.pathname === "/api/records") {
        const table = tableSchema.safeParse(url.searchParams.get("table"));
        if (!table.success) return json(res, 400, { error: "Tabla inválida" });
        if (url.searchParams.has("key")) {
          const parsed = searchSchema.safeParse({ table: table.data, key: url.searchParams.get("key") });
          if (!parsed.success) return json(res, 400, { error: "Identificador inválido" });
          const { stdout } = await callJava("lsdfs.ConsultaWeb", [sourceFor(table.data), fieldFor(table.data), parsed.data.key]);
          const records = stdout.trimEnd() ? stdout.trimEnd().split(/\r?\n/).map(line => parseRow(table.data, line)) : [];
          return json(res, 200, { records });
        }
        const offsetText = url.searchParams.get("offset") ?? "0";
        if (!/^\d{1,8}$/.test(offsetText)) return json(res, 400, { error: "Desplazamiento inválido" });
        return json(res, 200, await scan(sourceFor(table.data), table.data, Number(offsetText), 25));
      }
      if (req.method === "GET" && url.pathname === "/api/benchmark") return json(res, 200, latestReport);
      if (req.method === "POST" && ["/api/index", "/api/pack", "/api/benchmark"].includes(url.pathname)) {
        if (req.headers.origin && req.headers.origin !== `http://${req.headers.host}`) return json(res, 403, { error: "Origen no permitido" });
        let body;
        try { body = await readBody(req); } catch { return json(res, 400, { error: "Solicitud JSON inválida" }); }
        const parsed = (url.pathname === "/api/benchmark" ? benchmarkSchema : operationSchema).safeParse(body);
        if (!parsed.success) return json(res, 400, { error: "Parámetros inválidos" });
        if (busy) return json(res, 409, { error: "Hay otra operación en curso" });
        busy = true;
        try {
          if (url.pathname === "/api/benchmark") {
            const { stdout: commit } = await run("git", ["rev-parse", "HEAD"], { cwd: root });
            const { stdout: changes } = await run("git", ["status", "--porcelain"], { cwd: root });
            const dir = resultsDir;
            await mkdir(dir, { recursive: true });
            const report = path.join(dir, `web-${randomUUID()}.tsv`);
            await callJava("lsdfs.OperacionesWeb", ["benchmark", report, String(parsed.data.volume), commit.trim()], 180000);
            const lines = (await readFile(report, "utf8")).trimEnd().split(/\r?\n/);
            const headers = lines.shift().split("\t");
            latestReport = { report: path.relative(root, report), commit: commit.trim(), dirty: Boolean(changes.trim()),
              rows: lines.map(line => Object.fromEntries(line.split("\t").map((value, i) => [headers[i], value]))) };
            return json(res, 200, latestReport);
          }
          const { table, threads } = parsed.data;
          const dir = outputDir;
          await mkdir(dir, { recursive: true });
          const base = path.join(dir, `${table}-${randomUUID()}`);
          const index = `${base}.indice.tsv`;
          if (url.pathname === "/api/index") {
            const { stdout } = await callJava("lsdfs.OperacionesWeb", ["index", sourceFor(table), index, fieldFor(table), String(threads)]);
            return json(res, 200, { indice: path.relative(root, index), bytes: Number(stdout.trim()) });
          }
          const compacted = `${base}.compactado.tsv`;
          const { stdout } = await callJava("lsdfs.OperacionesWeb", ["pack", sourceFor(table), compacted, index, fieldFor(table), String(threads)]);
          const [activos, eliminados, bytesAntes, bytesDespues] = stdout.trim().split("\t").map(Number);
          return json(res, 200, { compactado: path.relative(root, compacted), indice: path.relative(root, index), activos, eliminados, bytesAntes, bytesDespues });
        } finally { busy = false; }
      }
      if (req.method !== "GET") return json(res, 405, { error: "Método no permitido" });
      const file = files[url.pathname];
      if (!file) return json(res, 404, { error: "No encontrado" });
      const data = await readFile(path.join(root, "demo", file[0]));
      res.writeHead(200, { "Content-Type": `${file[1]}; charset=utf-8` });
      res.end(data);
    } catch (error) {
      console.error("Error en la API:", error.message);
      return json(res, 500, { error: "No se pudo completar la operación. Comprueba los datos y la compilación." });
    }
  });
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT || 3000);
  createServer().listen(port, "127.0.0.1", () => console.log(`Servidor local: http://127.0.0.1:${port}`));
}
