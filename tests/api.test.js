import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { spawn, execFileSync } from "node:child_process";
import net from "node:net";
import { once } from "node:events";

test("API Java integra búsqueda, INDEX, PACK y descarga de mediciones", async (t) => {
  const dir = await mkdtemp(path.join(tmpdir(), "lsdfs-java-api-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const source = path.join(dir, "empleados.tsv");
  const original = "0\t00000001\tAna\t35\t0001\n1\t00000002\tJosé\t28\t0002\n0\t00000001\tLucía\t40\t0001\n";
  await writeFile(source, original);
  for (const table of ["planillas", "asistencias", "areas"]) await writeFile(path.join(dir, `${table}.tsv`), "");
  const socket = net.createServer();
  socket.listen(0, "127.0.0.1");
  await once(socket, "listening");
  const port = socket.address().port;
  await new Promise(resolve => socket.close(resolve));
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin", "java") : "java";
  const commit = "a".repeat(40);
  const server = spawn(java, ["-Dfile.encoding=UTF-8", "-cp", "out", "lsdfs.ServidorWeb"], {
    env: { ...process.env, PORT: String(port), HOST: "127.0.0.1", APP_DATA_DIR: dir,
      APP_OUTPUT_DIR: dir, APP_RESULTS_DIR: dir, RENDER_EXTERNAL_URL: "https://demo.onrender.com", RENDER_GIT_COMMIT: commit },
    stdio: ["ignore", "pipe", "pipe"],
  });
  t.after(async () => { if (server.exitCode === null) { server.kill(); await once(server, "exit"); } });
  let errors = "";
  server.stderr.on("data", chunk => { errors += chunk; });
  const base = `http://127.0.0.1:${port}`;
  let ready = false;
  for (let i = 0; i < 100; i++) {
    try { ready = (await fetch(`${base}/api/summary`)).ok; if (ready) break; } catch { /* Servidor iniciando. */ }
    await new Promise(resolve => setTimeout(resolve, 50));
  }
  assert.ok(ready, `Servidor no inició: ${errors}`);
  const post = (route, body, origin = "https://demo.onrender.com") => fetch(`${base}/api/${route}`, {
    method: "POST", headers: { Origin: origin, "Content-Type": "application/json" }, body: JSON.stringify(body),
  });
  const listing = await (await fetch(`${base}/api/records?table=empleados`)).json();
  assert.equal(listing.total, 3);
  assert.equal(listing.eliminados, 1);
  const found = await (await fetch(`${base}/api/records?table=empleados&key=00000001`)).json();
  assert.deepEqual(found.records.map(row => row.nombre), ["Ana", "Lucía"]);
  const removed = await (await fetch(`${base}/api/records?table=empleados&key=00000002`)).json();
  assert.equal(removed.records.length, 0);
  assert.equal((await fetch(`${base}/api/records?table=../empleados&key=1`)).status, 400);
  assert.equal((await fetch(`${base}/api/records`)).status, 400);
  assert.equal((await post("pack", { table: "empleados", threads: 3 })).status, 400);
  assert.equal((await post("pack", { table: "empleados", threads: 2 }, "https://otro.example")).status, 403);
  const indexResponse = await post("index", { table: "empleados", threads: 2 });
  assert.equal(indexResponse.status, 200);
  const index = await indexResponse.json();
  const response = await post("pack", { table: "empleados", threads: 2 });
  assert.equal(response.status, 200);
  const packed = await response.json();
  assert.equal(packed.activos, 2);
  assert.equal(packed.eliminados, 1);
  assert.equal(await readFile(source, "utf8"), original);
  assert.equal(await readFile(packed.compactado, "utf8"), original.split("\n").filter(line => line.startsWith("0\t")).join("\n") + "\n");
  const output = execFileSync(java, ["-Dfile.encoding=UTF-8", "-cp", "out", "lsdfs.WebIntegrationPrueba", source, index.indice, packed.compactado, packed.indice], { encoding: "utf8" });
  assert.match(output, /WebIntegrationPrueba: OK/);
  assert.equal((await fetch(`${base}/api/benchmark/report`)).status, 404);
  const benchmark = await post("benchmark", { volume: 1 });
  assert.equal(benchmark.status, 200);
  const report = await benchmark.json();
  assert.equal(report.commit, commit);
  assert.ok(report.rows.some(row => row.operacion === "PACK"));
  const download = await fetch(`${base}/api/benchmark/report`);
  assert.match(download.headers.get("content-disposition"), /attachment/);
  assert.match(await download.text(), /PACK\t1\t42/);
});
