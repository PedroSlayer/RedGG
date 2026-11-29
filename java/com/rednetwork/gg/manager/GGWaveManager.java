package com.rednetwork.gg.manager;

import com.rednetwork.gg.config.GGConfig;
import com.rednetwork.gg.skin.HeadRenderer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.slf4j.Logger;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class GGWaveManager {

    private static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.from("redgg:main");

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path creditsFile;
    private final HeadRenderer headRenderer;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();

    private final Properties creditsStore = new Properties();
    private final Set<UUID> rewardedCurrentWave = ConcurrentHashMap.newKeySet();
    private final AtomicLong waveExpiresAt = new AtomicLong(0L);
    private volatile GGConfig config;

    public GGWaveManager(ProxyServer proxy, Logger logger, Path dataDirectory, GGConfig config) {
        this.proxy = proxy;
        this.logger = logger;
        this.creditsFile = dataDirectory.resolve("credits.properties");
        this.headRenderer = new HeadRenderer(logger);
        this.config = config;
        loadCredits();
    }

    public void updateConfig(GGConfig newConfig) {
        this.config = newConfig;
    }

    private synchronized void loadCredits() {
        try {
            Files.createDirectories(creditsFile.getParent());
            if (Files.exists(creditsFile)) {
                try (InputStream in = Files.newInputStream(creditsFile)) {
                    creditsStore.load(in);
                }
            }
        } catch (IOException e) {
            logger.warn("Nao foi possivel carregar credits.properties.", e);
        }
    }

    private synchronized void saveCredits() {
        try (OutputStream out = Files.newOutputStream(creditsFile)) {
            creditsStore.store(out, "Creditos acumulados no RedGG");
        } catch (IOException e) {
            logger.warn("Nao foi possivel salvar credits.properties.", e);
        }
    }

    public synchronized int addCredits(String playerName, int amount) {
        String key = playerName.toLowerCase(Locale.ROOT);
        int current = getCredits(playerName);
        int updated = current + amount;
        creditsStore.setProperty(key, String.valueOf(updated));
        saveCredits();
        return updated;
    }

    public synchronized int getCredits(String playerName) {
        String raw = creditsStore.getProperty(playerName.toLowerCase(Locale.ROOT), "0");
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public boolean isWaveActive() {
        return System.currentTimeMillis() < waveExpiresAt.get();
    }

    public void triggerPurchase(String buyerName, String productName) {
        GGConfig cfg = this.config;
        String safeProduct = (productName == null || productName.isBlank()) ? "um produto" : productName;

        // Inicia nova janela de GG
        rewardedCurrentWave.clear();
        long durationMs = Math.max(5, cfg.gg.durationSeconds) * 1000L;
        waveExpiresAt.set(System.currentTimeMillis() + durationMs);

        headRenderer.renderHeadRowsAsync(buyerName, cfg.card.pixelChar).thenAccept(headRows -> {
            List<Component> lines = new ArrayList<>(10);
            lines.add(Component.empty());

            List<String> right = cfg.card.rightLines;
            for (int i = 0; i < 8; i++) {
                String rightRaw = (i < right.size()) ? right.get(i) : "";
                String formattedRight = applyPlaceholders(rightRaw, buyerName, safeProduct, cfg);
                String combined = headRows.get(i) + formattedRight;
                lines.add(miniMessage.deserialize(combined));
            }
            lines.add(Component.empty());

            for (Player player : proxy.getAllPlayers()) {
                for (Component line : lines) {
                    player.sendMessage(line);
                }
            }
            logger.info("Card RedGG enviado para {} jogadores (compra de {}, produto: {}).",
                proxy.getAllPlayers().size(), buyerName, safeProduct);
        });
    }

    public void handleChat(Player player, String rawMessage) {
        if (!isWaveActive() || rawMessage == null) {
            return;
        }
        String trimmed = rawMessage.trim().toLowerCase(Locale.ROOT);
        if (!matchesKeyword(trimmed)) {
            return;
        }
        if (!rewardedCurrentWave.add(player.getUniqueId())) {
            return;
        }

        GGConfig cfg = this.config;
        int gained = Math.max(1, cfg.gg.rewardCredits);
        int total = addCredits(player.getUsername(), gained);

        String feedback = cfg.gg.rewardMessage
            .replace("{player}", player.getUsername())
            .replace("{credits}", String.valueOf(gained))
            .replace("{total}", String.valueOf(total));
        player.sendMessage(miniMessage.deserialize(feedback));

        if (cfg.gg.rewardCommands != null) {
            for (String cmdTemplate : cfg.gg.rewardCommands) {
                if (cmdTemplate == null || cmdTemplate.isBlank()) {
                    continue;
                }
                String cmd = cmdTemplate
                    .replace("{player}", player.getUsername())
                    .replace("{credits}", String.valueOf(gained))
                    .replace("{total}", String.valueOf(total));
                proxy.getCommandManager().executeAsync(proxy.getConsoleCommandSource(), cmd);
            }
        }

        // Notifica o servidor Paper atual do jogador (ex: lobby-01/lobby-02) para executar rewardCommands locais se houver
        player.getCurrentServer().ifPresent(serverConn -> {
            try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
                 DataOutputStream out = new DataOutputStream(baos)) {
                out.writeUTF("GG_REWARD");
                out.writeUTF(player.getUsername());
                out.writeInt(gained);
                out.writeInt(total);
                serverConn.sendPluginMessage(CHANNEL, baos.toByteArray());
            } catch (IOException e) {
                logger.warn("Falha ao enviar GG_REWARD ao servidor backend: {}", e.getMessage());
            }
        });
    }

    private boolean matchesKeyword(String message) {
        List<String> keywords = config.gg.keywords;
        if (keywords == null || keywords.isEmpty()) {
            return message.equals("gg");
        }
        for (String kw : keywords) {
            if (message.equalsIgnoreCase(kw)) {
                return true;
            }
        }
        return false;
    }

    private String applyPlaceholders(String raw, String buyer, String product, GGConfig cfg) {
        return raw
            .replace("{player}", buyer)
            .replace("{product}", product)
            .replace("{prefix}", cfg.card.playerPrefix == null ? "" : cfg.card.playerPrefix)
            .replace("{credits}", String.valueOf(cfg.gg.rewardCredits))
            .replace("{store_url}", cfg.card.storeUrl)
            .replace("{store_display}", cfg.card.storeDisplay)
            .replace("{coupon}", cfg.card.couponCode)
            .replace("{discount}", cfg.card.discountPercent);
    }
}
