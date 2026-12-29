package com.nextinngames.tradeWar.policy;

import com.palmergames.bukkit.towny.object.Nation;
import com.palmergames.bukkit.towny.object.Town;

import java.util.Locale;

/**
 * A nation, or a town without a nation: the only things that can hold trade policies.
 * Names compare case-insensitively, like Towny's.
 */
public record PolicyHolder(PolicyScope scope, String name) {

    /**
     * The holder whose policies govern {@code town}: its nation if it has one, otherwise the town itself.
     */
    public static PolicyHolder governing(Town town) {
        if (town == null) {
            return null;
        }
        Nation nation = town.getNationOrNull();
        return nation != null ? new PolicyHolder(PolicyScope.NATION, nation.getName()) : new PolicyHolder(PolicyScope.TOWN, town.getName());
    }

    /** From a target type ({@code nation} / {@code town}) and name. */
    public static PolicyHolder of(String targetType, String name) {
        return new PolicyHolder(Tariff.NATION.equals(targetType) ? PolicyScope.NATION : PolicyScope.TOWN, name);
    }

    /** Parses {@link #key()}, or returns null. */
    public static PolicyHolder fromKey(String key) {
        if (key == null) {
            return null;
        }
        int colon = key.indexOf(':');
        if (colon <= 0 || colon == key.length() - 1) {
            return null;
        }
        String type = key.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!type.equals(Tariff.NATION) && !type.equals(Tariff.TOWN)) {
            return null;
        }
        return of(type, key.substring(colon + 1));
    }

    /** {@code nation} or {@code town}, as used by tariff and agreement targets. */
    public String targetType() {
        return scope == PolicyScope.NATION ? Tariff.NATION : Tariff.TOWN;
    }

    /** e.g. {@code nation:Cuba}. */
    public String key() {
        return targetType() + ":" + name;
    }

    /** e.g. {@code Nation of Cuba}. */
    public String label() {
        return scope.label() + " of " + name;
    }

    /** Name shown on map popups: nations are suffixed so they can't be mistaken for a town. */
    public String mapLabel() {
        return scope == PolicyScope.NATION ? name + " (nation)" : name;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PolicyHolder other && scope == other.scope && name.equalsIgnoreCase(other.name);
    }

    @Override
    public int hashCode() {
        return 31 * scope.hashCode() + name.toLowerCase(Locale.ROOT).hashCode();
    }
}
