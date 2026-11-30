package lsdfs;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/** Construye índices de registros activos sobre los archivos TSV de LSDFS. */
public final class Indexacion {
    private Indexacion() {
    }

    public static void construir(Path origen, String campo, Path destino, int hilos)
            throws IOException {
        Campo esquema = Campo.de(campo);
        if (hilos != 0) {
            throw new IllegalArgumentException("hilos debe ser 0 en el modo secuencial");
        }
        if (origen.toAbsolutePath().normalize().equals(destino.toAbsolutePath().normalize())
                || (Files.exists(destino) && Files.isSameFile(origen, destino))) {
            throw new IllegalArgumentException("El origen y el destino deben ser distintos");
        }

        Par[] pares;
        try (RandomAccessFile archivo = new RandomAccessFile(origen.toFile(), "r")) {
            pares = leerBloque(archivo, esquema, 0, archivo.length());
        }
        escribirIndice(destino, pares);
    }

    private static Par[] leerBloque(RandomAccessFile archivo, Campo campo, long inicio, long fin)
            throws IOException {
        Pares pares = new Pares();
        archivo.seek(inicio);
        long offset = inicio;
        while (offset < fin) {
            String linea = leerUtf8(archivo);
            if (linea == null) {
                throw new IOException("Fin inesperado del TSV en el byte " + offset);
            }
            if (activo(linea, offset)) {
                pares.agregar(campo.par(campo.extraer(linea, offset), offset));
            }
            offset = archivo.getFilePointer();
        }
        Par[] bloque = pares.resultado();
        ordenar(bloque, new Par[bloque.length], 0, bloque.length, campo);
        return bloque;
    }

    private static String leerUtf8(RandomAccessFile archivo) throws IOException {
        String linea = archivo.readLine();
        if (linea == null) {
            return null;
        }
        return new String(linea.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }

    private static boolean activo(String linea, long offset) throws IOException {
        if (linea.startsWith("0\t")) {
            return true;
        }
        if (linea.startsWith("1\t")) {
            return false;
        }
        throw new IOException("Indicador inválido en el byte " + offset);
    }

    private static void escribirIndice(Path destino, Par[] pares) throws IOException {
        Path salida = destino.toAbsolutePath();
        Path temporal = Files.createTempFile(salida.getParent(), "lsdfs-index-", ".tmp");
        try {
            try (BufferedWriter escritor = Files.newBufferedWriter(temporal, StandardCharsets.UTF_8)) {
                for (Par par : pares) {
                    escritor.write(par.clave());
                    escritor.write('\t');
                    escritor.write(Long.toString(par.offset()));
                    escritor.write('\n');
                }
            }
            Files.move(temporal, salida, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporal);
        }
    }

    private static void ordenar(Par[] pares, Par[] auxiliar, int inicio, int fin, Campo campo) {
        if (fin - inicio < 2) {
            return;
        }
        int medio = inicio + (fin - inicio) / 2;
        ordenar(pares, auxiliar, inicio, medio, campo);
        ordenar(pares, auxiliar, medio, fin, campo);
        mezclar(pares, inicio, medio, pares, medio, fin, auxiliar, inicio, campo);
        System.arraycopy(auxiliar, inicio, pares, inicio, fin - inicio);
    }

    private static void mezclar(Par[] izquierda, int i, int finIzquierda,
                                Par[] derecha, int j, int finDerecha,
                                Par[] destino, int posicion, Campo campo) {
        while (i < finIzquierda && j < finDerecha) {
            if (campo.comparar(izquierda[i], derecha[j]) <= 0) {
                destino[posicion++] = izquierda[i++];
            } else {
                destino[posicion++] = derecha[j++];
            }
        }
        System.arraycopy(izquierda, i, destino, posicion, finIzquierda - i);
        System.arraycopy(derecha, j, destino, posicion + finIzquierda - i, finDerecha - j);
    }

    private record Par(String clave, long numero, long offset) {
    }

    private static final class Pares {
        private Par[] datos = new Par[16];
        private int cantidad;

        void agregar(Par par) {
            if (cantidad == datos.length) {
                datos = Arrays.copyOf(datos, Math.multiplyExact(datos.length, 2));
            }
            datos[cantidad++] = par;
        }

        Par[] resultado() {
            return Arrays.copyOf(datos, cantidad);
        }
    }

    private record Campo(int columna, boolean numerico) {
        static Campo de(String nombre) {
            return switch (nombre) {
                case "dni", "codigo" -> new Campo(1, false);
                case "nombre", "mes", "fecha" -> new Campo(2, false);
                case "jefe", "entrada" -> new Campo(3, false);
                case "edad", "salario_centimos" -> new Campo(3, true);
                case "area", "salida" -> new Campo(4, false);
                default -> throw new IllegalArgumentException("Campo desconocido: " + nombre);
            };
        }

        String extraer(String linea, long offset) throws IOException {
            int inicio = 0;
            for (int posicion = 0; posicion < columna; posicion++) {
                int tabulacion = linea.indexOf('\t', inicio);
                if (tabulacion < 0) {
                    throw new IOException("Falta la columna " + columna + " en el byte " + offset);
                }
                inicio = tabulacion + 1;
            }
            int fin = linea.indexOf('\t', inicio);
            return linea.substring(inicio, fin < 0 ? linea.length() : fin);
        }

        Par par(String clave, long offset) throws IOException {
            try {
                return new Par(clave, numerico ? Long.parseLong(clave) : 0, offset);
            } catch (NumberFormatException error) {
                throw new IOException("Clave numérica inválida en el byte " + offset, error);
            }
        }

        int compararClave(Par primero, Par segundo) {
            return numerico
                    ? Long.compare(primero.numero(), segundo.numero())
                    : primero.clave().compareTo(segundo.clave());
        }

        int comparar(Par primero, Par segundo) {
            int orden = compararClave(primero, segundo);
            return orden == 0 ? Long.compare(primero.offset(), segundo.offset()) : orden;
        }
    }
}
