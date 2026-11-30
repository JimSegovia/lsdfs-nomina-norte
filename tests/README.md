# Pruebas de los módulos

Ubica aquí las pruebas de indexación, compactación, generación y mediciones. La [muestra compartida](../ejemplos/empleados.jsonl) incluye una edad repetida, caracteres UTF-8 y un registro marcado para eliminación. Usa destinos temporales para las salidas de cada prueba.

## INDEX en Java 17

Desde la raíz del repositorio, con JDK 17:

```sh
javac --release 17 -encoding UTF-8 -Xlint:all -d out src/lsdfs/Indexacion.java tests/java/lsdfs/IndexacionPrueba.java
java -cp out lsdfs.IndexacionPrueba
```

La salida esperada es `IndexacionPrueba: OK`. La prueba crea su propia muestra TSV y comprueba que los tres modos generen el mismo índice. La consulta por edad 35 devuelve Ana y Lucía. Sus offsets son 0 y 62 en la muestra original, y 0 y 30 al reconstruir el índice sobre una muestra equivalente a la salida de PACK.

Para medir búsquedas sin incluir la carga del índice, usa `Indexacion.cargar(indice, campo)` antes de iniciar la medición y mide `Indexacion.buscar(origen, indiceCargado, clave)`. Usa el TSV de la misma versión que el índice cargado y vuelve a cargar el índice después de PACK.

## Generación y benchmark en Java 17

```sh
javac --release 17 -encoding UTF-8 -Xlint:all -d out src/lsdfs/*.java tests/java/lsdfs/*.java
java -cp out lsdfs.GeneradorPrueba
java -cp out lsdfs.BenchmarkPrueba
```

Las pruebas confirman la reproducción byte por byte, las referencias entre las cuatro tablas y las métricas del TSV. La prueba de PACK usa un compactador simulado y comprueba la reconstrucción del índice con el módulo Java de Diego. Consulta los [comandos de ejecución](../docs/nicolas.md) para obtener un reporte.
