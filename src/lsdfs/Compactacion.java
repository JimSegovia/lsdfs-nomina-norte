package lsdfs;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Copia las filas activas del TSV a un archivo compactado.
 * Cada fila empieza con 0 (activa) o 1 (marcada) seguido de tabulación.
 * Los bytes de las filas activas se conservan tal cual, en su orden original.
 * El espacio recuperado es bytesAntes menos bytesDespues.
 */
public final class Compactacion {
    private Compactacion() {
    }

    /** Usa el hilo llamante si hilos vale 0, o crea uno o dos trabajadores. */
    public static Resumen compactar(Path origen, Path destino, int hilos)
            throws IOException {
        if (hilos < 0 || hilos > 2) {
            throw new IllegalArgumentException("hilos debe ser 0, 1 o 2");
        }
        if (origen.toAbsolutePath().normalize().equals(destino.toAbsolutePath().normalize())
                || (Files.exists(destino) && Files.isSameFile(origen, destino))) {
            throw new IllegalArgumentException("El origen y el destino deben ser distintos");
        }

        Path salida = destino.toAbsolutePath();
        if (salida.getParent() != null) {
            Files.createDirectories(salida.getParent());
        }
        // Construimos en un temporal para no publicar una salida a medias si algo falla.
        Path temporal = Files.createTempFile(salida.getParent(), "lsdfs-pack-", ".tmp");
        try {
            Resumen resumen;
            long longitud = Files.size(origen);
            if (hilos == 0) {
                resumen = compactarSecuencial(origen, temporal, longitud);
            } else {
                long[] limites = {0, longitud};
                if (hilos == 2) {
                    long corte = alinearCorte(origen, longitud / 2, longitud);
                    limites = new long[] {0, corte, longitud};
                }
                resumen = compactarParalelo(origen, temporal, longitud, limites);
            }
            long escrito = Files.size(temporal);
            if (escrito != resumen.bytesDespues) {
                throw new IOException("Tamaño final " + escrito
                        + " distinto del esperado " + resumen.bytesDespues);
            }
            Files.move(temporal, salida, StandardCopyOption.REPLACE_EXISTING);
            return resumen;
        } finally {
            Files.deleteIfExists(temporal);
        }
    }

    private static Resumen compactarSecuencial(Path origen, Path temporal, long longitud)
            throws IOException {
        long activos = 0;
        long eliminados = 0;
        long bytesActivos = 0;
        try (RandomAccessFile entrada = new RandomAccessFile(origen.toFile(), "r");
             RandomAccessFile salida = new RandomAccessFile(temporal.toFile(), "rw")) {
            salida.setLength(0);
            while (entrada.getFilePointer() < longitud) {
                long offset = entrada.getFilePointer();
                byte[] fila = leerFila(entrada, offset);
                if (fila == null) {
                    throw new IOException("Fin inesperado del TSV en el byte " + offset);
                }
                if (activa(fila, offset)) {
                    salida.write(fila);
                    activos++;
                    bytesActivos += fila.length;
                } else {
                    eliminados++;
                }
            }
        }
        return new Resumen(activos, eliminados, longitud, bytesActivos);
    }

    private static Resumen compactarParalelo(Path origen, Path temporal, long longitud,
                                             long[] limites) throws IOException {
        // Pasada 1: cada trabajador cuenta filas y bytes activos de su bloque.
        Contador[] contadores = new Contador[limites.length - 1];
        for (int i = 0; i < contadores.length; i++) {
            contadores[i] = new Contador(i + 1, origen, limites[i], limites[i + 1]);
        }
        try {
            for (Thread contador : contadores) {
                contador.start();
            }
        } finally {
            esperarTrabajadores(contadores);
        }
        long activos = 0;
        long eliminados = 0;
        long[] bytesPorBloque = new long[contadores.length];
        for (int i = 0; i < contadores.length; i++) {
            long[] conteo = contadores[i].resultado();
            activos += conteo[0];
            eliminados += conteo[1];
            bytesPorBloque[i] = conteo[2];
        }

        // Suma de prefijos exclusiva: cada bloque escribe en un rango disjunto.
        // Si conservan 120, 75 y 160 bytes, los desplazamientos son 0, 120 y 195.
        long[] desplazamientos = new long[bytesPorBloque.length];
        long total = 0;
        for (int i = 0; i < bytesPorBloque.length; i++) {
            desplazamientos[i] = total;
            total += bytesPorBloque[i];
        }

        // Preparamos el destino con su tamaño final antes de escribir en paralelo.
        try (RandomAccessFile salida = new RandomAccessFile(temporal.toFile(), "rw")) {
            salida.setLength(total);
        }

        // Pasada 2: cada trabajador escribe las filas activas de su bloque.
        Escritor[] escritores = new Escritor[limites.length - 1];
        for (int i = 0; i < escritores.length; i++) {
            escritores[i] = new Escritor(i + 1, origen, temporal,
                    limites[i], limites[i + 1], desplazamientos[i]);
        }
        try {
            for (Thread escritor : escritores) {
                escritor.start();
            }
        } finally {
            esperarTrabajadores(escritores);
        }
        return new Resumen(activos, eliminados, longitud, total);
    }

