package lsdfs;

import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Catálogo inmutable con acceso por ID y por rango de bytes. */
final class Documentos implements CatalogoDocumentos {
    record Entrada(String id, boolean marcado, String tipo, String ruta, long inicio, long longitud) {}

    private final List<Entrada> entradas;
    private final Map<String, Entrada> indice;
    private final Map<String, Path> archivos;
    private final Map<String, Object> resumen;
    private final long bytesFisicos;

    private Documentos(List<Entrada> entradas, Map<String, Entrada> indice,
                       Map<String, Path> archivos, long bytesFisicos) {
        this.entradas = List.copyOf(entradas);
        this.indice = Map.copyOf(indice);
        this.archivos = Map.copyOf(archivos);
        this.bytesFisicos = bytesFisicos;
        long marcados = entradas.stream().filter(Entrada::marcado).count();
        long bytes = entradas.stream().mapToLong(Entrada::longitud).sum();
        resumen = Map.of("total", entradas.size(), "activos", entradas.size() - marcados,
                "marcados", marcados, "bytes", bytes);
    }

    static Documentos cargar(Path catalogo, Path raiz) throws IOException {
        List<Entrada> entradas = new ArrayList<>();
        try (var lector = Files.newBufferedReader(catalogo, StandardCharsets.UTF_8)) {
            String linea;
            int numero = 0;
            while ((linea = lector.readLine()) != null) {
                numero++;
                if (linea.isBlank() || linea.startsWith("#")) continue;
                String[] campos = linea.split("\t", -1);
                if (campos.length != 6 || !campos[0].matches("[A-Za-z0-9_-]{1,64}")
                        || !campos[1].matches("activo|marcado") || !campos[2].matches("original|contenedor")) {
                    throw new IOException("Catálogo inválido en línea " + numero);
                }
                try {
                    entradas.add(new Entrada(campos[0], campos[1].equals("marcado"), campos[2], campos[3],
                            Long.parseLong(campos[4]), Long.parseLong(campos[5])));
                } catch (NumberFormatException error) {
                    throw new IOException("Rango inválido en línea " + numero, error);
                }
            }
        }
        return indexar(entradas, raiz, 0);
    }

    static Documentos indexar(List<Entrada> entradas, Path raiz, int hilos) throws IOException {
        Path base = raiz.toRealPath();
        record Archivo(Path ruta, long bytes) {}
        var porRuta = new ConcurrentHashMap<String, Archivo>();
        var indice = new ConcurrentHashMap<String, Entrada>();
        var tareas = repartir(entradas.size(), hilos, (inicio, fin) -> {
            for (int i = inicio; i < fin; i++) {
                Entrada entrada = entradas.get(i);
                Archivo archivo = porRuta.get(entrada.ruta());
                if (archivo == null) {
                    Path ruta = resolver(base, entrada.ruta());
                    archivo = new Archivo(ruta, Files.size(ruta));
                    porRuta.putIfAbsent(entrada.ruta(), archivo);
                }
                long tamano = archivo.bytes();
                long offset = entrada.inicio();
                long longitud = entrada.longitud();
                if (offset < 0 || longitud < 0 || offset > tamano || longitud > tamano - offset
                        || (entrada.tipo().equals("original") && (offset != 0 || longitud != tamano))) {
                    throw new IOException("Rango inválido: " + entrada.id());
                }
                if (indice.putIfAbsent(entrada.id(), entrada) != null) {
                    throw new IOException("Identificador duplicado: " + entrada.id());
                }
            }
        });
        ejecutar(tareas, hilos);
        Map<String, Path> archivos = new LinkedHashMap<>();
        Map<Path, Long> tamanos = new LinkedHashMap<>();
        porRuta.forEach((ruta, archivo) -> {
            archivos.put(ruta, archivo.ruta());
            tamanos.put(archivo.ruta(), archivo.bytes());
        });
        long bytes = tamanos.values().stream().mapToLong(Long::longValue).sum();
        return new Documentos(entradas, indice, archivos, bytes);
    }

    private static Path resolver(Path raiz, String valor) throws IOException {
        Path relativa = Path.of(valor);
        if (relativa.isAbsolute()) throw new IOException("Ruta absoluta no permitida");
        Path archivo = raiz.resolve(relativa).toRealPath();
        if (!archivo.startsWith(raiz) || !Files.isRegularFile(archivo)) {
            throw new IOException("Ruta fuera del catálogo");
        }
        return archivo;
    }

    @Override public Path guardarEn(Path carpeta) throws IOException {
        Path catalogo = carpeta.resolve("catalogo.tsv");
        try (var escritor = Files.newBufferedWriter(catalogo, StandardCharsets.UTF_8)) {
            for (Entrada entrada : entradas) {
                escritor.write(String.join("\t", entrada.id(), entrada.marcado() ? "marcado" : "activo",
                        entrada.tipo(), entrada.ruta(), Long.toString(entrada.inicio()),
                        Long.toString(entrada.longitud())));
                escritor.write('\n');
            }
        }
        return catalogo;
    }

