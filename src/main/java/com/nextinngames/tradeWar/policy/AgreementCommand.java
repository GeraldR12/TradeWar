package com.nextinngames.tradeWar.policy;

import com.nextinngames.tradeWar.DiscordWebhook;
import com.nextinngames.tradeWar.TradeWar;
import com.palmergames.bukkit.towny.object.Nation;
import com.palmergames.bukkit.towny.object.Town;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * /t|/n agreement add <nation:Name|town:Name> <item|all> <percent> [duration]
 * /t|/n agreement accept|deny <nation:Name|town:Name> [item|all]
 * /t|/n agreement remove <nation:Name|town:Name|all> [item|all]
 * /t|/n agreement list
 * <p>
 * {@code add} offers an agreement; it only takes effect once the other side's King/Mayor accepts it.
 * Once signed, buyers from each side get the same discount in the other side's shops, refunded after the
 * purchase from the bank of the nation or town that owns the shop.
 */
public class AgreementCommand extends PolicySubCommand {
    private static final List<String> ALL_ITEMS = Arrays.stream(Material.values())
            .filter(m -> m.isItem() && !m.isAir())
            .map(Material::name)
            .toList();

    public AgreementCommand(TradeWar plugin, PolicyScope scope) {
        super(plugin, scope, "agreement");
    }

    @Override
    protected Set<String> extraActions() {
        return Set.of("accept", "deny");
    }

    @Override
    protected void sendHelp(Player player) {
        String cmd = scope.command() + " agreement";
        player.sendMessage("§6--- " + scope.label() + " Trade Agreements ---");
        player.sendMessage("§e" + cmd + " add <nation:Name|town:Name> <item|all> <%> [30m|2h|7d]");
        player.sendMessage("§e" + cmd + " accept <nation:Name|town:Name> [item|all]");
        player.sendMessage("§e" + cmd + " deny <nation:Name|town:Name> [item|all]");
        player.sendMessage("§e" + cmd + " remove <nation:Name|town:Name|all> [item|all]");
        player.sendMessage("§e" + cmd + " list");
        player.sendMessage("§7Both sides give each other's buyers the same discount in their shops, paid from the bank of the shop's nation or town.");
    }

    // ---------------------------------------------------------------- add (offer)

    @Override
    protected void add(Player player, PolicyHolder holder, String[] args) {
        if (args.length != 4 && args.length != 5) {
            player.sendMessage(usage("add <nation:Name|town:Name> <item|all> <%> [30m|2h|7d]"));
            return;
        }
        PolicyHolder partner = resolvePartner(player, args[1]);
        if (partner == null) {
            return;
        }
        if (partner.equals(holder)) {
            player.sendMessage("§c[TW] You cannot make a trade agreement with yourself.");
            return;
        }

        ItemArg item = parseItem(args[2]);
        if (item == null) {
            player.sendMessage("§c[TW] Unknown item '" + args[2] + "'. Use an item name like IRON_INGOT, or 'all'.");
            return;
        }

        double percentage;
        try {
            percentage = Double.parseDouble(args[3]);
        } catch (NumberFormatException e) {
            player.sendMessage("§c[TW] Discount percentage must be a valid number.");
            return;
        }
        double max = Agreements.maxPercentage(plugin);
        if (!Double.isFinite(percentage) || percentage <= 0.0 || percentage > max) {
            player.sendMessage("§c[TW] Discount percentage must be greater than 0 and no more than " + PolicyRules.formatPercent(max) + "%.");
            return;
        }

        long duration = 0L;
        if (args.length == 5) {
            try {
                duration = PolicyRules.parseDurationMillis(args[4]);
            } catch (NumberFormatException | ArithmeticException e) {
                player.sendMessage("§c[TW] Invalid duration '" + args[4] + "'. Use e.g. 90 (minutes), 30m, 2h or 7d.");
                return;
            } catch (IllegalArgumentException e) {
                player.sendMessage("§c[TW] Duration must be greater than 0.");
                return;
            }
        }

        long now = System.currentTimeMillis();
        String conflict = Agreements.conflict(plugin, holder, partner, now);
        if (conflict != null) {
            player.sendMessage("§c[TW] " + conflict);
            return;
        }

        Agreements.pruneExpiredProposals(plugin, now);
        AgreementProposal proposal = new AgreementProposal(holder, partner, item.item(), percentage, duration, now);
        plugin.getData().proposals.removeIf(p -> p.sameDeal(proposal));
        plugin.getData().proposals.add(proposal);
        plugin.getData().saveData();

        String timeout = PolicyRules.formatRemaining(now + Agreements.proposalTimeoutMillis(plugin), now);
        player.sendMessage("§a[TW] Trade agreement offered to the " + partner.label() + ": " + terms(proposal)
                + ". They have " + timeout + " to accept.");
        Agreements.notifyManagers(partner, offerMessage(proposal));
    }

