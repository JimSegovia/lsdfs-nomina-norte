# LSDFS Nómina Norte

Prototipo académico de Recursos Humanos para comparar la indexación y la compactación secuenciales y paralelas. Usa datos sintéticos. La ejecución integrada está planteada para una máquina virtual en la nube.

## Estructura

| Ruta | Contenido |
|---|---|
| [`src/lsdfs/`](src/lsdfs/) | Indexación, generación y benchmark en Java 17 sobre TSV UTF-8 |
| [`app/`](app/) | Prototipo de compactación en Python sobre JSONL |
| [`app/cloud/`](app/cloud/) | API, coordinación de trabajos y despliegue |
| [`demo/`](demo/) | Interfaz web conectada a la API local. Consulta las [instrucciones de ejecución](app/cloud/README.md). |
| [`ejemplos/`](ejemplos/) | Muestra pequeña de registros JSONL sintéticos |
| [`tests/`](tests/) | Pruebas de los módulos |
| [`docs/`](docs/) | Contrato de datos y funciones |

Consulta la [guía de generación y mediciones en Java](docs/nicolas.md) para compilar, preparar datos y exportar resultados. El [contrato del prototipo Python](docs/contrato_modulos.md) describe el formato JSONL.
