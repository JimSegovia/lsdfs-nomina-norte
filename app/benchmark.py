"""Mide INDEX, PACK y búsqueda sobre la misma entrada por tamaño."""

import argparse
import csv
import json
import os
from collections import defaultdict
from dataclasses import asdict, dataclass, replace
from importlib import import_module
from pathlib import Path
from statistics import median
from tempfile import TemporaryDirectory
from time import perf_counter
from typing import Callable
from uuid import uuid4

from .generate import generate


MODOS = (("secuencial", 1), ("paralelo", 1), ("paralelo", 2))


@dataclass(frozen=True)
class AdaptadorBusqueda:
    cargar: Callable
    consultar: Callable


@dataclass(frozen=True)
class ConfigBenchmark:
    commit: str
    tamanos: tuple[int, ...] = (1_000,)
    semilla: int = 42
    proporcion_bajas: float = 0.1
    repeticiones: int = 3
    campo: str = "dni"
    directorio_temporal: str | Path | None = None
    condiciones: str = ""
    busqueda: AdaptadorBusqueda | None = None


@dataclass(frozen=True)
class Medicion:
    corrida: str
    operacion: str
    tamano: int
    semilla: int
    proporcion_bajas: float
    campo: str
    vcpu_observadas: int | None
    commit: str
    condiciones: str
    modo: str
    procesos: int | None
    repeticion: int
    segundos: float
    bytes_recuperados: int | None = None
    claves: tuple[str | int, ...] | None = None
    mediana_segundos: float | None = None
    speedup: float | None = None
    eficiencia: float | None = None


def run_benchmark(
    config: ConfigBenchmark, *, ejecutar_index: Callable, ejecutar_pack: Callable,
) -> list[Medicion]:
    """Devuelve las mediciones crudas con sus medianas y métricas derivadas."""
    if not config.tamanos or len(set(config.tamanos)) != len(config.tamanos):
        raise ValueError("Indica uno o más tamaños sin repetir")
    if any(type(tamano) is not int or not 0 < tamano <= 99_999_999 for tamano in config.tamanos):
        raise ValueError("Los tamaños deben ser enteros entre 1 y 99 999 999")
    if type(config.repeticiones) is not int or config.repeticiones < 1:
        raise ValueError("Se necesita al menos una repetición")
    if config.campo not in ("dni", "edad"):
        raise ValueError("El campo del benchmark de Empleados debe ser dni o edad")
    if not config.commit.strip():
        raise ValueError("Indica el commit ejecutado")

    vcpu = _vcpu_observadas()
    corrida = uuid4().hex
    mediciones = []
    for tamano in config.tamanos:
        with TemporaryDirectory(dir=config.directorio_temporal, prefix="lsdfs-") as temporal:
            carpeta = Path(temporal)
            entrada = carpeta / "empleados.jsonl"
            inicio = perf_counter()
            generate(
                entrada, "empleados", cantidad=tamano, semilla=config.semilla,
                proporcion_bajas=config.proporcion_bajas,
            )
            segundos = perf_counter() - inicio
            base = dict(
                corrida=corrida, tamano=tamano, semilla=config.semilla,
                proporcion_bajas=config.proporcion_bajas,
                campo=config.campo, vcpu_observadas=vcpu, commit=config.commit,
                condiciones=config.condiciones,
            )
            mediciones.append(Medicion(operacion="GENERACION", **base, modo="", procesos=None,
                                      repeticion=1, segundos=segundos))
            claves = _claves_de_prueba(entrada, config.campo) if config.busqueda else None
            for repeticion in range(1, config.repeticiones + 1):
                for modo, procesos in MODOS:
                    with TemporaryDirectory(dir=carpeta) as destino:
                        mediciones.extend(_medir_caso(
                            entrada, Path(destino), config, base, modo, procesos, repeticion,
                            claves, ejecutar_index, ejecutar_pack,
                        ))
    return _calcular_metricas(mediciones)


def _medir_caso(entrada, destino, config, base, modo, procesos, repeticion,
                claves, ejecutar_index, ejecutar_pack):
    indice = destino / "indice.jsonl"
    compactado = destino / "compactado.jsonl"
    indice_nuevo = destino / "indice_nuevo.jsonl"
    opciones = dict(modo=modo, procesos=procesos)
    caso = dict(**base, **opciones, repeticion=repeticion)

    inicio = perf_counter()
    ejecutar_index(entrada, config.campo, indice, **opciones)
    segundos_index = perf_counter() - inicio

    inicio = perf_counter()
    resumen = ejecutar_pack(entrada, compactado, **opciones)
    ejecutar_index(compactado, config.campo, indice_nuevo, **opciones)
    segundos_pack = perf_counter() - inicio
    recuperados = resumen["bytes_antes"] - resumen["bytes_despues"]
    if (resumen["bytes_antes"] != entrada.stat().st_size
            or resumen["bytes_despues"] != compactado.stat().st_size
            or recuperados < 0):
        raise ValueError("Los tamaños informados por PACK no coinciden con sus archivos")

    mediciones = [
        Medicion(operacion="INDEX", **caso, segundos=segundos_index),
        Medicion(operacion="PACK", **caso, segundos=segundos_pack, bytes_recuperados=recuperados),
    ]
    if config.busqueda is not None:
        inicio = perf_counter()
        cargado = config.busqueda.cargar(indice)
        segundos_carga = perf_counter() - inicio

        inicio = perf_counter()
        for clave in claves:
            config.busqueda.consultar(entrada, cargado, clave)
        segundos_consultas = perf_counter() - inicio
        mediciones.extend((
            Medicion(operacion="BUSQUEDA_CARGA", **caso, segundos=segundos_carga),
            Medicion(operacion="BUSQUEDA_CONSULTAS", **caso, segundos=segundos_consultas, claves=claves),
        ))
    return mediciones


