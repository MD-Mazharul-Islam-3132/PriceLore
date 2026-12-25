package me.bddumb.pricelore;

import com.earth2me.essentials.IEssentials;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class PriceLorePlugin extends JavaPlugin implements Listener {

    // Read by network threads, replaced (never edited) by the main thread
    private volatile Map<Material, BigDecimal> prices = new EnumMap<>(Material.class);
    // Players viewing a plugin menu -> number of menu (top) slots
    private final Map<UUID, Integer> menuSlots = new ConcurrentHashMap<>();
    private final Set<UUID> pendingResync = new HashSet<>(); // main thread only
    private IEssentials essentials;
    private PacketListenerCommon packetListener;

    @Override
    public void onEnable() {
        essentials = (IEssentials) getServer().getPluginManager().getPlugin("Essentials");
        refreshPrices();
        Bukkit.getOnlinePlayers().forEach(p -> track(p, p.getOpenInventory().getTopInventory()));
        packetListener = PacketEvents.getAPI().getEventManager()
                .registerListener(new LoreListener(this), PacketListenerPriority.HIGHEST);
        getServer().getPluginManager().registerEvents(this, this);
        // Picks up /setworth and /ess reload within 5 seconds
        getServer().getScheduler().runTaskTimer(this, this::refreshPrices, 100L, 100L);
        Bukkit.getOnlinePlayers().forEach(this::resend);
    }

    @Override
    public void onDisable() {
        if (packetListener != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(packetListener);
        }
        Bukkit.getOnlinePlayers().forEach(this::resend);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) return false;
        essentials.getWorth().reloadConfig(); // re-read worth.yml
        refreshPrices();
        Bukkit.getOnlinePlayers().forEach(this::resend);
        sender.sendMessage("PriceLore reloaded.");
        return true;
    }

    BigDecimal priceOf(Material material) {
        return prices.get(material);
    }

    boolean isMenuSlot(UUID player, int slot) {
        return slot < menuSlots.getOrDefault(player, 0);
    }

    // Real blocks and entities have a location; menus made by plugins do not
    private void track(HumanEntity player, Inventory top) {
        boolean storage = top.getType() == InventoryType.CRAFTING
                || top.getLocation() != null
                || (top.getType() == InventoryType.ENDER_CHEST && top.getHolder() instanceof Player)
                || (top.getType() == InventoryType.PLAYER && top.getHolder() instanceof Player);
        if (storage) {
            menuSlots.remove(player.getUniqueId());
        } else {
            menuSlots.put(player.getUniqueId(), top.getSize());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        track(event.getPlayer(), event.getInventory());
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        menuSlots.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        menuSlots.remove(event.getPlayer().getUniqueId());
    }

    private void refreshPrices() {
        Map<Material, BigDecimal> fresh = new EnumMap<>(Material.class);
        for (Material material : Material.values()) {
            if (material.isLegacy() || !material.isItem() || material.isAir()) continue;
            BigDecimal price = essentials.getWorth().getPrice(essentials, new ItemStack(material));
            if (price != null) fresh.put(material, price);
        }
        if (!fresh.equals(prices)) {
            prices = fresh;
            Bukkit.getOnlinePlayers().forEach(this::resend);
        }
    }

    // Clients can guess wrong about stacking when tooltips differ, so resend after moves
    @EventHandler(priority = EventPriority.MONITOR)
    public void onClick(InventoryClickEvent event) {
        resync(event.getWhoClicked());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDrag(InventoryDragEvent event) {
        resync(event.getWhoClicked());
    }

    // Never resend in creative: it would delete the item held on the cursor
    private void resend(Player player) {
        if (player.getGameMode() != GameMode.CREATIVE) player.updateInventory();
    }

    private void resync(HumanEntity human) {
        if (human instanceof Player player && pendingResync.add(player.getUniqueId())) {
            getServer().getScheduler().runTask(this, () -> {
                pendingResync.remove(player.getUniqueId());
                if (player.isOnline()) resend(player);
            });
        }
    }
}
