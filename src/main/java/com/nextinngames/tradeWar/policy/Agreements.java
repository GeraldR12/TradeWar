package com.nextinngames.tradeWar.policy;

import com.nextinngames.tradeWar.DiscordWebhook;
import com.nextinngames.tradeWar.TradeWar;
import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.object.Nation;
import com.palmergames.bukkit.towny.object.Resident;
import com.palmergames.bukkit.towny.object.Town;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Trade agreement bookkeeping shared by the agreement command, the other policy commands, the shop listener
 * and the Towny listener.
 * <p>
 * An agreement is stored twice, once in each side's {@link PolicySet}, with the other side as partner,
 * so each side's shops can look up their own discounts. Every change here keeps both copies in step.
 */
public final class Agreements {
    static final int DISCORD_GREEN = 3066993;
    private static final long DEFAULT_PROPOSAL_TIMEOUT = 24L * 60L * 60L * 1000L;
    private static final double DEFAULT_MAX_PERCENTAGE = 50.0;

    private Agreements() {
    }

    /** Signs a proposal: both sides get their copy. Replaces an existing agreement on the same item. */
    static void sign(TradeWar plugin, AgreementProposal proposal, long now) {
        long expiry = proposal.durationMillis() > 0 ? now + proposal.durationMillis() : 0L;
        plugin.getData().getOrCreate(proposal.from()).putAgreement(new TradeAgreement(
                proposal.to().targetType(), proposal.to().name(), proposal.item(), proposal.percentage(), expiry));
        plugin.getData().getOrCreate(proposal.to()).putAgreement(new TradeAgreement(
                proposal.from().targetType(), proposal.from().name(), proposal.item(), proposal.percentage(), expiry));
        plugin.getData().proposals.removeIf(p -> p.sameDeal(proposal));
        plugin.getData().saveData();
        refreshMaps(plugin);
    }

    /**
     * Ends the agreements between {@code a} and {@code b} matching {@code which} (both copies), and drops pending
     * proposals between them when {@code which} accepts everything.
     *
     * @return a's copies of the ended agreements
     */
    static List<TradeAgreement> end(TradeWar plugin, PolicyHolder a, PolicyHolder b, Predicate<TradeAgreement> which) {
        List<TradeAgreement> ended = new ArrayList<>();
        PolicySet aSet = plugin.getData().get(a);
        if (aSet != null) {
            aSet.agreements.removeIf(agreement -> {
                if (agreement.isWith(b) && which.test(agreement)) {
                    ended.add(agreement);
                    return true;
                }
                return false;
            });
            plugin.getData().pruneIfEmpty(a);
        }
        PolicySet bSet = plugin.getData().get(b);
        if (bSet != null) {
            for (TradeAgreement mine : ended) {
                bSet.agreements.removeIf(theirs -> theirs.isWith(a) && TradeAgreement.sameItem(theirs.item(), mine.item()));
            }
            plugin.getData().pruneIfEmpty(b);
        }
        return ended;
    }

    /**
     * Called when {@code actor} sanctions or embargoes {@code other}: any agreement between them is broken.
     */
    public static void breakForHostility(TradeWar plugin, PolicyHolder actor, PolicyHolder other, String action) {
        if (actor == null || other == null || actor.equals(other)) {
            return;
        }
        List<TradeAgreement> ended = end(plugin, actor, other, a -> true);
        boolean hadProposals = plugin.getData().proposals.removeIf(p -> p.isBetween(actor, other));
        if (ended.isEmpty() && !hadProposals) {
            return;
        }
        plugin.getData().saveData();
        refreshMaps(plugin);
        if (ended.isEmpty()) {
            return;
        }
        Bukkit.broadcastMessage("§l[TradeWar] §eThe " + actor.label() + " §cbroke §eits trade agreement with the §f"
                + other.label() + " §eby declaring " + action + "!");
        DiscordWebhook.sendEmbed(plugin, "Trade Agreement Broken", 16711680, new String[][]{
                {"Broken By", actor.label()}, {"Partner", other.label()}, {"Reason", action}});
    }

