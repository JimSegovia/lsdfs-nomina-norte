"""Pruebas de PACK (encargo de Joshua) según 05_Joshua.md y contrato."""

import hashlib
import json
from pathlib import Path

import pytest

from app.packing import pack

MUESTRA = Path(__file__).resolve().parents[1] / "ejemplos" / "empleados.jsonl"


def _write_jsonl(path: Path, filas: list[dict]) -> None:
    with open(path, "wb") as f:
        for r in filas:
            f.write((json.dumps(r, ensure_ascii=False) + "\n").encode("utf-8"))


def _read_bytes(path: Path) -> bytes:
    return path.read_bytes()


def test_muestra_ana_lucia_en_orden(tmp_path):
    dest_sec = tmp_path / "sec.jsonl"
    dest_par = tmp_path / "par.jsonl"
    r_sec = pack(MUESTRA, dest_sec, modo="secuencial", procesos=1)
    r_par = pack(MUESTRA, dest_par, modo="paralelo", procesos=2)
    assert r_sec["activos"] == 2 and r_sec["eliminados"] == 1
    assert r_par == r_sec
    assert _read_bytes(dest_sec) == _read_bytes(dest_par)
    lineas = dest_sec.read_text(encoding="utf-8").splitlines()
    assert len(lineas) == 2
    objs = [json.loads(l) for l in lineas]
    assert [o["nombre"] for o in objs] == ["Ana", "Lucía"]
    assert all(o["eliminado"] is False for o in objs)
    assert r_sec["bytes_despues"] == len(_read_bytes(dest_sec))
    assert r_sec["bytes_antes"] - r_sec["bytes_despues"] == 84  # línea de José
    assert r_sec["bytes_antes"] == 257


def test_vacio(tmp_path):
    vacio = tmp_path / "vacio.jsonl"
    vacio.write_bytes(b"")
    for modo, proc in [("secuencial", 1), ("paralelo", 1), ("paralelo", 2)]:
        out = tmp_path / f"out_{proc}_{modo}.jsonl"
        r = pack(vacio, out, modo=modo, procesos=proc)
        assert r == {"activos": 0, "eliminados": 0, "bytes_antes": 0, "bytes_despues": 0}
        assert out.read_bytes() == b""


def test_sin_bajas_identico(tmp_path):
    origen = tmp_path / "in.jsonl"
    filas = [
        {"dni": "00000001", "nombre": "Lucía", "edad": 35, "area": "Administración", "eliminado": False},
        {"dni": "00000003", "nombre": "Ana", "edad": 35, "area": "Operaciones", "eliminado": False},
    ]
    _write_jsonl(origen, filas)
    antes = _read_bytes(origen)
    out = tmp_path / "out.jsonl"
    r = pack(origen, out, modo="secuencial", procesos=1)
    assert _read_bytes(out) == antes
    assert r["activos"] == 2 and r["eliminados"] == 0
    assert r["bytes_antes"] == r["bytes_despues"]


def test_todas_marcadas(tmp_path):
    origen = tmp_path / "in.jsonl"
    _write_jsonl(origen, [
        {"dni": "1", "eliminado": True},
        {"dni": "2", "eliminado": True},
    ])
    out = tmp_path / "out.jsonl"
    r = pack(origen, out, modo="paralelo", procesos=2)
    assert r["activos"] == 0 and r["eliminados"] == 2
    assert out.read_bytes() == b""
    assert r["bytes_despues"] == 0


def test_tamanos_tildes_y_paridad(tmp_path):
    origen = tmp_path / "in.jsonl"
    filas = [
        {"dni": "00000001", "nombre": "Lucía Ñandú", "edad": 35, "area": "Administración", "eliminado": False},
        {"dni": "00000002", "nombre": "José", "edad": 28, "area": "Tecnología", "eliminado": True},
        {"dni": "00000003", "nombre": "A", "edad": 20, "area": "X", "eliminado": False},
        {"dni": "00000004", "nombre": "Nombre muy largo " * 10, "edad": 40, "area": "Operaciones", "eliminado": False},
        {"dni": "00000005", "nombre": "Sofía", "edad": 29, "area": "Tecnología", "eliminado": True},
    ]
    _write_jsonl(origen, filas)
    h_antes = hashlib.sha256(_read_bytes(origen)).hexdigest()
    outs = {}
    for modo, proc in [("secuencial", 1), ("paralelo", 1), ("paralelo", 2)]:
        out = tmp_path / f"out_{modo}_{proc}.jsonl"
        r = pack(origen, out, modo=modo, procesos=proc)
        outs[(modo, proc)] = (_read_bytes(out), r)
    base_bytes, base_r = outs[("secuencial", 1)]
    assert base_r["activos"] == 3 and base_r["eliminados"] == 2
    for k, (b, r) in outs.items():
        assert b == base_bytes, f"paridad falla en {k}"
        assert r == base_r, f"métricas difieren en {k}"
    # orden original y sin marcadas
    objs = [json.loads(l) for l in base_bytes.decode("utf-8").splitlines()]
    assert [o["dni"] for o in objs] == ["00000001", "00000003", "00000004"]
    assert all(o["eliminado"] is False for o in objs)
    # origen intacto
    assert hashlib.sha256(_read_bytes(origen)).hexdigest() == h_antes
    # espacio recuperado exacto
    assert base_r["bytes_antes"] - base_r["bytes_despues"] == len(_read_bytes(origen)) - len(base_bytes)


def test_rango_vacio_una_linea_dos_procesos(tmp_path):
    origen = tmp_path / "in.jsonl"
    _write_jsonl(origen, [{"dni": "1", "eliminado": False}])
    out = tmp_path / "out.jsonl"
    r = pack(origen, out, modo="paralelo", procesos=2)
    assert r["activos"] == 1 and r["eliminados"] == 0
    assert _read_bytes(out) == _read_bytes(origen)


def test_origen_destino_distintos(tmp_path):
    with pytest.raises(ValueError):
        pack(MUESTRA, MUESTRA, modo="secuencial", procesos=1)


def test_error_formato_indica_posicion(tmp_path):
    origen = tmp_path / "mal.jsonl"
    origen.write_bytes(b'{"dni":"1","eliminado":false}\n{mal json}\n')
    out = tmp_path / "out.jsonl"
    with pytest.raises(ValueError, match=":"):
        pack(origen, out, modo="secuencial", procesos=1)
