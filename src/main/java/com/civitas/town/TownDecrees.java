package com.civitas.town;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * R105 town decrees. Existing mayor settings (tax, immigration, auto-approval)
 * are listed and changed through their current Town fields. New decrees
 * {@code gathering}, {@code curfew} and {@code relief} persist on the town.
 * Missing saves keep defaults so older worlds keep R92/R104 behavior.
 */
public final class TownDecrees {
    public static final String TAX = "tax";
    public static final String IMMIGRATION = "immigration";
    public static final String AUTO = "auto";
    public static final String GATHERING = "gathering";
    public static final String CURFEW = "curfew";
    public static final String RELIEF = "relief";

    public static final boolean DEFAULT_GATHERING = true;
    public static final boolean DEFAULT_CURFEW = false;
    public static final boolean DEFAULT_RELIEF = true;

    private TownDecrees() {
    }

    public static List<String> names() {
        return List.of(TAX, IMMIGRATION, AUTO, GATHERING, CURFEW, RELIEF);
    }

    public static String canonicalName(String raw) {
        if (raw == null) {
            return null;
        }
        String name = raw.trim().toLowerCase(Locale.ROOT);
        return switch (name) {
            case TAX, "税率" -> TAX;
            case IMMIGRATION, "移民" -> IMMIGRATION;
            case AUTO, "autoapprove", "自动审批" -> AUTO;
            case GATHERING, "聚集" -> GATHERING;
            case CURFEW, "宵禁" -> CURFEW;
            case RELIEF, "救济" -> RELIEF;
            default -> null;
        };
    }

    public static String displayName(String canonical) {
        if (canonical == null) {
            return "";
        }
        return switch (canonical) {
            case TAX -> "税率";
            case IMMIGRATION -> "移民";
            case AUTO -> "自动审批";
            case GATHERING -> "聚集";
            case CURFEW -> "宵禁";
            case RELIEF -> "救济";
            default -> canonical;
        };
    }

    public static boolean gatheringEnabled(Town town) {
        return town == null || town.gatheringEnabled;
    }

    public static boolean curfewEnabled(Town town) {
        return town != null && town.curfewEnabled;
    }

    public static boolean reliefEnabled(Town town) {
        return town == null || town.reliefEnabled;
    }

    public static boolean night(long dayTime) {
        long time = Math.floorMod(dayTime, 24000L);
        return time >= 13000L && time <= 23000L;
    }

    public static boolean gatheringAllowed(Town town, long dayTime) {
        if (!gatheringEnabled(town)) {
            return false;
        }
        return !(curfewEnabled(town) && night(dayTime));
    }

    public static boolean isMayor(Town town, UUID actor) {
        return town != null && actor != null && town.founder != null && town.founder.equals(actor);
    }

    public static String currentValue(Town town, String canonical) {
        if (town == null || canonical == null) {
            return "";
        }
        return switch (canonical) {
            case TAX -> Integer.toString(town.marketTaxPercent);
            case IMMIGRATION -> onOff(town.immigrationEnabled);
            case AUTO -> onOff(town.autoApprove);
            case GATHERING -> onOff(town.gatheringEnabled);
            case CURFEW -> onOff(town.curfewEnabled);
            case RELIEF -> onOff(town.reliefEnabled);
            default -> "";
        };
    }

    public static String displayValue(Town town, String canonical) {
        String value = currentValue(town, canonical);
        if (TAX.equals(canonical)) {
            return value;
        }
        if ("on".equals(value)) {
            return "开";
        }
        if ("off".equals(value)) {
            return "关";
        }
        return value;
    }

    public static List<String> listLines(Town town) {
        List<String> lines = new ArrayList<>();
        if (town == null) {
            return lines;
        }
        for (String name : names()) {
            lines.add(displayName(name) + " " + displayValue(town, name) + " (" + name + ")");
        }
        return lines;
    }

