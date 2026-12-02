package lsdfs;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Servidor HTTP de la demostración, ejecutado directamente en Java 17. */
public final class ServidorWeb {
    private static final Map<String, List<String>> CAMPOS = Map.of(
            "empleados", List.of("dni", "nombre", "edad", "area"),
            "planillas", List.of("dni", "mes", "salario_centimos"),
            "asistencias", List.of("dni", "fecha", "entrada", "salida"),
            "areas", List.of("codigo", "nombre", "jefe"));
    private static final Map<String, String> ARCHIVOS = Map.of(
            "/", "index.html", "/style.css", "style.css", "/search.bundle.js", "search.bundle.js");
    private static final Pattern PROPIEDAD = Pattern.compile("\\s*\"(table|threads|volume)\"\\s*:\\s*(\"[a-z]+\"|[0-9]+)\\s*");
    private final Path datos;
    private final Path salidas;
    private final Path resultados;
    private final Path demo;
    private final String origenPublico;
    private final String commit;
    private final AtomicBoolean ocupado = new AtomicBoolean();
    private volatile Map<String, Object> ultimoReporte;
    private volatile String reporteTsv;

    public ServidorWeb(Path datos, Path salidas, Path resultados, Path demo,
                       String origenPublico, String commit) {
        this.datos = datos;
        this.salidas = salidas;
        this.resultados = resultados;
        this.demo = demo;
        this.origenPublico = origenPublico;
        this.commit = commit;
    }

    public HttpServer iniciar(String host, int puerto) throws IOException {
        HttpServer servidor = HttpServer.create(new InetSocketAddress(host, puerto), 0);
        servidor.createContext("/", this::atender);
        servidor.setExecutor(Executors.newFixedThreadPool(8));
        servidor.start();
        return servidor;
    }

    private void atender(HttpExchange exchange) throws IOException {
        try {
            String ruta = exchange.getRequestURI().getPath();
            String metodo = exchange.getRequestMethod();
            if (metodo.equals("GET")) {
                switch (ruta) {
                    case "/api/summary" -> resumen(exchange);
                    case "/api/records" -> registros(exchange);
                    case "/api/benchmark" -> responderJson(exchange, 200, ultimoReporte);
                    case "/api/benchmark/report" -> descargar(exchange);
                    default -> archivo(exchange, ruta);
                }
            } else if (metodo.equals("POST") && List.of("/api/index", "/api/pack", "/api/benchmark").contains(ruta)) {
                procesar(exchange, ruta);
            } else {
                responderJson(exchange, 405, Map.of("error", "Método no permitido"));
            }
        } catch (IllegalArgumentException error) {
            responderJson(exchange, 400, Map.of("error", "Parámetros inválidos"));
        } catch (Exception error) {
            error.printStackTrace(System.err);
            responderJson(exchange, 500, Map.of("error", "No se pudo completar la operación. Comprueba los datos y la compilación."));
        } finally {
            exchange.close();
        }
    }

    private Path fuente(String tabla) {
        if (tabla == null || !CAMPOS.containsKey(tabla)) throw new IllegalArgumentException("Tabla inválida");
        return datos.resolve(tabla + ".tsv");
    }

    private Map<String, Object> fila(String tabla, String linea) throws IOException {
        String[] partes = linea.split("\t", -1);
        List<String> campos = CAMPOS.get(tabla);
        if (partes.length != campos.size() + 1 || !(partes[0].equals("0") || partes[0].equals("1"))) {
            throw new IOException("Fila TSV inválida en " + tabla);
        }
        Map<String, Object> resultado = new LinkedHashMap<>();
        for (int i = 0; i < campos.size(); i++) resultado.put(campos.get(i), partes[i + 1]);
        resultado.put("eliminado", partes[0].equals("1"));
        return resultado;
    }

    private Map<String, Object> recorrer(String tabla, int offset, int limite) throws IOException {
        int total = 0, activos = 0;
        List<Map<String, Object>> filas = new ArrayList<>();
        try (var lector = Files.newBufferedReader(fuente(tabla), StandardCharsets.UTF_8)) {
            String linea;
            while ((linea = lector.readLine()) != null) {
                Map<String, Object> registro = fila(tabla, linea);
                if (total >= offset && filas.size() < limite) filas.add(registro);
                total++;
                if (!(boolean) registro.get("eliminado")) activos++;
            }
        }
        return Map.of("total", total, "activos", activos, "eliminados", total - activos, "records", filas);
    }

    private void resumen(HttpExchange exchange) throws IOException {
        Map<String, Object> tablas = new LinkedHashMap<>();
        for (String tabla : List.of("empleados", "planillas", "asistencias", "areas")) tablas.put(tabla, recorrer(tabla, 0, 0));
        responderJson(exchange, 200, Map.of("tables", tablas));
    }

