package lsdfs;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Random;

/** Medición reproducible del motor de documentos, incluida la publicación. */
public final class MedirDocumentos {
    private MedirDocumentos() {}

    public static void main(String[] args) throws Exception {
        Path trabajo = Path.of(args[0]);
        int total = Integer.parseInt(args[1]);
        if (total < 2) throw new IllegalArgumentException("Se requieren al menos dos documentos");
        if (args.length > 4 || (args.length == 4 && !args[3].equals("render"))) {
            throw new IllegalArgumentException("Argumento opcional: render");
        }
        boolean render = args.length == 4;
        Path originales = Files.createDirectories(trabajo.resolve("originales"));
        byte[] huella = render ? generarCargaRender(originales, total) : generar(originales, total);
        int activos = total - (render ? total / 10 : (total + 9) / 10);
        String marcado = render ? "DOC-0000010" : "DOC-0";
        String activo = render ? "DOC-0000001" : "DOC-1";
        Path versiones = trabajo.resolve("versiones");

        System.out.printf("# commit=%s java=%s os=%s cpu=%d corpus=%s%n", args[2],
                System.getProperty("java.version"), System.getProperty("os.name"),
                Runtime.getRuntime().availableProcessors(), render ? "render" : "binarios-semilla-42");
        System.out.println("documentos\toperacion\thilos\tmediana_ms\tspeedup\tbytes_antes\tbytes_despues\tactivos\tsha256_pack");

        for (boolean pack : new boolean[]{false, true}) {
            double base = 0;
            for (int hilos = 0; hilos <= 2; hilos++) {
                double[] tiempos = new double[3];
                long antes = 0;
                long despues = 0;
                for (int corrida = 0; corrida <= tiempos.length; corrida++) {
                    var almacen = new AlmacenDocumentos(originales, versiones);
                    long inicio = System.nanoTime();
                    var resultado = almacen.publicar(pack, hilos);
                    long fin = System.nanoTime();
                    if (corrida > 0) tiempos[corrida - 1] = (fin - inicio) / 1_000_000.0;
                    antes = (long) resultado.get("bytesAntes");
                    despues = (long) resultado.get("bytesDespues");
                    Path publicada = versiones.resolve((String) resultado.get("version"));
                    var documentos = almacen.activa().documentos();
                    if (documentos.buscar(marcado) != null || documentos.buscar(activo) == null
                            || ((Number) documentos.resumen().get("activos")).intValue() != activos
                            || ((Number) documentos.resumen().get("total")).intValue() != (pack ? activos : total)
                            || ((Number) resultado.get("eliminados")).intValue() != (pack ? total - activos : 0)) {
                        throw new IOException("Catálogo incorrecto tras publicar");
                    }
                    if (pack) verificar(publicada.resolve("compactado.bin"), huella);
                    Files.delete(versiones.resolve("activa"));
                    if (pack) Files.delete(publicada.resolve("compactado.bin"));
                    Files.delete(publicada.resolve(render ? EscalaDocumentos.INDICE : "catalogo.tsv"));
                    Files.delete(publicada.resolve("contenido"));
                    Files.delete(publicada);
                }
                Arrays.sort(tiempos);
                double mediana = tiempos[1];
                if (hilos == 0) base = mediana;
                System.out.printf(Locale.ROOT, "%d\t%s\t%d\t%.3f\t%.3f\t%d\t%d\t%d\t%s%n",
                        total, pack ? "PACK+INDEX" : "INDEX", hilos, mediana, base / mediana,
                        antes, despues, activos, pack ? HexFormat.of().formatHex(huella) : "");
            }
        }
    }

    private static byte[] generarCargaRender(Path originales, int total) throws Exception {
        EscalaDocumentos.generar(originales, total);
        try (var archivos = Files.find(originales, 2,
                (ruta, attrs) -> attrs.isRegularFile() && ruta.getFileName().toString().endsWith(".txt"))) {
            long cantidad = archivos.count();
            if (cantidad != total) throw new IOException("Cantidad de archivos físicos: " + cantidad);
            System.err.println("Cantidad de archivos físicos verificada en disco: " + cantidad);
        }

        MessageDigest huella = MessageDigest.getInstance("SHA-256");
        for (int numero = 1; numero <= total; numero++) {
            if (numero % 10 == 0) continue;
            String digits = Integer.toString(numero);
            String archivo = "DOC-" + "0".repeat(7 - digits.length()) + digits + ".txt";
            Path lote = originales.resolve("lote-" + (numero - 1) / 1000);
            huella.update(Files.readAllBytes(lote.resolve(archivo)));
        }
        return huella.digest();
    }

    private static void verificar(Path archivo, byte[] huella) throws Exception {
        try (var entrada = new DigestInputStream(Files.newInputStream(archivo), MessageDigest.getInstance("SHA-256"))) {
            entrada.transferTo(OutputStream.nullOutputStream());
            if (!Arrays.equals(huella, entrada.getMessageDigest().digest())) {
                throw new IOException("El contenedor no coincide con los documentos activos");
            }
        }
    }

    private static byte[] generar(Path originales, int total) throws Exception {
        Random aleatorio = new Random(42);
        MessageDigest huella = MessageDigest.getInstance("SHA-256");
        try (var catalogo = Files.newBufferedWriter(originales.resolve("catalogo.tsv"))) {
            for (int i = 0; i < total; i++) {
                Path carpeta = originales.resolve("lote-" + i / 1000);
                if (i % 1000 == 0) Files.createDirectory(carpeta);
                String archivo = "documento-" + i + ".bin";
                byte[] bytes = new byte[512 + aleatorio.nextInt(1024)];
                aleatorio.nextBytes(bytes);
                Files.write(carpeta.resolve(archivo), bytes);
                boolean marcado = i % 10 == 0;
                if (!marcado) huella.update(bytes);
                catalogo.write("DOC-" + i + "\t" + (marcado ? "marcado" : "activo") + "\toriginal\t"
                        + carpeta.getFileName() + "/" + archivo + "\t0\t" + bytes.length + "\n");
            }
        }
        return huella.digest();
    }
}
