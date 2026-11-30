# Datos y mediciones LSDFS en Java

Ejecuta los comandos desde la raíz del repositorio con `java` y `javac` del mismo JDK 17. En PowerShell, si hay varias versiones instaladas, usa los ejecutables de la carpeta `bin` del JDK 17.

```sh
javac --release 17 -encoding UTF-8 -Xlint:all -d out src/lsdfs/*.java tests/java/lsdfs/*.java
java -cp out lsdfs.IndexacionPrueba
java -cp out lsdfs.GeneradorPrueba
java -cp out lsdfs.BenchmarkPrueba
```

Cada prueba imprime su nombre seguido de `OK`.

## Generar los datos

```sh
java -cp out lsdfs.Generador datos/muestra-a.tsv empleados 10 42 0.1
java -cp out lsdfs.Generador datos/muestra-b.tsv empleados 10 42 0.1
git diff --no-index -- datos/muestra-a.tsv datos/muestra-b.tsv
java -cp out lsdfs.Generador datos/conjunto todas 1000 42 0.1
```

La comparación de las dos muestras debe terminar sin diferencias. Los argumentos indican destino, tabla, cantidad, semilla y probabilidad de marcar cada fila. Las tablas disponibles son `empleados`, `areas`, `planillas` y `asistencias`. `todas` genera las cuatro áreas del catálogo y, para cada DNI, una fila en Empleados, Planillas y Asistencias. `empleados.area` contiene un código de `areas.codigo`. Los archivos son TSV UTF-8 sin cabecera y con LF. Las marcas se sortean por fila, por lo que el conteo exacto de bajas depende de la semilla.

## Ejecutar la medición

Ejecuta una corrida a la vez en la VM, con el reporte en el volumen de datos. Guarda la versión del JDK y los recursos de la VM junto al reporte. Los datos se generan una vez por volumen y los archivos temporales se crean junto al TSV final y se limpian después de usarlos.

```sh
java -cp out lsdfs.Benchmark resultados/mediciones-1000.tsv $(git rev-parse HEAD) 42 0.1 1000
```

Si hay capacidad, repite con `100000`, `500000` y `1000000` como volúmenes en orden ascendente. Puedes pasarlos en una sola ejecución o usar un reporte por volumen para conservar los resultados completados por separado. Mide con el árbol de trabajo limpio y recompila al cambiar de commit. En PowerShell, `$(git rev-parse HEAD)` también obtiene el hash que se pasa al comando.

- `INDEX` mide construcción y escritura del índice de DNI con `hilos=0`, `1` y `2`. El TSV registra el modo y cuenta el secuencial como un hilo de ejecución.
- `CARGA_INDICE` mide `Indexacion.cargar`. `BUSQUEDA` mide un lote de hasta 100 consultas con el índice ya cargado. Los DNI del lote se eligen con `1 + piso(i * volumen / consultas)` para `i` desde cero. Un DNI marcado no produce coincidencias. La columna `segundos` registra el tiempo total del lote.
- Hay un calentamiento por configuración y tres repeticiones exportadas. Los tres modos de INDEX y PACK rotan su orden en las repeticiones medidas. La mediana es el segundo de los tres tiempos ordenados. El speedup divide la mediana secuencial por la mediana de esa configuración y la eficiencia divide el speedup por los hilos reportados. Carga y búsqueda son secuenciales y sus columnas de comparación quedan vacías.
- El reporte incluye volumen, semilla, proporción de bajas, commit completo y `vcpu_observadas`, obtenidas con `Runtime.getRuntime().availableProcessors()`. Cada fila conserva el tiempo de la repetición y repite las métricas de su configuración.

## Incluir PACK en la VM

Cuando `Compactacion.java` esté integrada, el coordinador puede pasar el método de Joshua a `Benchmark.ejecutar`. El mismo llamado se puede probar en `jshell --class-path out` desde la raíz del repositorio, usando el hash completo devuelto por `git rev-parse HEAD`.

```java
lsdfs.Benchmark.ejecutar(java.nio.file.Path.of("resultados/mediciones-completas.tsv"),
        new int[] {1_000}, 42L, 0.1, "HASH_COMPLETO_DEL_COMMIT", lsdfs.Compactacion::compactar);
```

Cada calentamiento y repetición usa un destino nuevo para PACK. El cronómetro incluye la compactación y la reconstrucción del índice de DNI con el mismo modo. `bytes_recuperados` es la diferencia entre el tamaño del TSV original y el compactado. El comando `java -cp out lsdfs.Benchmark` usa el módulo de INDEX integrado. La compactación de `app/packing.py` corresponde al prototipo JSONL.
