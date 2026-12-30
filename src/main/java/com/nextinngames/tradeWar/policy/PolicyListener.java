package com.nextinngames.tradeWar.policy;

import com.ghostchu.quickshop.api.event.economy.ShopPurchaseEvent;
import com.ghostchu.quickshop.api.event.economy.ShopSuccessPurchaseEvent;
import com.ghostchu.quickshop.api.event.management.ShopClickEvent;
import com.ghostchu.quickshop.api.shop.Shop;
import com.nextinngames.tradeWar.TradeWar;
import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.object.Nation;
import com.palmergames.bukkit.towny.object.Resident;
import com.palmergames.bukkit.towny.object.Town;
import com.palmergames.bukkit.towny.object.economy.Account;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Enforces embargoes and sanctions, charges tariffs and refunds trade agreement discounts, on QuickShop trades.
 * <p>
 * The policies that apply come from the shop's location (its town's nation, or the town itself if it has no nation)
 * and from the trader's own town in the same way. Tariffs only apply when a player buys from a selling shop: the buyer
 * pays the tariff on top of the shop price, straight into the bank of the nation or town that set it.
 * Trade agreement discounts work the other way: after the purchase, the shop's nation or town bank refunds the
 * discount to the buyer.
 */
public class PolicyListener implements Listener {
    private final TradeWar plugin;
    /** QuickShop fires several click events for one click; this remembers the last notice so it is sent once. */
    private final Map<UUID, LastNotice> lastNotice = new HashMap<>();
    private static final long NOTICE_COOLDOWN_MILLIS = 1000L;

    private record LastNotice(String shopKey, long time) {}

