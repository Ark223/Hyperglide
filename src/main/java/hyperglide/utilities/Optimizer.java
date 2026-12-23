package hyperglide.utilities;

import com.google.gson.Gson;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.entry.RegistryEntry;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BinaryOperator;

/**
 * Finds efficient anvil combinations using precomputed paths.
 */
public final class Optimizer {
    private static final int capacity = 8;
    private static final int maximum = 39;

    /**
     * Prevents instantiation of the utility class.
     */
    private Optimizer() {}

    //region Item combinations

    /**
     * Finds the next affordable anvil operation.
     *
     * @param item selected item type
     * @param selected desired enchantments
     * @param inventory available inventory slots
     * @param experience available experience levels
     * @return next combination, or null when unavailable
     */
    public static Plan find(Item item, Set<String> selected,
        List<Input> inventory, int experience) {

        if (selected.isEmpty() || experience <= 0) return null;

        var entries = Enchants.selection(item, selected);
        if (entries == null) return null;

        Request request = new Request(item, selected, entries, experience);
        Candidates candidates = scan(request, inventory);

        candidates.targets.sort(
            Comparator.comparingInt(Candidate::size)
            .reversed().thenComparingInt(Candidate::penalty)
        );

        for (Candidate target : candidates.targets) {
            List<Candidate> pool = pool(target, candidates.books);
            if (pool.isEmpty()) continue;

            Plan plan = next(request, target, pool);
            if (plan != null) return plan;
        }

        return null;
    }

    /**
     * Collects eligible items and books from the inventory.
     *
     * @param request combination request
     * @param inventory available inventory slots
     * @return available anvil ingredients
     */
    private static Candidates scan(Request request, List<Input> inventory) {
        List<Candidate> books = new ArrayList<>();
        List<Candidate> targets = new ArrayList<>();

        for (Input input : inventory) {
            ItemStack stack = input.stack;
            if (!valid(stack)) continue;

            if (stack.isOf(Items.ENCHANTED_BOOK)) {
                Candidate book = candidate(input, request, true);
                if (book != null && book.weight > 0 &&
                    book.total() <= maximum) books.add(book);
            }

            if (!stack.isOf(request.type)) continue;

            Candidate target = candidate(input, request, false);
            if (target == null) continue;

            if (!target.enchants.equals(request.selected)) {
                targets.add(target);
            }
        }

        return new Candidates(books, targets);
    }

    /**
     * Reads the enchantments eligible for a combination.
     *
     * @param input inventory slot and stack
     * @param request combination request
     * @param book whether the stack is a source book
     * @return eligible ingredient, or null when unsuitable
     */
    private static Candidate candidate(Input input, Request request, boolean book) {
        var component = Enchants.component(input.stack);
        Set<String> names = new HashSet<>();
        int weight = 0;

        for (var entry : component.getEnchantments()) {
            String name = Enchants.id(entry);
            boolean chosen = request.selected.contains(name);

            if (!request.accepts(entry, chosen, book)) return null;
            if (!chosen) continue;

            int level = component.getLevel(entry);
            int max = entry.value().getMaxLevel();

            if (level > max || book && level < max) return null;
            if (level < max) continue;

            names.add(name);
            weight += Enchants.cost(entry, level);
        }

        return new Candidate(input, Set.copyOf(names), weight);
    }

    /**
     * Prefers books without overlapping enchantments.
     *
     * @param target item to enchant
     * @param books available books
     * @return useful books for the target
     */
    private static List<Candidate> pool(Candidate target, List<Candidate> books) {
        List<Candidate> disjoint = new ArrayList<>();

        List<Candidate> pool = unique(target, books);
        pool.sort(priority(target));

        Set<String> used = new HashSet<>();
        Set<String> all = new HashSet<>();

        for (Candidate book : pool) {
            all.addAll(book.enchants);

            if (book.disjoint(used)) {
                disjoint.add(book);
                used.addAll(book.enchants);
            }
        }

        all.removeAll(target.enchants);
        return used.containsAll(all) ? disjoint : pool;
    }

    /**
     * Keeps the cheapest copy of each useful book.
     *
     * @param target item to enchant
     * @param books available books
     * @return books with distinct enchantment sets
     */
    private static List<Candidate> unique(Candidate target, List<Candidate> books) {
        Map<Set<String>, Candidate> unique = new HashMap<>();

        BinaryOperator<Candidate> comparer = (a, b)
            -> a.penalty() <= b.penalty() ? a : b;

        for (Candidate book : books) {
            if (book.input.slot == target.input.slot) continue;

            if (!target.enchants.containsAll(book.enchants)) {
                unique.merge(book.enchants, book, comparer);
            }
        }

        return new ArrayList<>(unique.values());
    }

    /**
     * Orders books by coverage and cost.
     *
     * @param target item to enchant
     * @return book priority comparator
     */
    private static Comparator<Candidate> priority(Candidate target) {
        return Comparator.comparingLong(
            (Candidate book) -> book.coverage(target))
            .reversed().thenComparingInt(Candidate::total)
            .thenComparingInt(book -> book.input.slot);
    }

