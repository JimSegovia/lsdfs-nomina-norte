package lsdfs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Pruebas ejecutables sin dependencias externas. */
public final class IndexacionPrueba {
    private static final String ANA = "0\t00000003\tAna\t35\tOperaciones";
    private static final String JOSE = "1\t00000002\tJosé\t28\tTecnología";
    private static final String LUCIA = "0\t00000001\tLucía\t35\tAdministración";

    public static void main(String[] args) throws IOException {
        Path directorio = Files.createTempDirectory("lsdfs-index-prueba-");
        Path origen = directorio.resolve("origen.tsv");
        Path indice = directorio.resolve("indice.tsv");
        Path compactado = directorio.resolve("version-2.tsv");
        try {
            probarMuestra(origen, indice, compactado);
            probarOrdenYEsquema(origen, indice);
            probarCortes(origen, indice);
            probarCrecimientoDelArreglo(origen, indice);
            probarVacios(origen, indice);
            probarErrores(origen, indice);
            System.out.println("IndexacionPrueba: OK");
        } finally {
            Files.deleteIfExists(indice);
            Files.deleteIfExists(compactado);
            Files.deleteIfExists(origen);
            Files.deleteIfExists(directorio);
        }
    }

    private static void probarMuestra(Path origen, Path indice, Path compactado) throws IOException {
        escribir(origen, ANA, JOSE, LUCIA);
        verificarModos(origen, "edad", indice, "35\t0\n35\t62\n");
        iguales(Indexacion.buscar(origen, indice, "edad", "35"), ANA, LUCIA);
        iguales(Indexacion.buscar(origen, indice, "edad", "28"));
        Indexacion.IndiceCargado cargado = Indexacion.cargar(indice, "edad");
        iguales(Indexacion.buscar(origen, cargado, "035"), ANA, LUCIA);
        iguales(Indexacion.buscar(origen, cargado, "34"));
        iguales(Indexacion.buscar(origen, cargado, "36"));

        verificarModos(origen, "dni", indice, "00000001\t62\n00000003\t0\n");
        iguales(Indexacion.buscar(origen, indice, "dni", "00000002"));
        iguales(Indexacion.buscar(origen, indice, "dni", "00000001"), LUCIA);
        iguales(Indexacion.buscar(origen, indice, "dni", "1"));

        // Simula los bytes de salida de PACK para probar la reconstrucción de offsets.
        escribir(compactado, ANA, LUCIA);
        verificarModos(compactado, "edad", indice, "35\t0\n35\t30\n");
        iguales(Indexacion.buscar(compactado, indice, "edad", "35"), ANA, LUCIA);
    }

    private static void probarOrdenYEsquema(Path origen, Path indice) throws IOException {
        String mayor = "0\t01\t2026-01\t10";
        String menor = "0\t02\t2026-01\t2";
        String extremo = "0\t03\t2026-01\t9223372036854775807";
        escribir(origen, mayor, menor, extremo);
        verificarModos(origen, "salario_centimos", indice, "2\t16\n10\t0\n9223372036854775807\t31\n");
        iguales(Indexacion.buscar(origen, indice, "salario_centimos", "10"), mayor);
        iguales(Indexacion.buscar(origen, indice, "salario_centimos", "9223372036854775807"), extremo);

        String empleado = "0\t00001\tLucía\t30\tÁrea";
        escribir(origen, empleado);
        verificarModos(origen, "nombre", indice, "Lucía\t0\n");
        iguales(Indexacion.buscar(origen, indice, "nombre", "Lucía"), empleado);

        String area = "0\t001\tTecnología\tInés";
        escribir(origen, area);
        verificarModos(origen, "nombre", indice, "Tecnología\t0\n");
        iguales(Indexacion.buscar(origen, indice, "nombre", "Tecnología"), area);
        verificarModos(origen, "codigo", indice, "001\t0\n");

        String asistencia = "0\t00001\t2026-01-01\t08:00\t17:00";
        escribir(origen, asistencia);
        verificarModos(origen, "salida", indice, "17:00\t0\n");
        iguales(Indexacion.buscar(origen, indice, "salida", "17:00"), asistencia);
    }

