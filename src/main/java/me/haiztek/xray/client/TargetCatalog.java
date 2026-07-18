package me.haiztek.xray.client;

import me.haiztek.xray.config.XrayConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.tags.ITagManager;

import java.util.*;

public final class TargetCatalog {
    private static final Set<Block> OBSERVED_INVENTORIES = Collections.newSetFromMap(new IdentityHashMap<>());

    private static List<Entry> entries = List.of();
    private static List<String> selectorSnapshot = List.of();
    private static List<String> blacklistSnapshot = List.of();
    private static Set<Block> enabledBlocks = Set.of();
    private static boolean catalogDirty = true;
    private static int revision;

    private TargetCatalog() {
    }

    public static void refresh() {
        ITagManager<Block> tags = ForgeRegistries.BLOCKS.tags();

        if (tags == null) return;

        List<TagKey<Block>> tagKeys = tags.getTagNames()
                                          .sorted(Comparator.comparing(tag -> tag.location().toString()))
                                          .toList();
        Set<Block> taggedOres = Collections.newSetFromMap(new IdentityHashMap<>());

        for (TagKey<Block> tag : tagKeys) {
            if (isOreTag(tag.location())) {
                tags.getTag(tag).forEach(taggedOres::add);
            }
        }

        List<Entry> refreshed = new ArrayList<>();
        for (Block block : ForgeRegistries.BLOCKS.getValues()) {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);

            if (id == null || block == Blocks.AIR) {
                continue;
            }

            boolean ore = taggedOres.contains(block) || looksLikeOre(id);
            boolean inventory = OBSERVED_INVENTORIES.contains(block) || detectInventory(block);
            if (inventory) {
                OBSERVED_INVENTORIES.add(block);
            }
            refreshed.add(Entry.block(id.toString(), block.getName(), block, ore, inventory));
        }

        for (TagKey<Block> tag : tagKeys) {
            ResourceLocation id = tag.location();
            boolean ore = isOreTag(id);
            boolean inventory = looksLikeInventoryTag(id);
            refreshed.add(Entry.tag("#" + id, Component.literal("#" + id), ore, inventory));
        }

