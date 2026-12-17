# Integración de documentos físicos

En Render, abre **Documentos físicos** y comprueba el contador de 1 000 000 de archivos individuales. Busca y descarga DOC-0999999. Su ruta es lote-999/DOC-0999999.txt. Busca DOC-1000000 para mostrar una entrada marcada. Tras ejecutar PACK, quedan 900 000 documentos activos en la versión compactada. Los originales se conservan en la imagen.

Para la muestra local de tres archivos, busca DOC-001 y DOC-002. Antes de PACK el segundo ya está marcado. Después, quedan dos filas activas y la segunda empieza en el byte 27 de compactado.bin. Las mediciones de documentos físicos usan conjuntos sintéticos independientes y las vistas de registros mantienen su propio conjunto y benchmark.

La construcción de la imagen escribe cada comprobante como un archivo UTF-8 independiente y comprueba el número de archivos antes de finalizar. El índice binario de escala guarda la cantidad y el tipo de almacenamiento. El ID determina directamente el lote y el nombre de archivo. El listado calcula las 25 entradas solicitadas. INDEX valida el inventario y PACK recorre los archivos activos para crear el contenedor. Después de PACK se calcula el desplazamiento de cada documento en el contenedor a partir de su ID y del tamaño fijo del comprobante.

## Almacenamiento y publicación

APP_DOCUMENTS_DIR elige la carpeta de origen. Su catálogo TSV UTF-8 usa estas columnas, separadas por tabulaciones. Las líneas que empiezan con # son comentarios.

| Campo | Reglas |
|---|---|
| ID | Único, de 1 a 64 caracteres ASCII. Admite letras, números, guion y guion bajo. |
| estado | activo o marcado. Los marcados se listan antes de PACK y devuelven 404 al buscar o descargar. |
| tipo | original o contenedor. |
| ruta | Ruta relativa al directorio del contenido. El archivo debe estar dentro de él. |
| inicio, longitud | Posición y cantidad de bytes. Un original empieza en 0 y ocupa todo el archivo. |

- **INDEX** valida los archivos y rangos catalogados, construye el mapa por ID y escribe un catálogo versionado. Los bytes del contenido se reutilizan.
- **PACK** copia solo los rangos activos a compactado.bin. Primero calcula el offset de cada documento. En paralelo cada hilo escribe en una región distinta del contenedor. Al final se reconstruye el catálogo con las nuevas ubicaciones.
- El servidor prepara cada versión en una carpeta independiente bajo APP_OUTPUT_DIR/documentos. Al terminar reemplaza de forma atómica el puntero activa y publica la vista en memoria. Una descarga captura su versión al empezar y lee el rango exacto con seek. Las consultas siguientes ven la versión publicada sin reiniciar. Al arrancar, el servidor recupera activa si existe.
- El directorio de origen queda intacto. Las versiones anteriores y los archivos que referencian quedan disponibles en disco. El ahorro reportado compara el contenido físico referenciado antes y después de PACK. No representa espacio liberado en todo el servidor. Para conservar las versiones al reemplazar el contenedor de despliegue, monta APP_OUTPUT_DIR en almacenamiento persistente.

## API

| Método y ruta | Resultado |
|---|---|
| GET /api/documents?offset=0 | Página de hasta 25 documentos, resumen y versión activa. |
| GET /api/documents?id=DOC-001 | Metadatos del documento activo. |
| GET /api/documents/download?id=DOC-001 | Bytes exactos del original o rango del contenedor. |
| POST /api/documents/index | Publica el índice de la versión actual. |
| POST /api/documents/pack | Publica el contenedor compactado y su índice. |

Los POST aceptan el cuerpo JSON {"threads":2}. El valor 0 ejecuta en secuencial y 1 o 2 eligen la cantidad de hilos trabajadores. Devuelven la versión, el resumen, el tamaño del índice, los bytes físicos referenciados antes y después y cuántas entradas se retiraron. Las lecturas incluyen la cabecera X-Document-Version. El resumen cuenta los bytes lógicos de cada entrada, incluso cuando varias apuntan al mismo archivo.

