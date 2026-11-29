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

## Primer paso para Nicolás

Desde la raíz del repositorio, crea tu rama:

```sh
git switch -c nicolas/mediciones
```

Crea `app/generate.py` para el generador y `app/benchmark.py` para las mediciones. Usa las firmas del [contrato compartido](docs/contrato_modulos.md) y toma [empleados.jsonl](ejemplos/empleados.jsonl) como referencia para el primer archivo. Puedes probar el benchmark con funciones simuladas, pasando `ejecutar_index` y `ejecutar_pack` como parámetros.

Agrega las pruebas en `tests/` y guarda las salidas de trabajo en `datos/` y `resultados/`. Git ignora esos dos directorios para mantener ligeros los cambios. Cuando esté listo, sube la rama y abre un *pull request* a `main`.