    public static Outcome apply(Town town, UUID actor, String rawName, String rawValue, long tick) {
        if (town == null) {
            return Outcome.reject("城镇不存在。");
        }
        if (!isMayor(town, actor)) {
            return Outcome.reject("只有镇长可以修改法令。");
        }
        String name = canonicalName(rawName);
        if (name == null) {
            return Outcome.reject("未知法令：" + (rawName == null ? "" : rawName) + "。");
        }
        String normalized = normalizeValue(name, rawValue);
        if (normalized == null) {
            return Outcome.reject(invalidValueMessage(name));
        }
        String before = currentValue(town, name);
        if (normalized.equals(before)) {
            return Outcome.unchanged(successMessage(name, normalized));
        }
        write(town, name, normalized);
        String text = chronicleText(name, normalized);
        String key = "decree:" + name + ":" + normalized + ":" + tick;
        return Outcome.changed(successMessage(name, normalized), text, key);
    }

    public static String normalizeValue(String canonical, String rawValue) {
        if (canonical == null || rawValue == null) {
            return null;
        }
        String value = rawValue.trim();
        if (TAX.equals(canonical)) {
            try {
                int percent = Integer.parseInt(value);
                if (percent < Town.MIN_MARKET_TAX_PERCENT || percent > Town.MAX_MARKET_TAX_PERCENT) {
                    return null;
                }
                return Integer.toString(percent);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if ("on".equalsIgnoreCase(value) || "开".equals(value) || "开启".equals(value)) {
            return "on";
        }
        if ("off".equalsIgnoreCase(value) || "关".equals(value) || "关闭".equals(value)) {
            return "off";
        }
        return null;
    }

    public static void loadDefaults(Town town) {
        if (town == null) {
            return;
        }
        town.gatheringEnabled = DEFAULT_GATHERING;
        town.curfewEnabled = DEFAULT_CURFEW;
        town.reliefEnabled = DEFAULT_RELIEF;
    }

    private static void write(Town town, String name, String normalized) {
        switch (name) {
            case TAX -> town.marketTaxPercent = Integer.parseInt(normalized);
            case IMMIGRATION -> town.immigrationEnabled = "on".equals(normalized);
            case AUTO -> town.autoApprove = "on".equals(normalized);
            case GATHERING -> town.gatheringEnabled = "on".equals(normalized);
            case CURFEW -> town.curfewEnabled = "on".equals(normalized);
            case RELIEF -> town.reliefEnabled = "on".equals(normalized);
            default -> {
            }
        }
    }

    private static String chronicleText(String name, String normalized) {
        if (TAX.equals(name)) {
            return "法令 税率 " + normalized;
        }
        return "法令 " + displayName(name) + ("on".equals(normalized) ? " 开启" : " 关闭");
    }

    private static String successMessage(String name, String normalized) {
        if (TAX.equals(name)) {
            return "法令 税率 已设为 " + normalized + "。";
        }
        return "法令 " + displayName(name) + " 已" + ("on".equals(normalized) ? "开启" : "关闭") + "。";
    }

    private static String invalidValueMessage(String name) {
        if (TAX.equals(name)) {
            return "税率必须是 " + Town.MIN_MARKET_TAX_PERCENT + " 到 "
                    + Town.MAX_MARKET_TAX_PERCENT + " 之间的整数。";
        }
        return "法令值必须是 on 或 off。";
    }

    private static String onOff(boolean value) {
        return value ? "on" : "off";
    }

    public static final class Outcome {
        public final boolean ok;
        public final boolean changed;
        public final String message;
        public final String chronicleText;
        public final String chronicleKey;

        private Outcome(boolean ok, boolean changed, String message, String chronicleText, String chronicleKey) {
            this.ok = ok;
            this.changed = changed;
            this.message = message;
            this.chronicleText = chronicleText;
            this.chronicleKey = chronicleKey;
        }

        static Outcome reject(String message) {
            return new Outcome(false, false, message, null, null);
        }

        static Outcome unchanged(String message) {
            return new Outcome(true, false, message, null, null);
        }

        static Outcome changed(String message, String chronicleText, String chronicleKey) {
            return new Outcome(true, true, message, chronicleText, chronicleKey);
        }
    }
}
