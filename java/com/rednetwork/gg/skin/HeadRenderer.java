package com.rednetwork.gg.skin;

import org.slf4j.Logger;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class HeadRenderer {

    private static final long CACHE_TTL_MS = 5 * 60 * 1000L;

    // Fallback 8x8 Steve face (RGB) caso as APIs de skin estejam indisponiveis
    private static final String[][] STEVE_FALLBACK = {
        {"#2F200D", "#2F200D", "#2F200D", "#2F200D", "#2F200D", "#2F200D", "#2F200D", "#2F200D"},
        {"#2F200D", "#2F200D", "#2F200D", "#2F200D", "#2F200D", "#2F200D", "#2F200D", "#2F200D"},
        {"#2F200D", "#B88C6B", "#B88C6B", "#B88C6B", "#B88C6B", "#B88C6B", "#B88C6B", "#2F200D"},
        {"#B88C6B", "#B88C6B", "#B88C6B", "#B88C6B", "#B88C6B", "#B88C6B", "#B88C6B", "#B88C6B"},
        {"#B88C6B", "#FFFFFF", "#494696", "#B88C6B", "#B88C6B", "#494696", "#FFFFFF", "#B88C6B"},
        {"#B88C6B", "#B88C6B", "#B88C6B", "#966B4F", "#966B4F", "#B88C6B", "#B88C6B", "#B88C6B"},
        {"#B88C6B", "#B88C6B", "#523523", "#6B4733", "#6B4733", "#523523", "#B88C6B", "#B88C6B"},
        {"#B88C6B", "#B88C6B", "#523523", "#523523", "#523523", "#523523", "#B88C6B", "#B88C6B"}
    };

    private record CachedHead(String[][] colors, long fetchedAt) {}

    private final Logger logger;
    private final HttpClient httpClient;
    private final Map<String, CachedHead> cache = new ConcurrentHashMap<>();

    public HeadRenderer(Logger logger) {
        this.logger = logger;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    }

    public CompletableFuture<List<String>> renderHeadRowsAsync(String playerName, String pixelChar) {
        return CompletableFuture.supplyAsync(() -> {
            String[][] grid = getColorGrid(playerName);
            List<String> rows = new ArrayList<>(8);
            for (int y = 0; y < 8; y++) {
                StringBuilder sb = new StringBuilder(128);
                for (int x = 0; x < 8; x++) {
                    sb.append('<').append(grid[y][x]).append('>').append(pixelChar).append("</").append(grid[y][x]).append('>');
                }
                rows.add(sb.toString());
            }
            return rows;
        });
    }

    private String[][] getColorGrid(String playerName) {
        String key = playerName.toLowerCase(Locale.ROOT);
        CachedHead cached = cache.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && (now - cached.fetchedAt()) < CACHE_TTL_MS) {
            return cached.colors();
        }

        String encoded = URLEncoder.encode(playerName, StandardCharsets.UTF_8);
        String[] urls = {
            "https://mc-heads.net/avatar/" + encoded + "/8",
            "https://minotar.net/helm/" + encoded + "/8.png"
        };

        for (String url : urls) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "RedGG/1.0")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
                HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (resp.statusCode() == 200 && resp.body() != null && resp.body().length > 0) {
                    BufferedImage img = ImageIO.read(new ByteArrayInputStream(resp.body()));
                    if (img != null) {
                        String[][] grid = imageTo8x8(img);
                        cache.put(key, new CachedHead(grid, now));
                        return grid;
                    }
                }
            } catch (Exception e) {
                logger.debug("Falha ao buscar avatar em {}: {}", url, e.getMessage());
            }
        }

        return STEVE_FALLBACK;
    }

    private String[][] imageTo8x8(BufferedImage source) {
        BufferedImage img = source;
        if (source.getWidth() != 8 || source.getHeight() != 8) {
            BufferedImage scaled = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = scaled.createGraphics();
            g.drawImage(source.getScaledInstance(8, 8, Image.SCALE_SMOOTH), 0, 0, null);
            g.dispose();
            img = scaled;
        }

        String[][] grid = new String[8][8];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int argb = img.getRGB(x, y);
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                int b = argb & 0xFF;
                grid[y][x] = String.format("#%02X%02X%02X", r, g, b);
            }
        }
        return grid;
    }
}
