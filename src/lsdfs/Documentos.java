package lsdfs;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Adaptador provisional: catálogo preparado fuera de la aplicación. */
final class Documentos {
    record Entrada(String id, boolean marcado, String tipo, String ruta, long inicio, long longitud) {}
    private final Path raiz;
    private final List<Entrada> entradas = new ArrayList<>();
    private final Map<String, Entrada> indice = new LinkedHashMap<>();

    Documentos(Path raiz) throws IOException {
        this.raiz = raiz.toRealPath();
        List<String> lineas = Files.readAllLines(this.raiz.resolve("catalogo.tsv"), StandardCharsets.UTF_8);
        for (int i = 0; i < lineas.size(); i++) {
            String linea = lineas.get(i);
            if (linea.isBlank() || linea.startsWith("#")) continue;
            String[] campos = linea.split("\t", -1);
            if (campos.length != 6 || !campos[0].matches("[A-Za-z0-9_-]{1,64}")
                    || !campos[1].matches("activo|marcado") || !campos[2].matches("original|contenedor")) {
                throw new IOException("Catálogo inválido en línea " + (i + 1));
            }
            try {
                long inicio = Long.parseLong(campos[4]);
                long longitud = Long.parseLong(campos[5]);
                Entrada entrada = new Entrada(campos[0], campos[1].equals("marcado"), campos[2], campos[3], inicio, longitud);
                Path archivo = archivo(entrada);
                long tamano = Files.size(archivo);
                if (inicio < 0 || longitud < 0 || inicio > tamano || longitud > tamano - inicio
                        || (entrada.tipo().equals("original") && (inicio != 0 || longitud != tamano))
                        || indice.putIfAbsent(entrada.id(), entrada) != null) throw new IOException("Entrada inválida: " + entrada.id());
                entradas.add(entrada);
            } catch (NumberFormatException error) {
                throw new IOException("Rango inválido en línea " + (i + 1), error);
            }
        }
    }

    private Path archivo(Entrada entrada) throws IOException {
        Path relativa = Path.of(entrada.ruta());
        if (relativa.isAbsolute()) throw new IOException("Ruta absoluta no permitida");
        Path archivo = raiz.resolve(relativa).toRealPath();
        if (!archivo.startsWith(raiz) || !Files.isRegularFile(archivo)) throw new IOException("Ruta fuera del catálogo");
        return archivo;
    }

    Map<String, Object> resumen() {
        long marcados = entradas.stream().filter(Entrada::marcado).count();
        long bytes = entradas.stream().mapToLong(Entrada::longitud).sum();
        return Map.of("total", entradas.size(), "activos", entradas.size() - marcados, "marcados", marcados, "bytes", bytes);
    }

    Map<String, Object> pagina(int offset) {
        int inicio = Math.min(offset, entradas.size());
        List<Map<String, Object>> documentos = entradas.subList(inicio, Math.min(inicio + 25, entradas.size()))
                .stream().map(Documentos::datos).toList();
        return Map.of("resumen", resumen(), "documentos", documentos, "offset", inicio);
    }

    Entrada buscar(String id) {
        Entrada entrada = indice.get(id);
        return entrada == null || entrada.marcado() ? null : entrada;
    }

    static Map<String, Object> datos(Entrada entrada) {
        return Map.of("id", entrada.id(), "marcado", entrada.marcado(), "tipo", entrada.tipo(),
                "ruta", entrada.ruta(), "inicio", entrada.inicio(), "longitud", entrada.longitud());
    }

    void descargar(Entrada entrada, java.io.OutputStream salida) throws IOException {
        try (var archivo = new RandomAccessFile(archivo(entrada).toFile(), "r")) {
            archivo.seek(entrada.inicio());
            long restantes = entrada.longitud();
            byte[] buffer = new byte[8192];
            while (restantes > 0) {
                int leidos = archivo.read(buffer, 0, (int) Math.min(buffer.length, restantes));
                if (leidos < 0) throw new IOException("Documento incompleto");
                salida.write(buffer, 0, leidos);
                restantes -= leidos;
            }
        }
    }
}
