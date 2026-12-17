import { benchmarkSchema, operationSchema, searchSchema } from "../app/cloud/search-schema.js";

const container = document.querySelector("#vista");
const nav = [...document.querySelectorAll("[data-view]")];
const tables = { empleados: "Empleados", planillas: "Planillas", asistencias: "Asistencias", areas: "Áreas" };
let selected = "empleados";
let offset = 0;
let requestId = 0;
const escape = value => String(value ?? "").replace(/[&<>"']/g, char => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[char]);
const options = () => Object.entries(tables).map(([key, label]) => `<option value="${key}" ${key === selected ? "selected" : ""}>${label}</option>`).join("");
const heading = (title, text) => `<div class="intro"><h1 id="titulo">${title}</h1><p>${text}</p></div>`;
const cards = stats => `<div class="cards"><div class="card">Total<strong>${stats.total}</strong></div><div class="card">Activos<strong>${stats.activos}</strong></div><div class="card">Marcados<strong>${stats.eliminados}</strong></div></div>`;
const message = text => `<p class="empty">${escape(text)}</p>`;
const bytes = value => `${new Intl.NumberFormat("es-PE").format(value)} bytes`;
const numero = value => Number(value).toLocaleString("es-PE");

async function documents() {
  container.innerHTML = heading("Documentos físicos", "Busca por ID, descarga archivos o publica una versión del catálogo.") +
    `<div class="panel"><div class="controls">
      <label>Modo de ejecución<select id="document-threads"><option value="0">Secuencial</option><option value="1">1 hilo</option><option value="2" selected>2 hilos</option></select></label>
      <button type="button" data-document-action="index">Ejecutar INDEX</button>
      <button type="button" data-document-action="pack">Ejecutar PACK</button>
    </div><p id="document-operation" role="status"></p></div>` +
    `<div id="document-summary"></div><div class="panel"><form id="document-search" class="controls"><label>Identificador del documento<input name="id" maxlength="64" placeholder="Ejemplo: DOC-001" required></label><button class="primary" type="submit">Buscar por ID</button><button type="button" id="document-all">Ver todos</button></form><p id="document-status" aria-live="polite"></p><div id="document-list"></div><div class="controls"><button type="button" id="document-prev">Anterior</button><button type="button" id="document-next">Siguiente</button></div></div>`;
  const form = container.querySelector("#document-search");
  const summary = container.querySelector("#document-summary"), status = container.querySelector("#document-status"), list = container.querySelector("#document-list");
  const prev = container.querySelector("#document-prev"), next = container.querySelector("#document-next");
  const operationStatus = container.querySelector("#document-operation");
  const threads = container.querySelector("#document-threads");
  const actions = [...container.querySelectorAll("[data-document-action]")];
  let page = 0, sequence = 0;
  const view = requestId;
  function render(rows) {
    if (!rows.length) { list.innerHTML = message("No hay documentos que mostrar."); return; }
    list.innerHTML = `<div class="scroll"><table><thead><tr><th>ID</th><th>Estado</th><th>Ubicación</th><th>Byte inicial</th><th>Longitud</th><th>Descarga</th></tr></thead><tbody>${rows.map(row => `<tr><td>${escape(row.id)}</td><td>${row.marcado ? "Marcado" : "Activo"}</td><td>${row.tipo === "original" ? "Archivo" : "Contenedor"}: ${escape(row.ruta)}</td><td>${row.tipo === "contenedor" ? escape(row.inicio) : "—"}</td><td>${bytes(row.longitud)}</td><td>${row.marcado ? "—" : `<a href="/api/documents/download?id=${encodeURIComponent(row.id)}">Descargar</a>`}</td></tr>`).join("")}</tbody></table></div>`;
  }
  async function load(id = "") {
    const current = ++sequence;
    status.textContent = "Cargando…"; prev.disabled = true; next.disabled = true;
    try {
      const url = id ? `/api/documents?id=${encodeURIComponent(id)}` : `/api/documents?offset=${page}`;
      const data = await api(url);
      if (view !== requestId || current !== sequence) return;
      if (id) { render([data]); status.textContent = "Documento activo encontrado."; }
      else {
        const stats = data.resumen;
        summary.innerHTML = cards({ total: numero(stats.total), activos: numero(stats.activos), eliminados: numero(stats.marcados) }) +
          `<p>${stats.archivosFisicos === undefined ? "" : `${numero(stats.archivosFisicos)} archivos físicos en la versión activa · `}${bytes(stats.bytes)} de contenido · Versión activa <strong>${escape(data.version)}</strong></p>`;
        if (stats.archivosOriginales !== undefined) form.elements.id.placeholder = "Ejemplo: DOC-0999999";
        render(data.documentos); status.textContent = `${numero(stats.total)} documentos · página desde ${numero(data.offset + (stats.total ? 1 : 0))}`;
        prev.disabled = page === 0; next.disabled = page + 25 >= stats.total;
      }
    } catch (error) { if (view === requestId && current === sequence) { list.replaceChildren(); status.textContent = error.message; } }
  }
  form.addEventListener("submit", event => { event.preventDefault(); const id = form.elements.id.value.trim(); if (!/^[A-Za-z0-9_-]{1,64}$/.test(id)) { status.textContent = "Introduce un ID válido."; return; } load(id); });
  container.querySelector("#document-all").addEventListener("click", () => { page = 0; load(); });
  prev.addEventListener("click", () => { page = Math.max(0, page - 25); load(); });
  next.addEventListener("click", () => { page += 25; load(); });
  for (const button of actions) {
    button.addEventListener("click", async () => {
      const action = button.dataset.documentAction;
      const name = action.toUpperCase();
      const numThreads = Number(threads.value);
      for (const control of [...actions, threads]) control.disabled = true;
      operationStatus.textContent = `Ejecutando ${name}…`;
      try {
        const result = await api(`/api/documents/${action}`, { threads: numThreads });
        if (view !== requestId) return;
        const details = action === "pack"
          ? `${result.eliminados} marcados retirados · ${bytes(result.bytesAntes)} → ${bytes(result.bytesDespues)}`
          : `Catálogo de ${bytes(result.bytesIndice)}`;
        operationStatus.textContent = `${name} publicado. ${details}.`;
        page = 0;
        await load();
      } catch (error) {
        operationStatus.textContent = error.message;
      } finally {
        for (const control of [...actions, threads]) control.disabled = false;
      }
    });
  }
  await load();
}

async function api(url, body) {
  const response = await fetch(url, body ? { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) } : undefined);
  const data = await response.json();
  if (!response.ok) throw new Error(data.error || "No se pudo completar la solicitud");
  return data;
}

function recordsTable(records) {
  if (!records.length) return message("No hay registros que mostrar.");
  const columns = Object.keys(records[0]);
  return `<div class="scroll"><table><thead><tr>${columns.map(c => `<th scope="col">${escape(c)}</th>`).join("")}</tr></thead><tbody>${records.map(row => `<tr>${columns.map(c => `<td>${escape(c === "eliminado" ? (row[c] ? "Marcado" : "Activo") : row[c])}</td>`).join("")}</tr>`).join("")}</tbody></table></div>`;
}

async function overview() {
  container.innerHTML = heading("Resumen del repositorio", "Estado actual de los archivos de datos.") + message("Cargando…");
  const id = requestId;
  const { tables: data } = await api("/api/summary");
  if (id !== requestId) return;
  const total = Object.values(data).reduce((sum, item) => ({ total: sum.total + item.total, activos: sum.activos + item.activos, eliminados: sum.eliminados + item.eliminados }), { total: 0, activos: 0, eliminados: 0 });
  container.innerHTML = heading("Resumen del repositorio", "Estado actual de los archivos de datos.") + cards(total) +
    `<div class="section-heading"><h2>Tablas y archivos físicos</h2></div><div class="collections">${Object.entries(data).map(([key, stats]) => `<button class="collection" data-open-table="${key}"><strong>${tables[key]}</strong><span class="collection-count">${stats.total} registros</span><span class="collection-meta">${stats.archivos.length} archivos · ${bytes(stats.bytes)}</span></button>`).join("")}</div>`;
  container.querySelectorAll("[data-open-table]").forEach(button => button.addEventListener("click", () => { selected = button.dataset.openTable; offset = 0; navigate("registros"); }));
}

async function records() {
  container.innerHTML = heading("Registros", "Busca por DNI o código. Cada resultado indica el archivo físico y el byte de inicio.") +
    `<div class="panel"><form id="search-form" class="controls"><label>Tabla<select name="table">${options()}</select></label><label>Identificador exacto<input name="key" inputmode="numeric" maxlength="64" placeholder="DNI o código"></label><button class="primary" type="submit">Buscar con INDEX</button><button class="primary" type="button" id="show-all">Ver todos</button></form><div id="record-status" aria-live="polite"></div><div id="record-list"></div><div class="controls"><button type="button" id="prev">Anterior</button><button type="button" id="next">Siguiente</button></div></div>`;
  const form = container.querySelector("#search-form");
  const status = container.querySelector("#record-status");
  const list = container.querySelector("#record-list");
  const prev = container.querySelector("#prev"), next = container.querySelector("#next");
  let loadId = 0;
  async function load(search = false) {
    const id = requestId;
    const currentLoad = ++loadId;
    status.textContent = "Cargando…";
    list.replaceChildren();
    prev.disabled = true; next.disabled = true;
    try {
      let url = `/api/records?table=${encodeURIComponent(selected)}`;
      if (search) {
        const parsed = searchSchema.safeParse({ table: selected, key: form.elements.key.value });
        if (!parsed.success) throw new Error("Introduce un identificador numérico válido.");
        url += `&key=${encodeURIComponent(parsed.data.key)}`;
      } else url += `&offset=${offset}`;
      const data = await api(url);
      if (id !== requestId || currentLoad !== loadId) return;
      list.innerHTML = recordsTable(data.records);
      status.textContent = search ? `${data.records.length} coincidencias activas` : `${data.total} registros · ${data.activos} activos · ${data.eliminados} marcados`;
      prev.disabled = search || offset === 0;
      next.disabled = search || offset + 25 >= data.total;
    } catch (error) { if (id === requestId && currentLoad === loadId) status.textContent = error.message; }
  }
  form.elements.table.addEventListener("change", () => { selected = form.elements.table.value; offset = 0; form.elements.key.value = ""; load(); });
  form.addEventListener("submit", event => { event.preventDefault(); load(true); });
  container.querySelector("#show-all").addEventListener("click", () => { offset = 0; load(); });
  prev.addEventListener("click", () => { offset = Math.max(0, offset - 25); load(); });
  next.addEventListener("click", () => { offset += 25; load(); });
  await load();
}

async function processing() {
  container.innerHTML = heading("Procesamiento", "INDEX organiza las búsquedas. PACK une los archivos y elimina los registros marcados. Dividir reparte los registros en archivos nuevos.") +
    `<div class="panel detail"><form id="operation-form" class="controls"><label>Tabla<select name="table">${options()}</select></label><label>Modo<select name="threads"><option value="0">Secuencial</option><option value="1">Paralelo · 1 trabajador</option><option value="2">Paralelo · 2 trabajadores</option></select></label><button class="primary" type="submit" name="action" value="index">Reconstruir INDEX</button><button class="primary" type="submit" name="action" value="pack">Unir y compactar con PACK</button><button class="primary" type="submit" name="action" value="split">Dividir archivos</button></form><p>Las consultas usan los archivos y el índice publicados por la última operación.</p><p id="operation-result" aria-live="polite"></p><div id="operation-files"></div></div>`;
  const form = container.querySelector("#operation-form"), result = container.querySelector("#operation-result");
  const files = container.querySelector("#operation-files");
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const parsed = operationSchema.safeParse({ table: form.elements.table.value, threads: Number(form.elements.threads.value) });
    if (!parsed.success) { result.textContent = "Parámetros inválidos."; return; }
    const buttons = [...form.querySelectorAll("button")];
    buttons.forEach(button => button.disabled = true);
    files.replaceChildren();
    result.textContent = "Procesando…";
    try {
      const data = await api(`/api/${event.submitter.value}`, parsed.data);
      if (Array.isArray(data.archivos)) {
        result.textContent = `${data.archivosAntes} → ${data.archivosDespues} archivos · ${data.eliminados} registros eliminados · ${bytes(data.bytesAntes - data.bytesDespues)} recuperados en la versión activa.`;
        files.innerHTML = recordsTable(data.archivos.map(file => ({ archivo: file.nombre, tamaño: bytes(file.bytes) })));
      } else {
        result.textContent = `Índice reconstruido para ${data.archivos} archivos · ${bytes(data.bytes)}.`;
      }
    } catch (error) { result.textContent = error.message; }
    finally { buttons.forEach(button => button.disabled = false); }
  });
}

