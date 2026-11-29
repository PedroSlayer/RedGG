package com.rednetwork.gg.paper;

import com.rednetwork.gg.config.GGConfig;
import com.rednetwork.gg.skin.HeadRenderer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class RedGGPaperPlugin extends JavaPlugin implements PluginMessageListener, CommandExecutor, TabCompleter {

    public static final String CHANNEL = "redgg:main";
    private static final List<String> SUBCOMMANDS = List.of("test", "trigger", "reload", "credits", "info");
    private static final Map<String, Integer> CREDITS_CACHE = new ConcurrentHashMap<>();
    private static volatile RedGGPaperPlugin instance;

    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private GGConfig config;
    private HeadRenderer headRenderer;

    public static int getCredits(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return 0;
        }
        return CREDITS_CACHE.getOrDefault(playerName.toLowerCase(Locale.ROOT), 0);
    }

    public static void requestCreditsSync(Player player) {
        RedGGPaperPlugin plugin = instance;
        if (plugin != null && player != null && player.isOnline()) {
            plugin.sendToProxy(player, "SYNC_CREDITS", player.getName());
        }
    }

    @Override
    public void onEnable() {
        instance = this;
        this.config = GGConfig.load(getDataFolder().toPath(), getSLF4JLogger());
        this.headRenderer = new HeadRenderer(getSLF4JLogger());

        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);

        PluginCommand cmd = getCommand("redgg");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }

        getSLF4JLogger().info("RedGG (Paper Bridge) ativo! Conectado ao proxy via canal '{}'.", CHANNEL);
    }

    @Override
    public void onDisable() {
        instance = null;
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, CHANNEL);
        getServer().getMessenger().unregisterIncomingPluginChannel(this, CHANNEL, this);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CHANNEL.equals(channel)) {
            return;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            String action = in.readUTF();
            if ("GG_REWARD".equals(action)) {
                String playerName = in.readUTF();
                int credits = in.readInt();
                int total = in.readInt();
                CREDITS_CACHE.put(playerName.toLowerCase(Locale.ROOT), total);
                executeLocalRewardCommands(playerName, credits, total);
            } else if ("CREDITS_SYNC".equals(action)) {
                String playerName = in.readUTF();
                int total = in.readInt();
                CREDITS_CACHE.put(playerName.toLowerCase(Locale.ROOT), total);
            }
        } catch (IOException e) {
            getSLF4JLogger().warn("Erro ao processar mensagem do Velocity em {}: {}", CHANNEL, e.getMessage());
        }
    }

    private void executeLocalRewardCommands(String playerName, int credits, int total) {
        GGConfig cfg = this.config;
        if (cfg == null || cfg.gg == null || cfg.gg.rewardCommands == null || cfg.gg.rewardCommands.isEmpty()) {
            return;
        }
        Bukkit.getScheduler().runTask(this, () -> {
            for (String template : cfg.gg.rewardCommands) {
                if (template == null || template.isBlank()) {
                    continue;
                }
                String cmd = template
                    .replace("{player}", playerName)
                    .replace("{credits}", String.valueOf(credits))
                    .replace("{total}", String.valueOf(total));
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
            }
        });
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("credits")) {
            String target = args.length > 1
                ? args[1]
                : (sender instanceof Player p ? p.getName() : null);
            if (target == null) {
                sender.sendMessage(miniMessage.deserialize("<#FCD04F>Use:</#FCD04F> <#FFFFFF>/redgg credits <jogador></#FFFFFF>"));
                return true;
            }
            if (sender instanceof Player p) {
                sendToProxy(p, "CREDITS", p.getName(), target);
            } else {
                sender.sendMessage(miniMessage.deserialize("<#F9772B>Use '/redgg credits " + target + "' no console do Velocity ou dentro do jogo.</#F9772B>"));
            }
            return true;
        }

        if (!isAdmin(sender)) {
            sender.sendMessage(miniMessage.deserialize("<#E22C27>Você não tem permissão para usar este comando.</#E22C27>"));
            return true;
        }

        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "test", "trigger" -> {
                String buyer = args.length > 1
                    ? args[1]
                    : (sender instanceof Player p ? p.getName() : "PedroSlayer");
                String product = args.length > 2
                    ? String.join(" ", Arrays.copyOfRange(args, 2, args.length))
                    : "um produto";

                Player carrier = findCarrier(sender);
                if (carrier != null) {
                    sendToProxy(carrier, "TRIGGER", buyer, product);
                } else {
                    broadcastLocalFallback(buyer, product);
                }
            }
            case "reload" -> {
                this.config = GGConfig.load(getDataFolder().toPath(), getSLF4JLogger());
                Player carrier = findCarrier(sender);
                if (carrier != null) {
                    String requester = sender instanceof Player p ? p.getName() : "";
                    sendToProxy(carrier, "RELOAD", requester);
                } else {
                    sender.sendMessage(miniMessage.deserialize("<#2DCA70>Configuração local do RedGG recarregada!</#2DCA70>"));
                }
            }
            case "info" -> {
                if (sender instanceof Player p) {
                    sendToProxy(p, "INFO", p.getName());
                } else {
                    sender.sendMessage(miniMessage.deserialize("<#FCD04F><bold>RedGG — Paper Bridge</bold></#FCD04F>"));
                    sender.sendMessage(miniMessage.deserialize(" <#CCD1D7>Canal Velocity:</#CCD1D7> <#2DCA70>" + CHANNEL + "</#2DCA70>"));
                    sender.sendMessage(miniMessage.deserialize(" <#828A92>Para ver o status da CentralCart, use /redgg info no jogo ou no console do Velocity.</#828A92>"));
                }
            }
            default -> sendHelp(sender);
        }
        return true;
    }

    private void broadcastLocalFallback(String buyerName, String productName) {
        GGConfig cfg = this.config;
        String safeProduct = (productName == null || productName.isBlank()) ? "um produto" : productName;
        headRenderer.renderHeadRowsAsync(buyerName, cfg.card.pixelChar).thenAccept(headRows -> {
            List<Component> lines = new ArrayList<>(10);
            lines.add(Component.empty());
            List<String> right = cfg.card.rightLines;
            for (int i = 0; i < 8; i++) {
                String rightRaw = (i < right.size()) ? right.get(i) : "";
                String formattedRight = rightRaw
                    .replace("{player}", buyerName)
                    .replace("{product}", safeProduct)
                    .replace("{prefix}", cfg.card.playerPrefix == null ? "" : cfg.card.playerPrefix)
                    .replace("{credits}", String.valueOf(cfg.gg.rewardCredits))
                    .replace("{store_url}", cfg.card.storeUrl)
                    .replace("{store_display}", cfg.card.storeDisplay)
                    .replace("{coupon}", cfg.card.couponCode)
                    .replace("{discount}", cfg.card.discountPercent);
                lines.add(miniMessage.deserialize(headRows.get(i) + formattedRight));
            }
            lines.add(Component.empty());

            Bukkit.getScheduler().runTask(this, () -> {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    for (Component line : lines) {
                        p.sendMessage(line);
                    }
                }
                getSLF4JLogger().info("Card RedGG (fallback local) enviado para {} jogadores (compra de {}).",
                    Bukkit.getOnlinePlayers().size(), buyerName);
            });
        });
    }

    private Player findCarrier(CommandSender sender) {
        if (sender instanceof Player p) {
            return p;
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            return online;
        }
        return null;
    }

    private void sendToProxy(Player carrier, String... fields) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(baos)) {
            for (String field : fields) {
                out.writeUTF(field == null ? "" : field);
            }
            carrier.sendPluginMessage(this, CHANNEL, baos.toByteArray());
        } catch (IOException e) {
            getSLF4JLogger().warn("Falha ao enviar mensagem ao Velocity via {}: {}", CHANNEL, e.getMessage());
        }
    }

    private boolean isAdmin(CommandSender sender) {
        return sender.isOp() || sender.hasPermission("redgg.admin");
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(miniMessage.deserialize(""));
        sender.sendMessage(miniMessage.deserialize("<#FCD04F><bold>Comandos do RedGG</bold></#FCD04F>"));
        sender.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg test [jogador] [produto]</#FFFFFF> <#828A92>- Simula uma compra e exibe o card em todos os servidores</#828A92>"));
        sender.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg trigger <jogador> [produto]</#FFFFFF> <#828A92>- Dispara o card (usável também pela CentralCart)</#828A92>"));
        sender.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg credits [jogador]</#FFFFFF> <#828A92>- Consulta créditos acumulados no ɢɢ</#828A92>"));
        sender.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg reload</#FFFFFF> <#828A92>- Recarrega config.json no lobby e no Velocity</#828A92>"));
        sender.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg info</#FFFFFF> <#828A92>- Status da integração CentralCart</#828A92>"));
        sender.sendMessage(miniMessage.deserialize(""));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        boolean admin = isAdmin(sender);
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> pool = admin ? SUBCOMMANDS : List.of("credits");
            return filter(pool, prefix);
        }
        if (args.length == 2) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("test") || sub.equals("trigger") || sub.equals("credits")) {
                List<String> names = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) {
                    names.add(p.getName());
                }
                return filter(names, args[1].toLowerCase(Locale.ROOT));
            }
        }
        return Collections.emptyList();
    }

    private List<String> filter(List<String> options, String prefix) {
        List<String> matches = new ArrayList<>();
        for (String opt : options) {
            if (opt.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                matches.add(opt);
            }
        }
        return matches;
    }
}
