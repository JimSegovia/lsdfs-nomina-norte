"use strict";

const datasets = {
  empleados: {
    label: "Empleados", key: "DNI", columns: ["DNI", "Nombre", "Área", "Edad"],
    rows: [
      ["00000001", "Lucía Reyes", "Administración", 35, false],
      ["00000002", "José Vargas", "Tecnología", 28, true],
      ["00000003", "Ana Paredes", "Operaciones", 35, false],
      ["00000004", "Mateo Salas", "Operaciones", 31, false],
      ["00000005", "Camila Torres", "Tecnología", 26, false],
      ["00000006", "Valeria Ríos", "Administración", 42, false],
      ["00000007", "Gabriel Soto", "Operaciones", 33, false],
      ["00000008", "Sofía Luna", "Tecnología", 29, true],
    ],
  },
  planillas: {
    label: "Planillas", key: "DNI", columns: ["DNI", "Mes", "Sueldo"],
    rows: [
      ["00000001", "2026-10", "S/ 3 200,00", false],
      ["00000003", "2026-10", "S/ 3 450,00", false],
      ["00000005", "2026-10", "S/ 4 100,00", false],
      ["00000007", "2026-10", "S/ 3 050,00", true],
    ],
  },
  asistencias: {
    label: "Asistencias", key: "DNI", columns: ["DNI", "Fecha", "Entrada", "Salida"],
    rows: [
      ["00000001", "2026-10-28", "08:02", "17:04", false],
      ["00000003", "2026-10-28", "07:56", "17:00", false],
      ["00000005", "2026-10-28", "08:07", "17:12", false],
      ["00000006", "2026-10-28", "08:00", "17:00", false],
      ["00000007", "2026-10-28", "08:00", "17:05", true],
    ],
  },
  areas: {
    label: "Áreas", key: "código", columns: ["Código", "Nombre", "Responsable"],
    rows: [
      ["A01", "Administración", "Lucía Reyes", false],
      ["A02", "Tecnología", "Camila Torres", false],
      ["A03", "Operaciones", "Ana Paredes", false],
    ],
  },
};

const container = document.querySelector("#vista");
const nav = Array.from(document.querySelectorAll("[data-view]"));
let selectedDataset = "empleados";

function totals(rows) {
  const marked = rows.filter((row) => row.at(-1)).length;
  return { total: rows.length, active: rows.length - marked, marked };
}

function heading(title, description) {
  return `<div class="intro"><h1 id="titulo">${title}</h1><p>${description}</p></div>`;
}

function cards(items) {
  return `<div class="cards">${items.map(([label, value]) =>
    `<div class="card">${label}<strong>${value}</strong></div>`).join("")}</div>`;
}

function table(columns, rows, label) {
  const header = columns.map((column) => `<th scope="col">${column}</th>`);
  const body = rows.map((row) => `<tr>${row.map((cell) => `<td>${cell}</td>`).join("")}</tr>`);
  return `<div class="scroll"><table aria-label="${label}"><thead><tr>${header.join("")}</tr></thead><tbody>${body.join("")}</tbody></table></div>`;
}

function overview() {
  const combined = totals(Object.values(datasets).flatMap((dataset) => dataset.rows));
  const percent = Math.round(combined.active / combined.total * 100);
  const collections = Object.entries(datasets).map(([key, dataset]) => {
    const stats = totals(dataset.rows);
    return `<button class="collection" type="button" data-dataset="${key}">
      <span class="collection-top"><strong>${dataset.label}</strong><span class="collection-arrow" aria-hidden="true">↗</span></span>
      <span class="collection-count">${stats.total} registros</span>
      <span class="collection-meta">${stats.active} ${stats.active === 1 ? "activo" : "activos"} · ${stats.marked} ${stats.marked === 1 ? "marcado" : "marcados"}</span>
    </button>`;
  }).join("");
  container.innerHTML = `<div class="hero">
    <div class="hero-copy">
      <p class="hero-label">RECURSOS HUMANOS</p>
      <h1 id="titulo">Resumen del<br class="desktop-break"> repositorio</h1>
      <p>Consulta los registros y revisa el estado de los archivos de Recursos Humanos.</p>
      <button class="primary" type="button" data-dataset="empleados">Explorar registros <span aria-hidden="true">↗</span></button>
    </div>
    <div class="hero-report">
      <p class="report-label">Estado de los registros</p>
      <div class="report-total">${combined.total}<span> registros en total</span></div>
      <div class="status-track" style="--active-share: ${percent}%" aria-hidden="true"><span></span></div>
      <div class="legend"><span><i></i>${combined.active} activos</span><span><i></i>${combined.marked} marcados</span></div>
    </div>
  </div>
  <div class="section-heading"><h2>Archivos disponibles</h2><span>${Object.keys(datasets).length} archivos</span></div>
  <div class="collections">${collections}</div>`;
  container.querySelectorAll("[data-dataset]").forEach((button) => {
    button.addEventListener("click", () => {
      selectedDataset = button.dataset.dataset;
      navigate("registros");
    });
  });
}