def _vcpu_observadas():
    if hasattr(os, "sched_getaffinity"):
        return len(os.sched_getaffinity(0))
    contar = getattr(os, "process_cpu_count", os.cpu_count)
    return contar()


def _claves_de_prueba(entrada, campo):
    claves = {}
    with entrada.open(encoding="utf-8") as archivo:
        for linea in archivo:
            registro = json.loads(linea)
            if not registro["eliminado"]:
                claves[registro[campo]] = None
                if len(claves) == 5:
                    break
    # Añade una clave ausente de ese tipo, incluso si todas las filas son bajas.
    return (*claves, "00000000" if campo == "dni" else 0)


def _grupo(medicion):
    return medicion.tamano, medicion.operacion, medicion.modo, medicion.procesos


def _calcular_metricas(mediciones):
    tiempos = defaultdict(list)
    for fila in mediciones:
        tiempos[_grupo(fila)].append(fila.segundos)
    medianas = {grupo: median(segundos) for grupo, segundos in tiempos.items()}
    filas = []
    for fila in mediciones:
        centro = medianas[_grupo(fila)]
        speedup = None
        eficiencia = None
        if fila.operacion in ("INDEX", "PACK"):
            referencia = medianas[(fila.tamano, fila.operacion, "secuencial", 1)]
            if centro > 0 and referencia > 0:
                speedup = referencia / centro
                eficiencia = speedup / fila.procesos
        filas.append(replace(fila, mediana_segundos=centro, speedup=speedup, eficiencia=eficiencia))
    return filas


def registrar_publicacion(mediciones, *, tamano, segundos):
    """Añade la duración de la publicación que realiza el coordinador."""
    if not 0 <= segundos < float("inf"):
        raise ValueError("La duración de publicación debe ser finita y no negativa")
    for fila in mediciones:
        if fila.operacion == "GENERACION" and fila.tamano == tamano:
            mediciones.append(replace(fila, operacion="PUBLICACION", segundos=segundos,
                                      mediana_segundos=segundos))
            return
    raise ValueError(f"No hay una corrida para {tamano} registros")


def exportar_csv(mediciones, destino):
    destino = Path(destino)
    destino.parent.mkdir(parents=True, exist_ok=True)
    with destino.open("w", encoding="utf-8", newline="") as archivo:
        writer = csv.DictWriter(archivo, fieldnames=tuple(Medicion.__dataclass_fields__))
        writer.writeheader()
        for medicion in mediciones:
            fila = asdict(medicion)
            if medicion.claves is not None:
                fila["claves"] = json.dumps(medicion.claves, ensure_ascii=False)
            writer.writerow(fila)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--salida", type=Path, required=True, help="Ruta del reporte CSV")
    parser.add_argument("--commit", required=True, help="Commit del código ejecutado")
    parser.add_argument("--tamanos", type=int, nargs="+", default=(1_000,))
    parser.add_argument("--semilla", type=int, default=42)
    parser.add_argument("--bajas", type=float, default=0.1)
    parser.add_argument("--campo", choices=("dni", "edad"), default="dni")
    parser.add_argument("--directorio-temporal", type=Path)
    parser.add_argument("--condiciones", default="", help="Incidencias o tamaños omitidos")
    parser.add_argument(
        "--adaptador-busqueda",
        help="Módulo Python con cargar(indice) y consultar(origen, indice_cargado, clave)",
    )
    args = parser.parse_args()
    try:
        from .indexing import build_index
        from .packing import pack
    except ImportError as error:
        parser.error(f"Para la corrida real se requieren INDEX y PACK del equipo: {error}")

    busqueda = None
    if args.adaptador_busqueda:
        try:
            modulo = import_module(args.adaptador_busqueda)
            busqueda = AdaptadorBusqueda(cargar=modulo.cargar, consultar=modulo.consultar)
        except (ImportError, AttributeError) as error:
            parser.error(f"No se pudo preparar la búsqueda: {error}")
    config = ConfigBenchmark(
        commit=args.commit, tamanos=tuple(args.tamanos), semilla=args.semilla,
        proporcion_bajas=args.bajas, campo=args.campo,
        directorio_temporal=args.directorio_temporal, condiciones=args.condiciones,
        busqueda=busqueda,
    )
    try:
        mediciones = run_benchmark(config, ejecutar_index=build_index, ejecutar_pack=pack)
        exportar_csv(mediciones, args.salida)
    except (OSError, ValueError) as error:
        parser.error(str(error))
    print(f"Reporte: {args.salida} ({len(mediciones)} mediciones)")


if __name__ == "__main__":
    main()
