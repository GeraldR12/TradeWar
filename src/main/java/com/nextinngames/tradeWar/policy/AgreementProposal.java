package com.nextinngames.tradeWar.policy;

import java.util.HashMap;
import java.util.Map;

/**
 * A trade agreement one holder has offered another, waiting for the other side to accept or deny it.
 */
public record AgreementProposal(
        PolicyHolder from,
        PolicyHolder to,
        String item,          // Material name, or null for all goods
        double percentage,
        long durationMillis,  // How long the agreement runs once signed (0 for permanent)
        long createdAt
) {
    public boolean isExpired(long now, long timeoutMillis) {
        return now - createdAt > timeoutMillis;
    }

    public boolean involves(PolicyHolder holder) {
        return from.equals(holder) || to.equals(holder);
    }

    public boolean isBetween(PolicyHolder a, PolicyHolder b) {
        return (from.equals(a) && to.equals(b)) || (from.equals(b) && to.equals(a));
    }

    /** Same sender, receiver and item: a newer proposal replaces it. */
    public boolean sameDeal(AgreementProposal other) {
        return from.equals(other.from) && to.equals(other.to) && TradeAgreement.sameItem(item, other.item);
    }

    public String itemLabel() {
        return TradeAgreement.itemLabel(item);
    }

    public AgreementProposal renamed(PolicyHolder oldHolder, PolicyHolder newHolder) {
        return new AgreementProposal(
                from.equals(oldHolder) ? newHolder : from,
                to.equals(oldHolder) ? newHolder : to,
                item, percentage, durationMillis, createdAt);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("from", from.key());
        map.put("to", to.key());
        map.put("item", item == null ? "ALL" : item);
        map.put("percentage", percentage);
        map.put("duration", durationMillis);
        map.put("created", createdAt);
        return map;
    }

    public static AgreementProposal fromMap(Map<?, ?> map) {
        PolicyHolder from = PolicyHolder.fromKey((String) map.get("from"));
        PolicyHolder to = PolicyHolder.fromKey((String) map.get("to"));
        if (from == null || to == null) {
            throw new IllegalArgumentException("Bad proposal holders: " + map);
        }
        return new AgreementProposal(
                from,
                to,
                TradeAgreement.parseItem((String) map.get("item")),
                ((Number) map.get("percentage")).doubleValue(),
                ((Number) map.get("duration")).longValue(),
                ((Number) map.get("created")).longValue()
        );
    }
}
