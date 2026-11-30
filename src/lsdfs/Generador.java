package lsdfs;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.Random;

/** Genera tablas sintéticas reproducibles con el formato TSV de LSDFS. */
public final class Generador {
    static final int MAX_FILAS = 99_999_999;
    private static final String[] NOMBRES = {"Ana", "Bruno", "Camila", "Diego", "Inés",
        "José", "Lucía", "Martín", "Nicolás", "Sofía"};
    private static final String[] APELLIDOS = {"Aguilar", "Cárdenas", "Díaz", "Espinoza",
        "García", "Loayza", "Quispe", "Ríos", "Salazar", "Valdés"};
    private static final String[] AREAS = {"Operaciones", "Tecnología", "Administración",
        "Recursos Humanos"};
    private static final LocalDate INICIO = LocalDate.of(2025, 1, 1);

    private Generador() {
    }

    public static void generar(Path destino, String tabla, int cantidad, long semilla,
                               double proporcionBajas) throws IOException {
        long semillaTabla = switch (tabla) {
            case "empleados" -> semilla;
            case "planillas" -> semilla + 1;
            case "asistencias" -> semilla + 2;
            case "areas" -> semilla + 3;
            default -> throw new IllegalArgumentException("Tabla desconocida: " + tabla);
        };
        if (cantidad < 0 || cantidad > MAX_FILAS) {
            throw new IllegalArgumentException("cantidad debe estar entre 0 y " + MAX_FILAS);
        }
        validarProporcion(proporcionBajas);

        Random random = new Random(semillaTabla);
        Path salida = destino.toAbsolutePath();
        Path directorio = Files.createDirectories(salida.getParent());
        Path temporal = Files.createTempFile(directorio, "lsdfs-generador-", ".tmp");
        try {
            try (BufferedWriter escritor = Files.newBufferedWriter(temporal, StandardCharsets.UTF_8)) {
                for (int fila = 0; fila < cantidad; fila++) {
                    escritor.write(random.nextDouble() < proporcionBajas ? '1' : '0');
                    escritor.write('\t');
                    escritor.write(campos(tabla, fila, random));
                    escritor.write('\n');
                }
            }
            Files.move(temporal, salida, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporal);
        }
    }

    /** Crea cuatro áreas y una fila por DNI en Empleados, Planillas y Asistencias. */
    public static void generarConjunto(Path directorio, int cantidad, long semilla,
                                       double proporcionBajas) throws IOException {
        generar(directorio.resolve("empleados.tsv"), "empleados", cantidad, semilla, proporcionBajas);
        generar(directorio.resolve("areas.tsv"), "areas", AREAS.length, semilla, proporcionBajas);
        generar(directorio.resolve("planillas.tsv"), "planillas", cantidad, semilla, proporcionBajas);
        generar(directorio.resolve("asistencias.tsv"), "asistencias", cantidad, semilla, proporcionBajas);
    }

    private static String campos(String tabla, int fila, Random random) {
        return switch (tabla) {
            case "empleados" -> dni(fila + 1) + "\t" + nombre(random) + "\t"
                    + (18 + random.nextInt(53)) + "\t" + codigoArea(random.nextInt(AREAS.length));
            case "planillas" -> dni(fila + 1) + "\t" + "2025-" + rellenar(fila % 12 + 1, 2)
                    + "\t" + (113_000 + random.nextInt(837_001));
            case "asistencias" -> dni(fila + 1) + "\t" + INICIO.plusDays(fila % 365)
                    + "\t08:" + rellenar(random.nextInt(60), 2)
                    + "\t17:" + rellenar(random.nextInt(60), 2);
            case "areas" -> codigoArea(fila) + "\t" + nombreArea(fila) + "\t" + nombre(random);
            default -> throw new IllegalArgumentException("Tabla desconocida: " + tabla);
        };
    }

    private static String nombre(Random random) {
        return NOMBRES[random.nextInt(NOMBRES.length)] + " "
                + APELLIDOS[random.nextInt(APELLIDOS.length)];
    }

    private static String nombreArea(int fila) {
        return fila < AREAS.length ? AREAS[fila] : "Área " + codigoArea(fila);
    }

    private static String codigoArea(int fila) {
        return rellenar(fila + 1, 4);
    }

    static String dni(int numero) {
        return rellenar(numero, 8);
    }

    private static String rellenar(int numero, int ancho) {
        String texto = Integer.toString(numero);
        return "0".repeat(Math.max(0, ancho - texto.length())) + texto;
    }

    static void validarProporcion(double proporcionBajas) {
        if (!Double.isFinite(proporcionBajas) || proporcionBajas < 0 || proporcionBajas > 1) {
            throw new IllegalArgumentException("proporcionBajas debe estar entre 0 y 1");
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 5) {
            System.err.println("Uso: java lsdfs.Generador <destino> <tabla|todas> <cantidad> <semilla> <bajas>");
            System.exit(1);
        }
        Path destino = Path.of(args[0]);
        int cantidad = Integer.parseInt(args[2]);
        long semilla = Long.parseLong(args[3]);
        double bajas = Double.parseDouble(args[4]);
        if (args[1].equals("todas")) {
            generarConjunto(destino, cantidad, semilla, bajas);
        } else {
            generar(destino, args[1], cantidad, semilla, bajas);
        }
    }
}