        refreshed.sort(Comparator.comparing(Entry::selector));
        entries = List.copyOf(refreshed);
        catalogDirty = false;
        refreshEnabledTargets(true);
    }

    public static List<Entry> entries() {
        if (catalogDirty) {
            refresh();
        }
        return entries;
    }

    public static boolean refreshEnabledTargets() {
        return refreshEnabledTargets(false);
    }

    private static boolean refreshEnabledTargets(boolean force) {
        if (!XrayConfig.SPEC.isLoaded()) {
            return false;
        }

        List<String> configured = XrayConfig.blockTargets().stream()
                                            .map(XrayConfig::normalizeSelector)
                                            .filter(Objects::nonNull)
                                            .toList();
        List<String> blacklist = XrayConfig.blacklistSelectors().stream()
                                           .map(XrayConfig::normalizeBlacklistSelector)
                                           .filter(Objects::nonNull)
                                           .distinct()
                                           .toList();
        boolean selectorsChanged = !configured.equals(selectorSnapshot) || !blacklist.equals(blacklistSnapshot);
        if (!force && !selectorsChanged) {
            return false;
        }

        ITagManager<Block> tags = ForgeRegistries.BLOCKS.tags();
        Set<Block> resolved = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String selector : configured) {
            if (selector.startsWith("#")) {
                ResourceLocation id = ResourceLocation.tryParse(selector.substring(1));
                if (id != null && tags != null) {
                    tags.getTag(tags.createTagKey(id)).forEach(resolved::add);
                }
                continue;
            }

            ResourceLocation id = ResourceLocation.tryParse(selector);
            if (id != null && ForgeRegistries.BLOCKS.containsKey(id)) {
                resolved.add(ForgeRegistries.BLOCKS.getValue(id));
            }
        }

        resolved.remove(null);
        resolved.remove(Blocks.AIR);
        removeBlacklisted(resolved, blacklist, tags);
        boolean changed = selectorsChanged || !resolved.equals(enabledBlocks);
        selectorSnapshot = List.copyOf(configured);
        blacklistSnapshot = List.copyOf(blacklist);
        enabledBlocks = Collections.unmodifiableSet(resolved);
        if (changed) {
            revision++;
        }
        return changed;
    }

    /**
     * Blacklist always wins: applied as a subtraction after target resolution, so a block
     * matched by both a target and a blacklist selector never renders. Supports block ids,
     * {@code #tag} selectors, and {@code @modid} (every block registered under that
     * namespace).
     */
    private static void removeBlacklisted(Set<Block> resolved, List<String> blacklist, ITagManager<Block> tags) {
        if (blacklist.isEmpty() || resolved.isEmpty()) {
            return;
        }

        Set<Block> excluded = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> excludedMods = new HashSet<>();
        for (String selector : blacklist) {
            if (selector.startsWith("@")) {
                excludedMods.add(selector.substring(1));
                continue;
            }

            if (selector.startsWith("#")) {
                ResourceLocation id = ResourceLocation.tryParse(selector.substring(1));
                if (id != null && tags != null) {
                    tags.getTag(tags.createTagKey(id)).forEach(excluded::add);
                }
                continue;
            }

            ResourceLocation id = ResourceLocation.tryParse(selector);
            if (id != null && ForgeRegistries.BLOCKS.containsKey(id)) {
                excluded.add(ForgeRegistries.BLOCKS.getValue(id));
            }
        }

        resolved.removeAll(excluded);
        if (!excludedMods.isEmpty()) {
            resolved.removeIf(block -> {
                ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
                return id != null && excludedMods.contains(id.getNamespace());
            });
        }
    }

    public static boolean isEnabled(BlockState state) {
        return enabledBlocks.contains(state.getBlock());
    }

    public static boolean hasEnabledTargets() {
        return !enabledBlocks.isEmpty();
    }

    public static int revision() {
        return revision;
    }

    public static void observe(BlockEntity blockEntity) {
        Block block = blockEntity.getBlockState().getBlock();
        if (OBSERVED_INVENTORIES.contains(block)
                || !isInventory(blockEntity)
                || !OBSERVED_INVENTORIES.add(block)) {
            return;
        }

        catalogDirty = true;
    }

    private static boolean detectInventory(Block block) {
        if (block == Blocks.ENDER_CHEST) {
            return true;
        }

        if (!(block instanceof EntityBlock entityBlock)) {
            return false;
        }

        // The throwaway block entity has no level; modded code may assume one exists
        // anywhere in construction, capability lookup, or cap invalidation (e.g.
        // Sophisticated Backpacks NPEs in invalidateCaps), so every step is best-effort.
        BlockEntity blockEntity = null;
        try {
            blockEntity = entityBlock.newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
            return blockEntity != null && isInventory(blockEntity);
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (blockEntity != null) {
                try {
                    blockEntity.invalidateCaps();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean isInventory(BlockEntity blockEntity) {
        if (blockEntity instanceof Container || blockEntity instanceof MenuProvider) {
            return true;
        }

        LazyOptional<IItemHandler> itemHandler = blockEntity.getCapability(ForgeCapabilities.ITEM_HANDLER);
        return itemHandler.isPresent();
    }

    private static boolean looksLikeOre(ResourceLocation id) {
        String path = id.getPath().toLowerCase(Locale.ROOT);
        return path.equals("ancient_debris")
                || path.endsWith("_ore")
                || path.startsWith("ore_")
                || path.contains("_ore_");
    }

    private static boolean isOreTag(ResourceLocation id) {
        String path = id.getPath().toLowerCase(Locale.ROOT);
        return path.equals("ores")
                || path.startsWith("ores/")
                || path.endsWith("_ores")
                || path.contains("/ores/");
    }

    private static boolean looksLikeInventoryTag(ResourceLocation id) {
        String path = id.getPath().toLowerCase(Locale.ROOT);
        return path.contains("chest")
                || path.contains("barrel")
                || path.contains("container")
                || path.contains("storage");
    }

    public record Entry(
            String selector,
            Component label,
            Block block,
            boolean ore,
            boolean inventory,
            boolean tag
    ) {
        private static Entry block(String selector, Component label, Block block, boolean ore, boolean inventory) {
            return new Entry(selector, label, block, ore, inventory, false);
        }

        private static Entry tag(String selector, Component label, boolean ore, boolean inventory) {
            return new Entry(selector, label, null, ore, inventory, true);
        }

        public String searchableText() {
            return (label.getString() + " " + selector).toLowerCase(Locale.ROOT);
        }
    }
}
