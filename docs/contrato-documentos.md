# Integración de documentos físicos

La vista **Documentos físicos** usa un catálogo provisional precargado. La muestra incluida tiene tres archivos; no representa una medición de escala. El INDEX y PACK del resto de la aplicación siguen trabajando con registros y no modifican este catálogo.

## Preparar y ejecutar

1. Compila la web y el servidor como indica el README principal.
2. Inicia el servidor desde la raíz y abre la aplicación. El catálogo `documentos/catalogo.tsv` se carga al iniciar.
3. Busca `DOC-001` y descarga el documento. `DOC-002` está marcado y no se puede descargar.

`APP_DOCUMENTS_DIR` permite elegir otra carpeta ya preparada, que debe contener `catalogo.tsv` y los archivos referenciados. El catálogo se carga una vez: para cambiarlo hay que reiniciar el servidor. La muestra se copia a la imagen Docker.

## Contrato para Jim

El adaptador provisional está en `src/lsdfs/Documentos.java`. Jim puede reemplazarlo por su índice persistente conservando las respuestas HTTP. El catálogo es un TSV UTF-8 sin cabecera obligatoria; las líneas con `#` son comentarios. Cada fila tiene seis columnas:

```text
ID<TAB>estado<TAB>tipo<TAB>ruta<TAB>inicio<TAB>longitud
```

| Campo | Reglas |
|---|---|
| ID | Único, hasta 64 caracteres ASCII: letras, números, guion o guion bajo. |
| estado | `activo` o `marcado`. Los marcados se listan, pero no se buscan ni descargan. |
| tipo | `original` o `contenedor`. |
| ruta | Ruta relativa a la carpeta del catálogo; debe resolver a un archivo dentro de ella. |
| inicio, longitud | Desplazamiento y tamaño en bytes. Un original debe tener inicio 0 y longitud igual a la del archivo. En un contenedor delimitan exactamente el documento. |

Para conectar PACK, publicar conjuntamente el índice y contenedores de la nueva versión, manteniendo disponibles los archivos mientras haya consultas. El adaptador actual no observa cambios en caliente ni ejecuta PACK sobre documentos; hay que integrar el mecanismo de publicación de Jim. La versión compactada debe excluir las entradas marcadas. La suma de longitudes es contenido lógico de documentos, no necesariamente el espacio físico ocupado por contenedores o índices.

## API

- `GET /api/documents?offset=0`: página de hasta 25 entradas, incluido `resumen` con `total`, `activos`, `marcados` y `bytes`.
- `GET /api/documents?id=DOC-001`: metadatos de un documento activo; 404 si no existe o está marcado.
- `GET /api/documents/download?id=DOC-001`: descarga los bytes exactos del archivo o rango del contenedor; 404 para marcados o inexistentes.

Los metadatos incluyen `id`, `marcado`, `tipo`, `ruta`, `inicio` y `longitud`. Antes y después de conectar PACK, comparar el SHA-256 de una descarga activa y comprobar que un documento marcado no esté disponible. Probar luego los volúmenes reales de archivos y anotar entorno y commit.
