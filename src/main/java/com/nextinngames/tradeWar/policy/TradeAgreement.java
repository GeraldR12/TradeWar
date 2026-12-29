package com.nextinngames.tradeWar.policy;

import java.util.HashMap;
import java.util.Map;

/**
 * One side's copy of a signed trade agreement: the holder that stores it gives {@code percentage}% off
 * {@code item} (or all goods) in its shops to buyers governed by the partner. Both sides store a mirrored copy,
 * so the discount is the same in both directions.
 */
public record TradeAgreement(
        String partnerType, // "nation" or "town"
        String partnerName,
        String item,        // Material name, or null for all goods
        double percentage,
        long expiryTime     // Timestamp in milliseconds (0 for permanent)
) {
    public boolean isExpired(long now) {
        return expiryTime > 0 && now > expiryTime;
    }

    public PolicyHolder partner() {
        return PolicyHolder.of(partnerType, partnerName);
    }

    public boolean isWith(PolicyHolder holder) {
        return holder != null && partnerType.equals(holder.targetType()) && partnerName.equalsIgnoreCase(holder.name());
    }

    public boolean isWith(String type, String name) {
        return partnerType.equals(type) && partnerName.equalsIgnoreCase(name);
    }

    /** Whether this agreement covers {@code material} (a Material name). */
    public boolean covers(String material) {
        return item == null || item.equalsIgnoreCase(material);
    }

    /** Same partner and same item (or both all goods). */
    public boolean sameDeal(TradeAgreement other) {
        return isWith(other.partnerType, other.partnerName) && sameItem(item, other.item);
    }

    public String itemLabel() {
        return itemLabel(item);
    }

    public TradeAgreement withPartnerName(String newName) {
        return new TradeAgreement(partnerType, newName, item, percentage, expiryTime);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("partnerType", partnerType);
        map.put("partnerName", partnerName);
        map.put("item", item == null ? "ALL" : item);
        map.put("percentage", percentage);
        map.put("expiry", expiryTime);
        return map;
    }

    public static TradeAgreement fromMap(Map<?, ?> map) {
        return new TradeAgreement(
                (String) map.get("partnerType"),
                (String) map.get("partnerName"),
                parseItem((String) map.get("item")),
                ((Number) map.get("percentage")).doubleValue(),
                ((Number) map.get("expiry")).longValue()
        );
    }

    static String parseItem(String stored) {
        return stored == null || stored.equalsIgnoreCase("ALL") ? null : stored;
    }

    static boolean sameItem(String a, String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }

    /** {@code IRON_INGOT}, or {@code all goods}. */
    public static String itemLabel(String item) {
        return item == null ? "all goods" : item;
    }
}
