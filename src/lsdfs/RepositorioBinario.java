package lsdfs;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Archivos de registros variables, direccionados mediante desplazamientos físicos. */
final class RepositorioBinario {
    private static final int MAX_REGISTRO = 65536;
    private static final String INDICE = "indice.bin";
    private static final int FORMATO_INDICE = 0x4c534431;

    record Segmento(Path archivo, long bytes, long[] posiciones, Entrada[] claves) {}
    record Entrada(String clave, long posicion) {}
    record Registro(String contenido, boolean eliminado, String archivo, long byteInicio) {}
    record Version(Segmento[] segmentos) {
        int total() { return Arrays.stream(segmentos).mapToInt(s -> s.posiciones.length).sum(); }
        int activos() { return Arrays.stream(segmentos).mapToInt(s -> s.claves.length).sum(); }
        long bytes() { return Arrays.stream(segmentos).mapToLong(Segmento::bytes).sum(); }
    }

    static Version indexar(Version version, int hilos) throws IOException {
        Segmento[] segmentos = new Segmento[version.segmentos.length];
        trabajar(segmentos.length, hilos, i -> segmentos[i] = escanear(version.segmentos[i].archivo));
        return new Version(segmentos);
    }

    private static Segmento escanear(Path archivo) throws IOException {
        List<Long> posiciones = new ArrayList<>();
        List<Entrada> claves = new ArrayList<>();
        long bytes = Files.size(archivo);
        try (var entrada = abrir(archivo)) {
            for (long posicion = 0; posicion < bytes;) {
                byte[] registro = leer(entrada);
                posiciones.add(posicion);
                if (registro[0] == 0) {
                    int fin = 1;
                    while (fin < registro.length && registro[fin] != '\t') fin++;
                    claves.add(new Entrada(new String(registro, 1, fin - 1, StandardCharsets.UTF_8), posicion));
                }
                posicion += Integer.BYTES + registro.length;
            }
        }
        Entrada[] ordenadas = claves.toArray(Entrada[]::new);
        ordenar(ordenadas, new Entrada[ordenadas.length], 0, ordenadas.length);
        return new Segmento(archivo, bytes, posiciones.stream().mapToLong(Long::longValue).toArray(), ordenadas);
    }

    private static void ordenar(Entrada[] datos, Entrada[] auxiliar, int inicio, int fin) {
        if (fin - inicio < 2) return;
        int medio = (inicio + fin) >>> 1;
        ordenar(datos, auxiliar, inicio, medio);
        ordenar(datos, auxiliar, medio, fin);
        int izquierda = inicio;
        int derecha = medio;
        for (int i = inicio; i < fin; i++) {
            if (derecha == fin || izquierda < medio && datos[izquierda].clave.compareTo(datos[derecha].clave) <= 0) {
                auxiliar[i] = datos[izquierda++];
            } else {
                auxiliar[i] = datos[derecha++];
            }
        }
        System.arraycopy(auxiliar, inicio, datos, inicio, fin - inicio);
    }

    static List<Registro> buscar(Version version, String clave) throws IOException {
        List<Registro> resultados = new ArrayList<>();
        for (Segmento segmento : version.segmentos) {
            Entrada[] claves = segmento.claves;
            int inicio = 0;
            int fin = claves.length;
            while (inicio < fin) {
                int medio = (inicio + fin) >>> 1;
                if (claves[medio].clave.compareTo(clave) < 0) inicio = medio + 1;
                else fin = medio;
            }
            if (inicio == claves.length || !claves[inicio].clave.equals(clave)) continue;
            try (var archivo = new RandomAccessFile(segmento.archivo.toFile(), "r")) {
                for (int i = inicio; i < claves.length && claves[i].clave.equals(clave); i++) {
                    resultados.add(recuperar(segmento, archivo, claves[i].posicion));
                }
            }
        }
        return resultados;
    }

    static List<Registro> pagina(Version version, int inicio, int limite) throws IOException {
        List<Registro> resultados = new ArrayList<>();
        for (Segmento segmento : version.segmentos) {
            if (inicio >= segmento.posiciones.length) {
                inicio -= segmento.posiciones.length;
                continue;
            }
            try (var archivo = new RandomAccessFile(segmento.archivo.toFile(), "r")) {
                for (int i = inicio; i < segmento.posiciones.length && resultados.size() < limite; i++) {
                    resultados.add(recuperar(segmento, archivo, segmento.posiciones[i]));
                }
            }
            if (resultados.size() == limite) break;
            inicio = 0;
        }
        return resultados;
    }

