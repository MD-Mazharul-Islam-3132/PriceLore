package me.bddumb.pricelore;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCursorItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

final class LoreListener implements PacketListener {

    // Invisible tag that identifies the lines added by this plugin
    private static final String MARK = "pricelore";
    private static final int MAX_LORE_LINES = 256; // Minecraft's limit
    private final PriceLorePlugin plugin;

    LoreListener(PriceLorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) return;
        var type = event.getPacketType();
        if (type == PacketType.Play.Server.SET_SLOT) {
            var packet = new WrapperPlayServerSetSlot(event);
            if (packet.getWindowId() == 0
                    || !plugin.isMenuSlot(event.getUser().getUUID(), packet.getSlot())) {
                if (add(packet.getItem())) event.markForReEncode(true);
            }
        } else if (type == PacketType.Play.Server.WINDOW_ITEMS) {
            var packet = new WrapperPlayServerWindowItems(event);
            var items = packet.getItems();
            boolean changed = false;
            for (int slot = 0; slot < items.size(); slot++) {
                if (packet.getWindowId() == 0
                        || !plugin.isMenuSlot(event.getUser().getUUID(), slot)) {
                    changed |= add(items.get(slot));
                }
            }
            var carried = packet.getCarriedItem();
            if (carried.isPresent()) changed |= add(carried.get());
            if (changed) event.markForReEncode(true);
        } else if (type == PacketType.Play.Server.SET_CURSOR_ITEM) {
            var packet = new WrapperPlayServerSetCursorItem(event);
            if (add(packet.getStack())) event.markForReEncode(true);
        } else if (type == PacketType.Play.Server.SET_PLAYER_INVENTORY) {
            var packet = new WrapperPlayServerSetPlayerInventory(event);
            if (add(packet.getStack())) event.markForReEncode(true);
        }
    }

    // Creative clients send items back, so remove our lines before the server saves them
    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getPacketType() != PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) return;
        var packet = new WrapperPlayClientCreativeInventoryAction(event);
        ItemStack item = packet.getItemStack();
        if (item == null || item.isEmpty()) return;
        List<Component> lines = lines(item);
        if (removeOwnLines(lines)) {
            item.setComponent(ComponentTypes.LORE, new ItemLore(lines));
            event.markForReEncode(true);
        }
    }

    private List<Component> lines(ItemStack item) {
        ItemLore lore = item.getComponentOr(ComponentTypes.LORE, null);
        return lore == null ? new ArrayList<>() : new ArrayList<>(lore.getLines());
    }

    // The text check covers clients that drop the invisible tag
    private static boolean removeOwnLines(List<Component> lines) {
        boolean removed = lines.removeIf(line -> MARK.equals(line.insertion()));
        int start = lines.size() - 3;
        if (start >= 0 && startsWith(lines.get(start), "Price: ")
                && startsWith(lines.get(start + 1), "Total: ")
                && startsWith(lines.get(start + 2), "Quantity: ")) {
            lines.subList(start, lines.size()).clear();
            removed = true;
        }
        return removed;
    }

    private static boolean startsWith(Component line, String label) {
        return PlainTextComponentSerializer.plainText().serialize(line).startsWith(label);
    }

    private boolean add(ItemStack item) {
        if (item == null || item.isEmpty()) return false;
        BigDecimal price = plugin.priceOf(SpigotConversionUtil.toBukkitItemMaterial(item.getType()));
        if (price == null) return false;

        List<Component> lines = lines(item);
        lines.removeIf(line -> MARK.equals(line.insertion()));
        if (lines.size() > MAX_LORE_LINES - 3) return false; // too long would break the packet
        BigDecimal total = price.multiply(BigDecimal.valueOf(item.getAmount()));
        lines.add(line("Price: ", NamedTextColor.YELLOW, money(price), NamedTextColor.WHITE));
        lines.add(line("Total: ", NamedTextColor.GRAY, money(total), NamedTextColor.YELLOW));
        lines.add(line("Quantity: ", NamedTextColor.GRAY,
                String.valueOf(item.getAmount()), NamedTextColor.WHITE));
        item.setComponent(ComponentTypes.LORE, new ItemLore(lines));
        return true;
    }

    private static Component line(String label, NamedTextColor labelColor,
                                  String value, NamedTextColor valueColor) {
        return Component.text()
                .insertion(MARK)
                .decoration(TextDecoration.ITALIC, false)
                .append(Component.text(label, labelColor))
                .append(Component.text(value, valueColor))
                .build();
    }

    private static String money(BigDecimal amount) {
        var format = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
        format.setMaximumFractionDigits(340); // never round the real price
        return format.format(amount);
    }
}
