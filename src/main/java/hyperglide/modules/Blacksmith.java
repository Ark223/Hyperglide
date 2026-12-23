package hyperglide.modules;

import hyperglide.Hyperglide;
import hyperglide.utilities.API;
import hyperglide.utilities.Client;
import hyperglide.utilities.Config;
import hyperglide.utilities.Enchants;
import hyperglide.utilities.Optimizer;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.WidgetScreen;
import meteordevelopment.meteorclient.gui.WindowScreen;
import meteordevelopment.meteorclient.gui.renderer.GuiRenderer;
import meteordevelopment.meteorclient.gui.widgets.containers.WSection;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.ItemSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.AnvilScreen;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.screen.AnvilScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import java.util.*;
import java.util.function.Supplier;

public class Blacksmith extends Module {
    private static final int left = 0;
    private static final int right = 1;
    private static final int output = 2;
    private static final int first = 3;

    private final SettingGroup general = this.settings.getDefaultGroup();

    private final Setting<Item> item = this.general.add(new ItemSetting.Builder()
        .name("item-type")
        .description("Item to enchant in the anvil.")
        .defaultValue(Items.DIAMOND_PICKAXE)
        .filter(Enchants::supported)
        .build()
    );

    private final Setting<Integer> delay = this.general.add(new IntSetting.Builder()
        .name("action-delay")
        .description("Ticks to wait between inventory actions.")
        .defaultValue(3)
        .min(1)
        .sliderMax(5)
        .build()
    );

    private final Setting<Selection> enchants = this.general.add(new Config.Editor<>(
        "enchantments", "Enchantments to apply to the selected item.",
        new Selection(this.item::get), () -> Enchants.supported(this.item.get())
    ));

    private AnvilScreenHandler anvil;
    private Optimizer.Plan plan;
    private Query query;

    private int tick;
    private int step;

    /**
     * Registers the Blacksmith module.
     */
    public Blacksmith() {
        super(Hyperglide.CATEGORY, "blacksmith",
            "Combines items and books using selected enchantments."
        );
    }

    /**
     * Prepares the anvil state and lookup database.
     */
    @Override
    public void onActivate() {
        this.reset();
        Optimizer.ready();
    }

    /**
     * Clears the anvil state when disabled.
     */
    @Override
    public void onDeactivate() {
        this.reset();
    }

    //region Workflow control

    /**
     * Advances the anvil workflow while its screen is open.
     *
     * @param event post-tick event
     */
    @EventHandler
    private void tick(TickEvent.Post event) {
        AnvilScreenHandler anvil = this.anvil();
        if (anvil == null) {
            this.reset();
            return;
        }

        if (this.anvil != anvil) {
            this.reset();
            this.anvil = anvil;
        }

        if (this.tick > 0 && --this.tick > 0) {
            return;
        }

        if (this.plan == null) {
            this.begin();
        } else {
            this.advance();
        }
    }

    /**
     * Returns the open anvil handler.
     *
     * @return active anvil, or null when unavailable
     */
    private AnvilScreenHandler anvil() {
        if (!Client.ready() || !Client.interaction() ||
            !(this.mc.currentScreen instanceof AnvilScreen)) {
            return null;
        }

        var handler = this.mc.player.currentScreenHandler;
        if (!(handler instanceof AnvilScreenHandler anvil)) {
            return null;
        } else {
            return anvil;
        }
    }

    /**
     * Clears the current anvil state.
     */
    private void reset() {
        this.anvil = null;
        this.plan = null;
        this.query = null;

        this.tick = 0;
        this.step = 0;
    }

    /**
     * Starts the next available combination.
     */
    private void begin() {
        if (!this.empty() || !Optimizer.ready()) {
            return;
        }

        this.step = 0;
        this.plan = this.search();

        if (this.plan != null) {
            this.advance();
        }
    }

    /**
     * Advances the current combination.
     */
    private void advance() {
        Set<String> set = this.enchants.get().get();
        if (this.plan.type() != this.item.get() ||
            !this.plan.selected().equals(set)) {
            this.plan = null;
            return;
        }

        if (this.step < 4) {
            this.place();
        } else {
            this.collect();
        }
    }

    //endregion

    //region Anvil actions

