package com.rednetwork.gg.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class GGConfig {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public CentralCartConfig centralcart = new CentralCartConfig();
    public WebhookConfig webhook = new WebhookConfig();
    public WaveConfig gg = new WaveConfig();
    public CardConfig card = new CardConfig();

    public static class CentralCartConfig {
        public boolean pollingEnabled = false;
        public String apiUrl = "https://api.centralcart.io/v1/app/order";
        public String apiKey = "cc_sk_COLOQUE_SUA_CHAVE_AQUI";
        public int pollIntervalSeconds = 15;
    }

    public static class WebhookConfig {
        public boolean enabled = false;
        public String host = "0.0.0.0";
        public int port = 8095;
        public String path = "/centralcart";
        public String secret = "";
    }

    public static class WaveConfig {
        public int durationSeconds = 30;
        public int rewardCredits = 1;
        public List<String> keywords = List.of("gg", "gg!", "ggs", "ggwp");
        public List<String> rewardCommands = List.of();
        public String rewardMessage = "<#2DCA70>Você mandou <#F2F236>ɢɢ</#F2F236> e ganhou <#FC9D1A>+{credits} crédito!</#FC9D1A> <#828A92>(Total: {total})</#828A92>";
    }

    public static class CardConfig {
        public String pixelChar = "█";
        public String storeUrl = "https://loja.redmc.club";
        public String storeDisplay = "loja.redmc.club";
        public String couponCode = "RED10";
        public String discountPercent = "10%";
        public String playerPrefix = "";
        public List<String> rightLines = List.of(
            "",
            "  {prefix}<#F2F236>{player}</#F2F236> <#CCD1D7>acaba de adquirir um produto!</#CCD1D7>",
            "",
            "  <#484F56>▪</#484F56> <#CCD1D7>Mande</#CCD1D7> <#F2F236>ɢɢ</#F2F236> <#CCD1D7>no chat e ganhe</#CCD1D7> <#FC9D1A>+{credits} crédito!</#FC9D1A>",
            "",
            "  <#CCD1D7>Adquira você também:</#CCD1D7> <#FC9D1A><click:open_url:'{store_url}'><hover:show_text:'<#2DCA70>Clique para abrir a loja!</#2DCA70>'>{store_display}</hover></click></#FC9D1A>",
            "  <#F2F228>Cupom <bold>{coupon}</bold> com {discount} de desconto!</#F2F228>",
            ""
        );
    }

    public static GGConfig load(Path dataDirectory, Logger logger) {
        Path file = dataDirectory.resolve("config.json");
        try {
            Files.createDirectories(dataDirectory);
            if (Files.notExists(file)) {
                GGConfig defaults = new GGConfig();
                save(file, defaults);
                return defaults;
            }
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                GGConfig loaded = GSON.fromJson(reader, GGConfig.class);
                if (loaded == null) {
                    loaded = new GGConfig();
                }
                if (loaded.centralcart == null) loaded.centralcart = new CentralCartConfig();
                if (loaded.webhook == null) loaded.webhook = new WebhookConfig();
                if (loaded.gg == null) loaded.gg = new WaveConfig();
                if (loaded.card == null) loaded.card = new CardConfig();
                return loaded;
            }
        } catch (Exception e) {
            logger.warn("Erro ao carregar config.json do RedGG, usando padrao.", e);
            return new GGConfig();
        }
    }

    public static void save(Path file, GGConfig config) throws IOException {
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            GSON.toJson(config, writer);
        }
    }
}
