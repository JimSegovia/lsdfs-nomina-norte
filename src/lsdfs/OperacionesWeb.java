package lsdfs;

import java.nio.file.Files;
import java.nio.file.Path;

/** Adaptador de operaciones para la API local. */
public final class OperacionesWeb {
    private OperacionesWeb() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 5 && args[0].equals("index")) {
            Path origen = Path.of(args[1]);
            Path indice = Path.of(args[2]);
            Indexacion.construir(origen, args[3], indice, Integer.parseInt(args[4]));
            System.out.println(Files.size(indice));
        } else if (args.length == 6 && args[0].equals("pack")) {
            Path origen = Path.of(args[1]);
            Path destino = Path.of(args[2]);
            Path indice = Path.of(args[3]);
            int hilos = Integer.parseInt(args[5]);
            Compactacion.Resumen resumen = Compactacion.compactar(origen, destino, hilos);
            Indexacion.construir(destino, args[4], indice, hilos);
            System.out.printf("%d\t%d\t%d\t%d%n", resumen.activos, resumen.eliminados,
                    resumen.bytesAntes, resumen.bytesDespues);
        } else if (args.length == 4 && args[0].equals("benchmark")) {
            Benchmark.ejecutar(Path.of(args[1]), new int[] {Integer.parseInt(args[2])},
                    42L, 0.1, args[3], Compactacion::compactar);
        } else {
            throw new IllegalArgumentException("Operación inválida");
        }
    }
}
