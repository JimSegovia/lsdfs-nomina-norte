package lsdfs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Pruebas ejecutables sin dependencias externas. */
public final class CompactacionPrueba {
    private static final String ANA = "0\t00000003\tAna\t35\tOperaciones";
    private static final String JOSE = "1\t00000002\tJosé\t28\tTecnología";
    private static final String LUCIA = "0\t00000001\tLucía\t35\tAdministración";

    public static void main(String[] args) throws IOException {
        Path directorio = Files.createTempDirectory("lsdfs-pack-prueba-");
        Path origen = directorio.resolve("origen.tsv");
        Path destino = directorio.resolve("compactado.tsv");
        Path indice = directorio.resolve("indice.tsv");
        try {
            probarMuestra(origen, destino, indice);
            probarVacios(origen, destino);
            probarSinBajas(origen, destino);
            probarCortes(origen, destino);
            probarRangoVacio(origen, destino);
            probarErrores(origen, destino);
            System.out.println("CompactacionPrueba: OK");
        } finally {
            Files.deleteIfExists(indice);
            Files.deleteIfExists(destino);
            Files.deleteIfExists(origen);
            Files.deleteIfExists(directorio);
        }
    }

    private static void probarMuestra(Path origen, Path destino, Path indice) throws IOException {
        escribir(origen, ANA, JOSE, LUCIA);
        byte[] entrada = Files.readAllBytes(origen);
        byte[] esperado = (ANA + "\n" + LUCIA + "\n").getBytes(StandardCharsets.UTF_8);
        for (int hilos = 0; hilos <= 2; hilos++) {
            Compactacion.Resumen resumen = Compactacion.compactar(origen, destino, hilos);
            comprobar(resumen.activos == 2 && resumen.eliminados == 1, "Conteos inesperados");
            comprobar(resumen.bytesAntes == entrada.length, "bytesAntes inesperado");
            comprobar(resumen.bytesDespues == esperado.length, "bytesDespues inesperado");
            comprobar(Arrays.equals(esperado, Files.readAllBytes(destino)),
                    "Salida inesperada con hilos=" + hilos);
            comprobar(Arrays.equals(entrada, Files.readAllBytes(origen)), "Se alteró la entrada");
            comprobar(resumen.bytesAntes - resumen.bytesDespues
                            == entrada.length - esperado.length,
                    "Espacio recuperado inexacto");
        }

        // La reconstrucción del índice sobre la salida debe devolver Ana y Lucía,
        // en ese orden, con offsets 0 y 30.
        Indexacion.construir(destino, "edad", indice, 2);
        comprobar(Arrays.equals("35\t0\n35\t30\n".getBytes(StandardCharsets.UTF_8),
                        Files.readAllBytes(indice)),
                "Índice reconstruido inesperado");
        iguales(Indexacion.buscar(destino, indice, "edad", "35"), ANA, LUCIA);
        Indexacion.IndiceCargado cargado = Indexacion.cargar(indice, "edad");
        iguales(Indexacion.buscar(destino, cargado, "35"), ANA, LUCIA);
    }

    private static void probarVacios(Path origen, Path destino) throws IOException {
        Files.writeString(origen, "", StandardCharsets.UTF_8);
        for (int hilos = 0; hilos <= 2; hilos++) {
            Compactacion.Resumen resumen = Compactacion.compactar(origen, destino, hilos);
            comprobar(resumen.activos == 0 && resumen.eliminados == 0
                            && resumen.bytesAntes == 0 && resumen.bytesDespues == 0,
                    "Vacío inesperado con hilos=" + hilos);
            comprobar(Files.readAllBytes(destino).length == 0, "Salida no vacía");
        }
        escribir(origen, JOSE);
        for (int hilos = 0; hilos <= 2; hilos++) {
            Compactacion.Resumen resumen = Compactacion.compactar(origen, destino, hilos);
            comprobar(resumen.activos == 0 && resumen.eliminados == 1
                            && resumen.bytesDespues == 0,
                    "Todo marcado inesperado con hilos=" + hilos);
        }
    }

