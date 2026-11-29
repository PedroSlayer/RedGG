package com.rednetwork.gg.centralcart;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rednetwork.gg.config.GGConfig;
import com.rednetwork.gg.manager.GGWaveManager;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class CentralCartClient {

    private final Object plugin;
    private final ProxyServer proxy;
    private final Logger logger;
    private final GGWaveManager waveManager;
    private final Path seenOrdersFile;
    private final HttpClient httpClient;

    private final Set<String> seenOrders = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean initialSyncDone = new AtomicBoolean(false);

    private ScheduledTask pollTask;
    private HttpServer webhookServer;
    private GGConfig config;

    public CentralCartClient(
        Object plugin,
        ProxyServer proxy,
        Logger logger,
        Path dataDirectory,
        GGWaveManager waveManager,
        GGConfig config
    ) {
        this.plugin = plugin;
        this.proxy = proxy;
        this.logger = logger;
        this.waveManager = waveManager;
        this.seenOrdersFile = dataDirectory.resolve("seen_orders.txt");
        this.config = config;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .build();
        loadSeenOrders();
    }

    public void start() {
        stop();

        if (config.centralcart.pollingEnabled) {
            if (config.centralcart.apiKey == null
                || config.centralcart.apiKey.isBlank()
                || config.centralcart.apiKey.contains("COLOQUE_SUA_CHAVE")) {
                logger.warn("CentralCart polling habilitado, mas apiKey ainda nao foi configurada em config.json!");
            } else {
                long interval = Math.max(5, config.centralcart.pollIntervalSeconds);
                this.pollTask = proxy.getScheduler()
                    .buildTask(plugin, this::pollOrders)
                    .repeat(interval, TimeUnit.SECONDS)
                    .schedule();
                logger.info("CentralCart API polling ativo (intervalo: {}s).", interval);
            }
        }

        if (config.webhook.enabled) {
            startWebhookServer();
        }
    }

    public void reload(GGConfig newConfig) {
        this.config = newConfig;
        start();
    }

    public void stop() {
        if (pollTask != null) {
            pollTask.cancel();
            pollTask = null;
        }
        if (webhookServer != null) {
            webhookServer.stop(0);
            webhookServer = null;
        }
    }

    private void startWebhookServer() {
        try {
            InetSocketAddress addr = new InetSocketAddress(config.webhook.host, config.webhook.port);
            this.webhookServer = HttpServer.create(addr, 0);
            String path = config.webhook.path.startsWith("/") ? config.webhook.path : "/" + config.webhook.path;
            this.webhookServer.createContext(path, this::handleWebhook);
            this.webhookServer.setExecutor(Executors.newFixedThreadPool(2));
            this.webhookServer.start();
            logger.info("CentralCart Webhook HTTP ouvindo em http://{}:{}{}",
                config.webhook.host, config.webhook.port, path);
        } catch (IOException e) {
            logger.error("Erro ao iniciar servidor Webhook do RedGG na porta {}: {}",
                config.webhook.port, e.getMessage());
        }
    }

    private void handleWebhook(HttpExchange exchange) throws IOException {
        try {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendResponse(exchange, 405, "{\"error\":\"Method Not Allowed\"}");
                return;
            }

            if (config.webhook.secret != null && !config.webhook.secret.isBlank()) {
                String headerSecret = exchange.getRequestHeaders().getFirst("X-Webhook-Secret");
                String query = exchange.getRequestURI().getQuery();
                boolean headerMatch = config.webhook.secret.equals(headerSecret);
                boolean queryMatch = query != null && query.contains("secret=" + config.webhook.secret);
                if (!headerMatch && !queryMatch) {
                    sendResponse(exchange, 401, "{\"error\":\"Unauthorized\"}");
                    return;
                }
            }

            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            // Responde 200 rapido para evitar timeout na CentralCart
            sendResponse(exchange, 200, "{\"ok\":true}");

            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            String event = getString(root, "event");
            if (!"ORDER_APPROVED".equalsIgnoreCase(event)) {
                return;
            }

            JsonObject data = root.has("data") && root.get("data").isJsonObject()
                ? root.getAsJsonObject("data")
                : root;

            String eventId = getString(root, "id");
            String orderId = firstNonBlank(getString(data, "internal_id"), getString(data, "external_id"), eventId);
            if (orderId != null && !markOrderSeen(orderId)) {
                return;
            }

            String playerName = getString(data, "client_identifier");
            if (playerName == null || playerName.isBlank()) {
                return;
            }

            String productName = extractFirstPackageName(data);
            waveManager.triggerPurchase(playerName.trim(), productName);
        } catch (Exception e) {
            logger.warn("Erro ao processar webhook da CentralCart: {}", e.getMessage());
            try {
                sendResponse(exchange, 400, "{\"error\":\"Bad Request\"}");
            } catch (IOException ignored) {
            }
        }
    }

    private void sendResponse(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private void pollOrders() {
        try {
            String url = config.centralcart.apiUrl + "?page_size=20";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + config.centralcart.apiKey)
                .header("Accept", "application/json")
                .header("User-Agent", "RedGG/1.0")
                .timeout(Duration.ofSeconds(8))
                .GET()
                .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                logger.warn("CentralCart API retornou HTTP {}: {}", response.statusCode(), response.body());
                return;
            }

            JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
            JsonArray orders = root.has("data") && root.get("data").isJsonArray()
                ? root.getAsJsonArray("data")
                : null;
            if (orders == null) {
                return;
            }

            boolean firstSync = initialSyncDone.compareAndSet(false, true) && seenOrders.isEmpty();

            for (JsonElement elem : orders) {
                if (!elem.isJsonObject()) {
                    continue;
                }
                JsonObject order = elem.getAsJsonObject();
                String status = getString(order, "status");
                if (!"APPROVED".equalsIgnoreCase(status)) {
                    continue;
                }
                String orderId = firstNonBlank(getString(order, "internal_id"), getString(order, "external_id"));
                if (orderId == null || !markOrderSeen(orderId)) {
                    continue;
                }
                if (firstSync) {
                    // Na primeira sincronizacao sem historico local, apenas registra pedidos antigos sem dar spam
                    continue;
                }

                String playerName = getString(order, "client_identifier");
                if (playerName != null && !playerName.isBlank()) {
                    String productName = extractFirstPackageName(order);
                    waveManager.triggerPurchase(playerName.trim(), productName);
                }
            }
        } catch (Exception e) {
            logger.warn("Falha no polling da CentralCart API: {}", e.getMessage());
        }
    }

    private String extractFirstPackageName(JsonObject data) {
        if (data.has("packages") && data.get("packages").isJsonArray()) {
            JsonArray pkgs = data.getAsJsonArray("packages");
            if (!pkgs.isEmpty() && pkgs.get(0).isJsonObject()) {
                String name = getString(pkgs.get(0).getAsJsonObject(), "name");
                if (name != null && !name.isBlank()) {
                    return name;
                }
            }
        }
        return "um produto";
    }

    private String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        return obj.get(key).getAsString();
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private void loadSeenOrders() {
        try {
            Files.createDirectories(seenOrdersFile.getParent());
            if (Files.exists(seenOrdersFile)) {
                seenOrders.addAll(Files.readAllLines(seenOrdersFile, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            logger.warn("Nao foi possivel carregar seen_orders.txt.", e);
        }
    }

    private synchronized boolean markOrderSeen(String orderId) {
        if (!seenOrders.add(orderId)) {
            return false;
        }
        try {
            Files.writeString(
                seenOrdersFile,
                orderId + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
            );
        } catch (IOException e) {
            logger.warn("Nao foi possivel registrar pedido {} em seen_orders.txt.", orderId);
        }
        return true;
    }
}
