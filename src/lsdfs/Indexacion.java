package lsdfs;

import java.io.BufferedReader;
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

    public static String[] buscar(Path origen, Path indice, String campo, String clave)
            throws IOException {
        return buscar(origen, cargar(indice, campo), clave);
    }

    /** Carga el índice una sola vez para reutilizarlo en consultas a la misma versión del TSV. */
    public static IndiceCargado cargar(Path indice, String campo) throws IOException {
        Campo esquema = Campo.de(campo);
        Pares pares = new Pares();
        try (BufferedReader lector = Files.newBufferedReader(indice, StandardCharsets.UTF_8)) {
            String linea;
            int numeroLinea = 0;
            while ((linea = lector.readLine()) != null) {
                numeroLinea++;
                int separador = linea.indexOf('\t');
                if (separador < 0) {
                    throw new IOException("Falta el separador en la línea " + numeroLinea + " del índice");
                }
                long offset = leerOffset(linea.substring(separador + 1), numeroLinea);
                pares.agregar(esquema.par(linea.substring(0, separador), offset));
            }
        }
        return new IndiceCargado(esquema, pares.resultado());
    }

    public static String[] buscar(Path origen, IndiceCargado indice, String clave) throws IOException {
        Campo campo = indice.campo;
        Par consulta = campo.claveConsulta(clave);
        Par[] pares = indice.pares;
        int inicio = primeraCoincidencia(pares, campo, consulta);
        int fin = inicio;
        while (fin < pares.length && campo.compararClave(pares[fin], consulta) == 0) {
            fin++;
        }

        String[] lineas = new String[fin - inicio];
        if (lineas.length == 0) {
            return lineas;
        }
        try (RandomAccessFile archivo = new RandomAccessFile(origen.toFile(), "r")) {
            for (int i = inicio; i < fin; i++) {
                long offset = pares[i].offset();
                archivo.seek(offset);
                String linea = leerUtf8(archivo);
                if (linea == null || !activo(linea, offset)
                        || !campo.extraer(linea, offset).equals(pares[i].clave())) {
                    throw new IOException("El índice no coincide con el TSV en el byte " + offset);
                }
                lineas[i - inicio] = linea;
            }
        }
        return lineas;
    }

    private static int primeraCoincidencia(Par[] pares, Campo campo, Par consulta) {
        int inicio = 0;
        int fin = pares.length;
        while (inicio < fin) {
            int medio = inicio + (fin - inicio) / 2;
            if (campo.compararClave(pares[medio], consulta) < 0) {
                inicio = medio + 1;
            } else {
                fin = medio;
            }
        }
        return inicio;
    }

    private static long leerOffset(String valor, int numeroLinea) throws IOException {
        try {
            long offset = Long.parseLong(valor);
            if (offset >= 0) {
                return offset;
            }
        } catch (NumberFormatException error) {
            throw new IOException("Offset inválido en la línea " + numeroLinea + " del índice", error);
        }
        throw new IOException("Offset negativo en la línea " + numeroLinea + " del índice");
    }

    /** Índice inmutable que se puede compartir entre consultas. */
    public static final class IndiceCargado {
        private final Campo campo;
        private final Par[] pares;

        private IndiceCargado(Campo campo, Par[] pares) {
            this.campo = campo;
            this.pares = pares;
        }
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

        Par claveConsulta(String clave) {
            return new Par(clave, numerico ? Long.parseLong(clave) : 0, 0);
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
