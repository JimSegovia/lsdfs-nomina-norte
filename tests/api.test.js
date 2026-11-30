import { test } from "node:test";
import assert from "node:assert/strict";
import { createServer } from "../app/cloud/server.js";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";

test("API valida consultas y transforma las filas devueltas por INDEX", async (t) => {
  const calls = [];
  const server = createServer({ run: async (...args) => {
    calls.push(args);
    return { stdout: "0\t00000001\tLucía\t35\t0001\n" };
  } });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  t.after(() => server.close());
  const base = `http://127.0.0.1:${server.address().port}`;
  const invalid = await fetch(`${base}/api/records?table=../empleados&key=1`);
  assert.equal(invalid.status, 400);
  assert.equal(calls.length, 0);
  const response = await fetch(`${base}/api/records?table=empleados&key=00000001`);
  assert.deepEqual(await response.json(), { records: [{ dni: "00000001", nombre: "Lucía", edad: "35", area: "0001", eliminado: false }] });
  assert.equal(calls[0][1].at(-1), "00000001");
});

test("INDEX y PACK reales conservan los registros activos y su índice", async (t) => {
  const temp = await mkdtemp(path.join(tmpdir(), "lsdfs-web-test-"));
  t.after(() => rm(temp, { recursive: true, force: true }));
  const source = path.join(temp, "empleados.tsv");
  const original = "0\t00000001\tAna\t35\t0001\n1\t00000002\tJosé\t28\t0002\n0\t00000001\tLucía\t40\t0001\n";
  await writeFile(source, original);
  const server = createServer({ dataDir: temp, outputDir: temp });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  t.after(() => server.close());
  const base = `http://127.0.0.1:${server.address().port}`;
  const params = { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ table: "empleados", threads: 2 }) };
  const listing = await (await fetch(`${base}/api/records?table=empleados`)).json();
  assert.equal(listing.total, 3);
  assert.equal(listing.eliminados, 1);
  const found = await (await fetch(`${base}/api/records?table=empleados&key=00000001`)).json();
  assert.equal(found.records.length, 2);
  const removed = await (await fetch(`${base}/api/records?table=empleados&key=00000002`)).json();
  assert.equal(removed.records.length, 0);
  const badOperation = await fetch(`${base}/api/pack`, { ...params, body: JSON.stringify({ table: "empleados", threads: 3 }) });
  assert.equal(badOperation.status, 400);
  const indexResponse = await fetch(`${base}/api/index`, params);
  assert.equal(indexResponse.status, 200);
  const index = await indexResponse.json();
  const response = await fetch(`${base}/api/pack`, params);
  assert.equal(response.status, 200);
  const packed = await response.json();
  assert.equal(packed.activos, 2);
  assert.equal(packed.eliminados, 1);
  assert.equal(await readFile(source, "utf8"), original);
  assert.equal(await readFile(packed.compactado, "utf8"), original.split("\n").filter(line => line.startsWith("0\t")).join("\n") + "\n");
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin", "java") : "java";
  const output = execFileSync(java, ["-Dfile.encoding=UTF-8", "-cp", "out", "lsdfs.WebIntegrationPrueba", source, index.indice, packed.compactado, packed.indice], { encoding: "utf8" });
  assert.match(output, /WebIntegrationPrueba: OK/);
});
