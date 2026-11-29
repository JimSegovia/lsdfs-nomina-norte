"""Compactación PACK secuencial y paralela (encargo de Joshua).

Contrato implementado (02_Contrato_compartido.md):

    pack(origen, destino, *, modo, procesos)
        -> {"activos", "eliminados", "bytes_antes", "bytes_despues"}

Reglas:
- JSONL UTF-8, una línea por registro, LF al final de cada línea.
- Abrir en binario para calcular offsets desde cero.
- `eliminado` siempre booleano. Origen y destino distintos.
- `modo` en {"secuencial", "paralelo"}. Secuencial exige procesos=1.
  Paralelo admite 1 o 2 para las corridas principales (se acepta >2
  para ensayos, se reporta aparte según 01_Arquitectura).
- División por bytes con cortes alineados al siguiente inicio de línea.
  Cada trabajador procesa registros cuyo inicio < fin de su rango.
  Los límites pueden coincidir y dar un rango vacío.
- Errores de formato indican archivo y posición (offset del inicio
  de la línea que falló).
"""

from __future__ import annotations

import json
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

__all__ = ["pack"]


def _coerce(p) -> Path:
    return p if isinstance(p, Path) else Path(p)


def _parse_line(origen: Path, pos: int, raw: bytes) -> bool:
    """Devuelve `eliminado` de la línea. Lanza ValueError con archivo:posición."""
    if not raw.endswith(b"\n"):
        raise ValueError(f"{origen}:{pos}: línea sin LF final")
    try:
        texto = raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise ValueError(f"{origen}:{pos}: bytes no UTF-8 válidos ({exc})") from exc
    try:
        obj = json.loads(texto)
    except json.JSONDecodeError as exc:
        raise ValueError(f"{origen}:{pos}: JSON inválido ({exc})") from exc
    if not isinstance(obj, dict) or "eliminado" not in obj:
        raise ValueError(f"{origen}:{pos}: falta campo 'eliminado'")
    eliminado = obj["eliminado"]
    if not isinstance(eliminado, bool):
        raise ValueError(f"{origen}:{pos}: 'eliminado' debe ser booleano")
    return eliminado


def _pack_secuencial(origen: Path, destino: Path) -> dict:
    bytes_antes = origen.stat().st_size
    activos = 0
    eliminados = 0
    bytes_activos = 0
    with open(origen, "rb") as fin, open(destino, "wb") as fout:
        while True:
            pos = fin.tell()
            raw = fin.readline()
            if raw == b"":
                break
            eliminado = _parse_line(origen, pos, raw)
            if eliminado:
                eliminados += 1
            else:
                fout.write(raw)
                activos += 1
                bytes_activos += len(raw)
    bytes_despues = destino.stat().st_size
    if bytes_despues != bytes_activos:
        raise IOError(f"{destino}: tamaño final {bytes_despues} != esperado {bytes_activos}")
    return {
        "activos": activos,
        "eliminados": eliminados,
        "bytes_antes": bytes_antes,
        "bytes_despues": bytes_despues,
    }


def _calc_ranges(origen: Path, tamano: int, n: int) -> list[tuple[int, int]]:
    """Divide [0, tamano) en n rangos alineados a inicios de línea."""
    if tamano == 0 or n <= 1:
        return [(0, tamano)]
    cortes: list[int] = []
    with open(origen, "rb") as f:
        for k in range(1, n):
            corte = tamano * k // n
            if corte <= 0 or corte >= tamano:
                cortes.append(corte)
                continue
            f.seek(corte - 1)
            previo = f.read(1)
            if previo == b"\n":
                cortes.append(corte)  # ya es inicio de línea
            else:
                f.seek(corte)
                f.readline()  # avanzar al siguiente inicio de línea
                cortes.append(f.tell())  # puede ser == tamano
    limites = [0] + sorted(cortes) + [tamano]
    return [(limites[i], limites[i + 1]) for i in range(n)]


def _scan_range(args: tuple[str, int, int]) -> tuple[int, int, int]:
    """Primera pasada paralela: cuenta activos/eliminados/bytes activos del rango.

    Top-level para que sea picklable en Windows (spawn).
    """
    origen_s, ini, fin = args
    origen = Path(origen_s)
    activos = 0
    eliminados = 0
    bytes_activos = 0
    if ini >= fin:
        return (0, 0, 0)
    with open(origen, "rb") as f:
        f.seek(ini)
        while True:
            pos = f.tell()
            if pos >= fin:
                break
            raw = f.readline()
            if raw == b"":
                break
            eliminado = _parse_line(origen, pos, raw)
            if eliminado:
                eliminados += 1
            else:
                activos += 1
                bytes_activos += len(raw)
    return (activos, eliminados, bytes_activos)


