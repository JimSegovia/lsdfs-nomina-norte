import csv
import json
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from app.benchmark import (
    AdaptadorBusqueda, ConfigBenchmark, exportar_csv, registrar_publicacion, run_benchmark,
)


class BenchmarkTest(unittest.TestCase):
    def test_mide_misma_entrada_pack_con_reindice_y_busqueda_separada(self):
        reloj = 0
        originales = []
        destinos = []
        consultas = []
        compactados = []
        reconstrucciones = []
        tamanos_recuperados = []
        ocurrencias = {}

        def simular_index(origen, campo, destino, *, modo, procesos):
            nonlocal reloj
            self.assertEqual(campo, "dni")
            self.assertFalse(destino.exists())
            if origen.name == "compactado.jsonl":
                reconstrucciones.append((origen, modo, procesos))
                reloj += 2
            else:
                originales.append((origen, origen.read_bytes()))
                modo_actual = (modo, procesos)
                repeticion = ocurrencias.get(modo_actual, 0)
                ocurrencias[modo_actual] = repeticion + 1
                base = {("secuencial", 1): 8, ("paralelo", 1): 10, ("paralelo", 2): 4}
                reloj += base[modo_actual] + (1, -1, 0)[repeticion]
            destino.write_bytes(b"indice simulado")

        def simular_pack(origen, destino, *, modo, procesos):
            nonlocal reloj
            self.assertFalse(destino.exists())
            destinos.append(destino.parent)
            compactados.append((destino, modo, procesos))
            antes = origen.read_bytes()
            activas = [linea for linea in antes.splitlines(keepends=True)
                       if not json.loads(linea)["eliminado"]]
            despues = b"".join(activas)
            destino.write_bytes(despues)
            tamanos_recuperados.append(len(antes) - len(despues))
            reloj += 6 if modo == "secuencial" else 2
            return {"activos": len(activas), "eliminados": 4,
                    "bytes_antes": len(antes), "bytes_despues": len(despues)}

        def cargar(indice):
            nonlocal reloj
            reloj += 3
            return indice.read_bytes()

        def consultar(origen, indice_cargado, clave):
            nonlocal reloj
            self.assertEqual(indice_cargado, b"indice simulado")
            self.assertEqual(origen, originales[0][0])
            consultas.append(clave)
            reloj += 1

        with TemporaryDirectory() as temporal:
            carpeta = Path(temporal)
            config = ConfigBenchmark(
                commit="commit-de-prueba", tamanos=(20,), proporcion_bajas=0.2,
                directorio_temporal=carpeta, condiciones="Corrida simulada",
                busqueda=AdaptadorBusqueda(cargar, consultar),
            )
            with patch("app.benchmark.perf_counter", side_effect=lambda: reloj):
                filas = run_benchmark(config, ejecutar_index=simular_index, ejecutar_pack=simular_pack)
            self.assertEqual(list(carpeta.iterdir()), [])
            self.assertEqual(len(originales), 9)
            self.assertTrue(all(entrada == originales[0] for entrada in originales))
            self.assertEqual(len(set(destinos)), 9)
            self.assertEqual(compactados, reconstrucciones)

            index_p2 = [f for f in filas if f.operacion == "INDEX" and f.procesos == 2]
            self.assertEqual([f.segundos for f in index_p2], [5, 3, 4])
            self.assertEqual([f.mediana_segundos for f in index_p2], [4, 4, 4])
            self.assertEqual([f.speedup for f in index_p2], [2, 2, 2])
            self.assertEqual([f.eficiencia for f in index_p2], [1, 1, 1])
            packs = [f for f in filas if f.operacion == "PACK"]
            self.assertEqual([f.segundos for f in packs], [8, 4, 4] * 3)
            self.assertEqual([f.bytes_recuperados for f in packs], tamanos_recuperados)
            self.assertTrue(all(f.bytes_recuperados > 0 for f in packs))

            cargas = [f for f in filas if f.operacion == "BUSQUEDA_CARGA"]
            consultas_cronometradas = [f for f in filas if f.operacion == "BUSQUEDA_CONSULTAS"]
            self.assertEqual([f.segundos for f in cargas], [3] * 9)
            self.assertEqual([f.segundos for f in consultas_cronometradas], [6] * 9)
            self.assertEqual(consultas, list(consultas_cronometradas[0].claves) * 9)

            registrar_publicacion(filas, tamano=20, segundos=0.25)
            reporte = carpeta / "reporte.csv"
            exportar_csv(filas, reporte)
            with reporte.open(encoding="utf-8", newline="") as archivo:
                exportadas = list(csv.DictReader(archivo))
            self.assertEqual(len(exportadas), 38)
            self.assertEqual(exportadas[-1]["operacion"], "PUBLICACION")
            self.assertEqual(exportadas[-1]["segundos"], "0.25")
            self.assertTrue(all(f["commit"] == "commit-de-prueba" for f in exportadas))
            self.assertTrue(exportadas[0]["corrida"])
            self.assertEqual(len({f["corrida"] for f in exportadas}), 1)
            busqueda = next(f for f in exportadas if f["operacion"] == "BUSQUEDA_CONSULTAS")
            self.assertEqual(json.loads(busqueda["claves"]), list(consultas_cronometradas[0].claves))

    def test_calcula_medianas_por_tamano_sin_mezclar_casos(self):
        reloj = 0

        def index(origen, campo, destino, *, modo, procesos):
            nonlocal reloj
            tamano = len(origen.read_bytes().splitlines())
            reloj += tamano if modo == "secuencial" else 2
            destino.touch()

        def pack(origen, destino, *, modo, procesos):
            contenido = origen.read_bytes()
            destino.write_bytes(contenido)
            return {"activos": len(contenido.splitlines()), "eliminados": 0,
                    "bytes_antes": len(contenido), "bytes_despues": len(contenido)}

        config = ConfigBenchmark(
            commit="commit-de-prueba", tamanos=(8, 16), repeticiones=1, proporcion_bajas=0,
        )
        with patch("app.benchmark.perf_counter", side_effect=lambda: reloj):
            filas = run_benchmark(config, ejecutar_index=index, ejecutar_pack=pack)
        p2 = [f for f in filas if f.operacion == "INDEX" and f.procesos == 2]
        self.assertEqual([(f.tamano, f.speedup, f.eficiencia) for f in p2],
                         [(8, 4, 2), (16, 8, 4)])
        self.assertFalse(any(f.operacion.startswith("BUSQUEDA") for f in filas))