    /**
     * Finds the next combination for a target.
     *
     * @param request combination request
     * @param target item to enchant
     * @param books available books
     * @return planned combination, or null when unavailable
     */
    private static Plan next(Request request, Candidate target, List<Candidate> books) {
        books.sort(Comparator.comparingInt(Candidate::code));

        int move = lookup(target, books);
        int left = move >> 4, right = move & 15;

        boolean valid = valid(left, right, books.size());
        if (!valid) return direct(request, target, books);

        Candidate base = left == 0 ? target : books.get(left - 1);
        return plan(request, base, books.get(right - 1));
    }

    /**
     * Checks whether a stored move references valid ingredients.
     *
     * @param left left ingredient index
     * @param right right ingredient index
     * @param size available book count
     * @return true when both indices are valid
     */
    private static boolean valid(int left, int right, int size) {
        return left >= 0 && left <= size && right > 0
            && right <= size && left != right;
    }

    /**
     * Finds an affordable book to apply directly.
     *
     * @param request combination request
     * @param target item to enchant
     * @param books available books
     * @return direct combination, or null when unavailable
     */
    private static Plan direct(Request request, Candidate target, List<Candidate> books) {
        return books.stream()
            .filter(book -> request.affordable(target.cost(book)))
            .min(priority(target))
            .map(book -> plan(request, target, book)).orElse(null);
    }

    /**
     * Captures an affordable anvil combination.
     *
     * @param request combination request
     * @param target left ingredient
     * @param source right ingredient
     * @return planned combination, or null when unaffordable
     */
    private static Plan plan(Request request, Candidate target, Candidate source) {
        int cost = target.cost(source);
        if (!request.affordable(cost)) return null;

        Input left = target.input, right = source.input;
        var expected = Enchants.merge(left.stack, right.stack);

        return new Plan(request.type,
            Set.copyOf(request.selected), left.slot, right.slot,
            left.stack.copy(), right.stack.copy(), expected, cost
        );
    }

    /**
     * Checks whether a stack is eligible for combination.
     *
     * @param stack item or enchanted book
     * @return true when a single item is within the repair limit
     */
    private static boolean valid(ItemStack stack) {
        if (stack.getCount() != 1) return false;

        int penalty = repair(stack);
        return penalty >= 0 && penalty <= maximum;
    }

    /**
     * Returns the prior work penalty for a specific item.
     *
     * @param stack item or enchanted book
     * @return anvil repair cost
     */
    private static int repair(ItemStack stack) {
        return stack.getOrDefault(DataComponentTypes.REPAIR_COST, 0);
    }

    //endregion

    //region Book database

    /**
     * Retrieves the next operation from the trie.
     *
     * @param target item to enchant
     * @param books sorted book candidates
     * @return packed move, or zero when unavailable
     */
    private static int lookup(Candidate target, List<Candidate> books) {
        if (books.size() > capacity) return 0;

        Set<String> names = new HashSet<>();
        Database data = Lookup.paths.join();

        int penalty = target.penalty();
        int node = data.roots.getOrDefault(penalty, -1);

        for (Candidate book : books) {
            int code = book.code();

            if (node < 0 || code == 0) return 0;
            if (!book.disjoint(names)) return 0;

            names.addAll(book.enchants);
            node = data.child(node, code);
        }

        return data.move(node);
    }

    /**
     * Checks whether the database load has finished.
     *
     * @return true when combinations can be retrieved
     */
    public static boolean ready() {
        return Lookup.paths.isDone();
    }

    /**
     * Loads the enchantment database asynchronously.
     */
    private static final class Lookup {
        private static final Database empty =
            new Database(Map.of(), new int[0][]);

        private static final CompletableFuture<Database> paths =
            CompletableFuture.supplyAsync(Lookup::load);

        /**
         * Loads the lookup database.
         *
         * @return parsed database, or an empty database when unavailable
         */
        private static Database load() {
            String name = "/assets/hyperglide/anvil.json";

            try (var stream = Optimizer.class.getResourceAsStream(name)) {
                if (stream == null) return empty;

                var reader = new InputStreamReader(stream, StandardCharsets.UTF_8);
                Database data = new Gson().fromJson(reader, Database.class);
                if (data == null || data.roots == null || data.nodes == null) {
                    return empty;
                } else {
                    return data;
                }
            } catch (IOException | RuntimeException ignored) {
                return empty;
            }
        }
    }

    /**
     * Stores the shared lookup trie structure.
     *
     * @param roots root nodes by prior work penalty
     * @param nodes moves and descriptor ranges
     */
    private record Database(Map<Integer, Integer> roots, int[][] nodes) {
        /**
         * Finds the child matching a book descriptor.
         *
         * @param node current node index
         * @param code book descriptor
         * @return child node index, or -1 when unavailable
         */
        private int child(int node, int code) {
            int[] row = this.row(node);
            if (row == null) return -1;

            for (int idx = 1; idx + 2 < row.length; idx += 3) {
                if (code < row[idx]) break;
                if (code <= row[idx + 1]) return row[idx + 2];
            }

            return -1;
        }

