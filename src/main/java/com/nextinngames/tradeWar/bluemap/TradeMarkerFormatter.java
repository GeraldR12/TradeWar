package com.nextinngames.tradeWar.bluemap;

import java.util.List;
import java.util.Locale;

public final class TradeMarkerFormatter {

    private TradeMarkerFormatter() {
    }

    public static String markerId(String townName) {
        return "town-" + townName.toLowerCase(Locale.ROOT);
    }

    public static String label(TradeStatus status) {
        String icon = switch (status.severity()) {
            case EMBARGO -> "⛔";
            case SANCTION -> "🔴";
            case TARIFF -> "🟠";
            case NONE -> "";
        };
        return (icon.isEmpty() ? "" : icon + " ") + status.townName();
    }

    public static String styleClass(TradeStatus.Severity severity) {
        return switch (severity) {
            case EMBARGO -> "tradewar-embargo";
            case SANCTION -> "tradewar-sanction";
            case TARIFF -> "tradewar-tariff";
            case NONE -> "tradewar-none";
        };
    }

    public static String detailHtml(TradeStatus status, long now) {
        StringBuilder sb = new StringBuilder();
        sb.append("<div class=\"tradewar-popup\"><b>").append(escape(status.townName())).append("</b><br/>");
        sb.append("<i>Restrictions: ").append(status.restrictions().size()).append("</i><br/><br/>");
        for (TradeRestriction r : status.restrictions()) {
            sb.append(section(r, now));
        }
        sb.append("</div>");
        return sb.toString();
    }

    public static String agreementMarkerId(String townName) {
        return "agreement-" + townName.toLowerCase(Locale.ROOT);
    }

    public static String agreementLabel(String townName) {
        return "\uD83E\uDD1D " + townName;
    }

    public static String agreementHtml(String townName, List<TradeStatusAggregator.AgreementEntry> agreements, long now) {
        StringBuilder sb = new StringBuilder();
        sb.append("<div class=\"tradewar-popup\"><b>").append(escape(townName)).append("</b><br/>");
        sb.append("<i>Trade agreements: ").append(agreements.size()).append("</i><br/><br/>");
        for (TradeStatusAggregator.AgreementEntry a : agreements) {
            sb.append("\uD83E\uDD1D <b>TRADE AGREEMENT</b><br/>")
                    .append("With: ").append(escape(a.partner())).append("<br/>")
                    .append(formatPercentage(a.percentage())).append("% off ")
                    .append(a.item() == null ? "all goods" : escape(a.item())).append(", both ways<br/>")
                    .append("Expires: ").append(expiryLabel(a.expiresAt(), now)).append("<br/><br/>");
        }
        sb.append("</div>");
        return sb.toString();
    }

    private static String section(TradeRestriction r, long now) {
        return switch (r.type()) {
            case EMBARGO -> "⛔ <b>EMBARGO</b><br/>Applied by: " + escape(r.appliedBy()) + "<br/><br/>";
            case SANCTION -> "🔴 <b>SANCTION</b><br/>Applied by: " + escape(r.appliedBy()) + "<br/><br/>";
            case TARIFF -> "🟠 <b>TARIFF</b><br/>"
                    + "Applied by: " + escape(r.appliedBy()) + "<br/>"
                    + formatPercentage(r.percentage()) + "% on all goods<br/>"
                    + "Expires: " + expiryLabel(r.expiresAt(), now) + "<br/><br/>";
        };
    }

    private static String expiryLabel(long expiresAt, long now) {
        if (expiresAt <= 0) {
            return "Permanent";
        }
        long remaining = expiresAt - now;
        if (remaining <= 0) {
            return "Expired";
        }
        long totalMinutes = (remaining + 59_999L) / 60_000L;
        long hours = totalMinutes / 60;
        long minutes = totalMinutes % 60;
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        return minutes + "m";
    }

    private static String formatPercentage(double value) {
        if (value == Math.rint(value)) {
            return Long.toString((long) value);
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
