package com.nextinngames.tradeWar.policy;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradeAgreementTest {

    private static final long NOW = 1_000_000_000L;
    private static final PolicyHolder SPAIN = new PolicyHolder(PolicyScope.NATION, "Spain");
    private static final PolicyHolder ITALY = new PolicyHolder(PolicyScope.NATION, "Italy");
    private static final PolicyHolder FREEPORT = new PolicyHolder(PolicyScope.TOWN, "Freeport");

    @Test
    void discountAppliesOnlyToThePartnerAndCoveredItem() {
        List<TradeAgreement> agreements = List.of(new TradeAgreement(Tariff.NATION, "Spain", "IRON_INGOT", 10.0, 0L));
        assertEquals(10.0, PolicyRules.applicableDiscount(agreements, SPAIN, "IRON_INGOT", NOW));
        assertEquals(0.0, PolicyRules.applicableDiscount(agreements, SPAIN, "GOLD_INGOT", NOW));
        assertEquals(0.0, PolicyRules.applicableDiscount(agreements, ITALY, "IRON_INGOT", NOW));
        assertEquals(0.0, PolicyRules.applicableDiscount(agreements, null, "IRON_INGOT", NOW));
    }

    @Test
    void partnerNameMatchesCaseInsensitivelyButTypeMustMatch() {
        List<TradeAgreement> agreements = List.of(new TradeAgreement(Tariff.NATION, "spain", null, 5.0, 0L));
        assertEquals(5.0, PolicyRules.applicableDiscount(agreements, SPAIN, "STONE", NOW));
        assertEquals(0.0, PolicyRules.applicableDiscount(agreements, new PolicyHolder(PolicyScope.TOWN, "Spain"), "STONE", NOW));
    }

    @Test
    void bestMatchingAgreementWinsAndDiscountsDoNotStack() {
        List<TradeAgreement> agreements = List.of(
                new TradeAgreement(Tariff.NATION, "Spain", null, 5.0, 0L),
                new TradeAgreement(Tariff.NATION, "Spain", "IRON_INGOT", 15.0, 0L));
        assertEquals(15.0, PolicyRules.applicableDiscount(agreements, SPAIN, "IRON_INGOT", NOW));
        assertEquals(5.0, PolicyRules.applicableDiscount(agreements, SPAIN, "OAK_LOG", NOW));
    }

    @Test
    void expiredAgreementGivesNoDiscount() {
        List<TradeAgreement> agreements = List.of(new TradeAgreement(Tariff.TOWN, "Freeport", null, 20.0, NOW - 1));
        assertEquals(0.0, PolicyRules.applicableDiscount(agreements, FREEPORT, "STONE", NOW));
    }

    @Test
    void putAgreementReplacesSamePartnerAndItemOnly() {
        PolicySet set = new PolicySet();
        set.putAgreement(new TradeAgreement(Tariff.NATION, "Spain", "IRON_INGOT", 10.0, 0L));
        set.putAgreement(new TradeAgreement(Tariff.NATION, "Spain", null, 5.0, 0L));
        set.putAgreement(new TradeAgreement(Tariff.NATION, "SPAIN", "iron_ingot", 12.0, 0L));
        assertEquals(2, set.agreements.size());
        assertEquals(12.0, PolicyRules.applicableDiscount(set.agreements, SPAIN, "IRON_INGOT", NOW));
        assertFalse(set.isEmpty());
        assertTrue(set.hasActiveAgreementWith(SPAIN, NOW));
        assertFalse(set.hasActiveAgreementWith(ITALY, NOW));
    }

    @Test
    void agreementSurvivesYamlRoundTrip() {
        TradeAgreement all = new TradeAgreement(Tariff.TOWN, "Freeport", null, 7.5, 123L);
        TradeAgreement iron = new TradeAgreement(Tariff.NATION, "Spain", "IRON_INGOT", 10.0, 0L);
        assertEquals(all, TradeAgreement.fromMap(all.toMap()));
        assertEquals(iron, TradeAgreement.fromMap(iron.toMap()));
        assertEquals("ALL", all.toMap().get("item"));
    }

    @Test
    void proposalSurvivesYamlRoundTrip() {
        AgreementProposal proposal = new AgreementProposal(ITALY, FREEPORT, "IRON_INGOT", 10.0, 7_200_000L, NOW);
        assertEquals(proposal, AgreementProposal.fromMap(proposal.toMap()));
        assertTrue(proposal.isExpired(NOW + 10_000L, 5_000L));
        assertFalse(proposal.isExpired(NOW + 1_000L, 5_000L));
        assertTrue(proposal.isBetween(FREEPORT, ITALY));
    }

    @Test
    void holderKeysParseAndCompareIgnoringCase() {
        assertEquals(SPAIN, PolicyHolder.fromKey("nation:spain"));
        assertEquals(FREEPORT, PolicyHolder.fromKey("TOWN:Freeport"));
        assertEquals(SPAIN.hashCode(), new PolicyHolder(PolicyScope.NATION, "SPAIN").hashCode());
        assertNull(PolicyHolder.fromKey("player:Bob"));
        assertNull(PolicyHolder.fromKey("Spain"));
        assertNull(PolicyHolder.fromKey("nation:"));
        assertEquals("nation:Spain", SPAIN.key());
    }
}