    private static long alinearCorte(Path origen, long corte, long longitud)
            throws IOException {
        if (corte == 0 || corte == longitud) {
            return corte;
        }
        try (RandomAccessFile archivo = new RandomAccessFile(origen.toFile(), "r")) {
            // Si el byte anterior es LF, el corte ya está al inicio de una fila.
            // Si no, seguimos hasta el próximo LF. Así no partimos filas ni tildes.
            archivo.seek(corte - 1);
            for (long posicion = corte; posicion < longitud; posicion++) {
                if (archivo.read() == '\n') {
                    return posicion;
                }
            }
        }
        return longitud;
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
            throw new IOException("Se interrumpió la espera de los trabajadores de PACK", interrupcion);
        }
    }

    private static final class Contador extends Thread {
        private final Path origen;
        private final long inicio;
        private final long fin;
        private long[] conteo;
        private Throwable error;

        private Contador(int numero, Path origen, long inicio, long fin) {
            super("conteo de PACK " + numero);
            this.origen = origen;
            this.inicio = inicio;
            this.fin = fin;
        }

        @Override
        public void run() {
            // Cada trabajador tiene su propio lector y su propia posición en el archivo.
            try (RandomAccessFile archivo = new RandomAccessFile(origen.toFile(), "r")) {
                archivo.seek(inicio);
                long activos = 0;
                long eliminados = 0;
                long bytes = 0;
                // La fila pertenece al bloque si su primer byte está antes del límite.
                while (archivo.getFilePointer() < fin) {
                    long offset = archivo.getFilePointer();
                    byte[] fila = leerFila(archivo, offset);
                    if (fila == null) {
                        throw new IOException("Fin inesperado del TSV en el byte " + offset);
                    }
                    if (activa(fila, offset)) {
                        activos++;
                        bytes += fila.length;
                    } else {
                        eliminados++;
                    }
                }
                conteo = new long[] {activos, eliminados, bytes};
            } catch (IOException | RuntimeException | Error fallo) {
                error = fallo;
            }
        }

        private long[] resultado() throws IOException {
            if (error instanceof Error) {
                throw (Error) error;
            }
            if (error != null) {
                throw new IOException("Error en " + getName(), error);
            }
            return conteo;
        }
    }

    private static final class Escritor extends Thread {
        private final Path origen;
        private final Path temporal;
        private final long inicio;
        private final long fin;
        private final long desplazamiento;
        private Throwable error;

        private Escritor(int numero, Path origen, Path temporal,
                         long inicio, long fin, long desplazamiento) {
            super("escritura de PACK " + numero);
            this.origen = origen;
            this.temporal = temporal;
            this.inicio = inicio;
            this.fin = fin;
            this.desplazamiento = desplazamiento;
        }

        @Override
        public void run() {
            // Cada trabajador abre su propia referencia al destino.
            try (RandomAccessFile entrada = new RandomAccessFile(origen.toFile(), "r");
                 RandomAccessFile salida = new RandomAccessFile(temporal.toFile(), "rw")) {
                entrada.seek(inicio);
                long escritos = 0;
                while (entrada.getFilePointer() < fin) {
                    long offset = entrada.getFilePointer();
                    byte[] fila = leerFila(entrada, offset);
                    if (fila == null) {
                        throw new IOException("Fin inesperado del TSV en el byte " + offset);
                    }
                    if (activa(fila, offset)) {
                        // El desplazamiento propio evita que dos bloques se pisen.
                        salida.seek(desplazamiento + escritos);
                        salida.write(fila);
                        escritos += fila.length;
                    }
                }
            } catch (IOException | RuntimeException | Error fallo) {
                error = fallo;
            }
        }
    }

    /** Lee los bytes crudos de una fila, con su LF. Nulo solo al final del archivo. */
    private static byte[] leerFila(RandomAccessFile archivo, long offset) throws IOException {
        ByteArrayOutputStream fila = new ByteArrayOutputStream();
        int b;
        while ((b = archivo.read()) != -1) {
            fila.write(b);
            if (b == '\n') {
                return fila.toByteArray();
            }
        }
        if (fila.size() == 0) {
            return null;
        }
        throw new IOException("Falta el LF final en el byte " + offset);
    }

    /** La fila está activa si empieza con 0 y tabulación; marcada si empieza con 1. */
    private static boolean activa(byte[] fila, long offset) throws IOException {
        if (fila.length >= 2 && fila[1] == '\t') {
            if (fila[0] == '0') {
                return true;
            }
            if (fila[0] == '1') {
                return false;
            }
        }
        throw new IOException("Indicador inválido en el byte " + offset);
    }

    /** Conteos y tamaños de la compactación. El espacio recuperado es la diferencia. */
    public static final class Resumen {
        public final long activos;
        public final long eliminados;
        public final long bytesAntes;
        public final long bytesDespues;

        private Resumen(long activos, long eliminados, long bytesAntes, long bytesDespues) {
            this.activos = activos;
            this.eliminados = eliminados;
            this.bytesAntes = bytesAntes;
            this.bytesDespues = bytesDespues;
        }
    }
}
