package hyperglide.modules;

import hyperglide.Hyperglide;
import hyperglide.utilities.Config;
import hyperglide.utilities.Config.Overrides;
import hyperglide.utilities.Client;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.MobSpawnerBlockEntity;
import net.minecraft.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.block.spawner.TrialSpawnerLogic;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.attribute.DefaultAttributeRegistry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.WorldChunk;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class SpawnerESP extends Module {
    private static final int interval = 10;

    private final SettingGroup general = this.settings.getDefaultGroup();

    private final Setting<Set<EntityType<?>>> entities =
        this.general.add(new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Entities to search for in spawners.")
        .defaultValue(EntityType.BREEZE)
        .filter(type -> type != EntityType.PLAYER
             && type != EntityType.ARMOR_STAND
             && DefaultAttributeRegistry.hasDefinitionFor(type))
        .onChanged(types -> this.timer = 0)
        .build()
    );

    private final Setting<Config> defaults = this.general.add(new Config.Editor<>(
        "default-config", "Default settings for all entities.",
        new Config()
    ));

    private final Setting<Overrides> configs = this.general.add(new Config.Editor<>(
        "entity-configs", "Visual settings for each entity.",
        new Overrides(this.entities::get, this.defaults::get)
    ));

    private final Setting<Boolean> tracers = this.general.add(new BoolSetting.Builder()
        .name("tracers")
        .description("Draws tracers to detected spawners.")
        .defaultValue(true)
        .build()
    );

    private final List<Spawner> spawners = new ArrayList<>();

    private ClientWorld world;
    private int count, timer;

    public SpawnerESP() {
        super(Hyperglide.CATEGORY, "spawner-esp",
            "Highlights spawners containing selected entities."
        );
    }

    /**
     * Clears previously detected spawners.
     */
    @Override
    public void onActivate() {
        this.reset();
    }

    /**
     * Clears cached spawners when disabled.
     */
    @Override
    public void onDeactivate() {
        this.reset();
    }

    /**
     * Returns the number of rendered spawners.
     *
     * @return spawner count
     */
    @Override
    public String getInfoString() {
        return Integer.toString(this.count);
    }

    //region Event handlers

    /**
     * Refreshes spawners in loaded chunks.
     *
     * @param event post-tick event
     */
    @EventHandler
    private void tick(TickEvent.Post event) {
        if (!this.ready()) return;

        this.defaults.get().rainbow();
        this.configs.get().rainbow();

        if (this.timer > 0) {
            this.timer--;
            return;
        }

        this.timer = interval - 1;
        this.scan();
    }

    /**
     * Renders detected spawners and optional tracers.
     *
     * @param event 3D render event
     */
    @EventHandler
    private void render(Render3DEvent event) {
        this.count = 0;

        if (!Client.loaded() || this.world != this.mc.world) {
            return;
        }

        for (Spawner spawner : this.spawners) {
            this.draw(event, spawner);
        }
    }

    //endregion

    //region State and rendering

    /**
     * Resets the spawner cache and scan timer.
     */
    private void reset() {
        this.spawners.clear();
        this.world = null;

        this.count = 0;
        this.timer = 0;
    }

    /**
     * Prepares scanning for the current world.
     *
     * @return true when the world is ready
     */
    private boolean ready() {
        if (!Client.loaded()) {
            this.reset();
            return false;
        }

        if (this.world != this.mc.world) {
            this.reset();
            this.world = this.mc.world;
        }

        return true;
    }

    /**
     * Renders a spawner if it is selected and loaded.
     *
     * @param event 3D render event
     * @param spawner detected spawner
     */
    private void draw(Render3DEvent event, Spawner spawner) {
        if (!this.selected(spawner.type)) return;
        if (!this.loaded(spawner.block)) return;

        BlockPos pos = spawner.block.getPos();

        Config config = this.configs.get().get(spawner.type);
        config.render(event, pos, this.tracers.get());

        this.count++;
    }

    //endregion

    //region Spawner detection

    /**
     * Scans nearby loaded chunks without loading new ones.
     */
    private void scan() {
        this.spawners.clear();
        if (this.entities.get().isEmpty()) return;

        int cx = this.mc.player.getBlockX() >> 4;
        int cz = this.mc.player.getBlockZ() >> 4;

        int range = this.mc.options.getViewDistance().getValue();

        for (int tx = cx - range; tx <= cx + range; tx++)
        for (int tz = cz - range; tz <= cz + range; tz++) {
            WorldChunk chunk = this.chunk(tx, tz);
            if (chunk != null) this.scan(chunk);
        }
    }

    /**
     * Collects matching spawners in a loaded chunk.
     *
     * @param chunk chunk to scan
     */
    private void scan(WorldChunk chunk) {
        var entities = chunk.getBlockEntities();
        for (BlockEntity block : entities.values()) {
            if (block.isRemoved()) continue;

            EntityType<?> type = this.type(block);
            if (!this.selected(type)) continue;

            this.spawners.add(new Spawner(block, type));
        }
    }

    /**
     * Finds the displayed entity of a spawner.
     *
     * @param block block entity to inspect
     * @return displayed entity type, or null when unknown
     */
    private EntityType<?> type(BlockEntity block) {
        Entity entity = this.entity(block);
        return entity != null ? entity.getType() : null;
    }

    /**
     * Returns the entity displayed by a spawner.
     *
     * @param block block entity to inspect
     * @return displayed entity, or null when unknown
     */
    private Entity entity(BlockEntity block) {
        if (block instanceof MobSpawnerBlockEntity spawner) {
            return spawner.getLogic().getRenderedEntity(
                this.mc.world, spawner.getPos()
            );
        }

        if (block instanceof TrialSpawnerBlockEntity spawner) {
            TrialSpawnerLogic logic = spawner.getSpawner();
            return logic.getData().setDisplayEntity(logic,
                this.mc.world, spawner.getSpawnerState()
            );
        }

        return null;
    }

    /**
     * Checks whether an entity type is selected.
     *
     * @param type entity type
     * @return true when the entity is selected
     */
    private boolean selected(EntityType<?> type) {
        if (type == null) return false;
        return this.entities.get().contains(type);
    }

    /**
     * Checks whether a cached spawner is still loaded.
     *
     * @param block cached spawner
     * @return true when the spawner remains in the world
     */
    private boolean loaded(BlockEntity block) {
        if (block.isRemoved()) return false;
        BlockPos pos = block.getPos();

        int px = pos.getX() >> 4;
        int pz = pos.getZ() >> 4;

        WorldChunk chunk = this.chunk(px, pz);
        if (chunk == null) return false;

        var entities = chunk.getBlockEntities();
        return entities.get(pos) == block;
    }

    /**
     * Returns a loaded chunk without loading new ones.
     *
     * @param px chunk X position
     * @param pz chunk Z position
     * @return loaded chunk, or null when unavailable
     */
    private WorldChunk chunk(int px, int pz) {
        var manager = this.mc.world.getChunkManager();
        return manager.getWorldChunk(px, pz, false);
    }

    //endregion

    /**
     * Stores a detected spawner and its entity type.
     *
     * @param block spawner block entity
     * @param type displayed entity type
     */
    private record Spawner(BlockEntity block, EntityType<?> type) {}
}
