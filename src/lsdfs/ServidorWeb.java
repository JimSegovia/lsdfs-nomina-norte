package lsdfs;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
    private static final Pattern PROPIEDAD = Pattern.compile("\\s*\"(table|threads)\"\\s*:\\s*(\"[a-z]+\"|[0-9]+)\\s*");
    private final Path datos;
    private final Path salidas;
    private final Path resultados;
    private final Path demo;
    private final String origenPublico;
    private final String commit;
    private final AtomicBoolean ocupado = new AtomicBoolean();
    private final Map<String, RepositorioBinario.Version> originales = new LinkedHashMap<>();
    private final Map<String, RepositorioBinario.Version> versiones = new ConcurrentHashMap<>();
    private volatile Map<String, Object> ultimoReporte;
    private volatile String reporteTsv;
    private AlmacenDocumentos documentos;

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
        documentos = new AlmacenDocumentos(Path.of(System.getenv().getOrDefault("APP_DOCUMENTS_DIR", "documentos")),
                salidas.resolve("documentos"));
        for (String tabla : CAMPOS.keySet()) {
            var original = RepositorioBinario.cargar(datos.resolve(tabla));
            originales.put(tabla, original);
            Path referencia = salidas.resolve(tabla).resolve("activa");
            if (Files.exists(referencia)) {
                String id = Files.readString(referencia).strip();
                if (!id.matches("[0-9a-f-]{36}")) throw new IOException("Versión inválida para " + tabla);
                versiones.put(tabla, RepositorioBinario.cargar(referencia.getParent().resolve(id)));
            } else {
                versiones.put(tabla, original);
            }
        }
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
                    case "/api/documents" -> documentos(exchange);
                    case "/api/documents/download" -> descargarDocumento(exchange);
                    case "/api/records" -> registros(exchange);
                    case "/api/benchmark" -> responderJson(exchange, 200, ultimoReporte);
                    case "/api/benchmark/report" -> descargar(exchange);
                    default -> archivo(exchange, ruta);
                }
            } else if (metodo.equals("POST") && List.of("/api/index", "/api/pack", "/api/split", "/api/benchmark",
                    "/api/documents/index", "/api/documents/pack").contains(ruta)) {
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

    private void documentos(HttpExchange exchange) throws IOException {
        var version = documentos.activa();
        var catalogo = version.documentos();
        exchange.getResponseHeaders().set("X-Document-Version", version.id());
        Map<String, String> consulta = parametros(exchange.getRequestURI().getRawQuery());
        if (consulta.keySet().equals(java.util.Set.of("id"))) {
            String id = consulta.get("id");
            if (!id.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException();
            var entrada = catalogo.buscar(id);
            if (entrada == null) responderJson(exchange, 404, Map.of("error", "Documento no encontrado"));
            else responderJson(exchange, 200, Documentos.datos(entrada));
        } else if (consulta.isEmpty() || consulta.keySet().equals(java.util.Set.of("offset"))) {
            String offset = consulta.getOrDefault("offset", "0");
            if (!offset.matches("[0-9]{1,8}")) throw new IllegalArgumentException();
            var pagina = new LinkedHashMap<>(catalogo.pagina(Integer.parseInt(offset)));
            pagina.put("version", version.id());
            responderJson(exchange, 200, pagina);
        } else throw new IllegalArgumentException();
    }

    private void descargarDocumento(HttpExchange exchange) throws IOException {
        Map<String, String> consulta = parametros(exchange.getRequestURI().getRawQuery());
        if (!consulta.keySet().equals(java.util.Set.of("id")) || !consulta.get("id").matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException();
        var version = documentos.activa();
        var catalogo = version.documentos();
        var entrada = catalogo.buscar(consulta.get("id"));
        if (entrada == null) { responderJson(exchange, 404, Map.of("error", "Documento no encontrado")); return; }
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + entrada.id() + ".bin\"");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Document-Version", version.id());
        exchange.sendResponseHeaders(200, entrada.longitud() == 0 ? -1 : entrada.longitud());
        catalogo.descargar(entrada, exchange.getResponseBody());
    }

    private RepositorioBinario.Version version(String tabla) {
        if (tabla == null || !CAMPOS.containsKey(tabla)) throw new IllegalArgumentException("Tabla inválida");
        return versiones.get(tabla);
    }

    private Map<String, Object> fila(String tabla, RepositorioBinario.Registro registro) throws IOException {
        String[] partes = registro.contenido().split("\t", -1);
        List<String> campos = CAMPOS.get(tabla);
        if (partes.length != campos.size()) throw new IOException("Registro inválido en " + tabla);
        Map<String, Object> resultado = new LinkedHashMap<>();
        for (int i = 0; i < campos.size(); i++) resultado.put(campos.get(i), partes[i]);
        resultado.put("eliminado", registro.eliminado());
        resultado.put("archivo", registro.archivo());
        resultado.put("offsetBytes", registro.byteInicio());
        return resultado;
    }

    private static Map<String, Object> estadisticas(RepositorioBinario.Version version) {
        List<Map<String, Object>> archivos = new ArrayList<>();
        for (var segmento : version.segmentos()) {
            archivos.add(Map.of("nombre", segmento.archivo().getFileName().toString(), "bytes", segmento.bytes()));
        }
        return Map.of("total", version.total(), "activos", version.activos(),
                "eliminados", version.total() - version.activos(), "bytes", version.bytes(), "archivos", archivos);
    }

    private void resumen(HttpExchange exchange) throws IOException {
        Map<String, Object> tablas = new LinkedHashMap<>();
        for (String tabla : List.of("empleados", "planillas", "asistencias", "areas")) tablas.put(tabla, estadisticas(version(tabla)));
        responderJson(exchange, 200, Map.of("tables", tablas));
    }

    private void registros(HttpExchange exchange) throws IOException {
        Map<String, String> consulta = parametros(exchange.getRequestURI().getRawQuery());
        String tabla = consulta.get("table");
        var version = version(tabla);
        List<RepositorioBinario.Registro> registros;
        Map<String, Object> datos = new LinkedHashMap<>();
        if (!consulta.containsKey("key")) {
            String valor = consulta.getOrDefault("offset", "0");
            if (!valor.matches("[0-9]{1,8}")) throw new IllegalArgumentException();
            registros = RepositorioBinario.pagina(version, Integer.parseInt(valor), 25);
            datos.putAll(estadisticas(version));
        } else {
            String clave = consulta.get("key").trim();
            if (!clave.matches("[0-9]{1,64}")) throw new IllegalArgumentException();
            registros = RepositorioBinario.buscar(version, clave);
        }
        List<Map<String, Object>> filas = new ArrayList<>();
        for (var registro : registros) filas.add(fila(tabla, registro));
        datos.put("records", filas);
        responderJson(exchange, 200, datos);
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
        boolean operacionDocumentos = ruta.startsWith("/api/documents/");
        var requeridos = operacionDocumentos ? java.util.Set.of("threads")
                : benchmark ? java.util.Set.of("table") : java.util.Set.of("table", "threads");
        if (!campos.keySet().equals(requeridos)) throw new IllegalArgumentException();
        String tabla = campos.get("table");
        if (!operacionDocumentos) version(tabla);
        String numero = campos.getOrDefault("threads", "0");
        if (!numero.matches("[0-2]")) throw new IllegalArgumentException();
        int hilos = Integer.parseInt(numero);
        if (!ocupado.compareAndSet(false, true)) {
            responderJson(exchange, 409, Map.of("error", "Hay otra operación en curso"));
            return;
        }
        try {
            if (operacionDocumentos) {
                responderJson(exchange, 200, documentos.publicar(ruta.endsWith("/pack"), hilos));
                return;
            }
            if (benchmark) { medir(exchange, tabla); return; }
            var actual = version(tabla);
            if (ruta.equals("/api/split")) {
                long divisibles = Arrays.stream(actual.segmentos()).filter(s -> s.posiciones().length > 1).count();
                if (divisibles == 0 || divisibles + actual.segmentos().length > 64) {
                    responderJson(exchange, 422, Map.of("error", divisibles == 0
                            ? "Se necesitan al menos dos registros en un archivo para dividirlo."
                            : "La división superaría los 64 archivos por tabla. Puedes unirlos con PACK."));
                    return;
                }
            }
            Path carpeta = Files.createDirectories(salidas.resolve(tabla));
            Path destino = Files.createDirectory(carpeta.resolve(UUID.randomUUID().toString()));
            Path indice = destino.resolve("indice.bin");
            if (ruta.equals("/api/index")) {
                var indexada = RepositorioBinario.indexar(actual, hilos);
                RepositorioBinario.guardarIndice(indexada, indice);
                versiones.put(tabla, indexada);
                responderJson(exchange, 200, Map.of("indice", indice.toString(), "bytes", Files.size(indice),
                        "archivos", actual.segmentos().length));
            } else {
                var nueva = ruta.equals("/api/pack")
                        ? RepositorioBinario.compactar(actual, destino, hilos)
                        : RepositorioBinario.dividir(actual, destino, hilos);
                RepositorioBinario.guardarIndice(nueva, indice);
                Path temporal = Files.createTempFile(carpeta, "activa-", ".tmp");
                try {
                    Files.writeString(temporal, destino.getFileName().toString());
                    Files.move(temporal, carpeta.resolve("activa"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporal);
                }
                versiones.put(tabla, nueva);
                responderJson(exchange, 200, Map.of("indice", indice.toString(),
                        "activos", nueva.activos(), "eliminados", actual.total() - nueva.total(),
                        "bytesAntes", actual.bytes(), "bytesDespues", nueva.bytes(),
                        "archivosAntes", actual.segmentos().length, "archivosDespues", nueva.segmentos().length,
                        "archivos", estadisticas(nueva).get("archivos")));
            }
        } finally { ocupado.set(false); }
    }

    private void medir(HttpExchange exchange, String tabla) throws Exception {
        String revision = commit == null ? "local" : commit;
        var original = originales.get(tabla);
        Files.createDirectories(resultados);
        Path reporte = resultados.resolve("web-" + UUID.randomUUID() + ".tsv");
        StringBuilder mediciones = new StringBuilder("operacion\ttabla\tvolumen\tarchivos\tbytes\tmodo\thilos\trepeticion\tsegundos\tmediana_segundos\tspeedup\teficiencia\tvcpu\tcommit\n");
        for (String operacion : List.of("INDEX", "PACK")) {
            double base = 0;
            for (int hilos = 0; hilos <= 2; hilos++) {
                double[] tiempos = new double[3];
                for (int i = -1; i < tiempos.length; i++) {
                    Path temporal = Files.createTempDirectory(resultados, "medicion-");
                    try {
                        long inicio = System.nanoTime();
                        var procesada = operacion.equals("INDEX") ? RepositorioBinario.indexar(original, hilos)
                                : RepositorioBinario.compactar(original, temporal, hilos);
                        RepositorioBinario.guardarIndice(procesada, temporal.resolve("indice.bin"));
                        if (i >= 0) tiempos[i] = Math.max(1, System.nanoTime() - inicio) / 1_000_000_000.0;
                    } finally {
                        try (var archivos = Files.newDirectoryStream(temporal)) {
                            for (Path archivo : archivos) Files.delete(archivo);
                        }
                        Files.delete(temporal);
                    }
                }
                double[] ordenados = tiempos.clone();
                Arrays.sort(ordenados);
                double mediana = ordenados[1];
                if (hilos == 0) base = mediana;
                int trabajadores = Math.max(1, hilos);
                for (int i = 0; i < tiempos.length; i++) {
                    mediciones.append(String.format(java.util.Locale.ROOT,
                            "%s\t%s\t%d\t%d\t%d\t%s\t%d\t%d\t%.9f\t%.9f\t%.4f\t%.4f\t%d\t%s%n",
                            operacion, tabla, original.total(), original.segmentos().length, original.bytes(),
                            hilos == 0 ? "secuencial" : "paralelo", trabajadores, i + 1,
                            tiempos[i], mediana, base / mediana, base / mediana / trabajadores,
                            Runtime.getRuntime().availableProcessors(), revision));
                }
            }
        }
        String texto = mediciones.toString().replace("\r\n", "\n");
        Files.writeString(reporte, texto, StandardCharsets.UTF_8);
        String[] lineas = texto.split("\n");
        String[] cabeceras = lineas[0].split("\t", -1);
        List<Map<String, String>> filas = new ArrayList<>();
        for (int i = 1; i < lineas.length; i++) {
            String[] valores = lineas[i].split("\t", -1);
            Map<String, String> fila = new LinkedHashMap<>();
            for (int j = 0; j < cabeceras.length; j++) fila.put(cabeceras[j], valores[j]);
            filas.add(fila);
        }
        Map<String, Object> resultado = Map.of("report", reporte.toString(), "commit", revision, "dirty", origenPublico == null, "rows", filas);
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
        ServidorWeb app = new ServidorWeb(Path.of(env.getOrDefault("APP_DATA_DIR", "dataset")),
                Path.of(env.getOrDefault("APP_OUTPUT_DIR", "datos/salidas-web")),
                Path.of(env.getOrDefault("APP_RESULTS_DIR", "resultados")), Path.of("demo"),
                env.get("RENDER_EXTERNAL_URL"), commit);
        app.iniciar(host, puerto);
        System.out.println("Servidor escuchando en " + host + ":" + puerto);
    }
}
