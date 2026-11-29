# Contrato compartido de datos y módulos

Este acuerdo permite que cada persona implemente y pruebe su parte sin esperar a las demás. Las rutas se reciben como objetos `Path` o cadenas. Los módulos reciben parámetros explícitos y funcionan sin iniciar un servidor web.

## Datos

Cada archivo es JSONL en UTF-8 con una línea por registro y salto LF al final de cada línea. Abrir los datos en modo binario para calcular offsets desde cero. `eliminado` siempre es booleano y el DNI se guarda como texto para conservar ceros iniciales. Cada campo indexado conserva un solo tipo por archivo.

| Archivo | Campos mínimos además de eliminado |
|---|---|
| Empleados | `dni`, `nombre`, `edad`, `area` |
| Planillas | `dni`, `mes`, `salario_centimos` |
| Asistencias | `dni`, `fecha`, `entrada`, `salida` |
| Áreas | `codigo`, `nombre`, `jefe` |

La [muestra de Empleados](../ejemplos/empleados.jsonl) contiene una edad repetida y nombres con tildes. La consulta de edad 35 devuelve Ana y Lucía. El DNI `00000002` está marcado y queda fuera del índice. Después de compactar quedan Ana y Lucía en ese orden.

## Funciones públicas

| Archivo | Firma | Resultado |
|---|---|---|
| `app/indexing.py` | `build_index(origen, campo, destino, *, modo, procesos)` | Escribe un JSONL de pares `[clave, offset]`, ordenados por clave y offset. |
| `app/indexing.py` | `find_records(origen, indice, clave)` | Devuelve todos los registros activos que coinciden con el valor y su tipo. |
| `app/packing.py` | `pack(origen, destino, *, modo, procesos)` | Escribe el JSONL compactado y devuelve `activos`, `eliminados`, `bytes_antes` y `bytes_despues`. |
| `app/generate.py` | `generate(destino, tabla, *, cantidad, semilla, proporcion_bajas)` | Escribe los datos y devuelve los conteos total, activos y eliminados. Para generar un conjunto, puede usar una función adicional que comparta los catálogos entre tablas. |
| `app/benchmark.py` | `run_benchmark(config, *, ejecutar_index, ejecutar_pack)` | Recibe funciones intercambiables y devuelve una lista de mediciones. |

`modo` admite `secuencial` o `paralelo`. En modo secuencial se pasa un proceso. En el paralelo se admite 1 o 2 para las corridas principales. Origen y destino son distintos. Cada prueba usa su propio directorio temporal. Al reportar un error de formato, indicar el archivo y la posición que falló.

## Rangos y ejemplo de integración

Para dividir el JSONL por bytes, calcular los puntos de corte y desplazar cada corte hasta el siguiente inicio de línea cuando no coincida ya con uno. Cada trabajador empieza en un límite calculado y procesa registros cuyo inicio es menor que el final de su rango. Los límites pueden coincidir y dar un rango vacío.

```python
build_index(entrada, "edad", indice_original, modo="paralelo", procesos=2)
activos_antes = find_records(entrada, indice_original, 35)
resumen = pack(entrada, salida, modo="paralelo", procesos=2)
build_index(salida, "edad", indice_nuevo, modo="paralelo", procesos=2)
assert find_records(salida, indice_nuevo, 35) == activos_antes
```

Aarón integra este flujo. Nicolás puede medirlo mediante funciones inyectadas. Los nombres y campos de la muestra pueden reutilizarse en pruebas sin importar otros módulos.
