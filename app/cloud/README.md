# Integración en la nube

## Ejecutar la aplicación localmente

Requiere Node.js, npm y JDK 17. Desde la raíz del repositorio:

```sh
npm install
npm run build:web
javac --release 17 -encoding UTF-8 -d out src/lsdfs/*.java
java -cp out lsdfs.Generador datos/conjunto todas 10 42 0.1
npm start
```

El generador escribe los cuatro TSV en `datos/conjunto/` y reemplaza los archivos existentes de ese conjunto: no ejecutes ese comando sobre datos que quieras conservar. Abre `http://127.0.0.1:3000` y detén el servidor con Ctrl+C. Si tienes varios JDK, configura `JAVA_HOME` con la ruta del JDK 17 antes de iniciar el servidor y usa su `javac` y `java` para compilar y generar datos.

## Funciones disponibles

- **Resumen:** lee los cuatro TSV y cuenta filas activas y marcadas.
- **Registros:** lista los datos en páginas de 25 filas; la búsqueda por DNI o código usa INDEX y devuelve únicamente filas activas. La búsqueda reconstruye un índice temporal en cada consulta: no se debe usar para medir rendimiento.
- **Procesamiento:** INDEX crea un archivo de índice; PACK crea una copia compactada y reconstruye su índice. Los archivos originales no se modifican y la aplicación sigue consultándolos. Las salidas están en `datos/salidas-web/`.
- **Rendimiento:** ejecuta el benchmark Java de Nicolás con INDEX, carga, búsqueda y PACK (incluida la reconstrucción del índice). Genera datos propios con semilla 42, 10 % de bajas, un calentamiento y tres repeticiones. Guarda un TSV único en `resultados/` e indica si había cambios sin confirmar. La pantalla conserva el último reporte mientras el servidor esté encendido.

La API acepta las tablas `empleados`, `planillas`, `asistencias` y `areas`. `GET /api/records?table=empleados&key=00000001` consulta INDEX; sin `key` lista una página. `GET /api/summary` devuelve los conteos. `POST /api/index` y `POST /api/pack` reciben JSON con `table` y `threads` (0, 1 o 2); `POST /api/benchmark` recibe `volume` entre 1 y 10000. `GET /api/benchmark` devuelve el último reporte de la sesión.

## Pruebas

Después de compilar también las pruebas Java, ejecuta las pruebas de integración de la API:

```sh
javac --release 17 -encoding UTF-8 -d out src/lsdfs/*.java tests/java/lsdfs/*.java
npm test
```

La prueba de integración verifica que PACK preserva el archivo original y que las búsquedas en el índice original y en el índice reconstruido devuelven las mismas filas activas.

Este servidor escucha solo en el equipo local. Falta decidir y preparar el despliegue. El contrato Python de `docs/contrato_modulos.md` describe JSONL, mientras esta integración usa el motor Java y TSV.
