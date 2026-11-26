import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Шағын Java + Redis қолданбасы (сыртқы кітапханасыз).
 *
 *  GET /              Redis-те "hits" санауышын арттырады (жүктеме/chaos тестіне)
 *  GET /health        Redis-ке тәуелсіз денсаулық тексеруі (probe үшін)
 *  GET /count         Redis-тен "hits" мәнін оқиды
 *  GET /error         Әдейі 500 қатесін жасайды (Loki үшін ERROR логы)
 *  GET /secret-check  Vault файлынан құпиясөзді оқығанын тексереді (Лаб 6)
 */
public class App {

    static final String REDIS_HOST = env("REDIS_HOST", "localhost");
    static final int REDIS_PORT = Integer.parseInt(env("REDIS_PORT", "6379"));
    static final int TIMEOUT_MS = Integer.parseInt(env("REDIS_TIMEOUT_MS", "5000"));
    static final int WORK_ITER = Integer.parseInt(env("WORK_ITER", "20000"));
    static final String PASSWORD_FILE = env("REDIS_PASSWORD_FILE", "/vault/secrets/redis");
    static final boolean USE_AUTH = Boolean.parseBoolean(env("REDIS_USE_AUTH", "false"));
    static final String POD = env("HOSTNAME", "local");
    static final String VERSION = env("APP_VERSION", "v1");
    static final int FAIL_PERCENT = Integer.parseInt(env("FAIL_PERCENT", "0"));

    static volatile double sink;

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
        server.setExecutor(Executors.newFixedThreadPool(50));

        server.createContext("/", ex -> {
            if (!ex.getRequestURI().getPath().equals("/")) {
                respond(ex, 404, "Not found\n");
                return;
            }
            if (FAIL_PERCENT > 0 && ThreadLocalRandom.current().nextInt(100) < FAIL_PERCENT) {
                log("ERROR", "Injected failure in version " + VERSION);
                respond(ex, 500, "Injected failure in " + VERSION + "\n");
                return;
            }
            try {
                burnCpu();
                long hits = Long.parseLong(redis("INCR", "hits"));
                respond(ex, 200, "Hello from java-redis-app " + VERSION + ", hits=" + hits + ", pod=" + POD + "\n");
            } catch (Exception e) {
                log("ERROR", "Redis operation failed on / : " + e);
                respond(ex, 500, "Redis error: " + e.getMessage() + "\n");
            }
        });

        server.createContext("/health", ex -> respond(ex, 200, "OK\n"));

        server.createContext("/count", ex -> {
            try {
                String v = redis("GET", "hits");
                respond(ex, 200, "hits=" + (v == null ? "0" : v) + "\n");
            } catch (Exception e) {
                log("ERROR", "Redis operation failed on /count : " + e);
                respond(ex, 500, "Redis error: " + e.getMessage() + "\n");
            }
        });

        server.createContext("/error", ex -> {
            try {
                throw new IllegalStateException("Simulated failure for lab");
            } catch (Exception e) {
                log("ERROR", "Unhandled exception in /error : " + e);
                respond(ex, 500, "Internal Server Error\n");
            }
        });

        server.createContext("/secret-check", ex -> {
            try {
                Path p = Path.of(PASSWORD_FILE);
                if (Files.exists(p)) {
                    String pw = Files.readString(p).trim();
                    log("INFO", "Redis password loaded from " + PASSWORD_FILE + " (" + pw.length() + " chars)");
                    respond(ex, 200, "Password file found, length=" + pw.length() + "\n");
                } else {
                    log("WARN", "Password file not found: " + PASSWORD_FILE);
                    respond(ex, 200, "Password file not found\n");
                }
            } catch (Exception e) {
                log("ERROR", "Cannot read password file: " + e);
                respond(ex, 500, "Cannot read password file\n");
            }
        });

        server.start();
        log("INFO", "java-redis-app started on :8080, redis=" + REDIS_HOST + ":" + REDIS_PORT);
    }

    // ---------- көмекші әдістер ----------

    static String env(String k, String d) {
        String v = System.getenv(k);
        return (v == null || v.isEmpty()) ? d : v;
    }

    static void log(String level, String msg) {
        System.out.println(Instant.now() + " " + level + " " + msg);
        System.out.flush();
    }

    static void respond(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    /** HPA тестінде CPU жүктемесі көрінуі үшін шағын есептеу. */
    static void burnCpu() {
        double x = 0;
        for (int i = 1; i <= WORK_ITER; i++) {
            x += Math.sqrt(i) * Math.sin(i);
        }
        sink = x;
    }

    // ---------- минималды Redis (RESP) клиенті ----------

    static String redis(String... args) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(REDIS_HOST, REDIS_PORT), TIMEOUT_MS);
            s.setSoTimeout(TIMEOUT_MS);
            OutputStream out = s.getOutputStream();
            BufferedInputStream in = new BufferedInputStream(s.getInputStream());
            if (USE_AUTH) {
                String pw = Files.readString(Path.of(PASSWORD_FILE)).trim();
                send(out, "AUTH", pw);
                readReply(in);
            }
            send(out, args);
            return readReply(in);
        }
    }

    static void send(OutputStream out, String... args) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(("*" + args.length + "\r\n").getBytes(StandardCharsets.UTF_8));
        for (String a : args) {
            byte[] b = a.getBytes(StandardCharsets.UTF_8);
            buf.write(("$" + b.length + "\r\n").getBytes(StandardCharsets.UTF_8));
            buf.write(b);
            buf.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        out.write(buf.toByteArray());
        out.flush();
    }

    static String readLine(BufferedInputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
        }
        if (c == -1 && sb.length() == 0) throw new IOException("Connection closed by Redis");
        return sb.toString();
    }

    static String readReply(BufferedInputStream in) throws IOException {
        String line = readLine(in);
        char type = line.charAt(0);
        String rest = line.substring(1);
        switch (type) {
            case '+':
            case ':':
                return rest;
            case '-':
                throw new IOException("Redis error: " + rest);
            case '$': {
                int len = Integer.parseInt(rest);
                if (len < 0) return null;
                byte[] data = in.readNBytes(len);
                in.readNBytes(2); // \r\n
                return new String(data, StandardCharsets.UTF_8);
            }
            default:
                throw new IOException("Unexpected Redis reply: " + line);
        }
    }
}