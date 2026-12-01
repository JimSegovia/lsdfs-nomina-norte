package lsdfs;

import java.nio.file.Files;
import java.nio.file.Path;

/** Adaptador de línea de comandos para la búsqueda local de la API. */
public final class ConsultaWeb {
    private ConsultaWeb() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !(args[1].equals("dni") || args[1].equals("codigo"))) {
            throw new IllegalArgumentException("Uso: ConsultaWeb <origen> <dni|codigo> <clave>");
        }
        Path indice = Files.createTempFile("lsdfs-web-index-", ".tsv");
        try {
            Path origen = Path.of(args[0]);
            Indexacion.construir(origen, args[1], indice, 0);
            for (String fila : Indexacion.buscar(origen, indice, args[1], args[2])) {
                System.out.println(fila);
            }
        } finally {
            Files.deleteIfExists(indice);
        }
    }
}
