# Integración en la nube

## Ejecutar la aplicación localmente

Requiere Node.js y npm para compilar la web, y JDK 17 para compilar y ejecutar el servidor. El backend no necesita Node.js. Desde la raíz del repositorio, en PowerShell:

```sh
npm install
npm run build:web
javac --release 17 -encoding UTF-8 -d out src/lsdfs/*.java
java -cp out lsdfs.Generador datos/conjunto todas 10 42 0.1
$env:APP_COMMIT = (git rev-parse HEAD)
java -cp out lsdfs.ServidorWeb
```

El generador escribe los cuatro TSV en `datos/conjunto/` y reemplaza los archivos existentes de ese conjunto: no ejecutes ese comando sobre datos que quieras conservar. Abre `http://127.0.0.1:3000` y detén el servidor con Ctrl+C. Si tienes varios JDK, usa `javac` y `java` del JDK 17. En Linux, establece el commit con `export APP_COMMIT="$(git rev-parse HEAD)"` antes de ejecutar el servidor. Para mediciones reproducibles, compila con el árbol limpio; el hash local por sí solo no demuestra que no existan cambios.

## Funciones disponibles

- **Resumen:** lee los cuatro TSV y cuenta filas activas y marcadas.
- **Registros:** lista los datos en páginas de 25 filas; la búsqueda por DNI o código usa INDEX y devuelve únicamente filas activas. La búsqueda reconstruye un índice temporal en cada consulta: no se debe usar para medir rendimiento.
- **Procesamiento:** INDEX crea un archivo de índice; PACK crea una copia compactada y reconstruye su índice. Los archivos originales no se modifican y la aplicación sigue consultándolos. Las salidas están en `datos/salidas-web/`.
- **Rendimiento:** ejecuta el benchmark Java de Nicolás con INDEX, carga, búsqueda y PACK (incluida la reconstrucción del índice). Genera datos propios con semilla 42, 10 % de bajas, un calentamiento y tres repeticiones. Guarda un TSV único en `resultados/`. La pantalla conserva el último reporte mientras el servidor esté encendido y permite descargarlo.

La API Java acepta las tablas `empleados`, `planillas`, `asistencias` y `areas`. `GET /api/records?table=empleados&key=00000001` consulta INDEX; sin `key` lista una página. `GET /api/summary` devuelve los conteos. `POST /api/index` y `POST /api/pack` reciben JSON con `table` y `threads` (0, 1 o 2); `POST /api/benchmark` recibe `volume` entre 1 y 10000. `GET /api/benchmark` devuelve el último reporte de la sesión.

## Pruebas

Después de compilar también las pruebas Java, ejecuta las pruebas de integración de la API:

```sh
javac --release 17 -encoding UTF-8 -d out src/lsdfs/*.java tests/java/lsdfs/*.java
npm test
```

La prueba de integración verifica que PACK preserva el archivo original y que las búsquedas en el índice original y en el índice reconstruido devuelven las mismas filas activas.

## Publicar en Render

Render construye la imagen desde el `Dockerfile` del repositorio; no es necesario instalar Docker en la computadora. Node se usa solo durante la construcción de la web; la imagen final inicia y ejecuta exclusivamente Java 17. Antes de empezar, sube los cambios de esta rama a GitHub.

1. Crea una cuenta en [Render](https://render.com/) e inicia sesión. Vincula la cuenta de GitHub y permite acceso al repositorio `lsdfs-nomina-norte`.
2. En el panel de Render, selecciona **New → Web Service** y conecta ese repositorio.
3. Selecciona la rama que contiene estos cambios. Configura **Language: Docker** y el plan **Free**. Deja el Dockerfile predeterminado en la raíz.
4. Crea el servicio y espera a que finalice la construcción. Render asignará una dirección `https://…onrender.com`.
5. Abre la URL y comprueba Resumen, Registros, Procesamiento y Rendimiento. Tras medir, pulsa **Descargar reporte TSV** y guárdalo antes de que la instancia se suspenda.

El contenedor genera un conjunto sintético de 100 registros por tabla principal durante la construcción. El plan Free puede suspenderse por inactividad y pierde las salidas y los reportes locales cuando se detiene o reinicia; los datos de muestra incluidos en la imagen se restauran. Las mediciones dependen de los recursos disponibles en Render y no sustituyen una corrida controlada. La API no tiene autenticación: usa únicamente datos sintéticos y comparte la URL para la demostración. Los límites y costos pueden cambiar; revisa el plan antes de crearlo.

La aplicación escucha en `127.0.0.1` por defecto y en `0.0.0.0` dentro del contenedor. Render establece `PORT`, `RENDER_EXTERNAL_URL` y `RENDER_GIT_COMMIT`; el último se registra en el reporte. El contrato Python de `docs/contrato_modulos.md` describe JSONL, mientras esta integración usa el motor Java y TSV.