    private static Registro recuperar(Segmento segmento, RandomAccessFile archivo, long posicion) throws IOException {
        archivo.seek(posicion);
        byte[] registro = leer(archivo);
        return new Registro(new String(registro, 1, registro.length - 1, StandardCharsets.UTF_8),
                registro[0] == 1, segmento.archivo.getFileName().toString(), posicion);
    }

    static Version compactar(Version origen, Path destino, int hilos) throws IOException {
        Segmento[] segmentos = origen.segmentos;
        long[] limites = new long[segmentos.length + 1];
        trabajar(segmentos.length, hilos, i -> {
            Segmento segmento = segmentos[i];
            long activos = 0;
            for (Entrada clave : segmento.claves) {
                int fila = Arrays.binarySearch(segmento.posiciones, clave.posicion);
                long siguiente = fila + 1 < segmento.posiciones.length
                        ? segmento.posiciones[fila + 1] : segmento.bytes;
                activos += siguiente - clave.posicion;
            }
            limites[i + 1] = activos;
        });
        // Los prefijos asignan a cada archivo de entrada su propio rango de escritura.
        for (int i = 1; i < limites.length; i++) limites[i] += limites[i - 1];
        Path unido = destino.resolve("compactado.bin");
        try (var archivo = new RandomAccessFile(unido.toFile(), "rw")) {
            archivo.setLength(limites[segmentos.length]);
        }
        trabajar(segmentos.length, hilos, i -> {
            Segmento segmento = segmentos[i];
            long bytes = 0;
            try (var entrada = abrir(segmento.archivo);
                 var canal = FileChannel.open(unido, StandardOpenOption.WRITE);
                 var salida = new DataOutputStream(new BufferedOutputStream(Channels.newOutputStream(canal)))) {
                canal.position(limites[i]);
                for (int n = 0; n < segmento.posiciones.length; n++) {
                    byte[] registro = leer(entrada);
                    if (registro[0] == 1) continue;
                    bytes += Integer.BYTES + registro.length;
                    if (limites[i] + bytes > limites[i + 1]) throw new IOException("El intervalo de PACK no coincide con el índice");
                    escribir(salida, registro);
                }
            }
            if (limites[i] + bytes != limites[i + 1]) throw new IOException("PACK escribió un intervalo incompleto");
        });
        return new Version(new Segmento[] {escanear(unido)});
    }

    static Version dividir(Version origen, Path destino, int hilos) throws IOException {
        // Cada tarea copia un intervalo de registros completo a su propio archivo físico.
        Segmento[] partes = new Segmento[origen.segmentos.length * 2];
        trabajar(partes.length, hilos, i -> {
            Segmento fuente = origen.segmentos[i / 2];
            int mitad = (fuente.posiciones.length + 1) / 2;
            int inicio = i % 2 == 0 ? 0 : mitad;
            int fin = i % 2 == 0 ? mitad : fuente.posiciones.length;
            if (inicio == fin && (i % 2 == 1 || fuente.posiciones.length != 0)) return;
            Path archivo = destino.resolve(String.format(Locale.ROOT, "segmento-%04d.bin", i));
            try (var entrada = new RandomAccessFile(fuente.archivo.toFile(), "r"); var salida = salida(archivo)) {
                if (inicio < fin) entrada.seek(fuente.posiciones[inicio]);
                for (int n = inicio; n < fin; n++) escribir(salida, leer(entrada));
            }
            partes[i] = escanear(archivo);
        });
        return new Version(Arrays.stream(partes).filter(Objects::nonNull).toArray(Segmento[]::new));
    }

    static Path guardarIndice(Version version, Path indice) throws IOException {
        try (var salida = salida(indice)) {
            salida.writeInt(FORMATO_INDICE);
            salida.writeInt(version.segmentos.length);
            for (Segmento segmento : version.segmentos) {
                salida.writeUTF(segmento.archivo.getFileName().toString());
                salida.writeLong(segmento.bytes);
                salida.writeInt(segmento.posiciones.length);
                for (long posicion : segmento.posiciones) salida.writeLong(posicion);
                salida.writeInt(segmento.claves.length);
                for (Entrada entrada : segmento.claves) {
                    salida.writeUTF(entrada.clave);
                    salida.writeLong(entrada.posicion);
                }
            }
        }
        return indice;
    }

