package lsdfs;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Objects;

/** Mide las operaciones sobre un mismo archivo de empleados por volumen. */
public final class Benchmark {
    private static final String CAMPO = "dni";
    private static final int REPETICIONES = 3;
    private static final int MAX_CONSULTAS = 100;

    private Benchmark() {
    }

    @FunctionalInterface
    public interface Operacion {
        void ejecutar(int hilos) throws Exception;
    }

    @FunctionalInterface
    public interface Compactador {
        void compactar(Path origen, Path destino, int hilos) throws Exception;
    }

    public record Medicion(int hilos, double segundos) {
    }

    public static Medicion medir(Operacion operacion, int hilos) throws Exception {
        if (hilos < 0 || hilos > 2) {
            throw new IllegalArgumentException("hilos debe ser 0, 1 o 2");
        }
        Objects.requireNonNull(operacion, "operacion");
        long inicio = System.nanoTime();
        operacion.ejecutar(hilos);
        long nanos = System.nanoTime() - inicio;
        return new Medicion(hilos, nanos / 1_000_000_000.0);
    }

    /** Exporta INDEX, carga y búsqueda. Si se proporciona un compactador, también mide PACK. */
    public static void ejecutar(Path reporte, int[] volumenes, long semilla, double proporcionBajas,
                                String commit, Compactador compactador) throws Exception {
        Generador.validarProporcion(proporcionBajas);
        if (!commit.matches("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("commit debe ser un hash completo de Git");
        }
        if (volumenes.length == 0 || Arrays.stream(volumenes).distinct().count() != volumenes.length) {
            throw new IllegalArgumentException("Indica al menos un volumen, sin repetirlos");
        }
        for (int volumen : volumenes) {
            if (volumen < 1 || volumen > Generador.MAX_FILAS) {
                throw new IllegalArgumentException("Cada volumen debe estar entre 1 y " + Generador.MAX_FILAS);
            }
        }

        int vcpu = Runtime.getRuntime().availableProcessors();
        Path salida = reporte.toAbsolutePath();
        Path directorio = Files.createDirectories(salida.getParent());
        Path trabajo = Files.createTempDirectory(directorio, "lsdfs-benchmark-");
        Path temporal = trabajo.resolve("mediciones.tsv");
        try {
            try (BufferedWriter escritor = Files.newBufferedWriter(temporal, StandardCharsets.UTF_8)) {
                escritor.write("operacion\tvolumen\tsemilla\tproporcion_bajas\tmodo\thilos\trepeticion"
                        + "\tsegundos\tvcpu_observadas\tcommit\tbytes_recuperados\tmediana_segundos"
                        + "\tspeedup\teficiencia\tcampo\tconsultas\n");
                for (int volumen : volumenes) {
                    Corrida corrida = new Corrida(volumen, semilla, proporcionBajas, vcpu, commit);
                    medirVolumen(escritor, trabajo, corrida, compactador);
                }
            }
            Files.move(temporal, salida, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporal);
            Files.delete(trabajo);
        }
    }

    private static void medirVolumen(BufferedWriter escritor, Path trabajo, Corrida corrida,
                                     Compactador compactador) throws Exception {
        Path origen = trabajo.resolve("empleados.tsv");
        Path indice = trabajo.resolve("indice.tsv");
        try {
            Generador.generar(origen, "empleados", corrida.volumen(), corrida.semilla(), corrida.bajas());
            medirSerie(escritor, corrida, "INDEX", 3, 0, (hilos, repeticion) -> {
                Files.deleteIfExists(indice);
                return new Resultado(medir(n -> Indexacion.construir(origen, CAMPO, indice, n), hilos), null);
            });

            Indexacion.IndiceCargado[] cargado = new Indexacion.IndiceCargado[1];
            medirSerie(escritor, corrida, "CARGA_INDICE", 1, 0, (hilos, repeticion) -> {
                cargado[0] = null;
                return new Resultado(medir(n -> cargado[0] = Indexacion.cargar(indice, CAMPO), hilos), null);
            });

            String[] claves = clavesConsulta(corrida.volumen());
            medirSerie(escritor, corrida, "BUSQUEDA", 1, claves.length, (hilos, repeticion) ->
                    new Resultado(medir(n -> {
                        for (String clave : claves) {
                            Indexacion.buscar(origen, cargado[0], clave);
                        }
                    }, hilos), null));
            cargado[0] = null;

            if (compactador != null) {
                long bytesAntes = Files.size(origen);
                medirSerie(escritor, corrida, "PACK", 3, 0, (hilos, repeticion) -> {
                    String sufijo = corrida.volumen() + "-" + hilos + "-" + repeticion + ".tsv";
                    Path salida = trabajo.resolve("compactado-" + sufijo);
                    Path indiceNuevo = trabajo.resolve("indice-compactado-" + sufijo);
                    try {
                        Medicion medicion = medir(n -> {
                            compactador.compactar(origen, salida, n);
                            Indexacion.construir(salida, CAMPO, indiceNuevo, n);
                        }, hilos);
                        return new Resultado(medicion, bytesAntes - Files.size(salida));
                    } finally {
                        Files.deleteIfExists(indiceNuevo);
                        Files.deleteIfExists(salida);
                    }
                });
            }
        } finally {
            Files.deleteIfExists(indice);
            Files.deleteIfExists(origen);
        }
    }

    private static String[] clavesConsulta(int volumen) {
        String[] claves = new String[Math.min(MAX_CONSULTAS, volumen)];
        for (int i = 0; i < claves.length; i++) {
            int numero = 1 + (int) ((long) i * volumen / claves.length);
            claves[i] = Generador.dni(numero);
        }
        return claves;
    }

    private static void medirSerie(BufferedWriter escritor, Corrida corrida, String operacion,
                                   int modos, int consultas, Ensayo ensayo) throws Exception {
        Resultado[][] resultados = new Resultado[modos][REPETICIONES];
        for (int hilos = 0; hilos < modos; hilos++) {
            ensayo.ejecutar(hilos, 0);
        }
        for (int repeticion = 0; repeticion < REPETICIONES; repeticion++) {
            // Cada modo ocupa una posición distinta en cada ronda medida.
            for (int turno = 0; turno < modos; turno++) {
                int hilos = (turno + repeticion) % modos;
                resultados[hilos][repeticion] = ensayo.ejecutar(hilos, repeticion + 1);
            }
        }

        double medianaSecuencial = mediana(resultados[0]);
        for (Resultado[] modo : resultados) {
            double mediana = mediana(modo);
            for (int repeticion = 0; repeticion < modo.length; repeticion++) {
                Resultado resultado = modo[repeticion];
                Medicion medicion = resultado.medicion();
                int hilos = Math.max(1, medicion.hilos());
                double speedup = modos > 1 ? speedup(medianaSecuencial, mediana) : Double.NaN;
                String bytes = resultado.bytesRecuperados() == null
                        ? "" : Long.toString(resultado.bytesRecuperados());
                escritor.write(String.join("\t", operacion, Integer.toString(corrida.volumen()),
                        Long.toString(corrida.semilla()), Double.toString(corrida.bajas()),
                        medicion.hilos() == 0 ? "secuencial" : "paralelo", Integer.toString(hilos),
                        Integer.toString(repeticion + 1), Double.toString(medicion.segundos()),
                        Integer.toString(corrida.vcpu()), corrida.commit(), bytes, Double.toString(mediana),
                        decimal(speedup), decimal(speedup / hilos), CAMPO, Integer.toString(consultas)));
                escritor.write('\n');
            }
        }
    }

    private static double mediana(Resultado[] resultados) {
        return mediana(resultados[0].medicion().segundos(), resultados[1].medicion().segundos(),
                resultados[2].medicion().segundos());
    }

    static double mediana(double primero, double segundo, double tercero) {
        double[] segundos = {primero, segundo, tercero};
        Arrays.sort(segundos);
        return segundos[1];
    }

    static double speedup(double medianaSecuencial, double mediana) {
        return mediana > 0 ? medianaSecuencial / mediana : Double.NaN;
    }

    private static String decimal(double valor) {
        return Double.isFinite(valor) ? Double.toString(valor) : "";
    }

    @FunctionalInterface
    private interface Ensayo {
        Resultado ejecutar(int hilos, int repeticion) throws Exception;
    }

    private record Corrida(int volumen, long semilla, double bajas, int vcpu, String commit) {
    }

    private record Resultado(Medicion medicion, Long bytesRecuperados) {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 5) {
            System.err.println("Uso: java lsdfs.Benchmark <reporte.tsv> <commit> <semilla> <bajas> <volumen>...");
            System.exit(1);
        }
        int[] volumenes = new int[args.length - 4];
        for (int i = 0; i < volumenes.length; i++) {
            volumenes[i] = Integer.parseInt(args[i + 4]);
        }
        Path reporte = Path.of(args[0]);
        ejecutar(reporte, volumenes, Long.parseLong(args[2]), Double.parseDouble(args[3]), args[1], null);
        System.out.println("Reporte INDEX, CARGA_INDICE y BUSQUEDA: " + reporte.toAbsolutePath());
    }
}
