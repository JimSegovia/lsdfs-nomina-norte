package lsdfs;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

interface CatalogoDocumentos {
    static CatalogoDocumentos cargar(Path carpeta, Path contenido) throws IOException {
        Path escala = carpeta.resolve(EscalaDocumentos.INDICE);
        return Files.isRegularFile(escala) ? EscalaDocumentos.cargar(escala, contenido)
                : Documentos.cargar(carpeta.resolve("catalogo.tsv"), contenido);
    }

    Path guardarEn(Path carpeta) throws IOException;
    CatalogoDocumentos reindexar(Path raiz, int hilos) throws IOException;
    CatalogoDocumentos compactar(Path destino, int hilos) throws IOException;
    Map<String, Object> resumen();
    long bytesFisicos();
    Map<String, Object> pagina(int offset);
    Documentos.Entrada buscar(String id) throws IOException;
    void descargar(Documentos.Entrada entrada, OutputStream salida) throws IOException;
}