    private static void probarCortes(Path origen, Path indice) throws IOException {
        // El punto medio cae en el segundo byte de la é.
        String primera = "0\t1\tabcdefghijé\t8\tQ";
        String segunda = "0\t2\tZ\t8\tQ";
        escribir(origen, primera, segunda);
        verificarModos(origen, "edad", indice, "8\t0\n8\t21\n");
        iguales(Indexacion.buscar(origen, indice, "edad", "8"), primera, segunda);

        // Filas de igual longitud para probar un corte que ya está alineado.
        primera = "0\t1\tA\t8\tQ";
        escribir(origen, primera, segunda);
        verificarModos(origen, "edad", indice, "8\t0\n8\t10\n");
        iguales(Indexacion.buscar(origen, indice, "edad", "8"), primera, segunda);
    }

    private static void probarVacios(Path origen, Path indice) throws IOException {
        Files.writeString(origen, "", StandardCharsets.UTF_8);
        verificarModos(origen, "edad", indice, "");
        iguales(Indexacion.buscar(origen, indice, "edad", "35"));
        escribir(origen, JOSE);
        verificarModos(origen, "edad", indice, "");
        iguales(Indexacion.buscar(origen, indice, "edad", "28"));
    }

    private static void probarCrecimientoDelArreglo(Path origen, Path indice) throws IOException {
        StringBuilder entrada = new StringBuilder();
        for (int edad = 49; edad >= 10; edad--) {
            entrada.append("0\t01\tA\t").append(edad).append("\tQ\n");
        }
        Files.writeString(origen, entrada, StandardCharsets.UTF_8);

        // Cada fila tiene 12 bytes. La primera edad del índice está al final del TSV.
        StringBuilder esperado = new StringBuilder();
        for (int edad = 10; edad <= 49; edad++) {
            int offset = (49 - edad) * 12;
            esperado.append(edad).append('\t').append(offset).append('\n');
        }
        verificarModos(origen, "edad", indice, esperado.toString());
        iguales(Indexacion.buscar(origen, indice, "edad", "10"), "0\t01\tA\t10\tQ");
    }

    private static void probarErrores(Path origen, Path indice) throws IOException {
        escribir(origen, ANA);
        esperarError(IllegalArgumentException.class,
                () -> Indexacion.construir(origen, "desconocido", indice, 0));
        esperarError(IllegalArgumentException.class,
                () -> Indexacion.construir(origen, "edad", indice, 3));
        esperarError(IllegalArgumentException.class,
                () -> Indexacion.construir(origen, "edad", origen, 2));
        comprobar(Files.readString(origen).equals(ANA + "\n"), "Se sobrescribió la entrada");

        escribir(origen, ANA, "0\t2\tB\tinvalida\tQ");
        Files.writeString(indice, "35\t0\n", StandardCharsets.UTF_8);
        esperarError(IOException.class, () -> Indexacion.construir(origen, "edad", indice, 2));
        comprobar(Files.readString(indice).equals("35\t0\n"), "Se alteró el índice anterior");
    }

    private static void verificarModos(Path origen, String campo, Path indice, String esperado)
            throws IOException {
        byte[] entrada = Files.readAllBytes(origen);
        byte[] salida = esperado.getBytes(StandardCharsets.UTF_8);
        for (int hilos = 0; hilos <= 2; hilos++) {
            Indexacion.construir(origen, campo, indice, hilos);
            comprobar(Arrays.equals(salida, Files.readAllBytes(indice)),
                    "Índice inesperado para " + campo + " con hilos=" + hilos);
            comprobar(Arrays.equals(entrada, Files.readAllBytes(origen)), "Se alteró la entrada");
        }
    }

    private static void escribir(Path ruta, String... lineas) throws IOException {
        Files.writeString(ruta, String.join("\n", lineas) + "\n", StandardCharsets.UTF_8);
    }

    private static void iguales(String[] obtenido, String... esperado) {
        comprobar(Arrays.equals(esperado, obtenido), "Búsqueda inesperada: " + Arrays.toString(obtenido));
    }

    private static void esperarError(Class<? extends Exception> tipo, Operacion operacion)
            throws IOException {
        try {
            operacion.ejecutar();
        } catch (IOException | RuntimeException error) {
            if (tipo.isInstance(error)) {
                return;
            }
            throw error;
        }
        throw new AssertionError("Se esperaba " + tipo.getSimpleName());
    }

    private static void comprobar(boolean condicion, String mensaje) {
        if (!condicion) {
            throw new AssertionError(mensaje);
        }
    }

    @FunctionalInterface
    private interface Operacion {
        void ejecutar() throws IOException;
    }
}
