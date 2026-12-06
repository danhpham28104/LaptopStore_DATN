package com.laptopstore.laptopstore.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * [DEMO-3] Máy chủ FastAPI giả lập (JDK HttpServer) dùng trong kiểm thử tích hợp Spring Boot.
 * Ghi lại mọi request để kiểm tra Spring gửi gì sang RAG; phản hồi có thể cấu hình theo từng test.
 */
public final class FakeRagServer {

    public record Recorded(String method, String path, String body) {}

    public static final class Reply {
        public final int status;
        public final String body;
        public final long delayMs;
        public Reply(int status, String body) { this(status, body, 0); }
        public Reply(int status, String body, long delayMs) {
            this.status = status; this.body = body; this.delayMs = delayMs;
        }
    }

    private static FakeRagServer instance;

    private final HttpServer server;
    public final List<Recorded> requests = new CopyOnWriteArrayList<>();
    public volatile Function<String, Reply> chatHandler = body -> new Reply(200, emptyChat());
    public volatile Function<String, Reply> reconcileHandler = body -> new Reply(200, "{\"success\":true}");
    public volatile Function<String, Reply> vectorIndexHandler = body -> new Reply(200, "{\"count\":0,\"items\":[],\"invalidVectorIds\":[]}");
    public volatile int deleteStatus = 200;

    private FakeRagServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
        server.start();
    }

    public static synchronized FakeRagServer get() {
        if (instance == null) {
            try {
                instance = new FakeRagServer();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return instance;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        requests.clear();
        chatHandler = body -> new Reply(200, emptyChat());
        reconcileHandler = body -> new Reply(200, "{\"success\":true}");
        vectorIndexHandler = body -> new Reply(200, "{\"count\":0,\"items\":[],\"invalidVectorIds\":[]}");
        deleteStatus = 200;
    }

    public List<Recorded> calls(String method, String pathPrefix) {
        return requests.stream().filter(r -> r.method().equals(method) && r.path().startsWith(pathPrefix)).toList();
    }

    public static String emptyChat() {
        return "{\"answer\":\"ok\",\"confidenceScore\":0.5,\"citations\":[],\"missingInformation\":[],\"recommendedProducts\":[]}";
    }

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new Recorded(method, path, body));

        Reply reply;
        if (method.equals("POST") && path.equals("/api/chat")) {
            reply = chatHandler.apply(body);
        } else if (method.equals("POST") && path.equals("/api/sync-product/reconcile")) {
            reply = reconcileHandler.apply(body);
        } else if (method.equals("GET") && path.equals("/api/vector-index")) {
            reply = vectorIndexHandler.apply(body);
        } else if (method.equals("DELETE") && path.startsWith("/api/sync-product/")) {
            reply = new Reply(deleteStatus, "{\"success\":" + (deleteStatus == 200) + ",\"message\":\"x\"}");
        } else if (method.equals("POST") && path.equals("/api/sync-product")) {
            reply = new Reply(200, "{\"success\":true,\"message\":\"ok\"}");
        } else {
            reply = new Reply(404, "{\"error\":\"not found\"}");
        }
        if (reply.delayMs > 0) {
            try { Thread.sleep(reply.delayMs); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
        byte[] out = reply.body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(reply.status, out.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(out);
        }
    }
}
