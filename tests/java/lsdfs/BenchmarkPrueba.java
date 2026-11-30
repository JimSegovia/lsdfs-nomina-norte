package lsdfs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class BenchmarkPrueba {
    private static final String COMMIT = "1234567890abcdef1234567890abcdef12345678";

    public static void main(String[] args) throws Exception {
        probarMedicion();
        Path directorio = Files.createTempDirectory("lsdfs-benchmark-prueba-");
        Path reporte = directorio.resolve("reporte.tsv");
        try {
            probarReporte(reporte);
            probarFalloDeReconstruccion(reporte);
            Benchmark.ejecutar(reporte, new int[] {5}, 42, 0.2, COMMIT, null);
            comprobar(Files.readAllLines(reporte).size() == 16, "El reporte sin adaptador debe tener 15 mediciones");
            try (var archivos = Files.list(directorio)) {
                comprobar(archivos.count() == 1, "Quedaron archivos temporales");
            }
            System.out.println("BenchmarkPrueba: OK");
        } finally {
            Files.deleteIfExists(reporte);
            Files.delete(directorio);
        }
    }

    private static void probarMedicion() throws Exception {
        int[] llamadas = {0};
        Benchmark.Medicion medicion = Benchmark.medir(hilos -> {
            comprobar(hilos == 2, "La operación recibió hilos incorrectos");
            llamadas[0]++;
            Thread.sleep(10);
        }, 2);
        comprobar(llamadas[0] == 1 && medicion.hilos() == 2 && medicion.segundos() >= 0.009,
                "No se midió la operación simulada en segundos");
        comprobar(Benchmark.mediana(9, 7, 8) == 8, "Mediana incorrecta");
        double speedup = Benchmark.speedup(8, Benchmark.mediana(5, 6, 4));
        comprobar(speedup == 1.6 && speedup / 2 == 0.8, "Speedup o eficiencia incorrectos");
    }

    private static void probarReporte(Path reporte) throws Exception {
        int[] llamadas = new int[3];
        Set<Path> destinos = new HashSet<>();
        long[] recuperados = {0};
        String[] entrada = new String[1];
        Benchmark.ejecutar(reporte, new int[] {20}, 42, 0.5, COMMIT, (origen, destino, hilos) -> {
            llamadas[hilos]++;
            comprobar(destinos.add(destino) && !Files.exists(destino), "PACK requiere un destino nuevo");
            String original = Files.readString(origen);
            if (entrada[0] == null) {
                entrada[0] = original;
            }
            comprobar(original.equals(entrada[0]), "Cambió la entrada entre corridas");
            StringBuilder activos = new StringBuilder();
            for (String fila : original.split("\n")) {
                if (fila.startsWith("0\t")) {
                    activos.append(fila).append('\n');
                }
            }
            Files.writeString(destino, activos, StandardCharsets.UTF_8);
            recuperados[0] = Files.size(origen) - Files.size(destino);
        });
        comprobar(Arrays.equals(llamadas, new int[] {4, 4, 4}), "Se esperaba un calentamiento y tres repeticiones");
        comprobar(recuperados[0] > 0, "La muestra de PACK debe tener filas marcadas");

        List<String> lineas = Files.readAllLines(reporte);
        comprobar(lineas.size() == 25, "Se esperaban 24 mediciones y una cabecera");
        String[] operaciones = {"INDEX", "CARGA_INDICE", "BUSQUEDA", "PACK"};
        for (String operacion : operaciones) {
            List<String[]> filas = lineas.stream().skip(1).map(linea -> linea.split("\t", -1))
                    .filter(fila -> fila[0].equals(operacion)).toList();
            boolean comparar = operacion.equals("INDEX") || operacion.equals("PACK");
            comprobar(filas.size() == (comparar ? 9 : 3), "Cantidad incorrecta de mediciones de " + operacion);
            for (int i = 0; i < filas.size(); i++) {
                String[] fila = filas.get(i);
                comprobar(fila.length == 16 && fila[1].equals("20") && fila[2].equals("42")
                        && fila[3].equals("0.5") && fila[9].equals(COMMIT), "Metadatos incorrectos");
                comprobar(Integer.parseInt(fila[8]) == Runtime.getRuntime().availableProcessors(), "vCPU incorrectas");
                int modo = i / 3;
                comprobar(fila[4].equals(modo == 0 ? "secuencial" : "paralelo")
                        && Integer.parseInt(fila[5]) == Math.max(1, modo)
                        && Integer.parseInt(fila[6]) == i % 3 + 1, "Modo, hilos o repetición incorrectos");
                String bytes = operacion.equals("PACK") ? Long.toString(recuperados[0]) : "";
                comprobar(fila[10].equals(bytes), "Bytes recuperados incorrectos");
                comprobar(fila[14].equals("dni") && fila[15].equals(operacion.equals("BUSQUEDA") ? "20" : "0"),
                        "La carga de trabajo no aparece en el reporte");
                double[] segundos = filas.subList(modo * 3, modo * 3 + 3).stream()
                        .mapToDouble(registro -> Double.parseDouble(registro[7])).sorted().toArray();
                comprobar(Double.parseDouble(fila[11]) == segundos[1], "Mediana del TSV incorrecta");
                if (comparar && segundos[1] > 0) {
                    double speedup = Double.parseDouble(filas.get(0)[11]) / segundos[1];
                    comprobar(Double.parseDouble(fila[12]) == speedup
                            && Double.parseDouble(fila[13]) == speedup / Math.max(1, modo), "Métricas incorrectas");
                } else {
                    comprobar(fila[12].isEmpty() && fila[13].isEmpty(), "Métricas sin comparación");
                }
            }
        }
    }

    private static void probarFalloDeReconstruccion(Path reporte) throws Exception {
        String anterior = Files.readString(reporte);
        try {
            Benchmark.ejecutar(reporte, new int[] {5}, 42, 0.2, COMMIT,
                    (origen, destino, hilos) -> Files.writeString(destino, "fila inválida\n"));
            throw new AssertionError("Debió fallar la reconstrucción del índice de PACK");
        } catch (IOException fallo) {
            comprobar(fallo.getMessage().contains("Indicador inválido"), "Error inesperado: " + fallo);
            comprobar(Files.readString(reporte).equals(anterior), "Se alteró el reporte anterior");
        }
    }

    private static void comprobar(boolean condicion, String mensaje) {
        if (!condicion) {
            throw new AssertionError(mensaje);
        }
    }
}
