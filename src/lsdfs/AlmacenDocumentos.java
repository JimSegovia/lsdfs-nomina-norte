package lsdfs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Publica el catálogo y sus archivos como una sola versión visible. */
final class AlmacenDocumentos {
    private static final String ORIGINAL = "original";
    private static final String CATALOGO = "catalogo.tsv";
    private static final String REFERENCIA = "activa";

    record Version(String id, String contenido, Documentos documentos) {}

    private final Path originales;
    private final Path versiones;
    private volatile Version activa;

    AlmacenDocumentos(Path originales, Path versiones) throws IOException {
        this.originales = originales.toRealPath();
        this.versiones = versiones.toAbsolutePath();
        Path referencia = versiones.resolve(REFERENCIA);
        if (Files.notExists(referencia)) {
            activa = new Version(ORIGINAL, ORIGINAL, Documentos.cargar(this.originales.resolve(CATALOGO), this.originales));
        } else {
            String id = identificador(referencia);
            Path carpeta = versiones.resolve(id);
            String contenido = Files.readString(carpeta.resolve("contenido")).strip();
            if (!contenido.equals(ORIGINAL) && !esVersion(contenido)) throw new IOException("Contenido inválido");
            activa = new Version(id, contenido, Documentos.cargar(carpeta.resolve(CATALOGO), raiz(contenido)));
        }
    }

    Version activa() { return activa; }

    private Path raiz(String contenido) {
        return contenido.equals(ORIGINAL) ? originales : versiones.resolve(contenido);
    }

    private static boolean esVersion(String id) {
        return id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    private static String identificador(Path referencia) throws IOException {
        String id = Files.readString(referencia).strip();
        if (!esVersion(id)) throw new IOException("Versión de documentos inválida");
        return id;
    }

    synchronized Map<String, Object> publicar(boolean pack, int hilos) throws IOException {
        Version anterior = activa;
        Files.createDirectories(versiones);
        String id = UUID.randomUUID().toString();
        Path carpeta = Files.createDirectory(versiones.resolve(id));
        Path temporal = null;
        boolean publicada = false;
        try {
            Documentos origen = anterior.documentos();
            String contenido = pack ? id : anterior.contenido();
            Documentos nuevo = pack ? origen.compactar(carpeta, hilos)
                    : origen.reindexar(raiz(contenido), hilos);
            Path catalogo = carpeta.resolve(CATALOGO);
            nuevo.guardar(catalogo);
            Files.writeString(carpeta.resolve("contenido"), contenido);

            Map<String, Object> resultado = new LinkedHashMap<>();
            resultado.put("version", id);
            resultado.put("operacion", pack ? "PACK" : "INDEX");
            resultado.put("resumen", nuevo.resumen());
            resultado.put("bytesIndice", Files.size(catalogo));
            resultado.put("bytesAntes", origen.bytesFisicos());
            resultado.put("bytesDespues", nuevo.bytesFisicos());
            resultado.put("eliminados", pack ? origen.resumen().get("marcados") : 0);

            Version version = new Version(id, contenido, nuevo);
            temporal = Files.createTempFile(versiones, "activa-", ".tmp");
            Files.writeString(temporal, id);
            Files.move(temporal, versiones.resolve(REFERENCIA),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            activa = version;
            publicada = true;
            return resultado;
        } finally {
            if (temporal != null) Files.deleteIfExists(temporal);
            if (!publicada) {
                Files.deleteIfExists(carpeta.resolve(CATALOGO));
                Files.deleteIfExists(carpeta.resolve("contenido"));
                Files.deleteIfExists(carpeta.resolve("compactado.bin"));
                Files.deleteIfExists(carpeta);
            }
        }
    }
}