async function performance() {
  container.innerHTML = heading("Rendimiento", "Mide INDEX y PACK sobre los archivos originales precargados.") +
    `<div class="panel detail"><form id="benchmark-form" class="controls"><label>Tabla<select name="table">${options()}</select></label><button class="primary" type="submit">Ejecutar medición</button></form><p>Un calentamiento y tres repeticiones por modo. PACK incluye la reconstrucción del índice.</p><p id="benchmark-status" aria-live="polite"></p><div id="benchmark-results"></div></div>`;
  const form = container.querySelector("#benchmark-form"), status = container.querySelector("#benchmark-status"), results = container.querySelector("#benchmark-results");
  function render(data) {
    if (!data) { status.textContent = "Todavía no hay mediciones en esta sesión."; return; }
    const first = data.rows[0];
    status.textContent = `${tables[first.tabla]} · ${first.archivos} archivos · ${bytes(Number(first.bytes))} · ${first.vcpu} procesadores disponibles para Java`;
    const rows = data.rows.filter(row => row.repeticion === "1").map(row => ({ operacion: row.operacion, volumen: row.volumen, modo: row.modo, hilos: row.hilos, mediana_segundos: row.mediana_segundos, speedup: row.speedup, eficiencia: row.eficiencia }));
    results.innerHTML = `<p class="note"><a href="/api/benchmark/report" download>Descargar reporte TSV</a></p>${recordsTable(rows)}`;
  }
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const parsed = benchmarkSchema.safeParse({ table: form.elements.table.value });
    if (!parsed.success) { status.textContent = "Selecciona una tabla válida."; return; }
    const button = form.querySelector("button"); button.disabled = true; status.textContent = "Midiendo…";
    try { render(await api("/api/benchmark", parsed.data)); }
    catch (error) { status.textContent = error.message; }
    finally { button.disabled = false; }
  });
  const id = requestId;
  const data = await api("/api/benchmark");
  if (id === requestId) render(data);
}

const views = { documentos: documents, resumen: overview, registros: records, procesamiento: processing, rendimiento: performance };
async function show(view) {
  requestId++;
  nav.forEach(button => button.toggleAttribute("aria-current", button.dataset.view === view));
  try { await views[view](); }
  catch (error) { container.innerHTML = heading("No se pudo cargar la vista", "Comprueba que el servidor y los archivos de datos estén disponibles.") + message(error.message); }
}
function readView() { const view = location.hash.slice(1); return Object.hasOwn(views, view) ? view : "documentos"; }
function navigate(view) { if (readView() !== view) history.pushState(null, "", `#${view}`); show(view); window.scrollTo(0, 0); }
nav.forEach(button => button.addEventListener("click", () => navigate(button.dataset.view)));
window.addEventListener("popstate", () => show(readView()));
show(readView());
