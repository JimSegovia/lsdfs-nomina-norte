"""Generación reproducible de archivos JSONL de Recursos Humanos."""

import argparse
import json
import random
import unicodedata
from datetime import date, timedelta
from decimal import Decimal
from pathlib import Path

from faker import Faker


AREAS = ("Operaciones", "Tecnología", "Administración", "Recursos Humanos")
TABLAS = ("areas", "empleados", "planillas", "asistencias")


def generate(destino, tabla, *, cantidad, semilla, proporcion_bajas):
    """Escribe una tabla y devuelve sus conteos: total, activos y eliminados."""
    tabla = unicodedata.normalize("NFD", tabla.casefold())
    tabla = "".join(caracter for caracter in tabla if not unicodedata.combining(caracter))
    if tabla not in TABLAS:
        raise ValueError(f"Tabla desconocida: {tabla}. Opciones: {', '.join(TABLAS)}")
    _validar(cantidad, semilla, proporcion_bajas)

    eliminados = int(Decimal(str(proporcion_bajas)) * cantidad)
    bajas_restantes = eliminados
    marcas = random.Random(semilla)
    faker = Faker("es_ES")
    faker.seed_instance(semilla)

    destino = Path(destino)
    destino.parent.mkdir(parents=True, exist_ok=True)
    with destino.open("w", encoding="utf-8", newline="\n") as archivo:
        for posicion in range(cantidad):
            registro = _registro(tabla, posicion, faker)
            # Muestreo sin reemplazo para lograr el conteo exacto en una pasada.
            eliminado = marcas.randrange(cantidad - posicion) < bajas_restantes
            bajas_restantes -= eliminado
            registro["eliminado"] = eliminado
            archivo.write(json.dumps(registro, ensure_ascii=False, separators=(",", ":")))
            archivo.write("\n")

    return {"total": cantidad, "activos": cantidad - eliminados, "eliminados": eliminados}


def _validar(cantidad, semilla, proporcion_bajas):
    if type(cantidad) is not int or not 0 <= cantidad <= 99_999_999:
        raise ValueError("cantidad debe ser un entero entre 0 y 99 999 999")
    if type(semilla) is not int:
        raise ValueError("semilla debe ser un entero")
    if type(proporcion_bajas) not in (int, float) or not 0 <= proporcion_bajas <= 1:
        raise ValueError("proporcion_bajas debe estar entre 0 y 1")


def _registro(tabla, posicion, faker):
    dni = f"{posicion + 1:08d}"
    if tabla == "empleados":
        return {
            "dni": dni,
            "nombre": faker.name(),
            "edad": faker.random_int(min=18, max=70),
            "area": AREAS[posicion % len(AREAS)],
        }
    if tabla == "areas":
        return {
            "codigo": f"{posicion + 1:04d}",
            "nombre": AREAS[posicion] if posicion < len(AREAS) else faker.company(),
            "jefe": faker.name(),
        }
    if tabla == "planillas":
        return {
            "dni": dni,
            "mes": f"2025-{posicion % 12 + 1:02d}",
            "salario_centimos": faker.random_int(min=113_000, max=950_000),
        }
    fecha = date(2025, 1, 1) + timedelta(days=posicion % 365)
    minuto = faker.random_int(min=0, max=59)
    return {
        "dni": dni,
        "fecha": fecha.isoformat(),
        "entrada": f"08:{minuto:02d}",
        "salida": f"17:{minuto:02d}",
    }


def generate_dataset(directorio, *, cantidad, semilla, proporcion_bajas):
    """Genera cuatro tablas con las áreas y los DNI del mismo catálogo."""
    _validar(cantidad, semilla, proporcion_bajas)
    directorio = Path(directorio)
    resumen = {}
    for tabla in TABLAS:
        # Planillas y Asistencias recorren el mismo catálogo de DNI que Empleados.
        resumen[tabla] = generate(
            directorio / f"{tabla}.jsonl",
            tabla,
            cantidad=len(AREAS) if tabla == "areas" else cantidad,
            semilla=semilla,
            proporcion_bajas=proporcion_bajas,
        )
    return resumen


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destino", type=Path, help="Archivo JSONL o carpeta para el conjunto")
    parser.add_argument("--tabla", choices=(*TABLAS, "todas"), default="empleados")
    parser.add_argument("--cantidad", type=int, default=1_000)
    parser.add_argument("--semilla", type=int, default=42)
    parser.add_argument("--bajas", type=float, default=0.1, help="Proporción entre 0 y 1")
    args = parser.parse_args()
    config = dict(cantidad=args.cantidad, semilla=args.semilla, proporcion_bajas=args.bajas)
    try:
        if args.tabla == "todas":
            conteos = generate_dataset(args.destino, **config)
        else:
            conteos = {args.tabla: generate(args.destino, args.tabla, **config)}
    except (ValueError, OSError) as error:
        parser.error(str(error))
    print(json.dumps({**config, "conteos": conteos}, indent=2))


if __name__ == "__main__":
    main()
