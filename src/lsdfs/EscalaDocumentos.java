package lsdfs;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Índice aritmético para la carga sintética de archivos individuales. */
public final class EscalaDocumentos implements CatalogoDocumentos {
    static final String INDICE = "escala.idx";
    private static final String CONTENEDOR = "compactado.bin";
    private static final int FORMATO = 0x4c534431;
    private static final int POR_CARPETA = 1000;
    private static final int ANCHO = texto(1).length;

    private final Path raiz;
    private final int originales;
    private final boolean compactado;

    private EscalaDocumentos(Path raiz, int originales, boolean compactado) {
        this.raiz = raiz;
        this.originales = originales;
        this.compactado = compactado;
    }

    static EscalaDocumentos cargar(Path indice, Path raiz) throws IOException {
        try (var entrada = new DataInputStream(Files.newInputStream(indice))) {
            if (entrada.readInt() != FORMATO) throw new IOException("Índice de escala inválido");
            int originales = entrada.readInt();
            boolean compactado = entrada.readBoolean();
            if (originales < 1 || originales > 9_999_999 || entrada.read() != -1) {
                throw new IOException("Tamaño del índice de escala inválido");
            }
            var catalogo = new EscalaDocumentos(raiz, originales, compactado);
            if (compactado && Files.size(raiz.resolve(CONTENEDOR)) != catalogo.bytesFisicos()) {
                throw new IOException("Tamaño del contenedor inválido");
            }
            return catalogo;
        }
    }

    private static String id(int numero) {
        String valor = Integer.toString(numero);
        return "DOC-" + "0".repeat(7 - valor.length()) + valor;
    }

    private static String carpeta(int numero) {
        return "lote-" + (numero - 1) / POR_CARPETA;
    }

    private static String ruta(int numero) {
        return carpeta(numero) + "/" + id(numero) + ".txt";
    }

    private static byte[] texto(int numero) {
        return (id(numero) + " | Comprobante de nómina sintético\n").getBytes(StandardCharsets.UTF_8);
    }

    private int activos() { return originales - originales / 10; }
    private int total() { return compactado ? activos() : originales; }

    @Override public Map<String, Object> resumen() {
        return Map.of("total", total(), "activos", activos(), "marcados", total() - activos(),
                "bytes", bytesFisicos(), "archivosFisicos", compactado ? 1 : originales,
                "archivosOriginales", originales);
    }

    @Override public long bytesFisicos() { return (long) total() * ANCHO; }

    private static int numeroActivo(int posicion) {
        return posicion / 9 * 10 + posicion % 9 + 1;
    }

    private Documentos.Entrada entrada(int numero) {
        long posicion = compactado ? (long) (numero - 1 - (numero - 1) / 10) * ANCHO : 0;
        return new Documentos.Entrada(id(numero), numero % 10 == 0,
                compactado ? "contenedor" : "original", compactado ? CONTENEDOR : ruta(numero),
                posicion, ANCHO);
    }

    @Override public Map<String, Object> pagina(int offset) {
        int inicio = Math.min(offset, total());
        int fin = Math.min(inicio + 25, total());
        List<Map<String, Object>> documentos = new ArrayList<>(fin - inicio);
        for (int i = inicio; i < fin; i++) {
            documentos.add(Documentos.datos(entrada(compactado ? numeroActivo(i) : i + 1)));
        }
        return Map.of("resumen", resumen(), "documentos", documentos, "offset", inicio);
    }

    @Override public Documentos.Entrada buscar(String id) throws IOException {
        if (!id.matches("DOC-[0-9]{7}")) return null;
        int numero = Integer.parseInt(id.substring(4));
        if (numero < 1 || numero > originales || numero % 10 == 0) return null;
        var entrada = entrada(numero);
        if (!compactado && !Files.isRegularFile(raiz.resolve(entrada.ruta()))) return null;
        return entrada;
    }

    @Override public void descargar(Documentos.Entrada entrada, OutputStream salida) throws IOException {
        try (var archivo = new RandomAccessFile(raiz.resolve(entrada.ruta()).toFile(), "r")) {
            archivo.seek(entrada.inicio());
            byte[] bytes = new byte[ANCHO];
            archivo.readFully(bytes);
            salida.write(bytes);
        }
    }

    @Override public Path guardarEn(Path carpeta) throws IOException {
        Path indice = carpeta.resolve(INDICE);
        try (var salida = new DataOutputStream(Files.newOutputStream(indice, StandardOpenOption.CREATE_NEW))) {
            salida.writeInt(FORMATO);
            salida.writeInt(originales);
            salida.writeBoolean(compactado);
        }
        return indice;
    }

    @Override public EscalaDocumentos reindexar(Path contenido, int hilos) throws IOException {
        if (compactado) {
            if (Files.size(contenido.resolve(CONTENEDOR)) != bytesFisicos()) {
                throw new IOException("Tamaño del contenedor inválido");
            }
        } else {
            Documentos.procesar(originales, hilos, (inicio, fin) -> {
                for (int i = inicio; i < fin; i++) {
                    Path archivo = contenido.resolve(ruta(i + 1));
                    if (Files.size(archivo) != ANCHO) throw new IOException("Tamaño incorrecto: " + archivo);
                }
            });
        }
        return new EscalaDocumentos(contenido, originales, compactado);
    }

    @Override public EscalaDocumentos compactar(Path destino, int hilos) throws IOException {
        Path archivo = destino.resolve(CONTENEDOR);
        if (compactado) {
            Files.copy(raiz.resolve(CONTENEDOR), archivo);
        } else {
            Files.createFile(archivo);
            try (var contenedor = new RandomAccessFile(archivo.toFile(), "rw")) {
                contenedor.setLength((long) activos() * ANCHO);
            }
            Documentos.procesar(activos(), hilos, (inicio, fin) -> {
                try (var contenedor = new RandomAccessFile(archivo.toFile(), "rw")) {
                    contenedor.seek((long) inicio * ANCHO);
                    try (var salida = new BufferedOutputStream(Channels.newOutputStream(contenedor.getChannel()))) {
                        for (int i = inicio; i < fin; i++) {
                            byte[] bytes = Files.readAllBytes(raiz.resolve(ruta(numeroActivo(i))));
                            if (bytes.length != ANCHO) throw new IOException("Longitud incorrecta en " + numeroActivo(i));
                            salida.write(bytes);
                        }
                    }
                }
            });
        }
        return new EscalaDocumentos(destino, originales, true);
    }

    static void generar(Path raiz, int originales) throws IOException {
        if (originales < 1 || originales > 9_999_999) throw new IllegalArgumentException("Cantidad inválida");
        Files.createDirectories(raiz);
        for (int numero = 1; numero <= originales; numero++) {
            if ((numero - 1) % POR_CARPETA == 0) Files.createDirectory(raiz.resolve(carpeta(numero)));
            Files.write(raiz.resolve(ruta(numero)), texto(numero), StandardOpenOption.CREATE_NEW);
        }
        new EscalaDocumentos(raiz, originales, false).guardarEn(raiz);
    }

    public static void main(String[] args) throws IOException {
        int originales = Integer.parseInt(args[1]);
        generar(Path.of(args[0]), originales);
        System.out.println("Documentos físicos generados: " + originales);
    }
}
