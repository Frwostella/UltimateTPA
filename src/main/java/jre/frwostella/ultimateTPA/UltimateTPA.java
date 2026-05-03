package jre.frwostella.ultimateTPA;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

public final class UltimateTPA extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private FileConfiguration messages;
    private File dataFile;
    private FileConfiguration data;

    private final Map<UUID, Map<UUID, TeleportRequest>> pendingRequests = new HashMap<>();
    private final Map<UUID, ActiveTeleport> activeTeleports = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResourceIfMissing("messages.yml");

        loadMessages();
        loadData();

        registerCommand("tpa");
        registerCommand("tpahere");
        registerCommand("tpaccept");
        registerCommand("tpdeny");
        registerCommand("tpauto");
        registerCommand("tpasettings");
        registerCommand("tpareload");

        Bukkit.getPluginManager().registerEvents(this, this);

        getLogger().info("UltimateTPA enabled.");
    }

    @Override
    public void onDisable() {
        for (Map<UUID, TeleportRequest> map : pendingRequests.values()) {
            for (TeleportRequest request : map.values()) {
                if (request.timeoutTask != null) {
                    request.timeoutTask.cancel();
                }
            }
        }

        for (ActiveTeleport activeTeleport : activeTeleports.values()) {
            activeTeleport.task.cancel();
        }

        pendingRequests.clear();
        activeTeleports.clear();
        saveData();

        getLogger().info("UltimateTPA disabled.");
    }

    private void registerCommand(String name) {
        PluginCommand pluginCommand = getCommand(name);

        if (pluginCommand == null) {
            getLogger().warning("Missing command in plugin.yml: " + name);
            return;
        }

        pluginCommand.setExecutor(this);
        pluginCommand.setTabCompleter(this);
    }

    private void saveResourceIfMissing(String fileName) {
        File file = new File(getDataFolder(), fileName);

        if (!file.exists()) {
            saveResource(fileName, false);
        }
    }

    private void loadMessages() {
        File messagesFile = new File(getDataFolder(), "messages.yml");
        messages = YamlConfiguration.loadConfiguration(messagesFile);
    }

    private void loadData() {
        dataFile = new File(getDataFolder(), "data.yml");

        if (!dataFile.exists()) {
            try {
                getDataFolder().mkdirs();
                dataFile.createNewFile();
            } catch (IOException exception) {
                exception.printStackTrace();
            }
        }

        data = YamlConfiguration.loadConfiguration(dataFile);
    }

    private void saveData() {
        if (data == null || dataFile == null) return;

        try {
            data.save(dataFile);
        } catch (IOException exception) {
            exception.printStackTrace();
        }
    }

    private void reloadEverything() {
        reloadConfig();
        loadMessages();
        loadData();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String commandName = command.getName().toLowerCase(Locale.ROOT);

        if (commandName.equals("tpareload")) {
            if (!sender.hasPermission("ultimatetpa.reload")) {
                send(sender, "no-permission");
                return true;
            }

            reloadEverything();
            send(sender, "reload");
            return true;
        }

        if (!(sender instanceof Player player)) {
            send(sender, "only-players");
            return true;
        }

        switch (commandName) {
            case "tpa" -> {
                if (args.length < 1) {
                    send(player, "tpa-usage");
                    return true;
                }

                Player target = Bukkit.getPlayerExact(args[0]);

                if (target == null) {
                    send(player, "player-not-found", Map.of("player", args[0]));
                    return true;
                }

                handleRequestStart(player, target, RequestType.TPA);
                return true;
            }

            case "tpahere" -> {
                if (args.length < 1) {
                    send(player, "tpahere-usage");
                    return true;
                }

                Player target = Bukkit.getPlayerExact(args[0]);

                if (target == null) {
                    send(player, "player-not-found", Map.of("player", args[0]));
                    return true;
                }

                handleRequestStart(player, target, RequestType.TPAHERE);
                return true;
            }

            case "tpaccept" -> {
                acceptRequestCommand(player, args.length >= 1 ? args[0] : null);
                return true;
            }

            case "tpdeny" -> {
                denyRequestCommand(player, args.length >= 1 ? args[0] : null);
                return true;
            }

            case "tpauto" -> {
                boolean newValue = !getSetting(player.getUniqueId(), "tpauto", false);
                setSetting(player.getUniqueId(), "tpauto", newValue);

                send(player, newValue ? "tpauto-on" : "tpauto-off");
                playConfiguredSound(player, "button-click");
                return true;
            }

            case "tpasettings" -> {
                openSettingsGui(player);
                playConfiguredSound(player, "button-click");
                return true;
            }
        }

        return true;
    }

    private void handleRequestStart(Player sender, Player target, RequestType type) {
        if (sender.getUniqueId().equals(target.getUniqueId())) {
            send(sender, "self-request");
            return;
        }

        if (type == RequestType.TPA && !getSetting(target.getUniqueId(), "tpa-enabled", true)) {
            send(sender, "tpa-disabled");
            return;
        }

        if (type == RequestType.TPAHERE && !getSetting(target.getUniqueId(), "tpahere-enabled", true)) {
            send(sender, "tpahere-disabled");
            return;
        }

        Optional<TeleportRequest> existing = getRequest(target.getUniqueId(), sender.getUniqueId());

        if (existing.isPresent()) {
            send(sender, "already-requested", Map.of("target", target.getName()));
            return;
        }

        createTeleportRequest(sender, target, type);
    }

    private void createTeleportRequest(Player sender, Player target, RequestType type) {
        TeleportRequest request = new TeleportRequest(
                sender.getUniqueId(),
                target.getUniqueId(),
                sender.getName(),
                target.getName(),
                type
        );

        pendingRequests
                .computeIfAbsent(target.getUniqueId(), ignored -> new HashMap<>())
                .put(sender.getUniqueId(), request);

        int timeout = Math.max(1, getConfig().getInt("teleport.request-timeout-seconds", 60));
        request.timeoutTask = Bukkit.getScheduler().runTaskLater(this, () -> expireRequest(request), timeout * 20L);

        if (type == RequestType.TPA) {
            send(sender, "request-sent", Map.of("target", target.getName()));
            send(target, "request-received", Map.of("sender", sender.getName()));
        } else {
            send(sender, "tpahere-sent", Map.of("target", target.getName()));
            send(target, "tpahere-received", Map.of("sender", sender.getName()));
        }

        playConfiguredSound(sender, "request-sent");
        playConfiguredSound(target, "request-received");

        sendClickableAccept(target, request);

        if (getSetting(target.getUniqueId(), "tpauto", false)) {
            acceptRequest(request);
        }
    }

    private void expireRequest(TeleportRequest request) {
        Optional<TeleportRequest> existing = getRequest(request.targetId, request.senderId);

        if (existing.isEmpty()) return;

        removeRequest(request);

        Player sender = Bukkit.getPlayer(request.senderId);
        Player target = Bukkit.getPlayer(request.targetId);

        if (sender != null) {
            send(sender, "request-expired-sender", Map.of("target", request.targetName));
            playConfiguredSound(sender, "teleport-cancel");
        }

        if (target != null) {
            send(target, "request-expired-target", Map.of("sender", request.senderName));
            playConfiguredSound(target, "teleport-cancel");
        }
    }

    private void acceptRequestCommand(Player target, String senderName) {
        Optional<TeleportRequest> optionalRequest = findRequest(target.getUniqueId(), senderName);

        if (optionalRequest.isEmpty()) {
            send(target, "no-request");
            return;
        }

        acceptRequest(optionalRequest.get());
    }

    private void denyRequestCommand(Player target, String senderName) {
        Optional<TeleportRequest> optionalRequest = findRequest(target.getUniqueId(), senderName);

        if (optionalRequest.isEmpty()) {
            send(target, "no-request");
            return;
        }

        denyRequest(optionalRequest.get());
    }

    private void acceptRequest(TeleportRequest request) {
        Optional<TeleportRequest> existing = getRequest(request.targetId, request.senderId);

        if (existing.isEmpty()) return;

        removeRequest(request);

        Player sender = Bukkit.getPlayer(request.senderId);
        Player target = Bukkit.getPlayer(request.targetId);

        if (sender == null || target == null) return;

        send(sender, "accepted-sender", Map.of("target", target.getName()));
        send(target, "accepted-target", Map.of("sender", sender.getName()));

        playConfiguredSound(sender, "button-click");
        playConfiguredSound(target, "button-click");

        if (request.type == RequestType.TPA) {
            startTeleport(sender, target);
        } else {
            startTeleport(target, sender);
        }
    }

    private void denyRequest(TeleportRequest request) {
        Optional<TeleportRequest> existing = getRequest(request.targetId, request.senderId);

        if (existing.isEmpty()) return;

        removeRequest(request);

        Player sender = Bukkit.getPlayer(request.senderId);
        Player target = Bukkit.getPlayer(request.targetId);

        if (sender != null) {
            send(sender, "denied-sender", Map.of("target", request.targetName));
            playConfiguredSound(sender, "teleport-cancel");
        }

        if (target != null) {
            send(target, "denied-target", Map.of("sender", request.senderName));
            playConfiguredSound(target, "teleport-cancel");
        }
    }

    private Optional<TeleportRequest> getRequest(UUID targetId, UUID senderId) {
        Map<UUID, TeleportRequest> map = pendingRequests.get(targetId);

        if (map == null) return Optional.empty();

        return Optional.ofNullable(map.get(senderId));
    }

    private Optional<TeleportRequest> findRequest(UUID targetId, String senderName) {
        Map<UUID, TeleportRequest> map = pendingRequests.get(targetId);

        if (map == null || map.isEmpty()) return Optional.empty();

        if (senderName == null) {
            return map.values().stream().findFirst();
        }

        return map.values()
                .stream()
                .filter(request -> request.senderName.equalsIgnoreCase(senderName))
                .findFirst();
    }

    private void removeRequest(TeleportRequest request) {
        Map<UUID, TeleportRequest> map = pendingRequests.get(request.targetId);

        if (map == null) return;

        TeleportRequest removed = map.remove(request.senderId);

        if (removed != null && removed.timeoutTask != null) {
            removed.timeoutTask.cancel();
        }

        if (map.isEmpty()) {
            pendingRequests.remove(request.targetId);
        }
    }

    private void startTeleport(Player playerToTeleport, Player destinationPlayer) {
        UUID playerId = playerToTeleport.getUniqueId();

        ActiveTeleport oldTeleport = activeTeleports.remove(playerId);

        if (oldTeleport != null) {
            oldTeleport.task.cancel();
        }

        int delay = Math.max(0, getConfig().getInt("teleport.teleport-delay-seconds", 5));
        Location startLocation = playerToTeleport.getLocation().clone();

        BukkitRunnable runnable = new BukkitRunnable() {
            int seconds = delay;

            @Override
            public void run() {
                Player player = Bukkit.getPlayer(playerId);
                Player destination = Bukkit.getPlayer(destinationPlayer.getUniqueId());

                if (player == null || destination == null) {
                    activeTeleports.remove(playerId);
                    cancel();
                    return;
                }

                if (seconds <= 0) {
                    player.teleport(destination.getLocation());
                    playConfiguredSound(player, "teleport-complete");
                    actionBar(player, msg("teleporting"));
                    activeTeleports.remove(playerId);
                    cancel();
                    return;
                }

                actionBar(player, msg("countdown", Map.of("seconds", String.valueOf(seconds))));
                playConfiguredSound(player, "countdown-tick");
                seconds--;
            }
        };

        BukkitTask task = runnable.runTaskTimer(this, 0L, 20L);
        activeTeleports.put(playerId, new ActiveTeleport(playerId, destinationPlayer.getUniqueId(), startLocation, task));
    }

    private void cancelTeleport(Player player, String messageKey) {
        ActiveTeleport activeTeleport = activeTeleports.remove(player.getUniqueId());

        if (activeTeleport == null) return;

        activeTeleport.task.cancel();
        playConfiguredSound(player, "teleport-cancel");
        send(player, messageKey);
    }

    private void sendClickableAccept(Player target, TeleportRequest request) {
        String acceptText = msg("click-accept");
        String commandText = msg("accept-command-text", Map.of("sender", request.senderName));

        TextComponent acceptComponent = new TextComponent(acceptText);
        acceptComponent.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tpaccept " + request.senderName));

        TextComponent commandComponent = new TextComponent(commandText);

        target.spigot().sendMessage(acceptComponent, commandComponent);
    }

    private void openSettingsGui(Player player) {
        Inventory inventory = Bukkit.createInventory(
                new SettingsGuiHolder(),
                27,
                color(getConfig().getString("gui.settings-title", "&8UltimateTPA Settings"))
        );

        boolean tpaEnabled = getSetting(player.getUniqueId(), "tpa-enabled", true);
        boolean tpahereEnabled = getSetting(player.getUniqueId(), "tpahere-enabled", true);
        boolean tpautoEnabled = getSetting(player.getUniqueId(), "tpauto", false);

        inventory.setItem(11, createItem(
                tpaEnabled ? Material.LIME_DYE : Material.GRAY_DYE,
                "&aTPA Requests",
                List.of("&7Status: " + (tpaEnabled ? "&aEnabled" : "&cDisabled"), "&eClick to toggle")
        ));

        inventory.setItem(13, createItem(
                tpahereEnabled ? Material.LIME_DYE : Material.GRAY_DYE,
                "&bTPAHere Requests",
                List.of("&7Status: " + (tpahereEnabled ? "&aEnabled" : "&cDisabled"), "&eClick to toggle")
        ));

        inventory.setItem(15, createItem(
                tpautoEnabled ? Material.LIME_DYE : Material.GRAY_DYE,
                "&dTPAuto",
                List.of("&7Status: " + (tpautoEnabled ? "&aEnabled" : "&cDisabled"), "&eClick to toggle")
        ));

        player.openInventory(inventory);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory topInventory = event.getView().getTopInventory();
        InventoryHolder holder = topInventory.getHolder();

        if (!(holder instanceof SettingsGuiHolder)) {
            return;
        }

        event.setCancelled(true);

        if (event.getRawSlot() < 0 || event.getRawSlot() >= topInventory.getSize()) {
            return;
        }

        HumanEntity humanEntity = event.getWhoClicked();

        if (!(humanEntity instanceof Player player)) return;

        playConfiguredSound(player, "button-click");

        UUID playerId = player.getUniqueId();
        int slot = event.getRawSlot();

        if (slot == 11) {
            boolean newValue = !getSetting(playerId, "tpa-enabled", true);
            setSetting(playerId, "tpa-enabled", newValue);
            send(player, newValue ? "setting-tpa-on" : "setting-tpa-off");
            openSettingsGui(player);
        } else if (slot == 13) {
            boolean newValue = !getSetting(playerId, "tpahere-enabled", true);
            setSetting(playerId, "tpahere-enabled", newValue);
            send(player, newValue ? "setting-tpahere-on" : "setting-tpahere-off");
            openSettingsGui(player);
        } else if (slot == 15) {
            boolean newValue = !getSetting(playerId, "tpauto", false);
            setSetting(playerId, "tpauto", newValue);
            send(player, newValue ? "tpauto-on" : "tpauto-off");
            openSettingsGui(player);
        }
    }

    @EventHandler
    public void onPlayerMove(PlayerMoveEvent event) {
        if (!getConfig().getBoolean("teleport.cancel-on-move", true)) return;

        ActiveTeleport activeTeleport = activeTeleports.get(event.getPlayer().getUniqueId());

        if (activeTeleport == null) return;

        Location from = event.getFrom();
        Location to = event.getTo();

        if (to == null) return;

        if (!sameBlock(from, to)) {
            cancelTeleport(event.getPlayer(), "moved-cancel");
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();

        ActiveTeleport activeTeleport = activeTeleports.remove(playerId);

        if (activeTeleport != null) {
            activeTeleport.task.cancel();
        }

        Iterator<Map.Entry<UUID, Map<UUID, TeleportRequest>>> targetIterator = pendingRequests.entrySet().iterator();

        while (targetIterator.hasNext()) {
            Map.Entry<UUID, Map<UUID, TeleportRequest>> entry = targetIterator.next();
            Map<UUID, TeleportRequest> senderMap = entry.getValue();

            Iterator<Map.Entry<UUID, TeleportRequest>> senderIterator = senderMap.entrySet().iterator();

            while (senderIterator.hasNext()) {
                TeleportRequest request = senderIterator.next().getValue();

                if (request.senderId.equals(playerId) || request.targetId.equals(playerId)) {
                    if (request.timeoutTask != null) {
                        request.timeoutTask.cancel();
                    }

                    senderIterator.remove();
                }
            }

            if (senderMap.isEmpty()) {
                targetIterator.remove();
            }
        }

        Iterator<Map.Entry<UUID, ActiveTeleport>> activeIterator = activeTeleports.entrySet().iterator();

        while (activeIterator.hasNext()) {
            ActiveTeleport teleport = activeIterator.next().getValue();

            if (teleport.playerId.equals(playerId) || teleport.destinationId.equals(playerId)) {
                teleport.task.cancel();
                activeIterator.remove();
            }
        }
    }

    private boolean sameBlock(Location a, Location b) {
        return Objects.equals(a.getWorld(), b.getWorld())
                && a.getBlockX() == b.getBlockX()
                && a.getBlockY() == b.getBlockY()
                && a.getBlockZ() == b.getBlockZ();
    }

    private ItemStack createItem(Material material, String name, List<String> lore) {
        ItemStack itemStack = new ItemStack(material);
        ItemMeta meta = itemStack.getItemMeta();

        if (meta != null) {
            meta.setDisplayName(color(name));
            meta.setLore(lore.stream().map(this::color).collect(Collectors.toList()));
            itemStack.setItemMeta(meta);
        }

        return itemStack;
    }

    private boolean getSetting(UUID uuid, String setting, boolean defaultValue) {
        return data.getBoolean("players." + uuid + "." + setting, defaultValue);
    }

    private void setSetting(UUID uuid, String setting, boolean value) {
        data.set("players." + uuid + "." + setting, value);
        saveData();
    }

    private void send(CommandSender sender, String key) {
        sender.sendMessage(msg(key));
    }

    private void send(CommandSender sender, String key, Map<String, String> placeholders) {
        sender.sendMessage(msg(key, placeholders));
    }

    private String msg(String key) {
        return msg(key, Collections.emptyMap());
    }

    private String msg(String key, Map<String, String> placeholders) {
        String text = messages.getString("messages." + key, "&cMissing message: " + key);

        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            text = text.replace("{" + entry.getKey() + "}", entry.getValue());
        }

        return color(text);
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }

    private void actionBar(Player player, String message) {
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(message));
    }

    private void playConfiguredSound(Player player, String path) {
        if (!getConfig().getBoolean("sounds.enabled", true)) return;

        String rawSound = getConfig().getString("sounds." + path + ".sound", "");
        float volume = (float) getConfig().getDouble("sounds." + path + ".volume", 1.0);
        float pitch = (float) getConfig().getDouble("sounds." + path + ".pitch", 1.0);

        if (rawSound == null || rawSound.isBlank()) return;

        String sound = normalizeSoundName(rawSound);
        player.playSound(player.getLocation(), sound, volume, pitch);
    }

    private String normalizeSoundName(String rawSound) {
        String sound = rawSound.trim();

        return switch (sound.toUpperCase(Locale.ROOT)) {
            case "ENTITY_EXPERIENCE_ORB_PICKUP" -> "entity.experience_orb.pickup";
            case "ENTITY_ENDERMAN_TELEPORT" -> "entity.enderman.teleport";
            case "UI_BUTTON_CLICK" -> "ui.button.click";
            case "BLOCK_NOTE_BLOCK_BASS" -> "block.note_block.bass";
            case "BLOCK_NOTE_BLOCK_PLING" -> "block.note_block.pling";
            case "BLOCK_NOTE_BLOCK_ICE_CHIME", "BLOCK_NOTE_BLOCK_ICECHIME", "BLOCK_NOTE_BLOCK_CHIME" -> "block.note_block.chime";
            default -> sound.toLowerCase(Locale.ROOT);
        };
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String commandName = command.getName().toLowerCase(Locale.ROOT);

        if (args.length == 1 && (commandName.equals("tpa") || commandName.equals("tpahere"))) {
            String input = args[0].toLowerCase(Locale.ROOT);

            return Bukkit.getOnlinePlayers()
                    .stream()
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(input))
                    .collect(Collectors.toList());
        }

        if (args.length == 1 && (commandName.equals("tpaccept") || commandName.equals("tpdeny")) && sender instanceof Player player) {
            Map<UUID, TeleportRequest> map = pendingRequests.get(player.getUniqueId());

            if (map == null) return Collections.emptyList();

            String input = args[0].toLowerCase(Locale.ROOT);

            return map.values()
                    .stream()
                    .map(request -> request.senderName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(input))
                    .collect(Collectors.toList());
        }

        return Collections.emptyList();
    }

    private enum RequestType {
        TPA,
        TPAHERE;

        public String display() {
            return this == TPA ? "TPA" : "TPAHere";
        }
    }

    private static final class TeleportRequest {
        private final UUID senderId;
        private final UUID targetId;
        private final String senderName;
        private final String targetName;
        private final RequestType type;
        private BukkitTask timeoutTask;

        private TeleportRequest(UUID senderId, UUID targetId, String senderName, String targetName, RequestType type) {
            this.senderId = senderId;
            this.targetId = targetId;
            this.senderName = senderName;
            this.targetName = targetName;
            this.type = type;
        }
    }

    private static final class ActiveTeleport {
        private final UUID playerId;
        private final UUID destinationId;
        private final Location startLocation;
        private final BukkitTask task;

        private ActiveTeleport(UUID playerId, UUID destinationId, Location startLocation, BukkitTask task) {
            this.playerId = playerId;
            this.destinationId = destinationId;
            this.startLocation = startLocation;
            this.task = task;
        }
    }

    private static final class SettingsGuiHolder implements InventoryHolder {
        @Override
        public Inventory getInventory() {
            return null;
        }
    }
}
