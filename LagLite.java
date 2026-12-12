package id.laglite;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Hopper;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fireball;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Item;
import org.bukkit.entity.LlamaSpit;
import org.bukkit.entity.Player;
import org.bukkit.entity.ShulkerBullet;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public final class LagLite extends JavaPlugin {

    private ClearDrop clearDrop;
    private HopperTuner hopperTuner;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        clearDrop = new ClearDrop(this);
        hopperTuner = new HopperTuner(this);
        getServer().getPluginManager().registerEvents(hopperTuner, this);

        ClearDropCommand cdCommand = new ClearDropCommand(this, clearDrop);
        getCommand("cleardrop").setExecutor(cdCommand);
        getCommand("cleardrop").setTabCompleter(cdCommand);
        getCommand("lagcheck").setExecutor(new LagCheckCommand(this));

        clearDrop.restart();
        hopperTuner.reload();
    }

    public void reloadAll() {
        reloadConfig();
        clearDrop.restart();
        hopperTuner.reload();
    }

    @Override
    public void onDisable() {
        if (clearDrop != null) clearDrop.stop();
        if (hopperTuner != null) hopperTuner.stop();
    }
}

/**
 * ClearDrop: hapus item di tanah dan entity tidak berguna secara berkala.
 * Mob, XP, armor stand, boat, minecart, item frame, villager, dll TIDAK pernah disentuh.
 */
final class ClearDrop {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final LagLite plugin;
    private BukkitTask task;

    private int interval = 600;
    private int remaining = 600;
    private int screenSeconds = 5;
    private boolean sound = true;
    private Set<Integer> chatWarnings = new HashSet<>();

    private long minItemAgeTicks = 200;
    private boolean clearItems = true;
    private boolean clearArrows = true;
    private boolean clearFireballs = true;
    private boolean clearClouds = true;
    private boolean clearFireworks = true;

    public ClearDrop(LagLite plugin) {
        this.plugin = plugin;
    }