    private void registros(HttpExchange exchange) throws IOException {
        Map<String, String> consulta = parametros(exchange.getRequestURI().getRawQuery());
        String tabla = consulta.get("table");
        Path origen = fuente(tabla);
        if (!consulta.containsKey("key")) {
            String valor = consulta.getOrDefault("offset", "0");
            if (!valor.matches("[0-9]{1,8}")) throw new IllegalArgumentException();
            responderJson(exchange, 200, recorrer(tabla, Integer.parseInt(valor), 25));
            return;
        }
        String clave = consulta.get("key").trim();
        if (!clave.matches("[0-9]{1,64}")) throw new IllegalArgumentException();
        Path indice = Files.createTempFile("lsdfs-web-index-", ".tsv");
        try {
            String campo = tabla.equals("areas") ? "codigo" : "dni";
            Indexacion.construir(origen, campo, indice, 0);
            List<Map<String, Object>> filas = new ArrayList<>();
            for (String linea : Indexacion.buscar(origen, indice, campo, clave)) filas.add(fila(tabla, linea));
            responderJson(exchange, 200, Map.of("records", filas));
        } finally { Files.deleteIfExists(indice); }
    }

    private void procesar(HttpExchange exchange, String ruta) throws Exception {
        String origen = exchange.getRequestHeaders().getFirst("Origin");
        String esperado = origenPublico == null || origenPublico.isBlank()
                ? "http://" + exchange.getRequestHeaders().getFirst("Host") : origenPublico;
        if (origen != null && !origen.equals(esperado)) {
            responderJson(exchange, 403, Map.of("error", "Origen no permitido"));
            return;
        }
        String tipo = exchange.getRequestHeaders().getFirst("Content-Type");
        if (tipo == null) throw new IllegalArgumentException();
        byte[] bytes = exchange.getRequestBody().readNBytes(4097);
        if (bytes.length > 4096) throw new IllegalArgumentException();
        String cuerpo = new String(bytes, StandardCharsets.UTF_8);
        Map<String, String> campos;
        if (tipo.toLowerCase(java.util.Locale.ROOT).startsWith("application/json")) campos = objetoJson(cuerpo);
        else if (tipo.toLowerCase(java.util.Locale.ROOT).startsWith("application/x-www-form-urlencoded")) campos = parametros(cuerpo);
        else throw new IllegalArgumentException();
        boolean benchmark = ruta.equals("/api/benchmark");
        if (!campos.keySet().equals(benchmark ? java.util.Set.of("volume") : java.util.Set.of("table", "threads"))) throw new IllegalArgumentException();
        String tabla = campos.get("table");
        if (!benchmark) fuente(tabla);
        String numero = campos.get(benchmark ? "volume" : "threads");
        if (numero == null || !numero.matches("[0-9]{1,5}")) throw new IllegalArgumentException();
        int valor = Integer.parseInt(numero);
        if (benchmark ? valor < 1 || valor > 10000 : valor > 2) throw new IllegalArgumentException();
        if (!ocupado.compareAndSet(false, true)) {
            responderJson(exchange, 409, Map.of("error", "Hay otra operación en curso"));
            return;
        }
        try {
            if (benchmark) { medir(exchange, valor); return; }
            Files.createDirectories(salidas);
            String base = tabla + "-" + UUID.randomUUID();
            Path indice = salidas.resolve(base + ".indice.tsv");
            String campo = tabla.equals("areas") ? "codigo" : "dni";
            if (ruta.equals("/api/index")) {
                Indexacion.construir(fuente(tabla), campo, indice, valor);
                responderJson(exchange, 200, Map.of("indice", indice.toString(), "bytes", Files.size(indice)));
            } else {
                Path salida = salidas.resolve(base + ".compactado.tsv");
                Compactacion.Resumen resumen = Compactacion.compactar(fuente(tabla), salida, valor);
                Indexacion.construir(salida, campo, indice, valor);
                responderJson(exchange, 200, Map.of("compactado", salida.toString(), "indice", indice.toString(),
                        "activos", resumen.activos, "eliminados", resumen.eliminados,
                        "bytesAntes", resumen.bytesAntes, "bytesDespues", resumen.bytesDespues));
            }
        } finally { ocupado.set(false); }
    }