        /**
         * Returns the operation stored at a node.
         *
         * @param node node index
         * @return packed operation, or zero when unavailable
         */
        private int move(int node) {
            int[] row = this.row(node);
            return row != null && row.length != 0 ? row[0] : 0;
        }

        /**
         * Returns the data stored at a trie node.
         *
         * @param node node index
         * @return node data, or null when unavailable
         */
        private int[] row(int node) {
            boolean exists = node >= 0 && node < this.nodes.length;
            return exists ? this.nodes[node] : null;
        }
    }

    //endregion

    /**
     * Holds an inventory stack and its slot.
     *
     * @param slot screen slot
     * @param stack item stack
     */
    public record Input(int slot, ItemStack stack) {}

    /**
     * Holds a planned anvil combination.
     *
     * @param type selected item type
     * @param selected desired enchantments
     * @param left left ingredient slot
     * @param right right ingredient slot
     * @param item left ingredient
     * @param book right ingredient
     * @param expected expected enchantment levels
     * @param cost required experience levels
     */
    public record Plan(Item type, Set<String> selected,
        int left, int right, ItemStack item, ItemStack book,
        Map<String, Integer> expected, int cost) {

        /**
         * Checks the anvil output against the planned enchantments.
         *
         * @param stack anvil result
         * @return true when the result matches the plan
         */
        public boolean matches(ItemStack stack) {
            if (!stack.isOf(this.item.getItem()) ||
                stack.getCount() != 1) {
                return false;
            }

            return Enchants.levels(stack)
                .equals(this.expected) && Objects.equals(
                    stack.get(DataComponentTypes.CUSTOM_NAME),
                    this.item.get(DataComponentTypes.CUSTOM_NAME)
                );
        }
    }

    /**
     * Holds the selected item, enchantments and available levels.
     *
     * @param type selected item type
     * @param selected desired enchantments
     * @param entries selected enchantment entries
     * @param levels available experience levels
     */
    private record Request(Item type, Set<String> selected,
        List<RegistryEntry<Enchantment>> entries, int levels) {

        /**
         * Checks whether an enchantment suits the combination.
         *
         * @param entry enchantment to check
         * @param chosen whether the enchantment is selected
         * @param book whether the ingredient is a book
         * @return true when the enchantment is suitable
         */
        private boolean accepts(
            RegistryEntry<Enchantment> entry, boolean chosen, boolean book) {
            return book ? chosen : Enchants.compatible(entry, this.entries);
        }

        /**
         * Checks whether a combination is affordable.
         *
         * @param cost combination cost
         * @return true when within the applicable level limit
         */
        private boolean affordable(int cost) {
            return cost > 0 && cost <= Math.min(maximum, this.levels);
        }
    }

    /**
     * Holds the eligible anvil ingredients.
     *
     * @param books available enchanted books
     * @param targets items awaiting enchantments
     */
    private record Candidates(List<Candidate> books, List<Candidate> targets) {}

    /**
     * Holds an ingredient and its enchantments.
     *
     * @param input inventory slot and stack
     * @param enchants completed enchantments
     * @param weight enchantment transfer cost
     */
    private record Candidate(Input input, Set<String> enchants, int weight) {
        /**
         * Returns the ingredient's prior work penalty.
         *
         * @return anvil repair cost
         */
        private int penalty() {
            return repair(this.input.stack);
        }

        /**
         * Counts the completed enchantments.
         *
         * @return enchantment count
         */
        private int size() {
            return this.enchants.size();
        }

        /**
         * Counts enchantments missing from the target.
         *
         * @param target item to enchant
         * @return number of useful enchantments
         */
        private long coverage(Candidate target) {
            return this.enchants.stream().filter(name ->
                !target.enchants.contains(name)).count();
        }

        /**
         * Checks whether the enchantments do not overlap.
         *
         * @param names enchantments to compare
         * @return true when no enchantments overlap
         */
        private boolean disjoint(Set<String> names) {
            return Collections.disjoint(this.enchants, names);
        }

        /**
         * Returns the transfer cost including prior work.
         *
         * @return ingredient cost
         */
        private int total() {
            return this.penalty() + this.weight;
        }

        /**
         * Calculates the combined anvil cost.
         *
         * @param source right ingredient
         * @return total combination cost
         */
        private int cost(Candidate source) {
            return this.penalty() + source.total();
        }

        /**
         * Packs the book cost and prior work penalty.
         *
         * @return book descriptor, or zero when unsupported
         */
        private int code() {
            int value = this.penalty() + 1;
            if (value <= 0 || Integer.bitCount(value) != 1 ||
                this.weight < 1 || this.weight > maximum) {
                return 0;
            }

            int zeroes = Integer.numberOfTrailingZeros(value);
            return zeroes * maximum + this.weight;
        }
    }
}