    @Override public Documentos reindexar(Path raiz, int hilos) throws IOException {
        return indexar(entradas, raiz, hilos);
    }

    @Override public Documentos compactar(Path destino, int hilos) throws IOException {
        List<Entrada> activos = entradas.stream().filter(entrada -> !entrada.marcado()).toList();
        List<Entrada> compactadas = new ArrayList<>(activos.size());
        String nombre = "compactado.bin";
        long bytes = 0;
        for (Entrada entrada : activos) {
            compactadas.add(new Entrada(entrada.id(), false, "contenedor", nombre, bytes, entrada.longitud()));
            bytes = Math.addExact(bytes, entrada.longitud());
        }
        Path contenedor = Files.createFile(destino.resolve(nombre));
        try (var archivo = new RandomAccessFile(contenedor.toFile(), "rw")) {
            archivo.setLength(bytes);
        }
        var tareas = repartir(activos.size(), hilos, (inicio, fin) -> {
            try (var archivo = new RandomAccessFile(contenedor.toFile(), "rw")) {
                archivo.seek(compactadas.get(inicio).inicio());
                OutputStream salida = Channels.newOutputStream(archivo.getChannel());
                byte[] buffer = new byte[8192];
                for (int i = inicio; i < fin; i++) copiar(activos.get(i), salida, buffer);
            }
        });
        ejecutar(tareas, hilos);
        return indexar(compactadas, destino, hilos);
    }

    @Override public Map<String, Object> resumen() { return resumen; }
    @Override public long bytesFisicos() { return bytesFisicos; }

    @Override public Map<String, Object> pagina(int offset) {
        int inicio = Math.min(offset, entradas.size());
        int limite = inicio + Math.min(25, entradas.size() - inicio);
        List<Map<String, Object>> documentos = entradas.subList(inicio, limite)
                .stream().map(Documentos::datos).toList();
        return Map.of("resumen", resumen, "documentos", documentos, "offset", inicio);
    }

    @Override public Entrada buscar(String id) {
        Entrada entrada = indice.get(id);
        return entrada == null || entrada.marcado() ? null : entrada;
    }

    static Map<String, Object> datos(Entrada entrada) {
        return Map.of("id", entrada.id(), "marcado", entrada.marcado(), "tipo", entrada.tipo(),
                "ruta", entrada.ruta(), "inicio", entrada.inicio(), "longitud", entrada.longitud());
    }

    @Override public void descargar(Entrada entrada, OutputStream salida) throws IOException {
        copiar(entrada, salida, new byte[8192]);
    }

    private void copiar(Entrada entrada, OutputStream salida, byte[] buffer) throws IOException {
        try (var archivo = new RandomAccessFile(archivos.get(entrada.ruta()).toFile(), "r")) {
            archivo.seek(entrada.inicio());
            long restantes = entrada.longitud();
            while (restantes > 0) {
                int leidos = archivo.read(buffer, 0, (int) Math.min(buffer.length, restantes));
                if (leidos < 0) throw new IOException("Documento incompleto: " + entrada.id());
                salida.write(buffer, 0, leidos);
                restantes -= leidos;
            }
        }
    }

    @FunctionalInterface
    interface Trabajo {
        void procesar(int inicio, int fin) throws IOException;
    }

    static void procesar(int total, int hilos, Trabajo trabajo) throws IOException {
        ejecutar(repartir(total, hilos, trabajo), hilos);
    }

    private static List<Callable<Void>> repartir(int total, int hilos, Trabajo trabajo) {
        int partes = Math.min(total, Math.max(1, hilos));
        List<Callable<Void>> tareas = new ArrayList<>(partes);
        for (int i = 0; i < partes; i++) {
            int inicio = (int) ((long) i * total / partes);
            int fin = (int) ((long) (i + 1) * total / partes);
            tareas.add(() -> { trabajo.procesar(inicio, fin); return null; });
        }
        return tareas;
    }

    private static void ejecutar(List<Callable<Void>> tareas, int hilos) throws IOException {
        if (tareas.isEmpty()) return;
        if (hilos == 0) {
            try {
                tareas.get(0).call();
            } catch (IOException error) {
                throw error;
            } catch (Exception error) {
                throw new IOException(error);
            }
            return;
        }
        var ejecutor = Executors.newFixedThreadPool(tareas.size());
        boolean interrumpido = false;
        try {
            for (var resultado : ejecutor.invokeAll(tareas)) resultado.get();
        } catch (InterruptedException error) {
            interrumpido = true;
            throw new IOException("Operación interrumpida", error);
        } catch (ExecutionException error) {
            throw new IOException("Falló el procesamiento de documentos", error.getCause());
        } finally {
            ejecutor.shutdownNow();
            while (!ejecutor.isTerminated()) {
                try {
                    ejecutor.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException error) {
                    interrumpido = true;
                }
            }
            if (interrumpido) Thread.currentThread().interrupt();
        }
    }
}