    static Version cargar(Path directorio) throws IOException {
        try (var entrada = abrir(directorio.resolve(INDICE))) {
            if (entrada.readInt() != FORMATO_INDICE) throw new IOException("Formato de índice desconocido");
            Segmento[] segmentos = new Segmento[entrada.readInt()];
            for (int i = 0; i < segmentos.length; i++) {
                String nombre = entrada.readUTF();
                if (!nombre.matches("(?:segmento-[0-9]+|compactado)\\.bin")) throw new IOException("Segmento inválido");
                Path archivo = directorio.resolve(nombre);
                long bytes = entrada.readLong();
                if (Files.size(archivo) != bytes) throw new IOException("El índice no corresponde a " + archivo);
                long[] posiciones = new long[entrada.readInt()];
                for (int n = 0; n < posiciones.length; n++) posiciones[n] = entrada.readLong();
                Entrada[] claves = new Entrada[entrada.readInt()];
                for (int n = 0; n < claves.length; n++) claves[n] = new Entrada(entrada.readUTF(), entrada.readLong());
                segmentos[i] = new Segmento(archivo, bytes, posiciones, claves);
            }
            return new Version(segmentos);
        }
    }

    private static DataInputStream abrir(Path archivo) throws IOException {
        return new DataInputStream(new BufferedInputStream(Files.newInputStream(archivo)));
    }

    private static DataOutputStream salida(Path archivo) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(archivo)));
    }

    private static byte[] leer(DataInput entrada) throws IOException {
        int longitud = entrada.readInt();
        if (longitud < 2 || longitud > MAX_REGISTRO) throw new IOException("Longitud de registro inválida");
        byte[] registro = new byte[longitud];
        entrada.readFully(registro);
        if (registro[0] != 0 && registro[0] != 1) throw new IOException("Marca inválida");
        return registro;
    }

    private static void escribir(DataOutput salida, byte[] registro) throws IOException {
        salida.writeInt(registro.length);
        salida.write(registro);
    }

    private interface Tarea { void ejecutar(int i) throws IOException; }

    private static void trabajar(int cantidad, int hilos, Tarea tarea) throws IOException {
        if (hilos == 0) {
            for (int i = 0; i < cantidad; i++) tarea.ejecutar(i);
            return;
        }
        Thread[] trabajadores = new Thread[Math.min(hilos, cantidad)];
        Throwable[] errores = new Throwable[trabajadores.length];
        for (int i = 0; i < trabajadores.length; i++) {
            int turno = i;
            trabajadores[i] = new Thread(() -> {
                try {
                    for (int n = turno; n < cantidad; n += trabajadores.length) tarea.ejecutar(n);
                } catch (IOException | RuntimeException | Error error) {
                    errores[turno] = error;
                }
            });
            trabajadores[i].start();
        }
        boolean interrumpido = false;
        for (Thread trabajador : trabajadores) {
            while (trabajador.isAlive()) {
                try { trabajador.join(); }
                catch (InterruptedException error) { interrumpido = true; }
            }
        }
        if (interrumpido) {
            Thread.currentThread().interrupt();
            throw new IOException("Operación interrumpida");
        }
        for (Throwable error : errores) {
            if (error != null) throw new IOException("Falló el procesamiento de un segmento", error);
        }
    }

    static void importar(Path origen, Path destino) throws IOException {
        for (String tabla : List.of("empleados", "planillas", "asistencias", "areas")) {
            Path carpeta = destino.resolve(tabla);
            Files.createDirectories(carpeta);
            Segmento[] segmentos = new Segmento[4];
            Path fuente = origen.resolve(tabla + ".tsv");
            long cantidad;
            try (var lineas = Files.lines(fuente, StandardCharsets.UTF_8)) {
                cantidad = lineas.count();
            }
            try (var entrada = Files.newBufferedReader(fuente, StandardCharsets.UTF_8)) {
                long porSegmento = (cantidad + segmentos.length - 1) / segmentos.length;
                for (int i = 0; i < segmentos.length; i++) {
                    Path archivo = carpeta.resolve("segmento-" + i + ".bin");
                    try (var salida = salida(archivo)) {
                        for (long n = 0; n < porSegmento; n++) {
                            String linea = entrada.readLine();
                            if (linea == null) break;
                            if (!linea.matches("[01]\\t.+")) throw new IOException("Registro de entrada inválido: " + tabla);
                            byte[] registro = linea.substring(1).getBytes(StandardCharsets.UTF_8);
                            registro[0] = (byte) (linea.charAt(0) - '0');
                            escribir(salida, registro);
                        }
                    }
                    segmentos[i] = escanear(archivo);
                }
            }
            guardarIndice(new Version(segmentos), carpeta.resolve(INDICE));
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Uso: RepositorioBinario <TSV existente> <destino binario>");
        importar(Path.of(args[0]), Path.of(args[1]));
    }
}
