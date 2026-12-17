# LSDFS Nómina Norte

Prototipo académico de Recursos Humanos para comparar la indexación y la compactación secuenciales y paralelas. Usa datos sintéticos. La ejecución integrada está planteada para una máquina virtual en la nube.

## Un millón de documentos físicos

La imagen desplegada en Render contiene **1 000 000 de comprobantes sintéticos individuales**, organizados en 1 000 lotes. Cada archivo de texto ocupa 48 bytes. La construcción de la imagen los genera y comprueba el conteo en disco. La carpeta `documentos/` del repositorio incluye tres archivos para una prueba local. [Generador y verificación de la imagen](Dockerfile)

En **Documentos físicos**, cada ID lleva directamente a su archivo. Por ejemplo, `DOC-0999999` se descarga desde `lote-999/DOC-0999999.txt`. INDEX y PACK publican versiones en caliente. El despliegue inicia con 900 000 documentos activos y 100 000 marcados. [Demo](https://lsdfs-nomina-norte.onrender.com/#documentos) · [Últimos 25 documentos](https://lsdfs-nomina-norte.onrender.com/api/documents?offset=999975) · [Mediciones](docs/contrato-documentos.md#medir-y-comprobar)

Con el mismo millón de archivos, medido aparte en **GitHub Actions**, dos hilos dieron una aceleración de **1,96×** tanto para INDEX como para PACK + INDEX. [Resultados y reproducción](docs/contrato-documentos.md#un-millón-de-comprobantes-del-despliegue)

Los TSV originales, los entornos de ejecución, las verificaciones de Render y el historial de integración están reunidos en [Evidencia del proyecto](docs/evidencia/README.md).

## Estructura

| Ruta | Contenido |
|---|---|
| [`src/lsdfs/`](src/lsdfs/) | Almacenamiento binario, INDEX, PACK, generación y benchmark en Java 17 |
| [`app/`](app/) | Prototipo de compactación en Python sobre JSONL |
| [`app/cloud/`](app/cloud/) | API, coordinación de trabajos y despliegue |
| [`demo/`](demo/) | Interfaz web conectada a la API local. Consulta las [instrucciones de ejecución](app/cloud/README.md). |
| [`ejemplos/`](ejemplos/) | Muestra pequeña de registros JSONL sintéticos |
| [`tests/`](tests/) | Pruebas de los módulos |
| [`docs/`](docs/) | Contrato de datos y funciones |

Consulta la [guía de generación y mediciones en Java](docs/nicolas.md) para compilar, preparar datos y exportar resultados. El [contrato del prototipo Python](docs/contrato_modulos.md) describe el formato JSONL.

## Almacenamiento binario y carga precargada

La carpeta [`dataset/`](dataset/) contiene la carga sintética ya construida: por tabla, cuatro archivos físicos `segmento-N.bin` y un `indice.bin`. La imagen Docker la copia tal cual y el servidor la abre al iniciar. Las mediciones de registros trabajan con esa carga existente.

- **Registro:** `longitud (int, 4 bytes) · marca (1 byte: 0 activo, 1 baja) · campos separados por tabulación en UTF-8`. La longitud es variable.
- **Índice (`indice.bin`):** para cada archivo guarda su tamaño, la posición de cada registro y las claves activas ordenadas, cada una con su desplazamiento en bytes. Se carga una sola vez y se reutiliza mientras la versión no cambie.
- **Consulta (`GET /api/records?table=…&key=…`):** búsqueda binaria en memoria y `seek(offset)` sobre el archivo indicado. Devuelve `archivo` y `offsetBytes`. Las bajas no aparecen. El mismo offset puede repetirse en archivos distintos; el nombre del archivo los distingue.
- **PACK (`POST /api/pack`):** une todos los archivos de la tabla en `compactado.bin`, omite los registros marcados (eliminación física), reconstruye el índice y publica la versión de forma atómica (`activa`). Las consultas siguientes leen esa versión, que también se recupera al reiniciar el servidor. La carga original no se modifica.
- **INDEX** (`POST /api/index`) reconstruye el índice de la versión activa. **División** (`POST /api/split`) reparte cada archivo en dos. Ambas aceptan modo secuencial (`threads: 0`) o paralelo (1 o 2 trabajadores).
- **Benchmark (`POST /api/benchmark`, cuerpo `{"table": …}`):** mide INDEX y PACK sobre la carga existente, con un calentamiento y tres repeticiones.

Cifras de la carga incluida (empleados): 4 archivos, 100 000 registros, 3 529 940 bytes, 9 947 bajas. Tras PACK: 1 archivo, 90 053 registros, 3 178 814 bytes.

### Regenerar la carga (opcional, fuera de la demo; produce archivos idénticos byte a byte)

```sh
java -cp out lsdfs.Generador datos/conjunto todas 100000 42 0.1
java -cp out lsdfs.RepositorioBinario datos/conjunto dataset
```

### Compilar y probar

```sh
javac --release 17 -encoding UTF-8 -Xlint:all -d out src/lsdfs/*.java tests/java/lsdfs/*.java
for t in Indexacion Generador Benchmark Compactacion; do java -cp out lsdfs.${t}Prueba; done
npm run build:web && npm test   # integración HTTP: búsqueda, PACK, división, reinicio
```

Límites: el índice vive completo en memoria, el servidor admite una operación de escritura a la vez y los desplazamientos se leen por `RandomAccessFile` sin caché de registros.
