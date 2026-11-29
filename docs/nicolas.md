# Generación y mediciones LSDFS

Ejecutar desde la raíz del proyecto con Python 3.10 o superior. La versión de Faker está fijada para que las pruebas y la VM usen el mismo generador de nombres.

```sh
python -m pip install -r requirements-nicolas.txt
python -B -m unittest discover -s tests -p "test_nicolas_*.py" -v
```

Las pruebas usan un directorio temporal y simulan las funciones de Diego y Joshua. Comprueban la generación, las firmas de integración y el cálculo de tiempos y métricas.

## Generar una muestra

```sh
python -m app.generate salida/empleados.jsonl --tabla empleados --cantidad 1000 --semilla 42 --bajas 0.1
python -m app.generate salida/conjunto --tabla todas --cantidad 1000 --semilla 42 --bajas 0.1
```

El primer comando produce 1 000 empleados, con 900 activos y 100 marcados. El segundo escribe cuatro áreas, 1 000 empleados y una fila por DNI en Planillas y Asistencias. La cantidad de bajas de cada archivo es el producto de su cantidad de registros y la proporción de bajas, redondeado hacia abajo. Ambos comandos muestran la configuración y los conteos. Los archivos se escriben en UTF-8, con LF. Usar rutas nuevas para las muestras y mantener las salidas grandes fuera de Git.

## Ejecutar en la VM

Cuando estén integrados `app/indexing.py` y `app/packing.py`, identificar el commit ejecutado con `git rev-parse HEAD` y reemplazar `HASH_DEL_COMMIT` con ese valor. Ejecutar primero con 1 000 registros, sin trabajos simultáneos de escritura o medición.

```sh
python -m app.benchmark --commit HASH_DEL_COMMIT --salida salida/benchmark-1000.csv --tamanos 1000 --semilla 42 --bajas 0.1
```

Si la VM tiene capacidad, medir después con `--tamanos 100000 500000 1000000` y otra ruta de salida. Si hace falta omitir un tamaño, indicar el motivo con `--condiciones "motivo"`. Se puede usar `--directorio-temporal` para apuntar a un directorio de trabajo existente en el volumen de la VM. Los archivos temporales de la medición se eliminan al terminar.

Cada tamaño usa el mismo archivo de entrada en las tres repeticiones de cada modo. INDEX mide la construcción y escritura del índice. PACK mide la compactación y la reconstrucción del índice con el mismo modo y número de procesos, y crea un destino nuevo en cada repetición. El CSV incluye los segundos crudos y la mediana de cada configuración, el identificador de corrida, commit, vCPU visibles para el proceso (según afinidad si está disponible) y bytes recuperados. El speedup de INDEX y PACK divide la mediana secuencial del mismo tamaño y operación por la mediana del modo medido. La eficiencia divide ese speedup por sus procesos.

## Integrar la búsqueda y la publicación

El benchmark necesita que la carga y la consulta estén disponibles como llamadas distintas. En el coordinador, pasar `AdaptadorBusqueda(cargar, consultar)` en `ConfigBenchmark.busqueda`. `cargar(indice)` devuelve el índice cargado. `consultar(origen, indice_cargado, clave)` usa ese resultado y devuelve las coincidencias ya resueltas. Para usar el mismo adaptador desde la línea de comandos, exponer esas dos funciones en un módulo e indicar `--adaptador-busqueda NOMBRE_DEL_MODULO`. Con el adaptador se miden por separado la carga y el lote de consultas sobre el índice cargado. Las claves del lote se registran en el CSV y son las mismas para todos los modos y repeticiones del tamaño.

El coordinador puede llamar a `run_benchmark(config, ejecutar_index=build_index, ejecutar_pack=pack)` directamente. Cronometrar su publicación de datos e índices con `time.perf_counter()` y añadir ese tiempo al reporte con `registrar_publicacion(mediciones, tamano=1000, segundos=duracion)` antes de llamar a `exportar_csv(mediciones, ruta)`. La generación ya se registra por separado.

La publicación del conjunto y la validación de la demo corresponden al flujo del coordinador. Las pruebas locales de este módulo no producen métricas de la VM.