## Medir y comprobar

### Un millón de comprobantes del despliegue

La opción `render-1000000` del flujo [Medición de documentos físicos](../.github/workflows/medir-documentos.yml) genera el mismo millón de archivos de texto de 48 bytes que produce el Dockerfile. La corrida se ejecuta en GitHub Actions y usa el motor Java de la demo. Cada configuración hace un calentamiento y tres repeticiones. El cronómetro incluye la operación y la publicación de la versión. El conteo físico de entrada y la comprobación del SHA-256 del contenedor se efectúan fuera del intervalo medido.

| Operación | Secuencial | 1 hilo trabajador | 2 hilos trabajadores | Aceleración con 2 hilos |
|---|---:|---:|---:|---:|
| INDEX | 2 446,587 ms | 2 472,591 ms | 1 245,504 ms | 1,964× |
| PACK + INDEX | 5 842,630 ms | 5 824,815 ms | 2 987,281 ms | 1,956× |

**Corrida del 17 de diciembre de 2026.** Linux, Java 17.0.21.1, cuatro CPU lógicas, AMD EPYC 7763. El paso de medición verificó 1 000 000 de archivos individuales en disco. PACK dejó 900 000 documentos activos y excluyó 100 000 marcados. El contenido referenciado pasó de 48 000 000 a 43 200 000 bytes. [Corrida en Actions](https://github.com/JimSegovia/lsdfs-nomina-norte/actions/runs/50128494704) · [TSV archivado](evidencia/documentos/un-millon/documentos-render-1000000.tsv) · [Entorno](evidencia/documentos/un-millon/entorno.txt)

Los tres modos de PACK produjeron el mismo SHA-256, que coincide con la concatenación esperada de los documentos activos:

```text
b1f364d39193162296bafb7d4f3c03b291c0c47296ca6fe39087198bb0053337
```

Para reproducir la medición en GitHub:

```sh
gh workflow run medir-documentos.yml --ref main -f corpus=render-1000000
```

### Serie con binarios de tamaño variable

El flujo **Medición de documentos físicos** de GitHub Actions compila Java 17, ejecuta las pruebas HTTP y publica los TSV y el entorno como artefacto. Genera 1 000, 10 000 y 100 000 archivos binarios de 512 a 1 535 bytes con semilla 42 y marca uno de cada diez. Se registra la mediana de tres ejecuciones por modo después de un calentamiento. Cada ejecución parte de los mismos originales. El tiempo de PACK incluye la reconstrucción del catálogo y la publicación. Fuera del tiempo medido se comprueba el SHA-256 del contenedor contra la concatenación esperada.

Resultados reproducidos en Linux con Java 17 y 4 CPU lógicas. Los tiempos están en milisegundos. [TSV completos y entorno](https://github.com/JimSegovia/lsdfs-nomina-norte/actions/runs/50077386523)

| Archivos | INDEX secuencial | INDEX 2 hilos | PACK + INDEX secuencial | PACK + INDEX 2 hilos |
|---:|---:|---:|---:|---:|
| 1 000 | 16,507 | 9,660 | 7,427 | 9,322 |
| 10 000 | 86,247 | 49,348 | 54,134 | 35,650 |
| 100 000 | 874,406 | 514,378 | 614,958 | 356,109 |

Con 100 000 archivos, los tres modos de PACK dejaron 90 000 documentos activos y el mismo SHA-256. El contenido físico referenciado pasó de 102 379 024 a 92 148 283 bytes. Con 1 000 archivos, el modo secuencial fue más rápido que el de dos hilos en PACK.

Para repetir una corrida desde la raíz, usa una carpeta de salida nueva.

```sh
javac --release 17 -encoding UTF-8 -d out src/lsdfs/*.java tests/java/lsdfs/*.java
java -cp out lsdfs.MedirDocumentos datos/medicion-docs-10000 10000 "$(git rev-parse HEAD)"
```