function records() {
  const dataset = datasets[selectedDataset];
  const options = Object.entries(datasets).map(([key, entry]) =>
    `<option value="${key}" ${key === selectedDataset ? "selected" : ""}>${entry.label}</option>`).join("");
  const stats = totals(dataset.rows);
  container.innerHTML = heading("Registros", "Explora los datos de muestra o busca un registro por su identificador.") +
    cards([["Total", stats.total], ["Activos", stats.active], ["Marcados", stats.marked]]) +
    `<div class="panel">
      <div class="controls">
        <label>Archivo<select id="archivo">${options}</select></label>
        <label>Buscar por ${dataset.key}<input id="busqueda" type="search" placeholder="Introduce un identificador"></label>
      </div>
      <div id="resultados" aria-live="polite"></div>
    </div>`;
  const filter = container.querySelector("#busqueda");
  const results = container.querySelector("#resultados");

  function update() {
    const query = filter.value.trim().toLowerCase();
    const rows = dataset.rows.filter((row) => row[0].toLowerCase().includes(query));
    results.innerHTML = rows.length ? table([...dataset.columns, "Estado"], rows.map((row) =>
      [...row.slice(0, -1), row.at(-1) ? '<span class="chip warn">Marcado</span>' :
        '<span class="chip">Activo</span>']), dataset.label) :
      '<p class="empty">No hay registros que coincidan con la búsqueda.</p>';
    results.insertAdjacentHTML("beforeend", `<p class="result-count">${rows.length} de ${stats.total} registros</p>`);
  }

  container.querySelector("#archivo").addEventListener("change", (event) => {
    selectedDataset = event.target.value;
    records();
    container.querySelector("#archivo").focus();
  });
  filter.addEventListener("input", update);
  update();
}

function processing() {
  container.innerHTML = heading("Procesamiento", "Ejemplo del flujo de indexación y compactación para el archivo Empleados.") +
    `<div class="split">
      <article class="panel detail"><h2>INDEX()</h2><p>Construye un índice ordenado con los DNI de los registros activos y sus posiciones en el archivo.</p>
        <dl><div><dt>Campo</dt><dd>DNI</dd></div><div><dt>Registros indexados</dt><dd>6</dd></div></dl></article>
      <article class="panel detail"><h2>PACK()</h2><p>Elimina físicamente las filas marcadas y reconstruye el índice con las posiciones nuevas.</p>
        <dl><div><dt>Registros antes</dt><dd>8</dd></div><div><dt>Registros después</dt><dd>6</dd></div>
        <div><dt>Registros eliminados</dt><dd>2</dd></div></dl></article>
    </div><p class="note">La ejecución real y el cálculo del espacio recuperado se realizan en el servidor.</p>`;
}

function performance() {
  const rows = [
    ["INDEX()", "Secuencial", 1, "8,00 s", "1,00×"],
    ["INDEX()", "Paralelo", 2, "5,10 s", "1,57×"],
    ["PACK()", "Secuencial", 1, "4,00 s", "1,00×"],
    ["PACK()", "Paralelo", 2, "3,20 s", "1,25×"],
  ];
  const comparison = [
    ["INDEX()", 8, 5.1],
    ["PACK()", 4, 3.2],
  ];
  container.innerHTML = heading("Rendimiento", "Tiempos ilustrativos de una comparación con 100 000 registros.") +
    `<div class="panel comparison"><div class="panel-head"><h2>Mediana de ejecución</h2></div>
      <div class="comparison-grid">${comparison.map(([operation, sequential, parallel]) => `<div class="benchmark">
        <h3>${operation}</h3>
        <div class="benchmark-row"><span>Secuencial</span><div class="benchmark-track"><i style="--size:${sequential / 8 * 100}%"></i></div><strong>${sequential.toLocaleString("es")} s</strong></div>
        <div class="benchmark-row parallel"><span>Paralelo</span><div class="benchmark-track"><i style="--size:${parallel / 8 * 100}%"></i></div><strong>${parallel.toLocaleString("es")} s</strong></div>
      </div>`).join("")}</div></div>
    <div class="panel"><div class="panel-head"><h2>Detalle de las corridas</h2></div>
      ${table(["Operación", "Modo", "Procesos", "Mediana", "Speedup"], rows, "Mediciones ilustrativas")}</div>
      <p class="note">Estas cifras simulan la vista del reporte. El informe final usará las mediciones de la VM.</p>`;
}

const views = { resumen: overview, registros: records, procesamiento: processing, rendimiento: performance };

function show(view) {
  nav.forEach((button) => {
    if (button.dataset.view === view) button.setAttribute("aria-current", "page");
    else button.removeAttribute("aria-current");
  });
  views[view]();
}

function readView() {
  const view = location.hash.slice(1);
  return Object.hasOwn(views, view) ? view : "resumen";
}

function navigate(view) {
  if (readView() !== view) history.pushState(null, "", `#${view}`);
  show(view);
  const title = container.querySelector("h1");
  title.tabIndex = -1;
  title.focus({ preventScroll: true });
  window.scrollTo(0, 0);
}

nav.forEach((button) => button.addEventListener("click", () => navigate(button.dataset.view)));
window.addEventListener("popstate", () => show(readView()));
show(readView());
