# LSDFS Nómina Norte

Prototipo académico de Recursos Humanos para comparar la indexación y la compactación secuenciales y paralelas. Usa datos sintéticos. La ejecución integrada está planteada para una máquina virtual en la nube.

## Estructura

| Ruta | Contenido |
|---|---|
| [`app/`](app/) | Módulos Python de indexación, compactación, generación y mediciones |
| [`app/cloud/`](app/cloud/) | API, coordinación de trabajos y despliegue |
| [`demo/`](demo/) | Maqueta web navegable. Abrir `index.html` en el navegador. |
| [`ejemplos/`](ejemplos/) | Muestra pequeña de registros JSONL sintéticos |
| [`tests/`](tests/) | Pruebas de los módulos |
| [`docs/`](docs/) | Contrato de datos y funciones |