    private static Component offerMessage(AgreementProposal p) {
        String reply = p.to().scope().command() + " agreement %s " + p.from().key() + " " + itemArg(p.item());
        return Component.text("[TradeWar] ", NamedTextColor.GOLD)
                .append(Component.text("The " + p.from().label() + " offers a trade agreement: ", NamedTextColor.YELLOW))
                .append(Component.text(terms(p), NamedTextColor.GREEN))
                .append(Component.text(", the same discount both ways. ", NamedTextColor.YELLOW))
                .append(button("[Accept]", NamedTextColor.GREEN, String.format(reply, "accept")))
                .append(Component.space())
                .append(button("[Deny]", NamedTextColor.RED, String.format(reply, "deny")));
    }

    private static Component button(String label, NamedTextColor color, String command) {
        return Component.text(label, color, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(command, NamedTextColor.GRAY)));
    }

    // ---------------------------------------------------------------- accept / deny

    @Override
    protected void extra(Player player, PolicyHolder holder, String action, String[] args) {
        if (args.length != 2 && args.length != 3) {
            player.sendMessage(usage(action + " <nation:Name|town:Name> [item|all]"));
            return;
        }
        ItemArg item = null;
        if (args.length == 3) {
            item = parseItem(args[2]);
            if (item == null) {
                player.sendMessage("§c[TW] Unknown item '" + args[2] + "'.");
                return;
            }
        }

        long now = System.currentTimeMillis();
        Agreements.pruneExpiredProposals(plugin, now);
        ItemArg itemFilter = item;
        List<AgreementProposal> matches = plugin.getData().proposals.stream()
                .filter(p -> p.to().equals(holder) && matchesHolder(p.from(), args[1]))
                .filter(p -> itemFilter == null || TradeAgreement.sameItem(p.item(), itemFilter.item()))
                .toList();
        if (matches.isEmpty()) {
            player.sendMessage("§c[TW] No pending trade agreement offer from '" + args[1] + "'.");
            return;
        }

        if (action.equals("deny")) {
            plugin.getData().proposals.removeAll(matches);
            plugin.getData().saveData();
            for (AgreementProposal p : matches) {
                player.sendMessage("§e[TW] Denied the trade agreement offer from the " + p.from().label() + " (" + terms(p) + ").");
                Agreements.notifyManagers(p.from(), Component.text("[TradeWar] The " + holder.label()
                        + " denied your trade agreement offer (" + terms(p) + ").", NamedTextColor.RED));
            }
            return;
        }

        if (matches.size() > 1) {
            player.sendMessage("§e[TW] There are several offers from " + args[1] + ". Pick one by item:");
            for (AgreementProposal p : matches) {
                player.sendMessage("§e- " + scope.command() + " agreement accept " + p.from().key() + " " + itemArg(p.item())
                        + " §7(" + terms(p) + ")");
            }
            return;
        }

        AgreementProposal proposal = matches.get(0);
        String conflict = Agreements.conflict(plugin, holder, proposal.from(), now);
        if (conflict != null) {
            player.sendMessage("§c[TW] " + conflict);
            return;
        }
        Agreements.sign(plugin, proposal, now);

        player.sendMessage("§a[TW] Trade agreement signed with the " + proposal.from().label() + ": " + terms(proposal) + ".");
        Agreements.notifyManagers(proposal.from(), Component.text("[TradeWar] The " + holder.label()
                + " accepted your trade agreement (" + terms(proposal) + ").", NamedTextColor.GREEN));
        Bukkit.broadcastMessage("§l[TradeWar] §a\uD83E\uDD1D " + announceName(proposal.from()) + " §eand the §f" + holder.label()
                + " §ehave signed a trade agreement: §a" + terms(proposal) + "§e!");
        playGlobalAlert();
        DiscordWebhook.sendEmbed(plugin, "Trade Agreement Signed", Agreements.DISCORD_GREEN, new String[][]{
                {"Offered By", proposal.from().label()},
                {"Accepted By", holder.label() + " (" + player.getName() + ")"},
                {"Item", proposal.itemLabel()},
                {"Discount", String.format(Locale.ROOT, "%.2f%%", proposal.percentage())},
                {"Duration", proposal.durationMillis() > 0 ? PolicyRules.formatRemaining(now + proposal.durationMillis(), now) : "Permanent"}
        });
    }

    // ---------------------------------------------------------------- remove

    @Override
    protected void remove(Player player, PolicyHolder holder, String[] args) {
        if (args.length != 2 && args.length != 3) {
            player.sendMessage(usage("remove <nation:Name|town:Name|all> [item|all]"));
            return;
        }
        PolicySet policies = plugin.getData().get(holder);
        List<TradeAgreement> own = policies == null ? List.of() : List.copyOf(policies.agreements);

        if (args[1].equalsIgnoreCase("all")) {
            boolean withdrew = plugin.getData().proposals.removeIf(p -> p.from().equals(holder));
            Set<PolicyHolder> partners = new LinkedHashSet<>();
            own.forEach(a -> partners.add(a.partner()));
            if (partners.isEmpty() && !withdrew) {
                player.sendMessage("§e[TW] You have no trade agreements or offers to remove.");
                return;
            }
            for (PolicyHolder partner : partners) {
                List<TradeAgreement> ended = Agreements.end(plugin, holder, partner, a -> true);
                announceEnded(player, holder, partner, String.join(", ", ended.stream().map(TradeAgreement::itemLabel).toList()));
            }
            plugin.getData().saveData();
            Agreements.refreshMaps(plugin);
            player.sendMessage("§a[TW] All trade agreements" + (withdrew ? " and offers" : "") + " ended.");
            return;
        }

        ItemArg item = null;
        if (args.length == 3) {
            item = parseItem(args[2]);
            if (item == null) {
                player.sendMessage("§c[TW] Unknown item '" + args[2] + "'.");
                return;
            }
        }
        ItemArg itemFilter = item;

        // Match stored entries so agreements with since-deleted holders can still be removed.
        Set<PolicyHolder> partners = new LinkedHashSet<>();
        for (TradeAgreement agreement : own) {
            if (matchesHolder(agreement.partner(), args[1]) && (itemFilter == null || TradeAgreement.sameItem(agreement.item(), itemFilter.item()))) {
                partners.add(agreement.partner());
            }
        }
        List<AgreementProposal> offers = plugin.getData().proposals.stream()
                .filter(p -> p.from().equals(holder) && matchesHolder(p.to(), args[1]))
                .filter(p -> itemFilter == null || TradeAgreement.sameItem(p.item(), itemFilter.item()))
                .toList();
        if (partners.isEmpty() && offers.isEmpty()) {
            player.sendMessage("§c[TW] You have no trade agreement or offer with '" + args[1] + "'"
                    + (itemFilter == null ? "" : " on " + TradeAgreement.itemLabel(itemFilter.item())) + ".");
            return;
        }

        plugin.getData().proposals.removeAll(offers);
        for (AgreementProposal offer : offers) {
            player.sendMessage("§e[TW] Withdrew your offer to the " + offer.to().label() + " (" + terms(offer) + ").");
        }
        for (PolicyHolder partner : partners) {
            List<TradeAgreement> ended = Agreements.end(plugin, holder, partner,
                    a -> itemFilter == null || TradeAgreement.sameItem(a.item(), itemFilter.item()));
            String what = String.join(", ", ended.stream().map(TradeAgreement::itemLabel).toList());
            player.sendMessage("§a[TW] Ended trade agreement with the " + partner.label() + " (" + what + ").");
            announceEnded(player, holder, partner, what);
        }
        plugin.getData().saveData();
        Agreements.refreshMaps(plugin);
    }

    private void announceEnded(Player player, PolicyHolder holder, PolicyHolder partner, String what) {
        Bukkit.broadcastMessage("§l[TradeWar] " + announceName(holder) + " §ehas ended its trade agreement with the §f"
                + partner.label() + " §e(" + what + ").");
        Agreements.notifyManagers(partner, Component.text("[TradeWar] The " + holder.label()
                + " ended its trade agreement with you (" + what + ").", NamedTextColor.YELLOW));
        DiscordWebhook.sendEmbed(plugin, "Trade Agreement Ended", 16753920, new String[][]{
                {"Ended By", holder.label() + " (" + player.getName() + ")"}, {"Partner", partner.label()}, {"Items", what}});
    }

    // ---------------------------------------------------------------- list

    @Override
    protected void list(Player player, PolicyHolder holder) {
        long now = System.currentTimeMillis();
        Agreements.pruneExpiredProposals(plugin, now);
        PolicySet policies = plugin.getData().get(holder);
        List<TradeAgreement> active = new ArrayList<>(policies == null ? List.of() : policies.agreements);
        active.removeIf(a -> a.isExpired(now));
        active.sort(Comparator.comparing(TradeAgreement::partnerName, String.CASE_INSENSITIVE_ORDER));
        List<AgreementProposal> incoming = plugin.getData().proposals.stream().filter(p -> p.to().equals(holder)).toList();
        List<AgreementProposal> outgoing = plugin.getData().proposals.stream().filter(p -> p.from().equals(holder)).toList();

        if (active.isEmpty() && incoming.isEmpty() && outgoing.isEmpty()) {
            player.sendMessage("§e[TW] The " + holder.label() + " has no trade agreements.");
            return;
        }
        player.sendMessage("§6--- " + holder.label() + " Trade Agreements ---");
        for (TradeAgreement agreement : active) {
            player.sendMessage("§a- " + describe(agreement, now));
        }
        if (!incoming.isEmpty()) {
            player.sendMessage("§6Offers to you:");
            for (AgreementProposal p : incoming) {
                String reply = scope.command() + " agreement %s " + p.from().key() + " " + itemArg(p.item());
                player.sendMessage(Component.text("- " + p.from().key() + " ", NamedTextColor.YELLOW)
                        .append(Component.text(terms(p) + " ", NamedTextColor.WHITE))
                        .append(button("[Accept]", NamedTextColor.GREEN, String.format(reply, "accept")))
                        .append(Component.space())
                        .append(button("[Deny]", NamedTextColor.RED, String.format(reply, "deny"))));
            }
        }
        if (!outgoing.isEmpty()) {
            player.sendMessage("§6Your offers, waiting for an answer:");
            for (AgreementProposal p : outgoing) {
                player.sendMessage("§7- " + p.to().key() + " §f" + terms(p));
            }
        }
    }

    /** e.g. {@code nation:Spain §f10% §eoff §fIRON_INGOT §e(6d 23h)}; shared with the Towny status screen. */
    static String describe(TradeAgreement agreement, long now) {
        return agreement.partnerType() + ":" + agreement.partnerName() + " §f" + PolicyRules.formatPercent(agreement.percentage())
                + "% §eoff §f" + agreement.itemLabel() + " §e(" + PolicyRules.formatRemaining(agreement.expiryTime(), now) + ")";
    }

    /** e.g. {@code 10% off IRON_INGOT (7d)}. */
    private static String terms(AgreementProposal p) {
        String duration = p.durationMillis() > 0 ? PolicyRules.formatRemaining(p.createdAt() + p.durationMillis(), p.createdAt()) : "permanent";
        return PolicyRules.formatPercent(p.percentage()) + "% off " + p.itemLabel() + " (" + duration + ")";
    }

    // ---------------------------------------------------------------- parsing

    /**
     * {@code nation:X} / {@code town:X}, or a bare name tried as a nation first, then a town. A town in a nation
     * cannot sign agreements itself, so it is refused with a pointer to its nation.
     */
    private static PolicyHolder resolvePartner(Player player, String raw) {
        String name;
        Nation nation = null;
        Town town = null;
        if ((name = stripPrefix(raw, PolicyRules.NATION_PREFIX)) != null) {
            nation = findNation(name);
        } else if ((name = stripPrefix(raw, PolicyRules.TOWN_PREFIX)) != null) {
            town = findTown(name);
        } else {
            nation = findNation(raw);
            if (nation == null) {
                town = findTown(raw);
            }
        }
        if (nation != null) {
            return new PolicyHolder(PolicyScope.NATION, nation.getName());
        }
        if (town == null) {
            player.sendMessage("§c[TW] No nation or town named '" + raw + "'.");
            return null;
        }
        Nation townNation = town.getNationOrNull();
        if (townNation != null) {
            player.sendMessage("§c[TW] " + town.getName() + " is part of the Nation of " + townNation.getName()
                    + ", which handles its trade. Offer the agreement to nation:" + townNation.getName() + " instead.");
            return null;
        }
        return new PolicyHolder(PolicyScope.TOWN, town.getName());
    }

    /** Whether a stored holder matches {@code nation:X}, {@code town:X} or a bare {@code X}. */
    private static boolean matchesHolder(PolicyHolder holder, String raw) {
        String name;
        if ((name = stripPrefix(raw, PolicyRules.NATION_PREFIX)) != null) {
            return holder.scope() == PolicyScope.NATION && holder.name().equalsIgnoreCase(name);
        }
        if ((name = stripPrefix(raw, PolicyRules.TOWN_PREFIX)) != null) {
            return holder.scope() == PolicyScope.TOWN && holder.name().equalsIgnoreCase(name);
        }
        return holder.name().equalsIgnoreCase(raw);
    }

    /** {@code all} (item null) or a valid item Material; null if neither. */
    private static ItemArg parseItem(String raw) {
        if (raw.equalsIgnoreCase("all")) {
            return new ItemArg(null);
        }
        Material material = Material.matchMaterial(raw);
        if (material == null || !material.isItem() || material.isAir()) {
            return null;
        }
        return new ItemArg(material.name());
    }

    private static String itemArg(String item) {
        return item == null ? "all" : item;
    }

    private record ItemArg(String item) {
    }

    // ---------------------------------------------------------------- tab completion

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length == 1) {
            return filterByStart(List.of("add", "remove", "list", "accept", "deny"), args[0]);
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        PolicyHolder own = senderHolder(sender);
        switch (action) {
            case "add" -> {
                if (args.length == 2) {
                    List<String> targets = new ArrayList<>();
                    nationNames().forEach(n -> targets.add(PolicyRules.NATION_PREFIX + n));
                    for (Town town : com.palmergames.bukkit.towny.TownyAPI.getInstance().getTowns()) {
                        if (!town.hasNation()) {
                            targets.add(PolicyRules.TOWN_PREFIX + town.getName());
                        }
                    }
                    if (own != null) {
                        targets.remove(own.key());
                    }
                    return filterByStart(targets, args[1]);
                }
                if (args.length == 3) {
                    return itemSuggestions(args[2]);
                }
                if (args.length == 4) {
                    return filterByStart(List.of("5", "10", "15", "20", "25"), args[3]);
                }
                if (args.length == 5) {
                    return filterByStart(List.of("30m", "1h", "12h", "1d", "7d"), args[4]);
                }
            }
            case "accept", "deny" -> {
                if (own == null) {
                    return List.of();
                }
                List<AgreementProposal> incoming = plugin.getData().proposals.stream().filter(p -> p.to().equals(own)).toList();
                if (args.length == 2) {
                    return filterByStart(incoming.stream().map(p -> p.from().key()).distinct().toList(), args[1]);
                }
                if (args.length == 3) {
                    return filterByStart(incoming.stream().filter(p -> matchesHolder(p.from(), args[1]))
                            .map(p -> itemArg(p.item())).distinct().toList(), args[2]);
                }
            }
            case "remove" -> {
                if (own == null) {
                    return List.of();
                }
                PolicySet policies = plugin.getData().get(own);
                List<String> partners = new ArrayList<>();
                List<String> items = new ArrayList<>();
                if (policies != null) {
                    for (TradeAgreement a : policies.agreements) {
                        partners.add(a.partner().key());
                        if (args.length == 3 && matchesHolder(a.partner(), args[1])) {
                            items.add(itemArg(a.item()));
                        }
                    }
                }
                for (AgreementProposal p : plugin.getData().proposals) {
                    if (p.from().equals(own)) {
                        partners.add(p.to().key());
                        if (args.length == 3 && matchesHolder(p.to(), args[1])) {
                            items.add(itemArg(p.item()));
                        }
                    }
                }
                if (args.length == 2) {
                    partners.add(0, "all");
                    return filterByStart(partners.stream().distinct().toList(), args[1]);
                }
                if (args.length == 3) {
                    return filterByStart(items.stream().distinct().toList(), args[2]);
                }
            }
            default -> {
                return List.of();
            }
        }
        return List.of();
    }

    private static List<String> itemSuggestions(String prefix) {
        List<String> out = new ArrayList<>();
        out.add("all");
        if (!prefix.isEmpty()) {
            out.addAll(filterByStart(ALL_ITEMS, prefix));
        }
        return filterByStart(out, prefix);
    }

    /** The holder the sender belongs to at this command's scope, quietly. */
    private PolicyHolder senderHolder(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            return null;
        }
        var resident = com.palmergames.bukkit.towny.TownyAPI.getInstance().getResident(player);
        PolicyHolder holder = PolicyHolder.governing(resident == null ? null : resident.getTownOrNull());
        return holder != null && holder.scope() == scope ? holder : null;
    }
}
