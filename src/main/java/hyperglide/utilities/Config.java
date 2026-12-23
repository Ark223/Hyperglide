package hyperglide.utilities;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.WidgetScreen;
import meteordevelopment.meteorclient.gui.WindowScreen;
import meteordevelopment.meteorclient.gui.renderer.GuiRenderer;
import meteordevelopment.meteorclient.gui.utils.SettingsWidgetFactory;
import meteordevelopment.meteorclient.gui.widgets.WLabel;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.EntityType;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Stores editable visual settings for a spawner.
 */
public final class Config implements API.Generic<Config> {

    private final Settings settings = new Settings();
    private final SettingGroup general = this.settings.getDefaultGroup();

    private final Setting<ShapeMode> shape = this.general.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape")
        .description("How detected spawners are rendered.")
        .defaultValue(ShapeMode.Both)
        .build()
    );

    private final Setting<SettingColor> side = this.general.add(new ColorSetting.Builder()
        .name("side-color")
        .description("The spawner fill color.")
        .defaultValue(new SettingColor(100, 200, 255, 32))
        .build()
    );

    private final Setting<SettingColor> line = this.general.add(new ColorSetting.Builder()
        .name("line-color")
        .description("The spawner outline color.")
        .defaultValue(new SettingColor(100, 200, 255, 255))
        .build()
    );

    private final Setting<Boolean> tracer = this.general.add(new BoolSetting.Builder()
        .name("tracer")
        .description("Draws a tracer to the spawner.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> color = this.general.add(new ColorSetting.Builder()
        .name("tracer-color")
        .description("The spawner tracer color.")
        .defaultValue(new SettingColor(100, 200, 255, 255))
        .build()
    );

    /**
     * Renders a spawner using these visual settings.
     *
     * @param event 3D render event
     * @param pos spawner position
     * @param tracers whether tracers are enabled globally
     */
    public void render(Render3DEvent event, BlockPos pos, boolean tracers) {
        Box box = new Box(pos);

        Render.box(event, box, this.side.get(),
            this.line.get(), this.shape.get()
        );

        if (tracers && this.tracer.get()) {
            Render.line(event, RenderUtils.center,
                box.getCenter(), this.color.get()
            );
        }
    }

    /**
     * Updates animated colors.
     */
    public void rainbow() {
        this.side.get().update();
        this.line.get().update();
        this.color.get().update();
    }

    //region Default editor

    /**
     * Creates the default configuration screen.
     *
     * @param theme active GUI theme
     * @return configuration screen
     */
    @Override
    public WidgetScreen createScreen(GuiTheme theme) {
        return this.screen(theme, "Default Config");
    }

    /**
     * Opens the visual settings editor.
     *
     * @param theme active GUI theme
     * @param title editor title
     * @return configuration screen
     */
    private WidgetScreen screen(GuiTheme theme, String title) {
        return new WindowScreen(theme, title) {
            @Override
            public void initWidgets() {
                Settings settings = Config.this.settings;
                WWidget widget = theme.settings(settings);
                this.add(widget).expandX();
            }
        };
    }

    //endregion

    //region Default serialization

    /**
     * Copies visual settings from another configuration.
     *
     * @param config configuration to copy
     * @return updated configuration
     */
    @Override
    public Config set(Config config) {
        this.side.set(new SettingColor(config.side.get()));
        this.line.set(new SettingColor(config.line.get()));
        this.color.set(new SettingColor(config.color.get()));

        this.shape.set(config.shape.get());
        this.tracer.set(config.tracer.get());
        return this;
    }

    /**
     * Creates an independent copy of the visual settings.
     *
     * @return copied configuration
     */
    @Override
    public Config copy() {
        return new Config().set(this);
    }

    /**
     * Serializes the visual settings.
     *
     * @return saved settings
     */
    @Override
    public NbtCompound toTag() {
        return this.settings.toTag();
    }

    /**
     * Restores visual settings from saved data.
     *
     * @param tag saved settings
     * @return restored configuration
     */
    @Override
    public Config fromTag(NbtCompound tag) {
        this.settings.reset();
        this.settings.fromTag(tag);
        return this;
    }

    //endregion

    /**
     * A generic setting with aligned editor and reset controls.
     *
     * @param <T> configuration type
     */
    public static final class Editor<T extends API.Generic<T>> extends GenericSetting<T> {
        static {
            SettingsWidgetFactory.registerCustomFactory(
                Editor.class, theme -> (table, setting) ->
                Editor.controls(theme, table, (Editor<?>) setting)
            );
        }

        /**
         * Creates an editable configuration setting.
         *
         * @param name setting name
         * @param description setting description
         * @param value default configuration
         */
        public Editor(String name, String description, T value) {
            this(name, description, value, null);
        }

        /**
         * Creates an editor with conditional visibility.
         *
         * @param name setting name
         * @param description setting description
         * @param value default configuration
         * @param visible setting visibility
         */
        public Editor(String name, String description, T value, IVisible visible) {
            super(name, description, value, null, null, visible);
        }

        /**
         * Adds the edit and reset button controllers.
         *
         * @param theme active GUI theme
         * @param table settings table
         * @param setting configuration setting
         */
        private static void controls(GuiTheme theme, WTable table, Editor<?> setting) {
            WButton bedit = theme.button(GuiRenderer.EDIT);
            WButton breset = theme.button(GuiRenderer.RESET);

            WButton edit = table.add(bedit).expandCellX().widget();
            edit.action = () -> MinecraftClient.getInstance().setScreen(
                setting.get().createScreen(theme)
            );

            WButton reset = table.add(breset).widget();
            reset.action = setting::reset;
        }
    }

    /**
     * Stores optional visual overrides for selected entity types.
     */
    public static final class Overrides implements API.Generic<Overrides> {
        private static final double spacing = 12.0;

        private final Supplier<Config> defaults;
        private final Supplier<Set<EntityType<?>>> entities;
        private final Map<String, Config> configs = new HashMap<>();

        /**
         * Creates an editor bound to the entity selection and global settings.
         *
         * @param entities selected entity types
         * @param defaults default visual settings
         */
        public Overrides(Supplier<Set<EntityType<?>>> entities,
            Supplier<Config> defaults) {
            this.entities = entities;
            this.defaults = defaults;
        }

        /**
         * Returns the custom or default visual settings.
         *
         * @param type entity type
         * @return applicable visual settings
         */
        public Config get(EntityType<?> type) {
            Config config = this.configs.get(id(type));
            return config != null ? config : this.defaults.get();
        }

        /**
         * Updates animated colors in custom configs.
         */
        public void rainbow() {
            for (Config config : this.configs.values()) {
                config.rainbow();
            }
        }

        //region Entity editor

        /**
         * Creates the entity configuration screen.
         *
         * @param theme active GUI theme
         * @return configuration screen
         */
        @Override
        public WidgetScreen createScreen(GuiTheme theme) {
            return new WindowScreen(theme, "Entity Configs") {
                @Override
                public void initWidgets() {
                    if (entities.get().isEmpty()) {
                        this.add(theme.label("Select entities first."));
                        return;
                    }

                    WTable table = this.add(theme.table()).expandX().widget();
                    table.horizontalSpacing = spacing;

                    Overrides.this.rows(theme, table, this);
                }
            };
        }

        /**
         * Populates the entity configuration table.
         *
         * @param theme active GUI theme
         * @param table entity settings table
         * @param parent parent screen
         */
        private void rows(GuiTheme theme, WTable table, WidgetScreen parent) {
            for (EntityType<?> type : this.entities.get().stream().sorted(
                Comparator.comparing(Overrides::id)).toList()) {
                this.row(theme, table, parent, type);
            }
        }

        /**
         * Adds the configuration controls for an entity.
         *
         * @param theme active GUI theme
         * @param table entity settings table
         * @param parent parent screen
         * @param type entity type to configure
         */
        private void row(GuiTheme theme, WTable table,
            WidgetScreen parent, EntityType<?> type) {

            String name = type.getName().getString();
            table.add(theme.label(name)).expandCellX();

            boolean exists = this.configs.containsKey(id(type));

            String label = exists ? "Custom" : "Default";
            WLabel state = table.add(theme.label(label)).widget();

            WButton edit = table.add(theme.button("Edit")).widget();
            edit.action = () -> this.edit(theme, parent, type, state);

            WButton reset = table.add(theme.button("Reset")).widget();
            reset.action = () -> this.reset(type, state);

            table.row();
        }

        /**
         * Opens an entity's custom configuration.
         *
         * @param theme active GUI theme
         * @param parent parent screen
         * @param type entity type
         * @param state configuration status label
         */
        private void edit(GuiTheme theme, WidgetScreen parent,
            EntityType<?> type, WLabel state) {

            Config config = this.configs.computeIfAbsent(
                id(type), key -> this.defaults.get().copy()
            );

            state.set("Custom");
            String name = type.getName().getString();

            WidgetScreen screen = config.screen(theme, name);
            screen.parent = parent;

            MinecraftClient.getInstance().setScreen(screen);
        }

        /**
         * Restores the default settings for an entity.
         *
         * @param type entity type
         * @param state configuration status label
         */
        private void reset(EntityType<?> type, WLabel state) {
            this.configs.remove(id(type));
            state.set("Default");
        }

        /**
         * Returns the registry identifier of an entity.
         *
         * @param type entity type
         * @return stable entity identifier
         */
        private static String id(EntityType<?> type) {
            return Registries.ENTITY_TYPE.getId(type).toString();
        }

        //endregion

        //region Entity serialization

        /**
         * Copies custom entity configs.
         *
         * @param value overrides to copy
         * @return updated overrides
         */
        @Override
        public Overrides set(Overrides value) {
            if (this == value) return this;

            this.configs.clear();
            value.configs.forEach((id, config) ->
                this.configs.put(id, config.copy())
            );

            return this;
        }

        /**
         * Creates an independent copy of the custom configs.
         *
         * @return copied overrides
         */
        @Override
        public Overrides copy() {
            return new Overrides(this.entities, this.defaults).set(this);
        }

        /**
         * Serializes the custom entity config data.
         *
         * @return saved overrides
         */
        @Override
        public NbtCompound toTag() {
            NbtCompound tag = new NbtCompound();
            this.configs.forEach((id, config) -> tag.put(id, config.toTag()));
            return tag;
        }

        /**
         * Restores custom entity configs from saved data.
         *
         * @param tag saved overrides
         * @return restored overrides
         */
        @Override
        public Overrides fromTag(NbtCompound tag) {
            this.configs.clear();

            for (String id : tag.getKeys()) {
                if (tag.get(id) instanceof NbtCompound data) {
                    Config config = new Config().fromTag(data);
                    this.configs.put(id, config);
                }
            }

            return this;
        }

        //endregion
    }
}
