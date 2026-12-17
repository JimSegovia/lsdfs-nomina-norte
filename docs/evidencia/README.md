# Evidencia de LSDFS Nómina Norte

## Documentos físicos en Render

La versión original tiene **1 000 000 de archivos de texto individuales** de 48 bytes cada uno. El Dockerfile ejecuta el generador dentro de la imagen y comprueba el conteo de los `.txt` antes de publicarla. Los documentos son sintéticos y se generan de forma reproducible. [Dockerfile](../../Dockerfile) · [Generador Java](../../src/lsdfs/EscalaDocumentos.java)

La [captura JSON de Render](render/verificacion-documentos.json) registra el contador, los 25 documentos del último lote, tres descargas desde lotes distintos con su SHA-256 y la respuesta HTTP 404 de un documento marcado. La fecha UTC y la versión activa están en la captura. [Demo](https://lsdfs-nomina-norte.onrender.com/#documentos)

## Mediciones de documentos físicos

Cada carpeta conserva los TSV originales de la corrida, el entorno y un JSON con el commit y el resultado de los pasos de pruebas y medición.

| Corrida | Volumen y formato | Evidencia |
|---|---|---|
| Medición de la carga de Render | 1 000 000 de archivos de texto de 48 bytes | [TSV](documentos/un-millon/documentos-render-1000000.tsv) · [Entorno](documentos/un-millon/entorno.txt) · [Verificaciones](documentos/un-millon/corrida.json) · [GitHub Actions](https://github.com/JimSegovia/lsdfs-nomina-norte/actions/runs/50128494704) |
| Verificación tras integrar el corpus de Render | 1 000, 10 000 y 100 000 binarios de tamaño variable | [Archivos](documentos/serie-verificacion-despliegue/) · [GitHub Actions](https://github.com/JimSegovia/lsdfs-nomina-norte/actions/runs/50084597323) |
| Repetición de la serie de integración | 1 000, 10 000 y 100 000 binarios de tamaño variable | [Archivos](documentos/serie-integracion/) · [GitHub Actions](https://github.com/JimSegovia/lsdfs-nomina-norte/actions/runs/50077852937) |
| Serie inicial de documentos físicos | 1 000, 10 000 y 100 000 binarios de tamaño variable | [Archivos](documentos/serie-inicial/) · [GitHub Actions](https://github.com/JimSegovia/lsdfs-nomina-norte/actions/runs/50077386523) |

En la corrida del millón, INDEX pasó de **2 446,587 ms** a **1 245,504 ms** con dos trabajadores. PACK + INDEX pasó de **5 842,630 ms** a **2 987,281 ms**. PACK produjo un contenedor con 900 000 comprobantes activos y conservó el mismo SHA-256 en las tres configuraciones. La prueba se hizo en GitHub Actions con el mismo conjunto sintético que genera la imagen de Render. [Método, resultados y comandos de reproducción](../contrato-documentos.md#medir-y-comprobar)

## Mediciones históricas de registros

Estas pruebas corresponden a versiones anteriores, con registros tabulares. Las cifras se conservan con los commits que las produjeron.

- GitHub Actions, 100 000 registros. [TSV](registros/mediciones-100000.tsv) · [Entorno](registros/entorno.txt) · [Corrida original](https://github.com/JimSegovia/lsdfs-nomina-norte/actions/runs/47012458074)
- Ensayo de Render, 1 000 registros. El TSV incluye el commit y la CPU observada. [TSV](registros/mediciones-render-1000.tsv)

## Avances en el repositorio

| Avance | Código y verificación |
|---|---|
| Motor Java y API web | [PR 6](https://github.com/JimSegovia/lsdfs-nomina-norte/pull/6) |
| Acceso directo a registros binarios por archivo y byte | [Commit 91cc8a1](https://github.com/JimSegovia/lsdfs-nomina-norte/commit/91cc8a1) |
| Agregado de la vista de documentos físicos | [PR 7](https://github.com/JimSegovia/lsdfs-nomina-norte/pull/7) |
| INDEX y PACK de documentos, publicación atómica y lectura de la versión activa | [PR 8](https://github.com/JimSegovia/lsdfs-nomina-norte/pull/8) · [Integración HTTP](../../tests/api.test.js) |
| Un millón de archivos físicos en la imagen y consulta por ID | [Commit 9e1bbf0](https://github.com/JimSegovia/lsdfs-nomina-norte/commit/9e1bbf0) |
| Medición reproducible del millón de comprobantes | [Commit 338a59b](https://github.com/JimSegovia/lsdfs-nomina-norte/commit/338a59b) · [Flujo de Actions](../../.github/workflows/medir-documentos.yml) |
