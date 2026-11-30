package lsdfs;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Guarda una clave y una posición en bytes por cada fila activa del TSV.
 * El índice queda ordenado para encontrar una clave sin recorrer todo el archivo.
 */
public final class Indexacion {
    private Indexacion() {
    }

    /** Usa el hilo llamante si hilos vale 0, o crea uno o dos trabajadores. */
    public static void construir(Path origen, String campo, Path destino, int hilos)
            throws IOException {
        Campo esquema = Campo.de(campo);
        if (hilos < 0 || hilos > 2) {
            throw new IllegalArgumentException("hilos debe ser 0, 1 o 2");
        }
        if (origen.toAbsolutePath().normalize().equals(destino.toAbsolutePath().normalize())
                || (Files.exists(destino) && Files.isSameFile(origen, destino))) {
            throw new IllegalArgumentException("El origen y el destino deben ser distintos");
        }

        Par[] pares;
        try (RandomAccessFile archivo = new RandomAccessFile(origen.toFile(), "r")) {
            long longitud = archivo.length();
            if (hilos == 0) {
                pares = leerBloque(archivo, esquema, 0, longitud);
            } else {
                long[] limites = {0, longitud};
                if (hilos == 2) {
                    long corte = alinearCorte(archivo, longitud / 2, longitud);
                    limites = new long[] {0, corte, longitud};
                }
                pares = construirParalelo(origen, esquema, limites);
            }
        }
        escribirIndice(destino, pares);
    }

    private static long alinearCorte(RandomAccessFile archivo, long corte, long longitud)
            throws IOException {
        if (corte == 0 || corte == longitud) {
            return corte;
        }
        // Si el byte anterior es LF, el corte ya está al inicio de una fila.
        // Si no, seguimos hasta el próximo LF. Así no partimos filas ni tildes.
        archivo.seek(corte - 1);
        for (long posicion = corte; posicion < longitud; posicion++) {
            if (archivo.read() == '\n') {
                return posicion;
            }
        }
        return longitud;
    }

    private static Par[] construirParalelo(Path origen, Campo campo, long[] limites)
            throws IOException {
        Trabajador[] trabajadores = new Trabajador[limites.length - 1];
        for (int i = 0; i < trabajadores.length; i++) {
            trabajadores[i] = new Trabajador(i + 1, origen, campo, limites[i], limites[i + 1]);
        }

        try {
            for (Thread trabajador : trabajadores) {
                trabajador.start();
            }
        } finally {
            esperarTrabajadores(trabajadores);
        }
        // join permite leer con seguridad el resultado o error de cada trabajador.
        for (Trabajador trabajador : trabajadores) {
            if (trabajador.error instanceof Error) {
                throw (Error) trabajador.error;
            }
            if (trabajador.error != null) {
                throw new IOException("Error en " + trabajador.getName(), trabajador.error);
            }
        }

        Par[] izquierda = trabajadores[0].pares;
        if (trabajadores.length == 1) {
            return izquierda;
        }
        // Los dos bloques ya están ordenados, así que solo queda mezclarlos.
        Par[] derecha = trabajadores[1].pares;
        Par[] pares = new Par[Math.addExact(izquierda.length, derecha.length)];
        mezclar(izquierda, 0, izquierda.length, derecha, 0, derecha.length, pares, 0, campo);
        return pares;
    }

    private static void esperarTrabajadores(Thread[] trabajadores) throws IOException {
        // Incluso si se interrumpe la espera, dejamos que todos cierren su lector.
        InterruptedException interrupcion = null;
        for (Thread trabajador : trabajadores) {
            while (true) {
                try {
                    trabajador.join();
                    break;
                } catch (InterruptedException error) {
                    interrupcion = error;
                }
            }
        }
        if (interrupcion != null) {
            Thread.currentThread().interrupt();
            throw new IOException("Se interrumpió la espera de los trabajadores de INDEX", interrupcion);
        }
    }

    private static final class Trabajador extends Thread {
        private final Path origen;
        private final Campo campo;
        private final long inicio;
        private final long fin;
        private Par[] pares;
        private Throwable error;

        private Trabajador(int numero, Path origen, Campo campo, long inicio, long fin) {
            super("bloque de INDEX " + numero);
            this.origen = origen;
            this.campo = campo;
            this.inicio = inicio;
            this.fin = fin;
        }

        @Override
        public void run() {
            // Cada trabajador tiene su propio lector y su propia posición en el archivo.
            try (RandomAccessFile archivo = new RandomAccessFile(origen.toFile(), "r")) {
                pares = leerBloque(archivo, campo, inicio, fin);
            } catch (IOException | RuntimeException | Error fallo) {
                error = fallo;
            }
        }
    }

    /** Carga el índice y devuelve las filas que coinciden con la clave. */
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