    public PolicyListener(TradeWar plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPurchaseRestrictions(ShopPurchaseEvent event) {
        Player trader = event.getPurchaser().getBukkitPlayer().orElse(null);
        if (trader == null) return;
        Resident resident = TownyAPI.getInstance().getResident(trader);
        if (resident == null) return;

        Town shopTown = TownyAPI.getInstance().getTown(event.getShop().getLocation());
        Nation shopNation = shopTown == null ? null : shopTown.getNationOrNull();
        PolicyHolder shopHolder = PolicyHolder.governing(shopTown);

        Town traderTown = resident.getTownOrNull();
        Nation traderNation = resident.getNationOrNull();
        PolicyHolder traderHolder = PolicyHolder.governing(traderTown);

        // What the shop's side has imposed on this trader.
        PolicySet shopSide = plugin.getData().get(shopHolder);
        if (shopSide != null) {
            if (PolicyRules.isEmbargoed(shopSide.embargoes, nameOf(traderNation))) {
                block(event, trader, "The " + shopHolder.label() + " has an embargo against your nation.");
                return;
            }
            if (PolicyRules.isSanctioned(shopSide.sanctions, nameOf(traderTown), trader.getUniqueId())) {
                block(event, trader, "The " + shopHolder.label() + " has sanctioned you or your town.");
                return;
            }
        }

        // What the trader's own side has imposed on this shop.
        if (traderHolder == null || traderHolder.equals(shopHolder)) return;
        PolicySet traderSide = plugin.getData().get(traderHolder);
        if (traderSide == null) return;
        if (PolicyRules.isEmbargoed(traderSide.embargoes, nameOf(shopNation))) {
            block(event, trader, "Your " + traderHolder.scope().label().toLowerCase(Locale.ROOT)
                    + " has an embargo against the Nation of " + shopNation.getName() + ".");
            return;
        }
        UUID ownerId = event.getShop().getOwner().getUniqueIdOptional().orElse(null);
        if (PolicyRules.isSanctioned(traderSide.sanctions, nameOf(shopTown), ownerId)) {
            block(event, trader, "Your " + traderHolder.scope().label().toLowerCase(Locale.ROOT)
                    + " has sanctioned this shop's town or owner.");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPurchaseTariffCheck(ShopPurchaseEvent event) {
        Player buyer = event.getPurchaser().getBukkitPlayer().orElse(null);
        if (buyer == null) return;
        Quote quote = quote(event.getShop(), buyer, event.getAmount());
        if (quote == null) return;

        if (!quote.resident().getAccount().canPayFromHoldings(event.getTotal() + quote.amount())) {
            block(event, buyer, "You cannot afford this purchase plus the " + formatMoney(quote.amount()) + " tariff ("
                    + PolicyRules.formatPercent(quote.percentage()) + "%) charged by the " + quote.holder().label() + ".");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPurchaseSuccess(ShopSuccessPurchaseEvent event) {
        Player buyer = event.getPurchaser().getBukkitPlayer().orElse(null);
        if (buyer == null) return;
        collectTariff(buyer, quote(event.getShop(), buyer, event.getAmount()));
        payDiscount(buyer, discount(event.getShop(), buyer, event.getAmount()));
    }

    private void collectTariff(Player buyer, Quote quote) {
        if (quote == null) return;
        String reason = "Tariff from " + buyer.getName();
        if (quote.resident().getAccount().payTo(quote.amount(), quote.bank(), reason)) {
            buyer.sendMessage("§6[TradeWar] §e" + formatMoney(quote.amount()) + " §7tariff ("
                    + PolicyRules.formatPercent(quote.percentage()) + "%) paid to the §f" + quote.holder().label());
        } else {
            plugin.getLogger().warning("Could not collect " + formatMoney(quote.amount()) + " tariff from "
                    + buyer.getName() + " for the " + quote.holder().label() + ".");
        }
    }

    /** Refunds the trade agreement discount from the shop's nation/town bank, if it can afford it. */
    private void payDiscount(Player buyer, Quote discount) {
        if (discount == null) return;
        String percent = PolicyRules.formatPercent(discount.percentage());
        if (discount.bank().canPayFromHoldings(discount.amount())
                && discount.bank().payTo(discount.amount(), discount.resident().getAccount(), "Trade agreement discount for " + buyer.getName())) {
            buyer.sendMessage("§a[TradeWar] \uD83E\uDD1D " + formatMoney(discount.amount()) + " §7trade agreement discount ("
                    + percent + "%) refunded by the §f" + discount.holder().label());
        } else {
            buyer.sendMessage("§e[TradeWar] The " + discount.holder().label() + "'s bank could not cover your " + percent
                    + "% trade agreement discount on this purchase.");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onShopClick(ShopClickEvent event) {
        Player clicker = event.user().getBukkitPlayer().orElse(null);
        Shop shop = event.shop().orElse(null);
        if (clicker == null || shop == null) return;
        if (isRepeatClick(clicker, shop)) return;
        Quote quote = quote(shop, clicker, 1);
        if (quote != null) {
            clicker.sendMessage("§e[TradeWar] The " + quote.holder().label() + " charges you a §c"
                    + PolicyRules.formatPercent(quote.percentage()) + "% §etariff here. Price per item with tariff: §f"
                    + formatMoney(shop.getPrice() + quote.amount()));
        }
        Quote discount = discount(shop, clicker, 1);
        if (discount != null) {
            clicker.sendMessage("§a[TradeWar] \uD83E\uDD1D Trade agreement with the " + discount.holder().label() + ": §f"
                    + PolicyRules.formatPercent(discount.percentage()) + "% §aoff. Price per item after the refund: §f"
                    + formatMoney(shop.getPrice() - discount.amount()));
        }
    }

    private boolean isRepeatClick(Player clicker, Shop shop) {
        String shopKey = shop.getLocation().getWorld().getName() + ":" + shop.getLocation().getBlockX() + ":"
                + shop.getLocation().getBlockY() + ":" + shop.getLocation().getBlockZ();
        long now = System.currentTimeMillis();
        LastNotice last = lastNotice.put(clicker.getUniqueId(), new LastNotice(shopKey, now));
        return last != null && last.shopKey().equals(shopKey) && now - last.time() < NOTICE_COOLDOWN_MILLIS;
    }

    /**
     * The trade agreement discount this buyer gets for {@code amount} items from {@code shop}, or null if none applies.
     * The returned bank is the one that pays the refund.
     */
    private Quote discount(Shop shop, Player buyer, int amount) {
        if (!shop.isSelling()) return null;
        Town shopTown = TownyAPI.getInstance().getTown(shop.getLocation());
        PolicyHolder shopHolder = PolicyHolder.governing(shopTown);
        PolicySet policies = plugin.getData().get(shopHolder);
        if (policies == null || policies.agreements.isEmpty()) return null;

        Resident resident = TownyAPI.getInstance().getResident(buyer);
        if (resident == null) return null;
        PolicyHolder buyerHolder = PolicyHolder.governing(resident.getTownOrNull());
        if (buyerHolder == null || shopHolder.equals(buyerHolder)) return null;

        double percentage = PolicyRules.applicableDiscount(
                policies.agreements, buyerHolder, shop.getItem().getType().name(), System.currentTimeMillis());
        if (percentage <= 0.0) return null;

        double discount = shop.getPrice() * amount * percentage / 100.0;
        if (discount <= 0.0) return null;
        Account bank = shopHolder.scope() == PolicyScope.NATION ? shopTown.getNationOrNull().getAccount() : shopTown.getAccount();
        return new Quote(shopHolder, bank, resident, percentage, discount);
    }

    /**
     * The tariff this buyer owes for {@code amount} items from {@code shop}, or null if none applies.
     */
    private Quote quote(Shop shop, Player buyer, int amount) {
        if (!shop.isSelling()) return null;
        Town shopTown = TownyAPI.getInstance().getTown(shop.getLocation());
        PolicyHolder shopHolder = PolicyHolder.governing(shopTown);
        PolicySet policies = plugin.getData().get(shopHolder);
        if (policies == null || policies.tariffs.isEmpty()) return null;

        Resident resident = TownyAPI.getInstance().getResident(buyer);
        if (resident == null) return null;
        Town buyerTown = resident.getTownOrNull();
        if (shopHolder.equals(PolicyHolder.governing(buyerTown))) return null;

        double percentage = PolicyRules.applicablePercentage(
                policies.tariffs, nameOf(buyerTown), nameOf(resident.getNationOrNull()), System.currentTimeMillis());
        if (percentage <= 0.0) return null;

        double tariff = shop.getPrice() * amount * percentage / 100.0;
        if (tariff <= 0.0) return null;
        Account bank = shopHolder.scope() == PolicyScope.NATION ? shopTown.getNationOrNull().getAccount() : shopTown.getAccount();
        return new Quote(shopHolder, bank, resident, percentage, tariff);
    }

    private static void block(ShopPurchaseEvent event, Player player, String reason) {
        event.setCancelled(true);
        player.sendMessage("§c[TradeWar] " + reason);
    }

    private static String nameOf(Town town) {
        return town == null ? null : town.getName();
    }

    private static String nameOf(Nation nation) {
        return nation == null ? null : nation.getName();
    }

    private static String formatMoney(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private record Quote(PolicyHolder holder, Account bank, Resident resident, double percentage, double amount) {
    }
}
