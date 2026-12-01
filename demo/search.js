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
    `<div class="section-heading"><h2>Archivos disponibles</h2></div><div class="collections">${Object.entries(data).map(([key, stats]) => `<button class="collection" data-open-table="${key}"><strong>${tables[key]}</strong><span class="collection-count">${stats.total} registros</span><span class="collection-meta">${stats.activos} activos · ${stats.eliminados} marcados</span></button>`).join("")}</div>`;
  container.querySelectorAll("[data-open-table]").forEach(button => button.addEventListener("click", () => { selected = button.dataset.openTable; offset = 0; navigate("registros"); }));
}

async function records() {
  container.innerHTML = heading("Registros", "Explora los archivos y busca por DNI o código exacto mediante INDEX.") +
    `<div class="panel"><form id="search-form" class="controls"><label>Archivo<select name="table">${options()}</select></label><label>Identificador exacto<input name="key" inputmode="numeric" maxlength="64" placeholder="DNI o código"></label><button class="primary" type="submit">Buscar con INDEX</button><button class="primary" type="button" id="show-all">Ver todos</button></form><div id="record-status" aria-live="polite"></div><div id="record-list"></div><div class="controls"><button type="button" id="prev">Anterior</button><button type="button" id="next">Siguiente</button></div></div>`;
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
  container.innerHTML = heading("Procesamiento", "Construye un índice o compacta una copia y reconstruye su índice.") +
    `<div class="panel detail"><form id="operation-form" class="controls"><label>Archivo<select name="table">${options()}</select></label><label>Modo<select name="threads"><option value="0">Secuencial</option><option value="1">Paralelo · 1 trabajador</option><option value="2">Paralelo · 2 trabajadores</option></select></label><button class="primary" type="submit" name="action" value="index">Construir INDEX</button><button class="primary" type="submit" name="action" value="pack">Ejecutar PACK + INDEX</button></form><p>PACK crea archivos nuevos; el archivo original no se modifica.</p><p id="operation-result" aria-live="polite"></p></div>`;
  const form = container.querySelector("#operation-form"), result = container.querySelector("#operation-result");
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const parsed = operationSchema.safeParse({ table: form.elements.table.value, threads: Number(form.elements.threads.value) });
    if (!parsed.success) { result.textContent = "Parámetros inválidos."; return; }
    const buttons = [...form.querySelectorAll("button")];
    buttons.forEach(button => button.disabled = true);
    result.textContent = "Procesando…";
    try {
      const data = await api(`/api/${event.submitter.value}`, parsed.data);
      result.textContent = data.compactado ? `Compactado: ${data.compactado}. Índice: ${data.indice}. Activos: ${data.activos}; eliminados: ${data.eliminados}; bytes recuperados: ${data.bytesAntes - data.bytesDespues}.` : `Índice creado: ${data.indice} (${data.bytes} bytes).`;
    } catch (error) { result.textContent = error.message; }
    finally { buttons.forEach(button => button.disabled = false); }
  });
}

async function performance() {
  container.innerHTML = heading("Rendimiento", "Ejecuta una medición local de INDEX, búsqueda y PACK con datos generados.") +
    `<div class="panel detail"><form id="benchmark-form" class="controls"><label>Registros<input type="number" name="volume" min="1" max="10000" value="1000" required></label><button class="primary" type="submit">Ejecutar medición</button></form><p>Prueba local: semilla 42, 10 % de bajas y tres repeticiones. PACK incluye la reconstrucción del índice.</p><p id="benchmark-status" aria-live="polite"></p><div id="benchmark-results"></div></div>`;
  const form = container.querySelector("#benchmark-form"), status = container.querySelector("#benchmark-status"), results = container.querySelector("#benchmark-results");
  function render(data) {
    if (!data) { status.textContent = "Todavía no hay mediciones en esta sesión."; return; }
    status.textContent = `Reporte: ${data.report} · commit base: ${data.commit}${data.dirty ? " · árbol con cambios sin confirmar" : ""}`;
    const rows = data.rows.filter(row => row.repeticion === "1").map(row => ({ operacion: row.operacion, volumen: row.volumen, modo: row.modo, hilos: row.hilos, mediana_segundos: row.mediana_segundos, speedup: row.speedup, eficiencia: row.eficiencia }));
    results.innerHTML = `<p class="note"><a href="/api/benchmark/report" download>Descargar reporte TSV</a></p>${recordsTable(rows)}`;
  }
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const parsed = benchmarkSchema.safeParse({ volume: Number(form.elements.volume.value) });
    if (!parsed.success) { status.textContent = "El volumen debe estar entre 1 y 10 000."; return; }
    const button = form.querySelector("button"); button.disabled = true; status.textContent = "Midiendo…";
    try { render(await api("/api/benchmark", parsed.data)); }
    catch (error) { status.textContent = error.message; }
    finally { button.disabled = false; }
  });
  const id = requestId;
  const data = await api("/api/benchmark");
  if (id === requestId) render(data);
}

const views = { resumen: overview, registros: records, procesamiento: processing, rendimiento: performance };
async function show(view) {
  requestId++;
  nav.forEach(button => button.toggleAttribute("aria-current", button.dataset.view === view));
  try { await views[view](); }
  catch (error) { container.innerHTML = heading("No se pudo cargar la vista", "Comprueba que el servidor y los archivos de datos estén disponibles.") + message(error.message); }
}
function readView() { const view = location.hash.slice(1); return Object.hasOwn(views, view) ? view : "resumen"; }
function navigate(view) { if (readView() !== view) history.pushState(null, "", `#${view}`); show(view); window.scrollTo(0, 0); }
nav.forEach(button => button.addEventListener("click", () => navigate(button.dataset.view)));
window.addEventListener("popstate", () => show(readView()));
show(readView());
