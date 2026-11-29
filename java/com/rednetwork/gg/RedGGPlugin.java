package com.rednetwork.gg;

import com.google.inject.Inject;
import com.rednetwork.gg.centralcart.CentralCartClient;
import com.rednetwork.gg.config.GGConfig;
import com.rednetwork.gg.manager.GGWaveManager;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

@Plugin(
    id = "redgg",
    name = "RedGG",
    version = "1.0.0",
    description = "Card global de compras da CentralCart com head 8x8 no chat e sistema de GG em toda a rede.",
    authors = {"Red Network"}
)
public class RedGGPlugin {

    public static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.from("redgg:main");
    private static final List<String> SUBCOMMANDS = List.of("test", "trigger", "reload", "credits", "info");

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();

    private GGConfig config;
    private GGWaveManager waveManager;
    private CentralCartClient centralCartClient;

    @Inject
    public RedGGPlugin(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        this.config = GGConfig.load(dataDirectory, logger);
        this.waveManager = new GGWaveManager(proxy, logger, dataDirectory, config);
        this.centralCartClient = new CentralCartClient(this, proxy, logger, dataDirectory, waveManager, config);
        this.centralCartClient.start();

        proxy.getChannelRegistrar().register(CHANNEL);

        CommandManager commandManager = proxy.getCommandManager();
        // Usa 'vredgg' no proxy para nao colidir com /redgg e /rgg do RedGG Paper nos lobbies
        CommandMeta meta = commandManager.metaBuilder("vredgg")
            .plugin(this)
            .build();
        commandManager.register(meta, new RedGGCommand());

        logger.info("RedGG ativo! Polling CentralCart: {} | Webhook: {} | Bridge: {}",
            config.centralcart.pollingEnabled, config.webhook.enabled, CHANNEL.getId());
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (centralCartClient != null) {
            centralCartClient.stop();
        }
    }