    /** Busca con un índice ya cargado, por ejemplo al medir varias consultas. */
    public static String[] buscar(Path origen, IndiceCargado indice, String clave) throws IOException {
        Campo campo = indice.campo;
        Par consulta = campo.claveConsulta(clave);
        Par[] pares = indice.pares;
        int inicio = primeraCoincidencia(pares, campo, consulta);
        // Las claves iguales están juntas. Contamos cuántas filas hay que recuperar.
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
                long offset = pares[i].offset;
                // El índice nos lleva directamente al primer byte de la fila.
                archivo.seek(offset);
                String linea = leerUtf8(archivo);
                if (linea == null || !activo(linea, offset)
                        || !campo.extraer(linea, offset).equals(pares[i].clave)) {
                    throw new IOException("El índice no coincide con el TSV en el byte " + offset);
                }
                lineas[i - inicio] = linea;
            }
        }
        return lineas;
    }

    private static int primeraCoincidencia(Par[] pares, Campo campo, Par consulta) {
        // Buscamos la primera posición con clave mayor o igual a la pedida.
        // Si encontramos una clave igual, seguimos buscando hacia la izquierda.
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
        // La fila pertenece al bloque si su primer byte está antes del límite.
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
        // readLine lee los bytes sin interpretar UTF-8. Los recuperamos para leer las tildes.
        byte[] bytes = linea.getBytes(StandardCharsets.ISO_8859_1);
        return new String(bytes, StandardCharsets.UTF_8);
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
        // Preparamos el índice completo antes de reemplazar el anterior.
        Path temporal = Files.createTempFile(salida.getParent(), "lsdfs-index-", ".tmp");
        try {
            try (BufferedWriter escritor = Files.newBufferedWriter(temporal, StandardCharsets.UTF_8)) {
                for (Par par : pares) {
                    escritor.write(par.clave);
                    escritor.write('\t');
                    escritor.write(Long.toString(par.offset));
                    escritor.write('\n');
                }
            }
            Files.move(temporal, salida, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporal);
        }
    }

    private static void ordenar(Par[] pares, Par[] auxiliar, int inicio, int fin, Campo campo) {
        // Un tramo de cero o un elemento ya está ordenado. Los demás se dividen en dos.
        if (fin - inicio < 2) {
            return;
        }
        int medio = inicio + (fin - inicio) / 2;
        ordenar(pares, auxiliar, inicio, medio, campo);
        ordenar(pares, auxiliar, medio, fin, campo);
        mezclar(pares, inicio, medio, pares, medio, fin, auxiliar, inicio, campo);
        for (int i = inicio; i < fin; i++) {
            pares[i] = auxiliar[i];
        }
    }

    private static void mezclar(Par[] izquierda, int siguienteIzquierda, int finIzquierda,
                                Par[] derecha, int siguienteDerecha, int finDerecha,
                                Par[] destino, int posicion, Campo campo) {
        // Miramos el primer par pendiente de cada tramo y copiamos el menor.
        while (siguienteIzquierda < finIzquierda && siguienteDerecha < finDerecha) {
            Par parIzquierdo = izquierda[siguienteIzquierda];
            Par parDerecho = derecha[siguienteDerecha];
            if (campo.comparar(parIzquierdo, parDerecho) <= 0) {
                destino[posicion] = parIzquierdo;
                siguienteIzquierda++;
            } else {
                destino[posicion] = parDerecho;
                siguienteDerecha++;
            }
            posicion++;
        }
        // Cuando se agota un tramo, copiamos lo que quede del otro.
        while (siguienteIzquierda < finIzquierda) {
            destino[posicion] = izquierda[siguienteIzquierda];
            siguienteIzquierda++;
            posicion++;
        }
        while (siguienteDerecha < finDerecha) {
            destino[posicion] = derecha[siguienteDerecha];
            siguienteDerecha++;
            posicion++;
        }
    }

    private static final class Par {
        private final String clave;
        private final long numero;
        private final long offset;

        private Par(String clave, long numero, long offset) {
            this.clave = clave;
            this.numero = numero;
            this.offset = offset;
        }
    }

    /** Arreglo que crece cuando se llenan sus posiciones. */
    private static final class Pares {
        private Par[] datos = new Par[16];
        private int cantidad;

        void agregar(Par par) {
            if (cantidad == datos.length) {
                datos = copiar(Math.multiplyExact(datos.length, 2));
            }
            datos[cantidad] = par;
            cantidad++;
        }

        Par[] resultado() {
            return copiar(cantidad);
        }

        private Par[] copiar(int capacidad) {
            Par[] copia = new Par[capacidad];
            for (int i = 0; i < cantidad; i++) {
                copia[i] = datos[i];
            }
            return copia;
        }
    }

    private static final class Campo {
        private final int columna;
        private final boolean numerico;

        private Campo(int columna, boolean numerico) {
            this.columna = columna;
            this.numerico = numerico;
        }

        static Campo de(String nombre) {
            // La columna 0 es el indicador. Los campos compartidos conservan su posición.
            // Edad y salario se comparan como números. DNI y código conservan sus ceros.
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
            // El offset se usa para leer filas. La consulta solo necesita la clave.
            return new Par(clave, numerico ? Long.parseLong(clave) : 0, 0);
        }

        int compararClave(Par primero, Par segundo) {
            if (numerico) {
                return Long.compare(primero.numero, segundo.numero);
            }
            return primero.clave.compareTo(segundo.clave);
        }

        int comparar(Par primero, Par segundo) {
            int orden = compararClave(primero, segundo);
            // Si hay empate, el menor offset mantiene el orden original de las filas.
            if (orden == 0) {
                return Long.compare(primero.offset, segundo.offset);
            }
            return orden;
        }
    }
}
