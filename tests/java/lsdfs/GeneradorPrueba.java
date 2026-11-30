package lsdfs;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class GeneradorPrueba {
    public static void main(String[] args) throws Exception {
        Path directorio = Files.createTempDirectory("lsdfs-generador-prueba-");
        Path muestra = directorio.resolve("muestra.tsv");
        Path repetida = directorio.resolve("repetida.tsv");
        String[] tablas = {"areas", "empleados", "planillas", "asistencias"};
        try {
            Generador.generar(muestra, "empleados", 10, 42, 0.1);
            Generador.generar(repetida, "empleados", 10, 42, 0.1);
            comprobar(Files.mismatch(muestra, repetida) == -1, "Misma semilla debe producir los mismos bytes");
            String texto = Files.readString(muestra, StandardCharsets.UTF_8);
            comprobar(texto.startsWith("0\t00000001\t") && texto.endsWith("\n") && !texto.contains("\r"),
                    "Se esperaba UTF-8 sin BOM y con LF");
            comprobar(texto.lines().anyMatch(linea -> linea.matches(".*[áéíóúÁÉÍÓÚ].*")), "Faltan tildes");
            comprobar(texto.lines().count() == 10, "Se esperaban diez filas");

            Generador.generar(repetida, "empleados", 10, 43, 0.1);
            comprobar(Files.mismatch(muestra, repetida) != -1, "La semilla debe cambiar los datos");
            Generador.generar(repetida, "empleados", 10, 42, 1);
            comprobar(Files.readAllLines(repetida).stream().allMatch(fila -> fila.startsWith("1\t")),
                    "Con proporción 1 todas las filas deben marcarse");
            Generador.generar(repetida, "empleados", 0, 42, 0);
            comprobar(Files.size(repetida) == 0, "Cero filas debe producir un archivo vacío");

            Generador.generarConjunto(directorio, 10, 42, 0);
            Set<String> codigos = new HashSet<>();
            List<String> areas = Files.readAllLines(directorio.resolve("areas.tsv"));
            comprobar(areas.size() == 4, "Faltan áreas del catálogo");
            for (String fila : areas) {
                String[] campos = fila.split("\t");
                comprobar(campos.length == 4 && campos[0].equals("0") && campos[1].matches("00\\d{2}"),
                        "Formato de áreas inválido");
                comprobar(codigos.add(campos[1]), "Código de área duplicado");
            }
            List<String> empleados = Files.readAllLines(directorio.resolve("empleados.tsv"));
            List<String> planillas = Files.readAllLines(directorio.resolve("planillas.tsv"));
            List<String> asistencias = Files.readAllLines(directorio.resolve("asistencias.tsv"));
            comprobar(empleados.size() == 10 && planillas.size() == 10 && asistencias.size() == 10,
                    "Conteos de tablas relacionadas incorrectos");
            Set<String> dnis = new HashSet<>();
            for (int i = 0; i < empleados.size(); i++) {
                String[] empleado = empleados.get(i).split("\t");
                String[] planilla = planillas.get(i).split("\t");
                String[] asistencia = asistencias.get(i).split("\t");
                comprobar(empleado.length == 5 && empleado[0].equals("0") && codigos.contains(empleado[4]),
                        "Área de empleado inválida");
                comprobar(empleado[1].matches("\\d{8}") && dnis.add(empleado[1]), "DNI inválido o duplicado");
                comprobar(planilla.length == 4 && planilla[1].equals(empleado[1])
                        && Integer.parseInt(planilla[3]) > 0, "Planilla inválida");
                comprobar(asistencia.length == 5 && asistencia[1].equals(empleado[1])
                        && asistencia[2].matches("\\d{4}-\\d{2}-\\d{2}"), "Asistencia inválida");
            }
            System.out.println("GeneradorPrueba: OK");
        } finally {
            for (String tabla : tablas) {
                Files.deleteIfExists(directorio.resolve(tabla + ".tsv"));
            }
            Files.deleteIfExists(muestra);
            Files.deleteIfExists(repetida);
            Files.delete(directorio);
        }
    }

    private static void comprobar(boolean condicion, String mensaje) {
        if (!condicion) {
            throw new AssertionError(mensaje);
        }
    }
}