    @Subscribe
    public void onPlayerChat(PlayerChatEvent event) {
        // Apenas le a mensagem sem cancelar/alterar para preservar chat assinado do 1.19.1+
        waveManager.handleChat(event.getPlayer(), event.getMessage());
    }

    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        player.getCurrentServer().ifPresent(conn ->
            sendCreditsSync(conn, player.getUsername(), waveManager.getCredits(player.getUsername()))
        );
    }

    private void sendCreditsSync(ServerConnection conn, String playerName, int totalCredits) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(baos)) {
            out.writeUTF("CREDITS_SYNC");
            out.writeUTF(playerName);
            out.writeInt(totalCredits);
            conn.sendPluginMessage(CHANNEL, baos.toByteArray());
        } catch (IOException e) {
            logger.warn("Falha ao enviar CREDITS_SYNC em {}: {}", CHANNEL.getId(), e.getMessage());
        }
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!CHANNEL.equals(event.getIdentifier())) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (!(event.getSource() instanceof ServerConnection)) {
            return;
        }

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            String action = in.readUTF();
            switch (action) {
                case "TRIGGER" -> {
                    String buyer = in.readUTF();
                    String product = in.readUTF();
                    waveManager.triggerPurchase(buyer, product);
                }
                case "RELOAD" -> {
                    String requester = in.readUTF();
                    reloadAll();
                    if (!requester.isBlank()) {
                        proxy.getPlayer(requester).ifPresent(p ->
                            p.sendMessage(miniMessage.deserialize("<#2DCA70>Configuração do RedGG recarregada (lobby + Velocity)!</#2DCA70>")));
                    }
                }
                case "INFO" -> {
                    String requester = in.readUTF();
                    proxy.getPlayer(requester).ifPresent(this::sendInfo);
                }
                case "CREDITS" -> {
                    String requester = in.readUTF();
                    String target = in.readUTF();
                    proxy.getPlayer(requester).ifPresent(p -> sendCredits(p, target));
                }
                case "SYNC_CREDITS" -> {
                    String target = in.readUTF();
                    ServerConnection conn = (ServerConnection) event.getSource();
                    sendCreditsSync(conn, target, waveManager.getCredits(target));
                }
                default -> logger.warn("Ação desconhecida recebida em {}: {}", CHANNEL.getId(), action);
            }
        } catch (IOException e) {
            logger.warn("Erro ao ler mensagem bridge em {}: {}", CHANNEL.getId(), e.getMessage());
        }
    }

    private void reloadAll() {
        config = GGConfig.load(dataDirectory, logger);
        waveManager.updateConfig(config);
        centralCartClient.reload(config);
    }

    private void sendCredits(CommandSource source, String target) {
        int total = waveManager.getCredits(target);
        source.sendMessage(miniMessage.deserialize(
            "<#FC9D1A>▍</#FC9D1A> <#CCD1D7>Créditos de <#FFFFFF>" + target
            + "</#FFFFFF>:</#CCD1D7> <#F2F236><bold>" + total + "</bold></#F2F236>"
        ));
    }

    private void sendInfo(CommandSource source) {
        source.sendMessage(miniMessage.deserialize(""));
        source.sendMessage(miniMessage.deserialize("<#FCD04F><bold>RedGG — Status</bold></#FCD04F>"));
        source.sendMessage(miniMessage.deserialize(" <#CCD1D7>Polling CentralCart:</#CCD1D7> " + statusBadge(config.centralcart.pollingEnabled)));
        source.sendMessage(miniMessage.deserialize(" <#CCD1D7>Webhook HTTP:</#CCD1D7> " + statusBadge(config.webhook.enabled)
            + " <#828A92>(porta " + config.webhook.port + config.webhook.path + ")</#828A92>"));
        source.sendMessage(miniMessage.deserialize(" <#CCD1D7>Janela de ɢɢ ativa:</#CCD1D7> " + statusBadge(waveManager.isWaveActive())));
        source.sendMessage(miniMessage.deserialize(""));
    }

    private String statusBadge(boolean on) {
        return on ? "<#2DCA70>[ᴀᴛɪᴠᴏ]</#2DCA70>" : "<#F9772B>[ɪɴᴀᴛɪᴠᴏ]</#F9772B>";
    }

    private final class RedGGCommand implements SimpleCommand {
        @Override
        public void execute(Invocation invocation) {
            CommandSource source = invocation.source();
            String[] args = invocation.arguments();

            if (args.length > 0 && args[0].equalsIgnoreCase("credits")) {
                String target = args.length > 1
                    ? args[1]
                    : (source instanceof Player p ? p.getUsername() : null);
                if (target == null) {
                    source.sendMessage(miniMessage.deserialize("<#FCD04F>Use:</#FCD04F> <#FFFFFF>/redgg credits <jogador></#FFFFFF>"));
                    return;
                }
                sendCredits(source, target);
                return;
            }

            if (!hasPermission(invocation)) {
                source.sendMessage(miniMessage.deserialize("<#E22C27>Você não tem permissão para usar este comando.</#E22C27>"));
                return;
            }

            if (args.length == 0) {
                sendHelp(source);
                return;
            }

            String sub = args[0].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "test", "trigger" -> {
                    String buyer = args.length > 1
                        ? args[1]
                        : (source instanceof Player p ? p.getUsername() : "PedroSlayer");
                    String product = args.length > 2
                        ? String.join(" ", Arrays.copyOfRange(args, 2, args.length))
                        : "um produto";
                    waveManager.triggerPurchase(buyer, product);
                }
                case "reload" -> {
                    reloadAll();
                    source.sendMessage(miniMessage.deserialize("<#2DCA70>Configuração do RedGG recarregada!</#2DCA70>"));
                }
                case "info" -> sendInfo(source);
                default -> sendHelp(source);
            }
        }

        private void sendHelp(CommandSource source) {
            source.sendMessage(miniMessage.deserialize(""));
            source.sendMessage(miniMessage.deserialize("<#FCD04F><bold>Comandos do RedGG</bold></#FCD04F>"));
            source.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg test [jogador] [produto]</#FFFFFF> <#828A92>- Simula uma compra e exibe o card em todos os servidores</#828A92>"));
            source.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg trigger <jogador> [produto]</#FFFFFF> <#828A92>- Dispara o card (usável também pela CentralCart)</#828A92>"));
            source.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg credits [jogador]</#FFFFFF> <#828A92>- Consulta créditos acumulados no ɢɢ</#828A92>"));
            source.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg reload</#FFFFFF> <#828A92>- Recarrega config.json</#828A92>"));
            source.sendMessage(miniMessage.deserialize(" <#FFFFFF>/redgg info</#FFFFFF> <#828A92>- Status da integração CentralCart</#828A92>"));
            source.sendMessage(miniMessage.deserialize(""));
        }

        @Override
        public boolean hasPermission(Invocation invocation) {
            return invocation.source().hasPermission("redgg.admin")
                || !(invocation.source() instanceof Player);
        }

        @Override
        public List<String> suggest(Invocation invocation) {
            String[] args = invocation.arguments();
            boolean isAdmin = hasPermission(invocation);

            if (args.length <= 1) {
                String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
                List<String> pool = isAdmin ? SUBCOMMANDS : List.of("credits");
                return filter(pool, prefix);
            }

            if (args.length == 2) {
                String sub = args[0].toLowerCase(Locale.ROOT);
                if (sub.equals("test") || sub.equals("trigger") || sub.equals("credits")) {
                    List<String> names = proxy.getAllPlayers().stream().map(Player::getUsername).toList();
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
}