    /**
     * Moves the next ingredient into the anvil.
     */
    private void place() {
        boolean second = this.step >= 2;
        boolean pick = (this.step & 1) == 0;

        int source = second ? this.plan.right() : this.plan.left();
        int target = second ? right : left;

        ItemStack item = second ? this.plan.book() : this.plan.item();
        if (!this.prepared(second) || !this.valid(source, item, pick)) {
            this.plan = null;
            return;
        }

        this.click(pick ? source : target, SlotActionType.PICKUP);
        this.step++;
    }

    /**
     * Checks whether the input slots are ready for an ingredient.
     *
     * @param second whether the right ingredient is being moved
     * @return true when the input slots match the current step
     */
    private boolean prepared(boolean second) {
        if (!this.stack(right).isEmpty()) return false;

        return !second ? this.stack(left).isEmpty()
            : this.same(left, this.plan.item());
    }

    /**
     * Checks whether the ingredient can be moved safely.
     *
     * @param source inventory slot containing the ingredient
     * @param item expected ingredient
     * @param pick whether the ingredient is being picked up
     * @return true when the cursor and inventory slot match
     */
    private boolean valid(int source, ItemStack item, boolean pick) {
        ItemStack cursor = this.anvil.getCursorStack();

        boolean empty = cursor.isEmpty();
        if (pick) return empty && this.same(source, item);

        boolean equal = ItemStack.areEqual(cursor, item);
        return equal && this.stack(source).isEmpty();
    }

    /**
     * Collects the completed combination.
     */
    private void collect() {
        if (!this.inputs()) {
            this.plan = null;
            return;
        } else if (!this.output()) {
            return;
        }

        this.click(output, SlotActionType.QUICK_MOVE);
        this.plan = null;
    }

    /**
     * Checks whether the planned ingredients are still in place.
     *
     * @return true when both inputs and the cursor match
     */
    private boolean inputs() {
        return this.anvil.getCursorStack().isEmpty()
            && this.same(left, this.plan.item())
            && this.same(right, this.plan.book());
    }

    /**
     * Checks whether the anvil result can be collected.
     *
     * @return true when the result matches and enough experience is available
     */
    private boolean output() {
        ItemStack stack = this.stack(output);
        if (stack.isEmpty()) return false;

        int cost = this.anvil.getLevelCost();
        int level = this.mc.player.experienceLevel;

        Slot slot = this.anvil.getSlot(output);
        return slot.canTakeItems(this.mc.player)
            && cost > 0 && cost <= level
            && this.plan.matches(stack);
    }

    //endregion

    //region Combo planning

    /**
     * Finds the next available combination.
     *
     * @return planned combination, or null when unavailable
     */
    private Optimizer.Plan search() {
        Set<String> selected = this.enchants.get().get();
        Item item = this.item.get();

        List<Optimizer.Input> inventory = this.inventory();
        Query query = new Query(item, selected, inventory);
        if (this.query != null && this.query.same(query)) {
            return null;
        }

        var plan = Optimizer.find(item, selected, inventory);
        this.query = plan == null ? query.copy() : null;
        return plan;
    }

    /**
     * Collects equipment and books from the inventory.
     *
     * @return available anvil ingredients
     */
    private List<Optimizer.Input> inventory() {
        List<Optimizer.Input> items = new ArrayList<>();

        int size = this.anvil.slots.size();
        Item item = this.item.get();

        for (int slot = first; slot < size; slot++) {
            if (!this.inventory(slot)) continue;

            ItemStack stack = this.stack(slot);
            if (stack.isOf(item) || stack.isOf(Items.ENCHANTED_BOOK)) {
                items.add(new Optimizer.Input(slot, stack));
            }
        }

        return items;
    }

    //endregion

    //region Inventory handling

    /**
     * Checks whether a slot belongs to the player.
     *
     * @param slot screen slot
     * @return true when the slot belongs to the player inventory
     */
    private boolean inventory(int slot) {
        var inventory = this.anvil.getSlot(slot).inventory;
        return inventory == this.mc.player.getInventory();
    }

    /**
     * Checks whether the anvil is ready for new ingredients.
     *
     * @return true when the slots and cursor are empty
     */
    private boolean empty() {
        return this.anvil.getCursorStack().isEmpty()
            && this.stack(left).isEmpty()
            && this.stack(right).isEmpty()
            && this.stack(output).isEmpty();
    }