def _write_range(args: tuple[str, str, int, int, int]) -> tuple[int, int]:
    """Segunda pasada paralela: escribe líneas activas del rango en su offset.

    Top-level para Windows (spawn). Cada worker abre su propia referencia
    al destino y coloca el puntero con seek().
    """
    origen_s, destino_s, ini, fin_rango, out_offset = args
    origen = Path(origen_s)
    destino = Path(destino_s)
    activos = 0
    eliminados = 0
    if ini >= fin_rango:
        return (0, 0)
    escritos = 0  # bytes ya colocados dentro de este rango
    with open(origen, "rb") as fin_f, open(destino, "r+b") as fout_f:
        fin_f.seek(ini)
        while True:
            pos = fin_f.tell()
            if pos >= fin_rango:
                break
            raw = fin_f.readline()
            if raw == b"":
                break
            eliminado = _parse_line(origen, pos, raw)
            if eliminado:
                eliminados += 1
            else:
                fout_f.seek(out_offset + escritos)
                fout_f.write(raw)
                escritos += len(raw)
                activos += 1
    return (activos, eliminados)


def _pack_paralelo(origen: Path, destino: Path, procesos: int) -> dict:
    bytes_antes = origen.stat().st_size
    if bytes_antes == 0:
        # Archivo vacío: salida vacía.
        with open(destino, "wb"):
            pass
        return {"activos": 0, "eliminados": 0, "bytes_antes": 0, "bytes_despues": 0}

    rangos = _calc_ranges(origen, bytes_antes, procesos)

    # Pasada 1: conteo por proceso.
    with ProcessPoolExecutor(max_workers=procesos) as ex:
        conteos = list(ex.map(_scan_range, [(str(origen), ini, fin) for ini, fin in rangos]))

    activos_por_rango = [c[0] for c in conteos]
    eliminados_por_rango = [c[1] for c in conteos]
    bytes_por_rango = [c[2] for c in conteos]

    # Suma de prefijos exclusiva -> offsets de salida disjuntos.
    # Ej. spec: 120, 75, 160 -> offsets 0, 120, 195, total 355.
    offsets: list[int] = []
    acc = 0
    for b in bytes_por_rango:
        offsets.append(acc)
        acc += b
    total = acc

    # Pre-alocar destino con el tamaño exacto.
    with open(destino, "wb") as f:
        f.truncate(total)

    # Pasada 2: escritura en rangos disjuntos.
    if total > 0 or any(ini < fin for ini, fin in rangos):
        with ProcessPoolExecutor(max_workers=procesos) as ex:
            list(
                ex.map(
                    _write_range,
                    [
                        (str(origen), str(destino), ini, fin, off)
                        for (ini, fin), off in zip(rangos, offsets)
                    ],
                )
            )

    # Validación final: si falla un trabajador la excepción ya se propagó
    # y el coordinador debe descartar esta salida temporal.
    bytes_despues = destino.stat().st_size
    if bytes_despues != total:
        raise IOError(f"{destino}: tamaño final {bytes_despues} != esperado {total}")

    return {
        "activos": sum(activos_por_rango),
        "eliminados": sum(eliminados_por_rango),
        "bytes_antes": bytes_antes,
        "bytes_despues": bytes_despues,
    }


def pack(origen, destino, *, modo: str, procesos: int) -> dict:
    """Escribe el JSONL compactado y devuelve conteos y tamaños.

    Args:
        origen: archivo JSONL de entrada (Path o str).
        destino: archivo JSONL de salida (Path o str), distinto de origen.
        modo: "secuencial" o "paralelo".
        procesos: 1 si secuencial; 1 o 2 para corridas principales en paralelo.

    Returns:
        dict con activos, eliminados, bytes_antes, bytes_despues.
        bytes_recuperados = bytes_antes - bytes_despues.
    """
    o = _coerce(origen)
    d = _coerce(destino)

    if modo not in ("secuencial", "paralelo"):
        raise ValueError(f"modo debe ser 'secuencial' o 'paralelo', fue {modo!r}")
    if not isinstance(procesos, int) or procesos < 1:
        raise ValueError(f"procesos debe ser entero >= 1, fue {procesos!r}")
    if modo == "secuencial" and procesos != 1:
        raise ValueError(f"en modo secuencial procesos debe ser 1, fue {procesos}")
    if not o.is_file():
        raise FileNotFoundError(f"{o}: archivo de origen no existe")
    try:
        mismo = o.resolve() == d.resolve()
    except OSError:
        mismo = False
    if mismo:
        raise ValueError(f"origen y destino deben ser distintos: {o}")

    d.parent.mkdir(parents=True, exist_ok=True)

    if modo == "secuencial":
        return _pack_secuencial(o, d)
    return _pack_paralelo(o, d, procesos)
