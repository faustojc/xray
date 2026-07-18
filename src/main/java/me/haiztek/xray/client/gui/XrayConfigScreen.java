package me.haiztek.xray.client.gui;

import me.haiztek.xray.client.TargetCatalog;
import me.haiztek.xray.client.XrayScanner;
import me.haiztek.xray.config.XrayConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public final class XrayConfigScreen extends Screen {
    private static final int HEADER_HEIGHT = 149;
    private static final int FOOTER_HEIGHT = 36;
    private static final int ROW_HEIGHT = 36;
    private static final int MAX_RESULTS = 250;

    private final Screen parent;
    private final LinkedHashSet<String> selectedTargets = new LinkedHashSet<>();
    private final LinkedHashSet<String> blacklistedTargets = new LinkedHashSet<>();
    private final List<Button> filterButtons = new ArrayList<>();
    private EditBox searchBox;
    private EditBox blacklistBox;
    private TargetList targetList;
    private Button enabledButton;
    private Filter filter = Filter.ALL;
    private boolean enabled;
    private int distance;
    private int resultCount;
    private boolean valuesLoaded;

    public XrayConfigScreen(Screen parent) {
        super(Component.literal("Xray targets"));
        this.parent = parent;
    }

    @Override
    public void render(@NotNull GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        graphics.fill(0, 0, width, HEADER_HEIGHT, 0xD90B1117);
        graphics.fill(0, height - FOOTER_HEIGHT, width, height, 0xE611171D);
        graphics.fill(0, HEADER_HEIGHT - 1, width, HEADER_HEIGHT, 0xFF55D6D0);
        graphics.drawCenteredString(font, title, width / 2, 14, 0xFFF1F5F7);
        graphics.drawString(
                font,
                Component.literal(selectedTargets.size() + " configured selectors · "
                        + blacklistedTargets.size() + " blacklisted · " + resultCount + " results"),
                12,
                height - 24,
                0xFF91A1AD,
                false
        );
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(parent);
        }
    }

    @Override
    protected void init() {
        if (!valuesLoaded) {
            TargetCatalog.refresh();
            selectedTargets.clear();
            selectedTargets.addAll(XrayConfig.blockTargets());
            blacklistedTargets.clear();
            blacklistedTargets.addAll(XrayConfig.blacklistSelectors());
            enabled = XrayConfig.ENABLED.get();
            distance = XrayConfig.DISTANCE.get();
            valuesLoaded = true;
        }
        filterButtons.clear();

        int contentWidth = Math.min(620, width - 24);
        int left = (width - contentWidth) / 2;

        searchBox = new EditBox(font, left, 34, contentWidth, 24, Component.literal("Search Xray targets"));
        searchBox.setHint(Component.literal("Search blocks, tags, or mod IDs"));
        searchBox.setMaxLength(128);
        searchBox.setResponder(value -> rebuildResults());
        addRenderableWidget(searchBox);

        enabledButton = Button.builder(
                                      enabledLabel(), button -> {
                                          enabled = !enabled;
                                          button.setMessage(enabledLabel());
                                      }
                              )
                              .bounds(left, 65, 108, 20)
                              .build();
        addRenderableWidget(enabledButton);

        int sliderX = left + 116;
        addRenderableWidget(new DistanceSlider(sliderX, 65, contentWidth - 116, 20));

        int filterWidth = (contentWidth - 3 * (Filter.values().length - 1)) / Filter.values().length;
        for (int index = 0; index < Filter.values().length; index++) {
            Filter buttonFilter = Filter.values()[index];
            Button button = Button.builder(
                                          filterLabel(buttonFilter), pressed -> {
                                              filter = buttonFilter;
                                              updateFilterLabels();
                                              rebuildResults();
                                          }
                                  )
                                  .bounds(left + index * (filterWidth + 3), 92, filterWidth, 20)
                                  .build();
            filterButtons.add(button);
            addRenderableWidget(button);
        }

        blacklistBox = new EditBox(font, left, 119, contentWidth - 84, 20, Component.literal("Blacklist selector"));
        blacklistBox.setHint(Component.literal("Blacklist: block id, #tag, or @modid"));
        blacklistBox.setMaxLength(128);
        blacklistBox.setResponder(value -> blacklistBox.setTextColor(
                value.trim().isEmpty() || XrayConfig.normalizeBlacklistSelector(value) != null
                        ? 0xFFE0E0E0
                        : 0xFFFF5555));
        addRenderableWidget(blacklistBox);
        addRenderableWidget(Button.builder(Component.literal("Ban/Unban"), button -> toggleBlacklistInput())
                                  .bounds(left + contentWidth - 78, 119, 78, 20)
                                  .build());

        targetList = new TargetList(minecraft, width, height, HEADER_HEIGHT, height - FOOTER_HEIGHT, ROW_HEIGHT);
        targetList.setRenderBackground(false);
        targetList.setRenderTopAndBottom(false);
        addRenderableWidget(targetList);

        addRenderableWidget(Button.builder(Component.literal("Done"), button -> saveAndClose())
                                  .bounds(width / 2 + 64, height - 29, 92, 20)
                                  .build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), button -> onClose())
                                  .bounds(width / 2 - 156, height - 29, 92, 20)
                                  .build());

        updateFilterLabels();
        rebuildResults();
        setInitialFocus(searchBox);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void saveAndClose() {
        XrayConfig.save(enabled, distance, selectedTargets, blacklistedTargets);
        XrayScanner.INSTANCE.reset();
        onClose();
    }

    private void toggleBlacklistInput() {
        String normalized = XrayConfig.normalizeBlacklistSelector(blacklistBox.getValue());
        if (normalized == null) {
            return;
        }

        if (!blacklistedTargets.remove(normalized)) {
            blacklistedTargets.add(normalized);
        }
        blacklistBox.setValue("");
        rebuildResults();
    }

    private void rebuildResults() {
        if (targetList == null || searchBox == null) {
            return;
        }

        String query = searchBox.getValue().trim().toLowerCase(Locale.ROOT);
        List<TargetCatalog.Entry> matches = TargetCatalog.entries().stream()
                                                         .filter(entry -> filter == Filter.BLACKLISTED
                                                                 ? blacklistedTargets.contains(entry.selector())
                                                                 : filter.matches(entry))
                                                         .filter(entry -> !query.isEmpty()
                                                                 ? entry.searchableText().contains(query)
                                                                 : filter == Filter.BLACKLISTED
                                                                         || entry.ore()
                                                                         || entry.inventory()
                                                                         || selectedTargets.contains(entry.selector()))
                                                         .sorted(Comparator
                                                                 .comparingInt((TargetCatalog.Entry entry) -> relevance(entry, query))
                                                                 .thenComparing(entry -> entry.label().getString(), String.CASE_INSENSITIVE_ORDER)
                                                                 .thenComparing(TargetCatalog.Entry::selector))
                                                         .limit(MAX_RESULTS)
                                                         .toList();

        resultCount = matches.size();
        targetList.setTargets(matches);
    }

    private int relevance(TargetCatalog.Entry entry, String query) {
        if (query.isEmpty()) {
            return selectedTargets.contains(entry.selector()) ? 0 : entry.ore() ? 1 : 2;
        }

        String name = entry.label().getString().toLowerCase(Locale.ROOT);
        String selector = entry.selector().toLowerCase(Locale.ROOT);
        if (selector.equals(query) || name.equals(query)) {
            return 0;
        }
        if (name.startsWith(query)) {
            return 1;
        }
        if (selector.startsWith(query) || selector.startsWith("#" + query)) {
            return 2;
        }
        return 3;
    }

    private void updateFilterLabels() {
        for (int index = 0; index < filterButtons.size(); index++) {
            Filter buttonFilter = Filter.values()[index];
            filterButtons.get(index).setMessage(filterLabel(buttonFilter));
        }
    }

    private Component filterLabel(Filter buttonFilter) {
        String label = buttonFilter.label;
        return Component.literal(buttonFilter == filter ? "[ " + label + " ]" : label);
    }

    private Component enabledLabel() {
        return Component.literal(enabled ? "Xray: On" : "Xray: Off");
    }

    private enum Filter {
        ALL("All"),
        ORES("Ores"),
        INVENTORIES("Inventories"),
        TAGS("Tags"),
        BLACKLISTED("Blacklisted");

        private final String label;

        Filter(String label) {
            this.label = label;
        }

        private boolean matches(TargetCatalog.Entry entry) {
            return switch (this) {
                case ALL -> true;
                case ORES -> entry.ore() && !entry.tag();
                case INVENTORIES -> entry.inventory() && !entry.tag();
                case TAGS -> entry.tag();
                // Handled in rebuildResults — needs the screen's blacklist set.
                case BLACKLISTED -> true;
            };
        }
    }

    private final class DistanceSlider extends AbstractSliderButton {
        private DistanceSlider(int x, int y, int width, int height) {
            super(
                    x,
                    y,
                    width,
                    height,
                    Component.empty(),
                    (distance - XrayConfig.MIN_DISTANCE)
                            / (double) (XrayConfig.MAX_DISTANCE - XrayConfig.MIN_DISTANCE)
            );
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal("Distance: " + distance + " blocks"));
        }

        @Override
        protected void applyValue() {
            distance = XrayConfig.MIN_DISTANCE + (int) Math.round(
                    value * (XrayConfig.MAX_DISTANCE - XrayConfig.MIN_DISTANCE));
            updateMessage();
        }
    }

    private final class TargetList extends ObjectSelectionList<TargetRow> {
        private TargetList(Minecraft minecraft, int width, int height, int top, int bottom, int itemHeight) {
            super(minecraft, width, height, top, bottom, itemHeight);
        }

        private void setTargets(List<TargetCatalog.Entry> targets) {
            clearEntries();
            targets.forEach(entry -> addEntry(new TargetRow(entry)));
        }

        @Override
        public int getRowWidth() {
            return Math.min(600, XrayConfigScreen.this.width - 36);
        }

        @Override
        protected int getScrollbarPosition() {
            return width / 2 + getRowWidth() / 2 + 6;
        }
    }

    private final class TargetRow extends ObjectSelectionList.Entry<TargetRow> {
        private static final int TOGGLE_WIDTH = 54;
        private static final int BAN_WIDTH = 50;

        private final TargetCatalog.Entry entry;

        private TargetRow(TargetCatalog.Entry entry) {
            this.entry = entry;
        }

        @Override
        public void render(
                GuiGraphics graphics,
                int rowIndex,
                int top,
                int left,
                int rowWidth,
                int rowHeight,
                int mouseX,
                int mouseY,
                boolean hovered,
                float partialTick
        ) {
            boolean selected = selectedTargets.contains(entry.selector());
            boolean banned = blacklistedTargets.contains(entry.selector());
            int background = hovered ? 0xD9323D46 : rowIndex % 2 == 0 ? 0xB51A2229 : 0xA6141B21;
            graphics.fill(left, top + 1, left + rowWidth, top + rowHeight - 1, background);
            graphics.fill(left, top + 1, left + 3, top + rowHeight - 1,
                    banned ? 0xFFB33A3A : selected ? 0xFF55D6D0 : 0xFF3C4851);

            int textX = left + 9;
            if (entry.block() != null) {
                ItemStack icon = new ItemStack(entry.block());
                if (!icon.isEmpty()) {
                    graphics.renderItem(icon, left + 9, top + 9);
                    textX += 23;
                }
            }

            int toggleX = toggleX(left, rowWidth);
            int banX = banX(left, rowWidth);
            int maxTextWidth = Math.max(40, banX - textX - 8);
            String displayName = font.plainSubstrByWidth(entry.label().getString(), maxTextWidth);
            String selector = font.plainSubstrByWidth(entry.selector(), maxTextWidth);
            graphics.drawString(font, displayName, textX, top + 6, 0xFFF2F5F7, false);
            graphics.drawString(font, selector, textX, top + 19, 0xFF8FA1AD, false);

            int banColor = banned ? 0xFFB33A3A : 0xFF3A4650;
            graphics.fill(banX, top + 9, banX + BAN_WIDTH, top + 27, banColor);
            graphics.drawCenteredString(
                    font,
                    banned ? "BANNED" : "BAN",
                    banX + BAN_WIDTH / 2,
                    top + 14,
                    0xFFFFFFFF
            );

            int toggleColor = selected ? 0xFF268B75 : 0xFF3A4650;
            graphics.fill(toggleX, top + 9, toggleX + TOGGLE_WIDTH, top + 27, toggleColor);
            graphics.drawCenteredString(
                    font,
                    selected ? "ADDED" : "ADD",
                    toggleX + TOGGLE_WIDTH / 2,
                    top + 14,
                    0xFFFFFFFF
            );
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0) {
                return false;
            }

            int left = targetList.getRowLeft();
            int banX = banX(left, targetList.getRowWidth());
            if (mouseX >= banX && mouseX < banX + BAN_WIDTH) {
                if (!blacklistedTargets.remove(entry.selector())) {
                    blacklistedTargets.add(entry.selector());
                }
                return true;
            }

            if (!selectedTargets.remove(entry.selector())) {
                selectedTargets.add(entry.selector());
            }
            return true;
        }

        private int toggleX(int left, int rowWidth) {
            return left + rowWidth - TOGGLE_WIDTH - 8;
        }

        private int banX(int left, int rowWidth) {
            return toggleX(left, rowWidth) - BAN_WIDTH - 4;
        }

        @Override
        public @NotNull Component getNarration() {
            boolean selected = selectedTargets.contains(entry.selector());
            boolean banned = blacklistedTargets.contains(entry.selector());
            return Component.literal(entry.label().getString()
                    + (selected ? ", added" : ", not added")
                    + (banned ? ", blacklisted" : ""));
        }
    }
}