    private static void probarSinBajas(Path origen, Path destino) throws IOException {
        escribir(origen, ANA, LUCIA);
        byte[] entrada = Files.readAllBytes(origen);
        for (int hilos = 0; hilos <= 2; hilos++) {
            Compactacion.Resumen resumen = Compactacion.compactar(origen, destino, hilos);
            comprobar(resumen.activos == 2 && resumen.eliminados == 0, "Conteos inesperados");
            comprobar(resumen.bytesAntes == resumen.bytesDespues, "Debió conservar el tamaño");
            comprobar(Arrays.equals(entrada, Files.readAllBytes(destino)),
                    "Sin bajas debe copiar idéntico con hilos=" + hilos);
        }
    }

    private static void probarCortes(Path origen, Path destino) throws IOException {
        // El punto medio cae en el segundo byte de la é.
        String primera = "0\t1\tabcdefghijé\t8\tQ";
        String segunda = "0\t2\tZ\t8\tQ";
        // La segunda fila está marcada: solo la primera sobrevive.
        String marcada = "1\t2\tZ\t8\tQ";
        escribir(origen, primera, marcada);
        byte[] entrada = Files.readAllBytes(origen);
        byte[] esperado = (primera + "\n").getBytes(StandardCharsets.UTF_8);
        for (int hilos = 0; hilos <= 2; hilos++) {
            Compactacion.Resumen resumen = Compactacion.compactar(origen, destino, hilos);
            comprobar(resumen.activos == 1 && resumen.eliminados == 1, "Conteos inesperados");
            comprobar(Arrays.equals(esperado, Files.readAllBytes(destino)),
                    "Corte con tilde inesperado con hilos=" + hilos);
            comprobar(Arrays.equals(entrada, Files.readAllBytes(origen)), "Se alteró la entrada");
        }

        // Filas de igual longitud para probar un corte que ya está alineado.
        escribir(origen, primera, segunda);
        esperado = Files.readAllBytes(origen);
        for (int hilos = 0; hilos <= 2; hilos++) {
            Compactacion.compactar(origen, destino, hilos);
            comprobar(Arrays.equals(esperado, Files.readAllBytes(destino)),
                    "Corte alineado inesperado con hilos=" + hilos);
        }
    }

    private static void probarRangoVacio(Path origen, Path destino) throws IOException {
        // Una sola fila con dos hilos deja un rango vacío.
        escribir(origen, ANA);
        byte[] entrada = Files.readAllBytes(origen);
        Compactacion.Resumen resumen = Compactacion.compactar(origen, destino, 2);
        comprobar(resumen.activos == 1 && resumen.eliminados == 0, "Conteos inesperados");
        comprobar(Arrays.equals(entrada, Files.readAllBytes(destino)), "Rango vacío inesperado");
    }

    private static void probarErrores(Path origen, Path destino) throws IOException {
        escribir(origen, ANA);
        esperarError(IllegalArgumentException.class,
                () -> Compactacion.compactar(origen, destino, 3));
        esperarError(IllegalArgumentException.class,
                () -> Compactacion.compactar(origen, origen, 2));
        comprobar(Files.readString(origen, StandardCharsets.UTF_8).equals(ANA + "\n"),
                "Se sobrescribió la entrada");

        // La salida anterior debe conservarse si la nueva compactación falla.
        Compactacion.compactar(origen, destino, 0);
        byte[] anterior = Files.readAllBytes(destino);
        // Sin LF al final del archivo: la última fila queda truncada.
        Files.write(origen, (ANA + "\n0\t2\tB").getBytes(StandardCharsets.UTF_8));
        esperarError(IOException.class, () -> Compactacion.compactar(origen, destino, 0));
        comprobar(Arrays.equals(anterior, Files.readAllBytes(destino)),
                "Se alteró la salida anterior");

        escribir(origen, ANA, "X\t2\tB\t8\tQ");
        esperarError(IOException.class, () -> Compactacion.compactar(origen, destino, 0));
    }

    private static void escribir(Path ruta, String... lineas) throws IOException {
        Files.writeString(ruta, String.join("\n", lineas) + "\n", StandardCharsets.UTF_8);
    }

    private static void iguales(String[] obtenido, String... esperado) {
        comprobar(Arrays.equals(esperado, obtenido),
                "Búsqueda inesperada: " + Arrays.toString(obtenido));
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
