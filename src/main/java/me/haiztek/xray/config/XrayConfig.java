package me.haiztek.xray.config;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

public final class XrayConfig {
    public static final int MIN_DISTANCE = 8;
    public static final int MAX_DISTANCE = 256;
    public static final int DEFAULT_DISTANCE = 64;

    public static final List<String> DEFAULT_TARGETS = List.of(
            "minecraft:coal_ore",
            "minecraft:deepslate_coal_ore",
            "minecraft:iron_ore",
            "minecraft:deepslate_iron_ore",
            "minecraft:copper_ore",
            "minecraft:deepslate_copper_ore",
            "minecraft:gold_ore",
            "minecraft:deepslate_gold_ore",
            "minecraft:redstone_ore",
            "minecraft:deepslate_redstone_ore",
            "minecraft:emerald_ore",
            "minecraft:deepslate_emerald_ore",
            "minecraft:lapis_ore",
            "minecraft:deepslate_lapis_ore",
            "minecraft:diamond_ore",
            "minecraft:deepslate_diamond_ore",
            "minecraft:nether_gold_ore",
            "minecraft:nether_quartz_ore",
            "minecraft:ancient_debris"
    );

    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue ENABLED;
    public static final ForgeConfigSpec.IntValue DISTANCE;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> TARGETS;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> BLACKLIST;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        ENABLED = builder
                .comment("Master switch for Xray rendering and scanning.")
                .define("enabled", true);
        DISTANCE = builder
                .comment("Global Xray distance in blocks. Results are limited to chunks sent by the server.")
                .defineInRange("distance", DEFAULT_DISTANCE, MIN_DISTANCE, MAX_DISTANCE);
        TARGETS = builder
                .comment(
                        "Block IDs and block tags rendered by Xray.",
                        "Prefix tags with #, for example #forge:ores."
                )
                .defineListAllowEmpty("targets", DEFAULT_TARGETS, XrayConfig::isValidSelector);
        BLACKLIST = builder
                .comment(
                        "Selectors excluded from Xray even when matched by targets (blacklist always wins).",
                        "Accepts block IDs (minecraft:coal_ore), #-prefixed tags (#forge:ores),",
                        "and @-prefixed mod IDs (@create) to exclude every block a mod registers."
                )
                .defineListAllowEmpty("blacklist", List.of(), XrayConfig::isValidBlacklistSelector);

        SPEC = builder.build();
    }

    private XrayConfig() {
    }

    public static List<String> blockTargets() {
        return TARGETS.get().stream().map(String::valueOf).toList();
    }

    public static List<String> blacklistSelectors() {
        return BLACKLIST.get().stream().map(String::valueOf).toList();
    }

    public static void save(boolean enabled, int distance, Collection<String> targets, Collection<String> blacklist) {
        LinkedHashSet<String> normalizedTargets = new LinkedHashSet<>();
        for (String target : targets) {
            String normalized = normalizeSelector(target);
            if (normalized != null) {
                normalizedTargets.add(normalized);
            }
        }

        LinkedHashSet<String> normalizedBlacklist = new LinkedHashSet<>();
        for (String entry : blacklist) {
            String normalized = normalizeBlacklistSelector(entry);
            if (normalized != null) {
                normalizedBlacklist.add(normalized);
            }
        }

        ENABLED.set(enabled);
        DISTANCE.set(Math.max(MIN_DISTANCE, Math.min(MAX_DISTANCE, distance)));
        TARGETS.set(List.copyOf(normalizedTargets));
        BLACKLIST.set(List.copyOf(normalizedBlacklist));
        SPEC.save();
    }

    public static boolean toggleEnabled() {
        boolean enabled = !Boolean.TRUE.equals(ENABLED.get());
        ENABLED.set(enabled);
        SPEC.save();
        return enabled;
    }

    public static String normalizeSelector(String value) {
        if (value == null) {
            return null;
        }

        String selector = value.trim();
        boolean tag = selector.startsWith("#");
        String idText = tag ? selector.substring(1) : selector;
        ResourceLocation id = ResourceLocation.tryParse(idText);
        return id == null ? null : (tag ? "#" : "") + id;
    }

    /**
     * Blacklist entries accept everything {@link #normalizeSelector} does plus the
     * {@code @modid} form. The {@code @} prefix is only legal here, so target and
     * blacklist selector grammars can never collide.
     */
    public static String normalizeBlacklistSelector(String value) {
        if (value == null) {
            return null;
        }

        String selector = value.trim();
        if (selector.startsWith("@")) {
            String namespace = selector.substring(1).trim().toLowerCase(Locale.ROOT);
            return !namespace.isEmpty() && ResourceLocation.isValidNamespace(namespace)
                    ? "@" + namespace
                    : null;
        }
        return normalizeSelector(selector);
    }

    private static boolean isValidSelector(Object value) {
        return value instanceof String selector && normalizeSelector(selector) != null;
    }

    private static boolean isValidBlacklistSelector(Object value) {
        return value instanceof String selector && normalizeBlacklistSelector(selector) != null;
    }
}
