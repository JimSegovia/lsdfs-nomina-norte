package lsdfs;

import java.nio.file.Path;
import java.util.Arrays;

/** Comprueba que la copia compactada y su índice conservan las búsquedas. */
public final class WebIntegrationPrueba {
    private WebIntegrationPrueba() { }

    public static void main(String[] args) throws Exception {
        String[] antes = Indexacion.buscar(Path.of(args[0]), Path.of(args[1]), "dni", "00000001");
        String[] despues = Indexacion.buscar(Path.of(args[2]), Path.of(args[3]), "dni", "00000001");
        if (antes.length != 2 || !Arrays.equals(antes, despues)) {
            throw new AssertionError("Los registros activos no coinciden");
        }
        System.out.println("WebIntegrationPrueba: OK");
    }
}