    /**
     * Why {@code a} and {@code b} cannot have a trade agreement right now (a tariff, sanction or embargo between
     * them in either direction), or null if nothing stands in the way.
     */
    static String conflict(TradeWar plugin, PolicyHolder a, PolicyHolder b, long now) {
        String reason = hostility(plugin.getData().get(a), b, now);
        if (reason != null) {
            return "Your " + a.scope().label().toLowerCase(Locale.ROOT) + " has " + reason + " the " + b.label()
                    + ". Remove it before making a trade agreement.";
        }
        reason = hostility(plugin.getData().get(b), a, now);
        if (reason != null) {
            return "The " + b.label() + " has " + reason + " you. They must remove it before you can make a trade agreement.";
        }
        return null;
    }

    private static String hostility(PolicySet policies, PolicyHolder other, long now) {
        if (policies == null) {
            return null;
        }
        if (other.scope() == PolicyScope.NATION && PolicyRules.isEmbargoed(policies.embargoes, other.name())) {
            return "an embargo against";
        }
        for (String key : policies.sanctions) {
            String town = PolicySubCommand.stripPrefix(key, PolicyRules.TOWN_PREFIX);
            if (town != null && other.equals(governingTarget(Tariff.TOWN, town))) {
                return "a sanction on";
            }
        }
        for (Tariff tariff : policies.tariffs) {
            if (!tariff.isExpired(now) && other.equals(governingTarget(tariff.targetType(), tariff.targetName()))) {
                return "a tariff on";
            }
        }
        return null;
    }

    /**
     * The holder a tariff/sanction target falls under: the nation itself, or for a town, its nation or the town.
     * Falls back to the stored name if the target no longer exists.
     */
    static PolicyHolder governingTarget(String targetType, String targetName) {
        if (Tariff.TOWN.equals(targetType)) {
            Town town = TownyAPI.getInstance().getTown(targetName);
            return town != null ? PolicyHolder.governing(town) : new PolicyHolder(PolicyScope.TOWN, targetName);
        }
        Nation nation = TownyAPI.getInstance().getNation(targetName);
        return new PolicyHolder(PolicyScope.NATION, nation != null ? nation.getName() : targetName);
    }

    /** Sends {@code message} to the online players who may accept agreements for {@code holder}. */
    static void notifyManagers(PolicyHolder holder, Component message) {
        if (holder.scope() == PolicyScope.NATION) {
            Nation nation = TownyAPI.getInstance().getNation(holder.name());
            Town capital = nation == null ? null : nation.getCapital();
            if (capital == null) {
                return;
            }
            for (Resident resident : capital.getResidents()) {
                if (resident.isKing() || resident.hasPermissionNode("towny.command.nation.agreement")) {
                    send(resident, message);
                }
            }
        } else {
            Town town = TownyAPI.getInstance().getTown(holder.name());
            if (town == null) {
                return;
            }
            for (Resident resident : town.getResidents()) {
                if (resident.isMayor() || resident.hasPermissionNode("towny.command.town.agreement")) {
                    send(resident, message);
                }
            }
        }
    }

    private static void send(Resident resident, Component message) {
        Player player = resident.getPlayer();
        if (player != null) {
            player.sendMessage(message);
        }
    }

    static long proposalTimeoutMillis(TradeWar plugin) {
        String configured = plugin.getConfig().getString("agreements.proposal-timeout", "24h");
        try {
            return PolicyRules.parseDurationMillis(configured);
        } catch (RuntimeException e) {
            return DEFAULT_PROPOSAL_TIMEOUT;
        }
    }

    static double maxPercentage(TradeWar plugin) {
        double configured = plugin.getConfig().getDouble("agreements.max-percentage", DEFAULT_MAX_PERCENTAGE);
        return Double.isFinite(configured) && configured > 0.0 && configured <= 100.0 ? configured : DEFAULT_MAX_PERCENTAGE;
    }

    /** Drops proposals past the timeout. */
    static void pruneExpiredProposals(TradeWar plugin, long now) {
        long timeout = proposalTimeoutMillis(plugin);
        if (plugin.getData().proposals.removeIf(p -> p.isExpired(now, timeout))) {
            plugin.getData().saveData();
        }
    }

    static void refreshMaps(TradeWar plugin) {
        plugin.getBlueMapIntegration().ifPresent(bm -> bm.fullRefresh());
        plugin.getPl3xMapIntegration().ifPresent(pm -> pm.fullRefresh());
    }
}
