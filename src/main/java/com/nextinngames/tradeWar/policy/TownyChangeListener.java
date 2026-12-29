package com.nextinngames.tradeWar.policy;

import com.nextinngames.tradeWar.TradeWar;
import com.palmergames.bukkit.towny.event.DeleteNationEvent;
import com.palmergames.bukkit.towny.event.DeleteTownEvent;
import com.palmergames.bukkit.towny.event.NationAddTownEvent;
import com.palmergames.bukkit.towny.event.NationRemoveTownEvent;
import com.palmergames.bukkit.towny.event.RenameNationEvent;
import com.palmergames.bukkit.towny.event.RenameTownEvent;
import com.palmergames.bukkit.towny.object.Resident;
import com.palmergames.bukkit.towny.object.Town;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.Set;

/**
 * Keeps trade policies in step with Towny: renames carry policies over, deletions drop the holder's own policies,
 * and a town's own policies pause while it is in a nation (the nation's apply instead) and resume when it leaves.
 */
public class TownyChangeListener implements Listener {
    private final TradeWar plugin;

    public TownyChangeListener(TradeWar plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTownJoinNation(NationAddTownEvent event) {
        notifyTown(event.getTown(), "§e[TradeWar] Your town's own tariffs, sanctions and embargoes are paused while it is part of the Nation of "
                + event.getNation().getName() + ". The nation's trade policy now applies.");
        // Agreements are not paused but ended: the partner agreed with the town, not with its new nation.
        PolicyHolder town = new PolicyHolder(PolicyScope.TOWN, event.getTown().getName());
        Set<PolicyHolder> partners = plugin.getData().dropAgreements(town);
        if (!partners.isEmpty()) {
            plugin.getData().saveData();
            for (PolicyHolder partner : partners) {
                Bukkit.broadcastMessage("§l[TradeWar] §eThe trade agreement between the §f" + town.label() + " §eand the §f"
                        + partner.label() + " §ehas ended: " + town.name() + " joined the Nation of " + event.getNation().getName() + ".");
            }
        }
        refreshMaps();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTownLeaveNation(NationRemoveTownEvent event) {
        notifyTown(event.getTown(), "§e[TradeWar] Your town has left its nation: its own tariffs, sanctions and embargoes apply again (/t tariff list).");
        refreshMaps();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTownRename(RenameTownEvent event) {
        plugin.getData().rename(PolicyScope.TOWN, event.getOldName(), event.getTown().getName());
        refreshMaps();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onNationRename(RenameNationEvent event) {
        plugin.getData().rename(PolicyScope.NATION, event.getOldName(), event.getNation().getName());
        refreshMaps();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTownDelete(DeleteTownEvent event) {
        plugin.getData().dropAgreements(new PolicyHolder(PolicyScope.TOWN, event.getTownName())); // Also drops pending offers.
        plugin.getData().townPolicies.remove(event.getTownName());
        plugin.getData().saveData();
        refreshMaps();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onNationDelete(DeleteNationEvent event) {
        plugin.getData().dropAgreements(new PolicyHolder(PolicyScope.NATION, event.getNationName())); // Also drops pending offers.
        plugin.getData().nationPolicies.remove(event.getNationName());
        plugin.getData().saveData();
        refreshMaps();
    }

    private void notifyTown(Town town, String message) {
        PolicySet own = plugin.getData().townPolicies.get(town.getName());
        if (own == null || own.isEmpty()) {
            return;
        }
        for (Resident resident : town.getResidents()) {
            Player player = resident.getPlayer();
            if (player != null) {
                player.sendMessage(message);
            }
        }
    }

    private void refreshMaps() {
        plugin.getBlueMapIntegration().ifPresent(bm -> bm.fullRefresh());
        plugin.getPl3xMapIntegration().ifPresent(pm -> pm.fullRefresh());
    }
}
