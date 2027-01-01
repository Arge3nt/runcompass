package me.plugin.runcompass;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.entity.PiglinBarterEvent;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.CompassMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class RunCompass extends JavaPlugin implements Listener {

    private final Set<UUID> runners = new LinkedHashSet<>(); // до перезапуска сервера

    // Игрок -> (мир -> место, откуда он из этого мира ушёл)
    private final Map<UUID, Map<UUID, Location>> exits = new HashMap<>();

    private NamespacedKey targetKey;

    private final List<UUID> swappers = new ArrayList<>();
    private UUID active;
    private BukkitTask swapTask;
    private int interval, left;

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

    // Бартер пиглинов по таблице между 1.16.1 и новой: сумма весов 417
    @EventHandler(ignoreCancelled = true)
    public void onBarter(PiglinBarterEvent event) {
        event.getOutcome().clear();
        event.getOutcome().add(rollBarter());
    }

    private ItemStack rollBarter() {
        int roll = ThreadLocalRandom.current().nextInt(417);
        if ((roll -= 5) < 0) return soulSpeed(Material.ENCHANTED_BOOK);
        if ((roll -= 8) < 0) return soulSpeed(Material.IRON_BOOTS);
        if ((roll -= 10) < 0) return fireResistance(Material.POTION);
        if ((roll -= 10) < 0) return fireResistance(Material.SPLASH_POTION);
        if ((roll -= 10) < 0) return stack(Material.IRON_NUGGET, 9, 36);
        if ((roll -= 20) < 0) return stack(Material.QUARTZ, 8, 16);
        if ((roll -= 20) < 0) return stack(Material.GLOWSTONE_DUST, 5, 12);
        if ((roll -= 20) < 0) return stack(Material.MAGMA_CREAM, 2, 6);
        if ((roll -= 14) < 0) return stack(Material.ENDER_PEARL, 2, 4);
        if ((roll -= 20) < 0) return stack(Material.STRING, 8, 24);
        if ((roll -= 40) < 0) return stack(Material.FIRE_CHARGE, 1, 5);
        if ((roll -= 40) < 0) return stack(Material.GRAVEL, 8, 16);
        if ((roll -= 40) < 0) return stack(Material.LEATHER, 4, 10);
        if ((roll -= 40) < 0) return stack(Material.NETHER_BRICK, 4, 16);
        if ((roll -= 40) < 0) return stack(Material.OBSIDIAN, 1, 1);
        if ((roll -= 40) < 0) return stack(Material.CRYING_OBSIDIAN, 1, 3);
        return stack(Material.SOUL_SAND, 4, 16);
    }

    private ItemStack stack(Material material, int min, int max) {
        return new ItemStack(material, ThreadLocalRandom.current().nextInt(min, max + 1));
    }

    private ItemStack fireResistance(Material material) {
        ItemStack item = new ItemStack(material);
        PotionMeta meta = (PotionMeta) item.getItemMeta();
        meta.setBasePotionType(PotionType.FIRE_RESISTANCE);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack soulSpeed(Material material) {
        ItemStack item = new ItemStack(material);
        int level = ThreadLocalRandom.current().nextInt(1, 4);
        if (item.getItemMeta() instanceof EnchantmentStorageMeta book) {
            book.addStoredEnchant(Enchantment.SOUL_SPEED, level, false);
            item.setItemMeta(book);
        } else {
            item.addEnchantment(Enchantment.SOUL_SPEED, level);
        }
        return item;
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

        if (command.getName().equals("swap")) {
            if (args.length != 1) return false;
            if (args[0].equalsIgnoreCase("stop")) {
                stopSwap();
                return true;
            }
            int seconds;
            try {
                seconds = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                return false;
            }
            startSwap(player, seconds);
            return true;
        }

        if (command.getName().equals("runner")) {
            if (args.length == 0) return false;
            setRunners(player, args);
            return true;
        }

        if (args.length != 1) return false;

        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            player.sendMessage("§cИгрок не в сети.");
            return true;
        }

        giveCompass(player, target);
        player.sendMessage("§eОтслеживаем " + target.getName());
        return true;
    }

    private void giveCompass(Player player, Player target) {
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
    }

    private void setRunners(Player sender, String[] names) {
        Set<Player> targets = new LinkedHashSet<>();
        for (String name : names) {
            Player found = Bukkit.getPlayerExact(name);
            if (found == null) {
                sender.sendMessage("§cИгрок не в сети: " + name);
                return;
            }
            targets.add(found);
        }
        stopSwap();
        runners.clear();
        targets.forEach(p -> runners.add(p.getUniqueId()));
        Player first = targets.iterator().next();

        for (Player hunter : Bukkit.getOnlinePlayers()) {
            if (targets.contains(hunter) || hunter.getGameMode() == GameMode.SPECTATOR) continue;
            hunter.teleport(around(first.getLocation()));
        }
        Bukkit.broadcastMessage("§aРаннеры: " + String.join(", ", targets.stream().map(Player::getName).toList()));
    }

    // Случайная точка ровно в 1.5 блоках по горизонтали, по возможности не в стене
    private Location around(Location center) {
        Location spot = center.clone();
        for (int attempt = 0; attempt < 20; attempt++) {
            double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
            spot = center.clone().add(Math.cos(angle) * 1.5, 0, Math.sin(angle) * 1.5);
            if (spot.getBlock().isPassable() && spot.clone().add(0, 1, 0).getBlock().isPassable()) break;
        }
        return spot;
    }

    private void startSwap(Player sender, int seconds) {
        stopSwap();
        List<Player> online = runners.stream().map(Bukkit::getPlayer).filter(Objects::nonNull).toList();
        if (online.size() < 2 || seconds < 10) {
            sender.sendMessage("§cСначала /runner минимум с двумя игроками, интервал от 10 секунд.");
            return;
        }
        online.forEach(p -> swappers.add(p.getUniqueId()));
        Player first = online.get(0);
        active = first.getUniqueId();
        for (Player other : online) {
            if (!other.equals(first)) {
                retarget(other.getUniqueId(), first);
                bench(other, first);
            }
        }
        interval = left = seconds;
        swapTask = Bukkit.getScheduler().runTaskTimer(this, this::tickSwap, 20L, 20L);
        Bukkit.broadcastMessage("§aSpeedrunner Swap начался. Первый: " + first.getName());
    }

    private void stopSwap() {
        if (swapTask == null) return;
        swapTask.cancel();
        swapTask = null;
        for (UUID id : swappers) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || id.equals(active) || p.getGameMode() != GameMode.SPECTATOR) continue;
            p.setSpectatorTarget(null);
            p.setGameMode(GameMode.SURVIVAL);
        }
        swappers.clear();
        Bukkit.broadcastMessage("§eSpeedrunner Swap остановлен.");
    }

    private void tickSwap() {
        Player current = Bukkit.getPlayer(active);
        if (current == null) return;

        // Ждущие смотрят глазами активного
        for (UUID id : swappers) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || p.equals(current)) continue;
            if (p.getGameMode() != GameMode.SPECTATOR) bench(p, current);
            else if (!current.equals(p.getSpectatorTarget())) p.setSpectatorTarget(current);
        }

        left--;
        if (left > 0) {
            if (left <= 5) current.sendActionBar("§cСмена через " + left);
            return;
        }
        swapFrom(current);
    }

    private void swapFrom(Player current) {
        left = interval;
        int start = swappers.indexOf(current.getUniqueId());
        for (int i = 1; i < swappers.size(); i++) {
            Player next = Bukkit.getPlayer(swappers.get((start + i) % swappers.size()));
            if (next == null) continue;
            transfer(current, next);
            return;
        }
    }

    private void bench(Player p, Player watch) {
        p.getInventory().clear();
        p.setGameMode(GameMode.SPECTATOR);
        p.teleport(watch.getLocation());
        p.setSpectatorTarget(watch);
    }

    // Новый раннер получает всё состояние прежнего
    private void transfer(Player from, Player to) {
        from.closeInventory();
        from.leaveVehicle();
        Location location = from.getLocation();

        to.setSpectatorTarget(null);
        to.setGameMode(GameMode.SURVIVAL);
        to.teleport(location);
        to.getInventory().setContents(from.getInventory().getContents());
        to.getInventory().setHeldItemSlot(from.getInventory().getHeldItemSlot());
        to.setHealth(Math.min(from.getHealth(), to.getMaxHealth()));
        to.setFoodLevel(from.getFoodLevel());
        to.setSaturation(from.getSaturation());
        to.setLevel(from.getLevel());
        to.setExp(from.getExp());
        to.setFireTicks(from.getFireTicks());
        to.setFallDistance(from.getFallDistance());
        to.setVelocity(from.getVelocity());
        to.getActivePotionEffects().forEach(e -> to.removePotionEffect(e.getType()));
        to.addPotionEffects(from.getActivePotionEffects());
        if (from.getRespawnLocation() != null) to.setRespawnLocation(from.getRespawnLocation(), true);

        exits.put(to.getUniqueId(), new HashMap<>(exits.getOrDefault(from.getUniqueId(), Map.of())));
        active = to.getUniqueId();
        retarget(from.getUniqueId(), to);

        from.getActivePotionEffects().forEach(e -> from.removePotionEffect(e.getType()));
        from.setFireTicks(0);
        bench(from, to);
        to.sendMessage("§aТвоя очередь!");
    }

    // Компасы охотников переключаются на нового раннера
    private void retarget(UUID old, Player now) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            for (ItemStack item : player.getInventory().getContents()) {
                if (item == null || !(item.getItemMeta() instanceof CompassMeta meta)) continue;
                if (!old.toString().equals(meta.getPersistentDataContainer()
                        .get(targetKey, PersistentDataType.STRING))) continue;
                meta.getPersistentDataContainer().set(targetKey, PersistentDataType.STRING,
                        now.getUniqueId().toString());
                meta.setDisplayName("§eКомпас: " + now.getName());
                item.setItemMeta(meta);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (swapTask != null && event.getPlayer().getUniqueId().equals(active)) swapFrom(event.getPlayer());
    }

    // Старый компас не выпадает, чтобы не копились копии
    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        if (swapTask != null && event.getPlayer().getUniqueId().equals(active)) stopSwap();
        event.getDrops().removeIf(item -> item.getItemMeta() != null
                && item.getItemMeta().getPersistentDataContainer().has(targetKey, PersistentDataType.STRING));
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (runners.contains(player.getUniqueId())) return;

        // Через тик, когда игрок уже появился в мире
        Bukkit.getScheduler().runTask(this, () -> {
            if (!player.isOnline()) return;
            for (UUID id : swapTask != null ? List.of(active) : runners) {
                Player target = Bukkit.getPlayer(id);
                if (target != null && !hasCompass(player, id)) giveCompass(player, target);
            }
        });
    }

    private boolean hasCompass(Player player, UUID target) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (item != null && item.getItemMeta() != null && target.toString().equals(item.getItemMeta()
                    .getPersistentDataContainer().get(targetKey, PersistentDataType.STRING))) return true;
        }
        return false;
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