    /**
     * Returns the item stack in a screen slot.
     *
     * @param slot screen slot
     * @return item stack
     */
    private ItemStack stack(int slot) {
        return this.anvil.getSlot(slot).getStack();
    }

    /**
     * Checks whether a slot matches the expected item.
     *
     * @param slot screen slot
     * @param stack expected item stack
     * @return true when the stacks match
     */
    private boolean same(int slot, ItemStack stack) {
        return ItemStack.areEqual(this.stack(slot), stack);
    }

    /**
     * Performs an inventory action and starts the delay.
     *
     * @param slot screen slot
     * @param action inventory action
     */
    private void click(int slot, SlotActionType action) {
        int idx = this.anvil.syncId;

        this.tick = this.delay.get();
        this.mc.interactionManager.clickSlot(
            idx, slot, 0, action, this.mc.player
        );
    }

    //endregion

    /**
     * Remembers a search that found no combination.
     *
     * @param item selected item type
     * @param selected desired enchantments
     * @param inventory available inventory slots
     */
    private record Query(Item item, Set<String> selected,
        List<Optimizer.Input> inventory) {

        /**
         * Checks whether the search inputs are unchanged.
         *
         * @param query current search inputs
         * @return true when another search is unnecessary
         */
        private boolean same(Query query) {
            if (this.item != query.item ||
                !this.selected.equals(query.selected) ||
                this.inventory.size() != query.inventory.size()) {
                return false;
            }

            for (int index = 0; index < this.inventory.size(); index++) {
                Optimizer.Input first = this.inventory.get(index);
                Optimizer.Input second = query.inventory.get(index);
                if (first.slot() != second.slot()) return false;

                ItemStack left = first.stack(), right = second.stack();
                if (!ItemStack.areEqual(left, right)) return false;
            }

            return true;
        }

        /**
         * Captures the current search inputs.
         *
         * @return independent search snapshot
         */
        private Query copy() {
            return new Query(this.item, this.selected,
                this.inventory.stream().map(
                    input -> new Optimizer.Input(
                    input.slot(), input.stack().copy()
                )).toList()
            );
        }
    }

    //region Enchantment selection

    /**
     * Stores editable enchantment selections for each item type.
     */
    public static final class Selection implements API.Generic<Selection> {
        private final Map<String, Set<String>> selections = new HashMap<>();
        private final Supplier<Item> item;

        /**
         * Creates enchantment selections for the chosen item.
         *
         * @param item selected item supplier
         */
        public Selection(Supplier<Item> item) {
            this.item = item;
        }

        /**
         * Returns selected enchantments for the current item.
         *
         * @return selected enchantments
         */
        public Set<String> get() {
            return Set.copyOf(this.values(this.item.get()));
        }

        /**
         * Returns the enchantment selection for an item.
         *
         * @param item item type
         * @return editable enchantment identifiers
         */
        private Set<String> values(Item item) {
            String id = Registries.ITEM.getId(item).toString();
            return this.selections.computeIfAbsent(id, key -> new HashSet<>());
        }

        /**
         * Opens enchantments available for the selected item.
         *
         * @param theme active GUI theme
         * @return enchantment selection screen
         */
        @Override
        public WidgetScreen createScreen(GuiTheme theme) {
            return new Editor(theme, this);
        }

        /**
         * Copies selections from another configuration.
         *
         * @param value configuration to copy
         * @return updated selection
         */
        @Override
        public Selection set(Selection value) {
            if (value == this) return this;

            this.selections.clear();
            value.selections.forEach((key, entries) ->
                this.selections.put(key, new HashSet<>(entries))
            );

            return this;
        }

        /**
         * Creates an independent copy of the selection.
         *
         * @return copied selection
         */
        @Override
        public Selection copy() {
            return new Selection(this.item).set(this);
        }

        /**
         * Serializes the selected enchantments by item type.
         *
         * @return saved selections
         */
        @Override
        public NbtCompound toTag() {
            NbtCompound tag = new NbtCompound();

            this.selections.forEach((key, entries) -> {
                NbtCompound value = new NbtCompound();
                entries.forEach(id -> value.putBoolean(id, true));
                tag.put(key, value);
            });

            return tag;
        }

