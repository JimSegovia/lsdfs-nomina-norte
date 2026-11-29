import json
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from app.generate import generate, generate_dataset


def leer_registros(ruta):
    return [json.loads(linea) for linea in ruta.read_bytes().splitlines()]


class GeneracionTest(unittest.TestCase):
    def test_reproducibilidad_formato_y_conteo(self):
        with TemporaryDirectory() as temporal:
            carpeta = Path(temporal)
            config = dict(cantidad=100, semilla=42, proporcion_bajas=0.29)
            a, b, c = (carpeta / f"{nombre}.jsonl" for nombre in "abc")
            conteos = generate(a, "empleados", **config)
            self.assertEqual(conteos, generate(b, "Empleados", **config))
            generate(c, "empleados", **{**config, "semilla": 99})
            datos = a.read_bytes()
            self.assertEqual(datos, b.read_bytes())
            self.assertNotEqual(datos, c.read_bytes())
            self.assertTrue(datos.endswith(b"\n"))
            self.assertNotIn(b"\r", datos)
            self.assertTrue(any(byte >= 128 for byte in datos))
            filas = leer_registros(a)
            self.assertEqual(len(filas), 100)
            self.assertEqual(filas[0]["dni"], "00000001")
            self.assertEqual(len({fila["dni"] for fila in filas}), 100)
            self.assertTrue(all(type(fila["eliminado"]) is bool for fila in filas))
            self.assertEqual(sum(fila["eliminado"] for fila in filas), 29)
            self.assertEqual(conteos, {"total": 100, "activos": 71, "eliminados": 29})

    def test_conjunto_comparte_dnis_y_areas(self):
        with TemporaryDirectory() as temporal:
            carpeta = Path(temporal)
            conteos = generate_dataset(carpeta, cantidad=12, semilla=5, proporcion_bajas=0.25)
            self.assertEqual(conteos["areas"]["total"], 4)
            empleados = leer_registros(carpeta / "empleados.jsonl")
            areas = leer_registros(carpeta / "areas.jsonl")
            self.assertEqual({fila["area"] for fila in empleados}, {fila["nombre"] for fila in areas})
            self.assertTrue(all(type(fila["codigo"]) is str for fila in areas))
            dnis = {fila["dni"] for fila in empleados}
            planillas = leer_registros(carpeta / "planillas.jsonl")
            asistencias = leer_registros(carpeta / "asistencias.jsonl")
            self.assertEqual({fila["dni"] for fila in planillas}, dnis)
            self.assertEqual({fila["dni"] for fila in asistencias}, dnis)
            self.assertTrue(all(type(fila["salario_centimos"]) is int for fila in planillas))
            self.assertTrue(all(fila["entrada"] < fila["salida"] for fila in asistencias))

    def test_vacio_y_todos_eliminados(self):
        with TemporaryDirectory() as temporal:
            carpeta = Path(temporal)
            vacio = carpeta / "vacio.jsonl"
            conteos = generate(vacio, "Áreas", cantidad=0, semilla=1, proporcion_bajas=0)
            self.assertEqual(conteos, {"total": 0, "activos": 0, "eliminados": 0})
            self.assertEqual(vacio.read_bytes(), b"")
            conteos = generate(vacio, "areas", cantidad=3, semilla=1, proporcion_bajas=1)
            self.assertEqual(conteos, {"total": 3, "activos": 0, "eliminados": 3})
            self.assertTrue(all(fila["eliminado"] for fila in leer_registros(vacio)))

    def test_no_inicia_conjunto_con_configuracion_invalida(self):
        with TemporaryDirectory() as temporal:
            carpeta = Path(temporal) / "datos"
            with self.assertRaisesRegex(ValueError, "cantidad"):
                generate_dataset(carpeta, cantidad=-1, semilla=5, proporcion_bajas=0.25)
            self.assertFalse(carpeta.exists())