    public void restart() {
        stop();
        FileConfiguration c = plugin.getConfig();
        if (!c.getBoolean("cleardrop.enabled", true)) return;

        interval = Math.max(10, c.getInt("cleardrop.interval-seconds", 600));
        remaining = interval;
        screenSeconds = Math.max(0, c.getInt("cleardrop.screen-countdown-seconds", 5));
        sound = c.getBoolean("cleardrop.sound", true);
        chatWarnings = new HashSet<>(c.getIntegerList("cleardrop.chat-warnings"));

        minItemAgeTicks = Math.max(0, c.getInt("cleardrop.min-item-age-seconds", 10)) * 20L;
        clearItems = c.getBoolean("cleardrop.clear.items", true);
        clearArrows = c.getBoolean("cleardrop.clear.stuck-arrows", true);
        clearFireballs = c.getBoolean("cleardrop.clear.stray-projectiles", true);
        clearClouds = c.getBoolean("cleardrop.clear.effect-clouds", true);
        clearFireworks = c.getBoolean("cleardrop.clear.stray-fireworks", true);

        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    public int getInterval() {
        return interval;
    }

    /** Hapus sekarang dan reset hitungan. Mengembalikan jumlah entity yang dihapus. */
    public int runNow() {
        int removed = clean();
        announceDone(removed);
        remaining = interval;
        return removed;
    }

    private void tick() {
        remaining--;

        if (remaining <= 0) {
            runNow();
            return;
        }

        if (chatWarnings.contains(remaining)) {
            String msg = plugin.getConfig().getString("cleardrop.messages.warning",
                    "&e[ClearDrop] Item di tanah dihapus dalam &c{time}&e!");
            Bukkit.getServer().broadcast(LEGACY.deserialize(msg.replace("{time}", formatTime(remaining))));
        }

        if (screenSeconds > 0 && remaining <= screenSeconds) {
            showCountdown(remaining);
        }
    }

    private void showCountdown(int seconds) {
        String sub = plugin.getConfig().getString("cleardrop.messages.title-subtitle",
                "Item di tanah akan dihapus");
        Title title = Title.title(
                Component.text(String.valueOf(seconds), NamedTextColor.RED, TextDecoration.BOLD),
                LEGACY.deserialize(sub),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(900), Duration.ofMillis(100)));

        for (Player p : Bukkit.getOnlinePlayers()) {
            p.showTitle(title);
            if (sound) {
                p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.0f);
            }
        }
    }

    private void announceDone(int removed) {
        String msg = plugin.getConfig().getString("cleardrop.messages.done",
                "&a[ClearDrop] {count} item/entity dibersihkan.");
        if (msg == null || msg.isBlank()) return;
        Bukkit.getServer().broadcast(LEGACY.deserialize(msg.replace("{count}", String.valueOf(removed))));
    }

    private int clean() {
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Entity e : world.getEntities()) {
                if (shouldRemove(e)) {
                    e.remove();
                    removed++;
                }
            }
        }
        return removed;
    }

    private boolean shouldRemove(Entity e) {
        // Daftar putih: hanya tipe di bawah ini yang bisa dihapus. Selain itu tidak disentuh.
        if (e instanceof Item item) {
            return clearItems && item.getTicksLived() >= minItemAgeTicks;
        }
        if (e instanceof AbstractArrow arrow) { // panah & trident
            return clearArrows && arrow.isInGround() && arrow.getTicksLived() >= 600;
        }
        if (e instanceof Fireball || e instanceof ShulkerBullet || e instanceof LlamaSpit) {
            return clearFireballs && e.getTicksLived() >= 600;
        }
        if (e instanceof AreaEffectCloud) {
            return clearClouds && e.getTicksLived() >= 600;
        }
        if (e instanceof Firework) {
            return clearFireworks && e.getTicksLived() >= 400;
        }
        return false;
    }

    public static String formatTime(int seconds) {
        int m = seconds / 60;
        int s = seconds % 60;
        if (m == 0) return s + " detik";
        if (s == 0) return m + " menit";
        return m + " menit " + s + " detik";
    }
}

final class ClearDropCommand implements CommandExecutor, TabCompleter {

    private final LagLite plugin;
    private final ClearDrop clearDrop;

    public ClearDropCommand(LagLite plugin, ClearDrop clearDrop) {
        this.plugin = plugin;
        this.clearDrop = clearDrop;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("§e/cleardrop now §7- hapus sekarang");
            sender.sendMessage("§e/cleardrop interval <detik> §7- ubah interval (sekarang: "
                    + clearDrop.getInterval() + " detik)");
            sender.sendMessage("§e/cleardrop warnings <detik,detik,...> §7- ubah pengumuman chat");
            sender.sendMessage("§e/cleardrop reload §7- muat ulang config");
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "now" -> {
                int n = clearDrop.runNow();
                sender.sendMessage("§aDibersihkan: " + n);
            }
            case "reload" -> {
                plugin.reloadAll();
                sender.sendMessage("§aConfig dimuat ulang.");
            }
            case "interval" -> {
                if (args.length < 2) {
                    sender.sendMessage("§cPakai: /cleardrop interval <detik>");
                    return true;
                }
                try {
                    int sec = Integer.parseInt(args[1]);
                    if (sec < 10) {
                        sender.sendMessage("§cMinimal 10 detik.");
                        return true;
                    }
                    plugin.getConfig().set("cleardrop.interval-seconds", sec);
                    plugin.saveConfig();
                    plugin.reloadAll();
                    sender.sendMessage("§aInterval diubah ke " + ClearDrop.formatTime(sec) + ".");
                } catch (NumberFormatException ex) {
                    sender.sendMessage("§cMasukkan angka detik, contoh: /cleardrop interval 600");
                }
            }
            case "warnings" -> {
                if (args.length < 2) {
                    sender.sendMessage("§cPakai: /cleardrop warnings 120,60,50,10");
                    return true;
                }
                List<Integer> list = new ArrayList<>();
                try {
                    for (String part : args[1].split(",")) {
                        int v = Integer.parseInt(part.trim());
                        if (v > 0) list.add(v);
                    }
                } catch (NumberFormatException ex) {
                    sender.sendMessage("§cFormat salah. Contoh: /cleardrop warnings 120,60,50,10");
                    return true;
                }
                plugin.getConfig().set("cleardrop.chat-warnings", list);
                plugin.saveConfig();
                plugin.reloadAll();
                sender.sendMessage("§aPengumuman chat: " + list);
            }
            default -> sender.sendMessage("§cPerintah tidak dikenal. Ketik /cleardrop");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("now", "interval", "warnings", "reload").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
        }
        return List.of();
    }
}

