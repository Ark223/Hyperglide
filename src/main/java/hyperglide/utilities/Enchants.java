package hyperglide.utilities;

import com.google.gson.Gson;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.util.Identifier;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;

/**
 * Provides enchantment lookups and compatibility checks.
 */
public final class Enchants {
    private static final MinecraftClient client = MinecraftClient.getInstance();

    private static final Map<String, List<String>> catalog = load();

    /**
     * Prevents instantiation of the utility class.
     */
    private Enchants() {}

    //region Item compatibility

    /**
     * Checks whether an item supports enchanted books.
     *
     * @param item item type
     * @return true when listed in the catalog
     */
    public static boolean supported(Item item) {
        return !types(item).isEmpty();
    }

    /**
     * Returns the vanilla enchantments listed for an item.
     *
     * @param item item type
     * @return enchantment identifiers from the shared catalog
     */
    public static List<String> types(Item item) {
        String idx = Registries.ITEM.getId(item).toString();
        return catalog.getOrDefault(idx, List.of());
    }

    /**
     * Returns the available enchantments for an item.
     *
     * @param item item type
     * @return applicable enchantments in the active registry
     */
    public static List<RegistryEntry<Enchantment>> available(Item item) {
        return resolve(item, types(item));
    }

    /**
     * Resolves the selected enchantments.
     *
     * @param item selected item type
     * @param selected enchantment identifiers
     * @return compatible enchantments, or null when invalid
     */
    public static List<RegistryEntry<Enchantment>>
        selection(Item item, Set<String> selected) {

        var entries = resolve(item, selected);
        if (entries.size() != selected.size()) {
            return null;
        }

        return entries.stream().allMatch(
            entry -> compatible(entry, entries)
        ) ? entries : null;
    }

    /**
     * Resolves enchantments by identifier.
     *
     * @param item item type
     * @param names enchantment identifiers
     * @return applicable registry entries
     */
    private static List<RegistryEntry<Enchantment>>
        resolve(Item item, Iterable<String> names) {
        if (client.world == null) return List.of();

        var manager = client.world.getRegistryManager();
        var registry = manager.getOrThrow(RegistryKeys.ENCHANTMENT);

        List<RegistryEntry<Enchantment>> entries = new ArrayList<>();
        ItemStack stack = item.getDefaultStack();

        for (String name : names) {
            Identifier id = Identifier.tryParse(name);
            if (id == null) continue;

            registry.getEntry(id).filter(
                entry -> item == Items.ENCHANTED_BOOK ||
                entry.value().isAcceptableItem(stack))
            .ifPresent(entries::add);
        }

        return entries;
    }

    //endregion

    //region Enchantment utilities

    /**
     * Returns the enchantment identifier.
     *
     * @param entry enchantment entry
     * @return namespaced enchantment identifier
     */
    public static String id(RegistryEntry<Enchantment> entry) {
        return entry.getKey().orElseThrow().getValue().toString();
    }

    /**
     * Checks whether an enchantment is compatible with the selection.
     *
     * @param entry enchantment to check
     * @param entries selected enchantments
     * @return true when the enchantment can be combined
     */
    public static boolean compatible(RegistryEntry<Enchantment> entry,
        Iterable<RegistryEntry<Enchantment>> entries) {

        String name = id(entry);

        return StreamSupport.stream(entries.spliterator(), false)
            .allMatch(other -> name.equals(id(other)) ||
                Enchantment.canBeCombined(entry, other)
        );
    }

    /**
     * Returns the enchantments stored on a stack.
     *
     * @param stack item or enchanted book
     * @return enchantment component
     */
    public static ItemEnchantmentsComponent component(ItemStack stack) {
        var type = stack.isOf(Items.ENCHANTED_BOOK)
            ? DataComponentTypes.STORED_ENCHANTMENTS
            : DataComponentTypes.ENCHANTMENTS;

        var item = ItemEnchantmentsComponent.DEFAULT;
        return stack.getOrDefault(type, item);
    }

    /**
     * Collects enchantments and their current levels.
     *
     * @param stack item or enchanted book
     * @return enchantment levels by identifier
     */
    public static Map<String, Integer> levels(ItemStack stack) {
        Map<String, Integer> levels = new HashMap<>();

        var component = component(stack);
        for (var entry : component.getEnchantments()) {
            levels.put(id(entry), component.getLevel(entry));
        }

        return levels;
    }

    /**
     * Calculates the cost of applying an enchantment from a book.
     *
     * @param entry enchantment entry
     * @param level enchantment level
     * @return enchantment transfer cost
     */
    public static int cost(RegistryEntry<Enchantment> entry, int level) {
        return Math.max(1, entry.value().getAnvilCost() / 2) * level;
    }

    /**
     * Combines the enchantment levels of two ingredients.
     *
     * @param left left ingredient
     * @param right right ingredient
     * @return expected enchantment levels
     */
    public static Map<String, Integer> merge(ItemStack left, ItemStack right) {
        Map<String, Integer> expected = levels(left);

        levels(right).forEach((key, level) ->
            expected.merge(key, level, Math::max)
        );

        return Map.copyOf(expected);
    }

    //endregion

    //region Enchantment catalog

    /**
     * Loads the shared enchantment profiles.
     *
     * @return enchantment identifiers by item
     */
    private static Map<String, List<String>> load() {
        String name = "/assets/hyperglide/enchants.json";

        try (var stream = Enchants.class.getResourceAsStream(name)) {
            if (stream == null) return Map.of();

            Map<String, List<String>> items = new HashMap<>();
            InputStreamReader reader = new InputStreamReader(stream);

            Profile[] profiles = new Gson().fromJson(reader, Profile[].class);
            if (profiles == null) return Map.of();

            for (Profile profile : profiles) {
                List<String> enchants = List.of(profile.enchants);

                for (String item : profile.items) {
                    items.put(item, enchants);
                }
            }

            return Map.copyOf(items);
        } catch (IOException | RuntimeException ignored) {
            return Map.of();
        }
    }

    /**
     * Groups items sharing the same enchantments.
     *
     * @param items item identifiers
     * @param enchants enchantment identifiers
     */
    private record Profile(String[] items, String[] enchants) {}

    //endregion
}