        /**
         * Restores the enchantment selections.
         *
         * @param tag saved selections
         * @return restored selection
         */
        @Override
        public Selection fromTag(NbtCompound tag) {
            this.selections.clear();

            for (String key : tag.getKeys()) {
                if (tag.get(key) instanceof NbtCompound value) {
                    Set<String> set = new HashSet<>(value.getKeys());
                    this.selections.put(key, set);
                }
            }

            return this;
        }
    }

    //endregion

    //region Enchantment editor

    /**
     * Displays and updates the enchantment selection.
     */
    private static final class Editor extends WindowScreen {
        private final Item item;
        private final Set<String> values;
        private final Set<String> defaults;

        private List<RegistryEntry<Enchantment>> entries;
        private boolean changed;
        private WTable table;

        /**
         * Opens the editor for the selected item.
         *
         * @param theme active GUI theme
         * @param selection enchantment selection
         */
        private Editor(GuiTheme theme, Selection selection) {
            super(theme, "Enchantments");

            this.item = selection.item.get();
            this.values = selection.values(this.item);
            this.defaults = Set.copyOf(this.values);
        }

        /**
         * Displays the available enchantments.
         */
        @Override
        public void initWidgets() {
            this.table = null;

            if (MinecraftClient.getInstance().world == null) {
                this.add(theme.label("Join a world to select enchantments."));
                return;
            }

            this.entries = this.entries();

            WSection section = theme.section("Books", true);
            section = this.add(section).expandX().widget();

            this.table = section.add(theme.table()).expandX().widget();
            this.refresh();
        }

        /**
         * Refreshes the list after selection changes.
         */
        @Override
        public void tick() {
            super.tick();

            if (this.changed && this.table != null) {
                this.refresh();
            }
        }

        /**
         * Rebuilds the compatible enchantment rows.
         */
        private void refresh() {
            this.changed = false;
            this.table.clear();

            for (var entry : this.entries) {
                if (this.visible(entry)) {
                    this.row(entry);
                }
            }
        }

        /**
         * Adds an enchantment and its selection controls.
         *
         * @param entry enchantment to display
         */
        private void row(RegistryEntry<Enchantment> entry) {
            String id = Enchants.id(entry);
            String name = entry.value().description().getString();

            var text = Enchantment.getName(entry, entry.value().getMaxLevel());
            var label = this.table.add(theme.label(name)).expandCellX().widget();
            label.tooltip = text.getString();

            var controls = this.table.add(theme.horizontalList()).right().widget();
            var checkbox = controls.add(theme.checkbox(this.values.contains(id))).widget();
            checkbox.action = () -> this.select(entry, checkbox.checked);

            var reset = controls.add(theme.button(GuiRenderer.RESET)).widget();
            reset.action = () -> this.select(entry, this.defaults.contains(id));
            reset.tooltip = "Reset";

            this.table.row();
        }

        /**
         * Updates the selected enchantments.
         *
         * @param entry enchantment to update
         * @param enabled whether to select the enchantment
         */
        private void select(RegistryEntry<Enchantment> entry, boolean enabled) {
            String id = Enchants.id(entry);

            if (!enabled) {
                this.values.remove(id);
            } else if (this.visible(entry)) {
                this.values.add(id);
            }

            this.changed = true;
        }

        /**
         * Returns applicable enchantments sorted by name.
         *
         * @return sorted enchantment entries
         */
        private List<RegistryEntry<Enchantment>> entries() {
            var entries = new ArrayList<>(Enchants.available(this.item));

            entries.sort(Comparator.comparing(entry ->
                entry.value().description().getString(),
                String.CASE_INSENSITIVE_ORDER
            ));

            return entries;
        }

        /**
         * Checks whether an enchantment should be shown.
         *
         * @param entry enchantment entry
         * @return true when selected or compatible with the selection
         */
        private boolean visible(RegistryEntry<Enchantment> entry) {
            return this.values.contains(Enchants.id(entry))
                || this.entries.stream().noneMatch(other ->
                   this.values.contains(Enchants.id(other))
                && !Enchantment.canBeCombined(entry, other)
            );
        }
    }

    //endregion
}