/**
 * Hopper Tuning: membatasi seberapa sering satu hopper boleh memindahkan item.
 * Default MATI karena memperlambat hopper bisa terasa di mesin farm.
 */
final class HopperTuner implements Listener {

    private record Key(UUID world, int x, int y, int z) {}

    private final LagLite plugin;
    private final Map<Key, Integer> lastMove = new HashMap<>();
    private boolean enabled;
    private int minTicks = 8;
    private BukkitTask cleaner;

    public HopperTuner(LagLite plugin) {
        this.plugin = plugin;
    }

    public void reload() {
        stop();
        enabled = plugin.getConfig().getBoolean("hopper-tuning.enabled", false);
        minTicks = Math.max(1, plugin.getConfig().getInt("hopper-tuning.min-ticks-between-transfers", 8));
        if (enabled) {
            cleaner = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                int now = Bukkit.getCurrentTick();
                lastMove.values().removeIf(t -> now - t > 200);
            }, 6000L, 6000L);
        }
    }

    public void stop() {
        if (cleaner != null) {
            cleaner.cancel();
            cleaner = null;
        }
        lastMove.clear();
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent e) {
        if (!enabled) return;
        if (!(e.getInitiator().getHolder(false) instanceof Hopper hopper)) return;

        Key key = new Key(hopper.getWorld().getUID(), hopper.getX(), hopper.getY(), hopper.getZ());
        int now = Bukkit.getCurrentTick();
        Integer last = lastMove.get(key);
        if (last != null && now - last < minTicks) {
            e.setCancelled(true);
            return;
        }
        lastMove.put(key, now);
    }
}

final class LagCheckCommand implements CommandExecutor {

    private final LagLite plugin;

    public LagCheckCommand(LagLite plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        double[] tps = Bukkit.getTPS(); // 1m, 5m, 15m (Paper)

        Component line = Component.text("TPS (1m/5m/15m): ", NamedTextColor.GOLD)
                .append(tpsPart(tps[0]))
                .append(Component.text(" / ", NamedTextColor.GRAY))
                .append(tpsPart(tps[1]))
                .append(Component.text(" / ", NamedTextColor.GRAY))
                .append(tpsPart(tps[2]));
        sender.sendMessage(line);

        if (plugin.getConfig().getBoolean("lagcheck.show-mspt", true)) {
            double mspt = Bukkit.getAverageTickTime();
            TextColor color = mspt <= 40 ? NamedTextColor.GREEN
                    : mspt <= 50 ? NamedTextColor.YELLOW : NamedTextColor.RED;
            sender.sendMessage(Component.text("MSPT: ", NamedTextColor.GOLD)
                    .append(Component.text(String.format(Locale.US, "%.1f ms", mspt), color)));
        }
        return true;
    }

    private Component tpsPart(double tps) {
        double shown = Math.min(tps, 20.0);
        TextColor color = shown >= 18 ? NamedTextColor.GREEN
                : shown >= 15 ? NamedTextColor.YELLOW : NamedTextColor.RED;
        return Component.text(String.format(Locale.US, "%.1f", shown), color);
    }
}