    private void medir(HttpExchange exchange, int volumen) throws Exception {
        if (commit == null || !commit.matches("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) {
            throw new IOException("Configura RENDER_GIT_COMMIT o APP_COMMIT con el hash completo");
        }
        Files.createDirectories(resultados);
        Path reporte = resultados.resolve("web-" + UUID.randomUUID() + ".tsv");
        Benchmark.ejecutar(reporte, new int[] {volumen}, 42L, 0.1, commit, Compactacion::compactar);
        String texto = Files.readString(reporte, StandardCharsets.UTF_8);
        String[] lineas = texto.split("\n");
        String[] cabeceras = lineas[0].split("\t", -1);
        List<Map<String, String>> filas = new ArrayList<>();
        for (int i = 1; i < lineas.length; i++) {
            String[] valores = lineas[i].split("\t", -1);
            Map<String, String> fila = new LinkedHashMap<>();
            for (int j = 0; j < cabeceras.length; j++) fila.put(cabeceras[j], valores[j]);
            filas.add(fila);
        }
        Map<String, Object> resultado = Map.of("report", reporte.toString(), "commit", commit, "dirty", origenPublico == null, "rows", filas);
        reporteTsv = texto;
        ultimoReporte = resultado;
        responderJson(exchange, 200, resultado);
    }

    private void descargar(HttpExchange exchange) throws IOException {
        String reporte = reporteTsv;
        if (reporte == null) { responderJson(exchange, 404, Map.of("error", "Todavía no hay un reporte")); return; }
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=mediciones.tsv");
        enviar(exchange, 200, "text/tab-separated-values; charset=utf-8", reporte.getBytes(StandardCharsets.UTF_8));
    }

    private void archivo(HttpExchange exchange, String ruta) throws IOException {
        String nombre = ARCHIVOS.get(ruta);
        if (nombre == null) { responderJson(exchange, 404, Map.of("error", "No encontrado")); return; }
        String tipo = nombre.endsWith(".css") ? "text/css" : nombre.endsWith(".js") ? "text/javascript" : "text/html";
        enviar(exchange, 200, tipo + "; charset=utf-8", Files.readAllBytes(demo.resolve(nombre)));
    }

    private static Map<String, String> parametros(String entrada) {
        Map<String, String> resultado = new LinkedHashMap<>();
        if (entrada == null || entrada.isEmpty()) return resultado;
        for (String par : entrada.split("&", -1)) {
            String[] partes = par.split("=", 2);
            String clave = URLDecoder.decode(partes[0], StandardCharsets.UTF_8);
            String valor = URLDecoder.decode(partes.length == 2 ? partes[1] : "", StandardCharsets.UTF_8);
            if (resultado.putIfAbsent(clave, valor) != null) throw new IllegalArgumentException();
        }
        return resultado;
    }

    /** Analiza exclusivamente los campos y tipos admitidos por las operaciones de esta API. */
    private static Map<String, String> objetoJson(String cuerpo) {
        String texto = cuerpo.trim();
        if (!texto.startsWith("{") || !texto.endsWith("}")) throw new IllegalArgumentException();
        String interior = texto.substring(1, texto.length() - 1);
        Map<String, String> resultado = new LinkedHashMap<>();
        Matcher matcher = PROPIEDAD.matcher(interior);
        int posicion = 0;
        while (posicion < interior.length()) {
            matcher.region(posicion, interior.length());
            if (!matcher.lookingAt()) throw new IllegalArgumentException();
            String clave = matcher.group(1);
            String valor = matcher.group(2);
            boolean cadena = valor.startsWith("\"");
            if (clave.equals("table") != cadena) throw new IllegalArgumentException();
            if (cadena) valor = valor.substring(1, valor.length() - 1);
            if (resultado.putIfAbsent(clave, valor) != null) throw new IllegalArgumentException();
            posicion = matcher.end();
            if (posicion < interior.length()) {
                if (interior.charAt(posicion++) != ',' || posicion == interior.length()) throw new IllegalArgumentException();
            }
        }
        return resultado;
    }

    private static void responderJson(HttpExchange exchange, int estado, Object valor) throws IOException {
        enviar(exchange, estado, "application/json; charset=utf-8", json(valor).getBytes(StandardCharsets.UTF_8));
    }

    private static String json(Object valor) {
        if (valor == null) return "null";
        if (valor instanceof String texto) {
            StringBuilder salida = new StringBuilder("\"");
            for (char c : texto.toCharArray()) {
                if (c == '"' || c == '\\') salida.append('\\').append(c);
                else if (c < 32) salida.append(String.format("\\u%04x", (int) c));
                else salida.append(c);
            }
            return salida.append('"').toString();
        }
        if (valor instanceof Number || valor instanceof Boolean) return valor.toString();
        if (valor instanceof Map<?, ?> mapa) {
            List<String> partes = new ArrayList<>();
            mapa.forEach((k, v) -> partes.add(json(k.toString()) + ":" + json(v)));
            return "{" + String.join(",", partes) + "}";
        }
        if (valor instanceof Iterable<?> lista) {
            List<String> partes = new ArrayList<>();
            lista.forEach(item -> partes.add(json(item)));
            return "[" + String.join(",", partes) + "]";
        }
        throw new IllegalArgumentException("Tipo JSON no admitido");
    }

    private static void enviar(HttpExchange exchange, int estado, String tipo, byte[] cuerpo) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", tipo);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(estado, cuerpo.length);
        exchange.getResponseBody().write(cuerpo);
    }

    public static void main(String[] args) throws IOException {
        Map<String, String> env = System.getenv();
        String host = env.getOrDefault("HOST", "127.0.0.1");
        int puerto = Integer.parseInt(env.getOrDefault("PORT", "3000"));
        String commit = env.getOrDefault("RENDER_GIT_COMMIT", env.get("APP_COMMIT"));
        ServidorWeb app = new ServidorWeb(Path.of(env.getOrDefault("APP_DATA_DIR", "datos/conjunto")),
                Path.of(env.getOrDefault("APP_OUTPUT_DIR", "datos/salidas-web")),
                Path.of(env.getOrDefault("APP_RESULTS_DIR", "resultados")), Path.of("demo"),
                env.get("RENDER_EXTERNAL_URL"), commit);
        app.iniciar(host, puerto);
        System.out.println("Servidor escuchando en " + host + ":" + puerto);
    }
}
