import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { mkdir, mkdtemp, readFile, rename, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { spawn, spawnSync, execFileSync } from "node:child_process";
import net from "node:net";
import { once } from "node:events";

test("API Java integra archivos binarios, búsqueda por bytes, PACK, división y mediciones", async (t) => {
  const dir = await mkdtemp(path.join(tmpdir(), "lsdfs-java-api-"));
  const source = path.join(dir, "empleados.tsv");
  const original = "0\t00000001\tAna\t35\t0001\n1\t00000002\tJosé\t28\t0002\n0\t00000001\tLucía\t40\t0001\n";
  await writeFile(source, original);
  for (const table of ["planillas", "asistencias", "areas"]) await writeFile(path.join(dir, `${table}.tsv`), "");
  const configuredJava = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin", "java") : "java";
  const settings = spawnSync(configuredJava, ["-XshowSettings:properties", "-version"], { encoding: "utf8" });
  assert.equal(settings.status, 0, settings.stderr);
  const javaHome = settings.stderr.match(/^\s*java\.home = (.+)$/m)?.[1]?.trim();
  assert.ok(javaHome, "Java debe informar java.home");
  const java = path.join(javaHome, "bin", process.platform === "win32" ? "java.exe" : "java");
  const dataset = path.join(dir, "dataset");
  const documents = path.join(dir, "documents");
  await mkdir(documents);
  await writeFile(path.join(documents, "original.txt"), "documento original");
  await writeFile(path.join(documents, "packed.bin"), "prefijoDOCUMENTOfinal");
  await writeFile(path.join(documents, "catalogo.tsv"), [
    "original\tactivo\toriginal\toriginal.txt\t0\t18",
    "marcado\tmarcado\toriginal\toriginal.txt\t0\t18",
    "compactado\tactivo\tcontenedor\tpacked.bin\t7\t9",
  ].join("\n"));
  execFileSync(java, ["-cp", "out", "lsdfs.RepositorioBinario", dir, dataset]);
  const physicalSource = path.join(dataset, "empleados", "segmento-0.bin");
  const originalBytes = await readFile(physicalSource);
  const socket = net.createServer();
  socket.listen(0, "127.0.0.1");
  await once(socket, "listening");
  const port = socket.address().port;
  await new Promise(resolve => socket.close(resolve));
  const commit = "a".repeat(40);
  const base = `http://127.0.0.1:${port}`;
  let server;
  async function stopServer() {
    if (!server || server.exitCode !== null || server.signalCode !== null) return;
    const closed = once(server, "close");
    server.kill();
    await closed;
  }
  t.after(async () => {
    await stopServer();
    await rm(dir, { recursive: true, force: true });
  });
  async function startServer(documentRoot = documents, output = path.join(dir, "versions")) {
    server = spawn(java, ["-Dfile.encoding=UTF-8", "-cp", "out", "lsdfs.ServidorWeb"], {
      env: { ...process.env, PORT: String(port), HOST: "127.0.0.1", APP_DATA_DIR: dataset,
        APP_OUTPUT_DIR: output, APP_RESULTS_DIR: dir, APP_DOCUMENTS_DIR: documentRoot, RENDER_EXTERNAL_URL: "https://demo.onrender.com", RENDER_GIT_COMMIT: commit },
      stdio: ["ignore", "ignore", "pipe"],
    });
    let errors = "";
    server.stderr.on("data", chunk => { errors += chunk; });
    for (let i = 0; i < 100; i++) {
      try {
        const response = await fetch(`${base}/api/summary`);
        await response.arrayBuffer();
        if (response.ok) return;
      } catch { /* Servidor iniciando. */ }
      if (server.exitCode !== null) break;
      await new Promise(resolve => setTimeout(resolve, 50));
    }
    assert.fail(`Servidor no inició: ${errors}`);
  }
  await startServer();
  const documentPage = await (await fetch(`${base}/api/documents`)).json();
  assert.deepEqual(documentPage.resumen, { total: 3, activos: 2, marcados: 1, bytes: 45 });
  assert.equal(documentPage.documentos.length, 3);
  const document = await (await fetch(`${base}/api/documents?id=compactado`)).json();
  assert.equal(document.tipo, "contenedor");
  assert.equal(document.inicio, 7);
  assert.equal(document.longitud, 9);
  assert.equal(await (await fetch(`${base}/api/documents/download?id=original`)).text(), "documento original");
  assert.equal(await (await fetch(`${base}/api/documents/download?id=compactado`)).text(), "DOCUMENTO");
  assert.equal((await fetch(`${base}/api/documents?id=marcado`)).status, 404);
  assert.equal((await fetch(`${base}/api/documents/download?id=marcado`)).status, 404);
  assert.equal((await fetch(`${base}/api/documents?id=../original`)).status, 400);
  const post = (route, body, origin = "https://demo.onrender.com") => fetch(`${base}/api/${route}`, {
    method: "POST", headers: { Origin: origin, "Content-Type": "application/json" }, body: JSON.stringify(body),
  });
  const readDocument = id => fetch(`${base}/api/documents/download?id=${id}`);
  const checksum = async response => createHash("sha256").update(Buffer.from(await response.arrayBuffer())).digest("hex");
  const originalHash = await checksum(await readDocument("original"));
  const rangeHash = await checksum(await readDocument("compactado"));
  assert.equal(documentPage.version, "original");
  assert.equal((await post("documents/index", { threads: 3 })).status, 400);
  assert.equal((await post("documents/pack", { threads: 2 }, "https://otro.example")).status, 403);
  const indexDocuments = await post("documents/index", { threads: 2 });
  assert.equal(indexDocuments.status, 200);
  const indexed = await indexDocuments.json();
  assert.equal(indexed.operacion, "INDEX");
  assert.deepEqual(indexed.resumen, documentPage.resumen);
  assert.equal((await fetch(`${base}/api/documents`)).headers.get("x-document-version"), indexed.version);
  const originalPath = path.join(documents, "original.txt");
  const unavailablePath = path.join(documents, "original.bak");
  await rename(originalPath, unavailablePath);
  try {
    assert.equal((await post("documents/pack", { threads: 2 })).status, 500);
    assert.equal((await fetch(`${base}/api/documents`)).headers.get("x-document-version"), indexed.version);
    assert.equal(await readFile(path.join(dir, "versions", "documentos", "activa"), "utf8"), indexed.version);
  } finally {
    await rename(unavailablePath, originalPath);
  }
  const [packDocuments, concurrentDownload] = await Promise.all([
    post("documents/pack", { threads: 2 }),
    readDocument("compactado"),
  ]);
  assert.equal(await checksum(concurrentDownload), rangeHash);
  assert.equal(packDocuments.status, 200);
  const packedDocuments = await packDocuments.json();
  assert.equal(packedDocuments.operacion, "PACK");
  assert.equal(packedDocuments.eliminados, 1);
  assert.equal(packedDocuments.bytesAntes, 39);
  assert.equal(packedDocuments.bytesDespues, 27);
  const afterDocumentPack = await (await fetch(`${base}/api/documents`)).json();
  assert.equal(afterDocumentPack.version, packedDocuments.version);
  assert.deepEqual(afterDocumentPack.resumen, { total: 2, activos: 2, marcados: 0, bytes: 27 });
  assert.deepEqual(afterDocumentPack.documentos.map(row => [row.ruta, row.inicio]), [["compactado.bin", 0], ["compactado.bin", 18]]);
  assert.equal(await checksum(await readDocument("original")), originalHash);
  assert.equal(await checksum(await readDocument("compactado")), rangeHash);
  assert.equal((await readDocument("marcado")).status, 404);
  assert.equal(await readFile(path.join(documents, "packed.bin"), "utf8"), "prefijoDOCUMENTOfinal");
  const reindexDocuments = await post("documents/index", { threads: 1 });
  assert.equal(reindexDocuments.status, 200);
  const reindexed = await reindexDocuments.json();
  assert.notEqual(reindexed.version, packedDocuments.version);
  assert.equal(await checksum(await readDocument("compactado")), rangeHash);
  const listing = await (await fetch(`${base}/api/records?table=empleados`)).json();
  assert.equal(listing.total, 3);
  assert.equal(listing.eliminados, 1);
  assert.equal(listing.archivos.length, 4);
  const found = await (await fetch(`${base}/api/records?table=empleados&key=00000001`)).json();
  assert.deepEqual(found.records.map(row => row.nombre), ["Ana", "Lucía"]);
  assert.deepEqual(found.records.map(row => row.archivo), ["segmento-0.bin", "segmento-2.bin"]);
  assert.deepEqual(found.records.map(row => row.offsetBytes), [0, 0]);
  const removed = await (await fetch(`${base}/api/records?table=empleados&key=00000002`)).json();
  assert.equal(removed.records.length, 0);
  assert.equal((await fetch(`${base}/api/records?table=../empleados&key=1`)).status, 400);
  assert.equal((await fetch(`${base}/api/records`)).status, 400);
  assert.equal((await post("pack", { table: "empleados", threads: 3 })).status, 400);
  assert.equal((await post("pack", { table: "empleados", threads: 2 }, "https://otro.example")).status, 403);
  const indexResponse = await post("index", { table: "empleados", threads: 2 });
  assert.equal(indexResponse.status, 200);
  assert.equal((await indexResponse.json()).archivos, 4);
  const response = await post("pack", { table: "empleados", threads: 2 });
  assert.equal(response.status, 200);
  const packed = await response.json();
  assert.equal(packed.activos, 2);
  assert.equal(packed.eliminados, 1);
  assert.equal(packed.archivosDespues, 1);
  assert.deepEqual(await readFile(physicalSource), originalBytes);
  const compacted = await readFile(path.join(path.dirname(packed.indice), "compactado.bin"));
  assert.equal(compacted.length, packed.bytesDespues);
  assert.ok(packed.bytesAntes > compacted.length);
  const afterPack = await (await fetch(`${base}/api/records?table=empleados&key=00000001`)).json();
  assert.deepEqual(afterPack.records.map(row => row.nombre), ["Ana", "Lucía"]);
  assert.deepEqual(afterPack.records.map(row => row.archivo), ["compactado.bin", "compactado.bin"]);
  const secondOffset = afterPack.records[1].offsetBytes;
  assert.equal(secondOffset, 4 + compacted.readUInt32BE(0));
  assert.equal(compacted.subarray(secondOffset + 5).toString("utf8"), "00000001\tLucía\t40\t0001");
  const splitResponse = await post("split", { table: "empleados", threads: 2 });
  assert.equal(splitResponse.status, 200);
  const split = await splitResponse.json();
  assert.equal(split.archivosDespues, 2);
  assert.equal(split.bytesAntes, split.bytesDespues);
  const afterSplit = await (await fetch(`${base}/api/records?table=empleados&offset=1`)).json();
  assert.equal(afterSplit.records[0].nombre, "Lucía");
  assert.equal(afterSplit.records[0].offsetBytes, 0);
  assert.equal((await fetch(`${base}/api/benchmark/report`)).status, 404);
  const benchmark = await post("benchmark", { table: "empleados" });
  assert.equal(benchmark.status, 200);
  const report = await benchmark.json();
  assert.equal(report.commit, commit);
  assert.ok(report.rows.some(row => row.operacion === "PACK"));
  const download = await fetch(`${base}/api/benchmark/report`);
  assert.match(download.headers.get("content-disposition"), /attachment/);
  assert.match(await download.text(), /PACK\templeados\t3\t4/);
  await stopServer();
  await startServer();
  const restored = await (await fetch(`${base}/api/records?table=empleados&key=00000001`)).json();
  assert.deepEqual(restored.records.map(row => row.archivo), ["segmento-0000.bin", "segmento-0001.bin"]);
  assert.deepEqual(restored.records.map(row => row.nombre), ["Ana", "Lucía"]);
  const restoredDocuments = await (await fetch(`${base}/api/documents`)).json();
  assert.equal(restoredDocuments.version, reindexed.version);
  assert.deepEqual(restoredDocuments.resumen, afterDocumentPack.resumen);
  assert.equal(await checksum(await readDocument("compactado")), rangeHash);

  await stopServer();
  const scale = path.join(dir, "scale");
  const scaleOutput = path.join(dir, "scale-versions");
  execFileSync(java, ["-cp", "out", "lsdfs.EscalaDocumentos", scale, "1003"]);
  await startServer(scale, scaleOutput);
  const first = "DOC-0000001";
  const last = "DOC-0001003";
  const firstFile = path.join(scale, "lote-0", first + ".txt");
  const lastFile = path.join(scale, "lote-1", last + ".txt");
  const lastBytes = await readFile(lastFile);
  const page = await (await fetch(`${base}/api/documents?offset=1000`)).json();
  assert.equal(page.resumen.archivosFisicos, 1003);
  assert.equal(page.documentos.at(-1).ruta, "lote-1/" + last + ".txt");
  await rename(firstFile, firstFile + ".bak");
  try {
    assert.equal((await readDocument(first)).status, 404);
    assert.deepEqual(Buffer.from(await (await readDocument(last)).arrayBuffer()), lastBytes);
    assert.equal((await post("documents/index", { threads: 2 })).status, 500);
  } finally {
    await rename(firstFile + ".bak", firstFile);
  }
  const scaleIndex = await post("documents/index", { threads: 2 });
  assert.equal(scaleIndex.status, 200);
  assert.equal((await scaleIndex.json()).resumen.archivosFisicos, 1003);
  const scalePack = await post("documents/pack", { threads: 2 });
  assert.equal(scalePack.status, 200);
  const packedScale = await scalePack.json();
  assert.equal(packedScale.eliminados, 100);
  assert.equal(packedScale.resumen.archivosFisicos, 1);
  const packedLast = await (await fetch(`${base}/api/documents?id=${last}`)).json();
  assert.equal(packedLast.inicio, 902 * lastBytes.length);
  assert.deepEqual(Buffer.from(await (await readDocument(last)).arrayBuffer()), lastBytes);
  assert.equal((await readDocument("DOC-0001000")).status, 404);
  await stopServer();
  await startServer(scale, scaleOutput);
  assert.deepEqual(Buffer.from(await (await readDocument(last)).arrayBuffer()), lastBytes);
});
