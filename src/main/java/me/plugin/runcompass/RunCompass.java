package me.plugin.runcompass;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.CompassMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class RunCompass extends JavaPlugin implements Listener {

    // Игрок -> (мир -> место, откуда он из этого мира ушёл)
    private final Map<UUID, Map<UUID, Location>> exits = new HashMap<>();

    private NamespacedKey targetKey;

    @Override
    public void onEnable() {
        targetKey = new NamespacedKey(this, "target");
        Bukkit.getPluginManager().registerEvents(this, this);
        // Обновляем компасы два раза в секунду
        Bukkit.getScheduler().runTaskTimer(this, this::updateCompasses, 10L, 10L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        rememberExit(event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        rememberExit(event);
    }

    // Кто-то сменил измерение: сообщаем тем, кого это касается
    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player moved = event.getPlayer();
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            for (UUID id : trackedBy(viewer)) {
                Player target = Bukkit.getPlayer(id);
                if (target != null && (viewer.equals(moved) || target.equals(moved))) {
                    announce(viewer, target);
                }
            }
        }
    }

    private Set<UUID> trackedBy(Player viewer) {
        Set<UUID> ids = new HashSet<>();
        for (ItemStack item : viewer.getInventory().getContents()) {
            if (item == null || !(item.getItemMeta() instanceof CompassMeta meta)) continue;
            String id = meta.getPersistentDataContainer().get(targetKey, PersistentDataType.STRING);
            if (id != null) ids.add(UUID.fromString(id));
        }
        return ids;
    }

    private void announce(Player viewer, Player target) {
        if (viewer.getWorld().equals(target.getWorld())) {
            viewer.sendMessage("§eОтслеживаем " + target.getName());
        } else if (exits.getOrDefault(target.getUniqueId(), Map.of()).containsKey(viewer.getWorld().getUID())) {
            viewer.sendMessage("§dОтслеживаем портал");
        } else {
            viewer.sendMessage("§c" + target.getName() + " в другом измерении, портал неизвестен");
        }
    }

    private void rememberExit(PlayerTeleportEvent event) {
        Location from = event.getFrom();
        if (event.getTo() == null || Objects.equals(from.getWorld(), event.getTo().getWorld())) return;
        exits.computeIfAbsent(event.getPlayer().getUniqueId(), id -> new HashMap<>())
                .put(from.getWorld().getUID(), from.toBlockLocation());
    }

    // Где цель в мире смотрящего, а если её там нет, то где она из него ушла
    private Location destination(Player viewer, Player target) {
        if (viewer.getWorld().equals(target.getWorld())) return target.getLocation().toBlockLocation();
        Location exit = exits.getOrDefault(target.getUniqueId(), Map.of()).get(viewer.getWorld().getUID());
        return exit != null ? exit : target.getLocation().toBlockLocation();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Команда только для игроков.");
            return true;
        }

        if (command.getName().equals("run")) {
            for (World world : Bukkit.getWorlds()) {
                world.setGameRule(GameRules.LOCATOR_BAR, false);
            }
            // 20 тиков = 1 секунда, 255 = максимальный усилитель
            player.addPotionEffect(new PotionEffect(PotionEffectType.SATURATION, 20, 255));
            player.sendMessage("§aЛокатор выключен, насыщение выдано.");
            return true;
        }

        if (args.length != 1) return false;

        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            player.sendMessage("§cИгрок не в сети.");
            return true;
        }

        ItemStack compass = new ItemStack(Material.COMPASS);
        CompassMeta meta = (CompassMeta) compass.getItemMeta();
        meta.setDisplayName("§eКомпас: " + target.getName());
        meta.getPersistentDataContainer().set(targetKey, PersistentDataType.STRING,
                target.getUniqueId().toString());
        meta.setLodestone(destination(player, target));
        meta.setLodestoneTracked(false); // настоящий магнетит не нужен
        compass.setItemMeta(meta);

        // Если инвентарь полон, компас упадёт рядом
        player.getInventory().addItem(compass).values()
                .forEach(item -> player.getWorld().dropItem(player.getLocation(), item));
        announce(player, target);
        return true;
    }

    private void updateCompasses() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            PlayerInventory inventory = player.getInventory();
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                ItemStack item = inventory.getItem(slot);
                if (item == null || !(item.getItemMeta() instanceof CompassMeta meta)) continue;

                String id = meta.getPersistentDataContainer().get(targetKey, PersistentDataType.STRING);
                if (id == null) continue;

                // Если цель вышла, компас показывает последнее место
                Player target = Bukkit.getPlayer(UUID.fromString(id));
                if (target == null) continue;

                Location next = destination(player, target);
                Location old = meta.getLodestone();
                if (old != null && Objects.equals(old.getWorld(), next.getWorld())
                        && old.getBlockX() == next.getBlockX()
                        && old.getBlockY() == next.getBlockY()
                        && old.getBlockZ() == next.getBlockZ()) continue;

                meta.setLodestone(next);
                meta.setLodestoneTracked(false);
                item.setItemMeta(meta);
                inventory.setItem(slot, item);
            }
        }
    }
}
