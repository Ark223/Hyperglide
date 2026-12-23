package hyperglide.modules;

import hyperglide.Hyperglide;
import hyperglide.utilities.Client;
import hyperglide.utilities.Hotbar;
import hyperglide.utilities.Packets;
import hyperglide.utilities.Player;
import hyperglide.utilities.Render;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.FluidBlock;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket.Action;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.WorldChunk;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.stream.IntStream;

public class MiningTweaks extends Module {
    private static final int interval = 15;
    private static final long pause = 250;
    private static final long space = 300;

    private static final int haxis = 16;
    private static final int yaxis = 8;
    private static final int limit = 6;

    private static final double reach = 5.0;
    private static final double threshold = 0.7;
    private static final double standard = 1.0;

    private final SettingGroup general = this.settings.getDefaultGroup();
    private final SettingGroup visuals = this.settings.createGroup("Visuals");

    private final Setting<Boolean> swapback = this.general.add(new BoolSetting.Builder()
        .name("swap-hand-back")
        .description("Restores the main hotbar slot after mining finishes.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> retries = this.general.add(new IntSetting.Builder()
        .name("maximum-retries")
        .description("Maximum mining retries after a block fails to break.")
        .defaultValue(1)
        .min(0)
        .sliderMax(2)
        .build()
    );

    private final Setting<Integer> timeout = this.general.add(new IntSetting.Builder()
        .name("packet-timeout")
        .description("Ticks to wait for server to confirm a block was broken.")
        .defaultValue(4)
        .min(1)
        .sliderMax(10)
        .build()
    );

    private final Setting<Integer> cooldown = this.general.add(new IntSetting.Builder()
        .name("retry-cooldown")
        .description("Delay in ticks before starting another mining attempt.")
        .defaultValue(5)
        .min(1)
        .sliderMax(10)
        .build()
    );

    private final Setting<Integer> arming = this.general.add(new IntSetting.Builder()
        .name("tool-sync-delay")
        .description("Delay in ticks after switching tools before mining starts.")
        .defaultValue(3)
        .min(1)
        .sliderMax(5)
        .build()
    );

    private final Setting<Integer> vanilla = this.general.add(new IntSetting.Builder()
        .name("vanilla-cutoff")
        .description("Uses vanilla mining for breaks within this limit in ticks.")
        .defaultValue(1)
        .min(0)
        .sliderMax(5)
        .build()
    );

    private final Setting<Boolean> render = this.visuals.add(new BoolSetting.Builder()
        .name("render")
        .description("Renders packet mining progress and queued blocks.")
        .defaultValue(true)
        .build()
    );

    private final Setting<ShapeMode> shape = this.visuals.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape")
        .description("How mining progress and queued blocks are rendered.")
        .defaultValue(ShapeMode.Lines)
        .visible(this.render::get)
        .build()
    );

    private final Setting<SettingColor> qside = this.visuals.add(new ColorSetting.Builder()
        .name("queue-side-color")
        .description("The queued block fill color.")
        .defaultValue(new SettingColor(255, 255, 255, 32))
        .visible(this.render::get)
        .build()
    );

    private final Setting<SettingColor> qline = this.visuals.add(new ColorSetting.Builder()
        .name("queue-line-color")
        .description("The queued block outline color.")
        .defaultValue(new SettingColor(255, 255, 255, 255))
        .visible(this.render::get)
        .build()
    );

    private final Setting<SettingColor> pside = this.visuals.add(new ColorSetting.Builder()
        .name("primary-side-color")
        .description("The primary block fill color.")
        .defaultValue(new SettingColor(255, 160, 0, 32))
        .visible(this.render::get)
        .build()
    );

    private final Setting<SettingColor> pline = this.visuals.add(new ColorSetting.Builder()
        .name("primary-line-color")
        .description("The primary block outline color.")
        .defaultValue(new SettingColor(255, 160, 0, 255))
        .visible(this.render::get)
        .build()
    );

    private final Setting<SettingColor> sside = this.visuals.add(new ColorSetting.Builder()
        .name("secondary-side-color")
        .description("The secondary block fill color.")
        .defaultValue(new SettingColor(255, 0, 0, 32))
        .visible(this.render::get)
        .build()
    );

    private final Setting<SettingColor> sline = this.visuals.add(new ColorSetting.Builder()
        .name("secondary-line-color")
        .description("The secondary block outline color.")
        .defaultValue(new SettingColor(255, 0, 0, 255))
        .visible(this.render::get)
        .build()
    );

    private final Deque<Request> queue = new ArrayDeque<>();

    private Target primary;
    private Target secondary;
    private ClientWorld world;
    private BlockPos decoy;

    private int scan;
    private int tick;
    private int slot;

    private long ready;
    private long resume;

    public MiningTweaks() {
        super(Hyperglide.CATEGORY, "mining-tweaks",
            "Enables queued packet mining with double break support."
        );
    }

    /**
     * Clears runtime state before the module starts.
     */
    @Override
    public void onActivate() {
        this.reset();
    }

    /**
     * Aborts active mining targets and clears runtime state.
     */
    @Override
    public void onDeactivate() {
        if (Client.ready() && Client.interaction() &&
            this.mc.world == this.world) {
            this.abort(this.primary);
            this.abort(this.secondary);
            this.restore();
        }

        this.reset();
    }

    //region Event handlers

    /**
     * Updates active mining targets and queued requests.
     *
     * @param event pre-tick event
     */
    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (this.world != this.mc.world) {
            this.reset();
        }

        if (!Client.ready() || Player.consuming()) {
            return;
        }

        this.tick++;
        this.clean();

        this.update(this.secondary);
        this.update(this.primary);
        this.fill();

        if (this.idle()) this.restore();
        this.refresh();
    }

    /**
     * Renders mining progress and queued blocks.
     *
     * @param event 3D render event
     */
    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!Client.ready() || !this.render.get() ||
            this.world != this.mc.world) {
            return;
        }

        for (Request request : this.queue) {
            Render.box(event, request.pos, this.qside.get(),
                this.qline.get(), this.shape.get()
            );
        }

        if (this.secondary != null) {
            this.box(event, this.secondary,
                this.sside.get(), this.sline.get()
            );
        }

        if (this.primary != null) {
            this.box(event, this.primary,
                this.pside.get(), this.pline.get()
            );
        }
    }

    //endregion

    //region State management

    /**
     * Clears queues, targets, timers and mining state.
     */
    private void reset() {
        this.queue.clear();

        this.primary = null;
        this.secondary = null;
        this.world = this.mc.world;
        this.decoy = null;

        this.scan = 0;
        this.tick = 0;
        this.slot = -1;

        this.ready = 0;
        this.resume = 0;
    }

    /**
     * Checks whether all mining operations have finished.
     *
     * @return true when no mining work remains
     */
    private boolean idle() {
        if (this.primary != null) return false;
        return this.secondary == null && this.queue.isEmpty();
    }

    //endregion

    //region Mining requests

    /**
     * Checks whether a block should use vanilla mining.
     *
     * @param pos block position to check
     * @return true when vanilla mining should handle the block
     */
    public boolean bypass(BlockPos pos) {
        int vanilla = this.vanilla.get();
        if (!Client.ready() || pos == null ||
            vanilla <= 0 || this.tracked(pos)) {
            return false;
        }

        BlockState state = this.mc.world.getBlockState(pos);
        if (!this.breakable(pos, state)) return false;

        float delta = this.delta(state, pos);
        return delta >= 1.0F / vanilla;
    }

    /**
     * Queues a block for packet mining.
     *
     * @param pos block position to mine
     * @param side preferred block face
     * @return true when the block is tracked or queued
     */
    public boolean mine(BlockPos pos, Direction side) {
        if (!Client.ready() || pos == null || side == null ||
            !Client.interaction() || Player.consuming()) {
            return false;
        }

        if (this.world != this.mc.world) this.reset();
        if (this.tracked(pos)) return true;

        BlockState state = this.mc.world.getBlockState(pos);
        if (!this.breakable(pos, state)) return false;

        this.queue.addLast(new Request(pos, side, 0, 0));
        this.fill();
        return true;
    }

    /**
     * Checks whether a block is active or queued.
     *
     * @param pos block position to check
     * @return true when the block is already tracked
     */
    public boolean tracked(BlockPos pos) {
        return this.primary != null && this.primary.pos.equals(pos)
            || this.secondary != null && this.secondary.pos.equals(pos)
            || this.queue.stream().anyMatch(req -> req.pos.equals(pos));
    }

    //endregion

    //region Queue management

    /**
     * Removes requests that can no longer be mined.
     */
    private void clean() {
        this.queue.removeIf(request -> !this.breakable(
            request.pos, this.mc.world.getBlockState(request.pos)
        ));
    }

    /**
     * Starts available primary and secondary mining targets.
     */
    private void fill() {
        if (this.queue.isEmpty()) return;
        if (this.primary == null) this.open();

        if (!this.queue.isEmpty() && this.parkable()) {
            this.overlap();
        }
    }

    /**
     * Starts the next available primary target.
     */
    private void open() {
        long timer = System.currentTimeMillis();
        if (timer < this.resume) return;

        if (this.secondary != null && this.decoy(
            this.secondary.slot) == null) return;

        Target target = this.next();
        if (target != null) this.begin(target);
    }

    /**
     * Starts another target when double break is available.
     */
    private void overlap() {
        BlockPos pos = this.decoy(this.primary.slot);
        if (pos == null) return;

        Target target = this.next();
        if (target == null) return;

        this.park(pos);
        this.begin(target);
    }

    /**
     * Removes the next breakable request and creates its target.
     *
     * @return next mining target, or null when none is available
     */
    private Target next() {
        Iterator<Request> iterator = this.queue.iterator();
        long now = System.currentTimeMillis();

        while (iterator.hasNext()) {
            Request request = iterator.next();
            if (now < request.ready) continue;

            iterator.remove();
            BlockState state = this.mc.world.getBlockState(request.pos);
            if (!this.breakable(request.pos, state)) continue;

            Direction side = this.face(request.pos, request.side);
            return new Target(request, state, side);
        }

        return null;
    }

    /**
     * Parks the primary target while preserving mining progress.
     *
     * @param pos active decoy position
     */
    private void park(BlockPos pos) {
        Target target = this.primary;

        this.select(target.slot);
        this.divert(pos);
        this.packet(Action.STOP_DESTROY_BLOCK, target.pos, target.side);

        target.limit = standard;
        target.normal = false;

        this.secondary = target;
        this.primary = null;
    }

    /**
     * Checks whether the primary target can be parked as secondary.
     *
     * @return true when double-break parking is currently allowed
     */
    private boolean parkable() {
        return this.secondary == null
            && System.currentTimeMillis() >= this.ready
            && this.primary != null && !this.primary.arming()
            && this.primary.updated == this.tick
            && this.primary.work < standard
            && !this.primary.finished();
    }

    //endregion

    //region Mining control

    /**
     * Prepares a target and selects its best tool.
     *
     * @param target target to begin
     */
    private void begin(Target target) {
        target.side = this.face(target.pos, target.side);
        target.slot = this.best(target.state, target.pos);

        this.primary = target;

        int selected = Hotbar.selected();
        this.select(target.slot);

        if (selected != target.slot) {
            this.delay(target);
            return;
        }

        this.start(target);
    }

    /**
     * Updates the current state of a mining target.
     *
     * @param target target to update
     */
    private void update(Target target) {
        if (target == null || !this.valid(target)) return;
        long timer = System.currentTimeMillis() - target.finish;

        if (target.arming()) {
            this.arm(target);
        } else if (!target.finished()) {
            this.work(target);
        } else if (timer >= this.timeout.get() * 50L) {
            this.fail(target);
        }
    }

    /**
     * Validates an active mining target.
     *
     * @param target target to validate
     * @return true when mining can continue
     */
    private boolean valid(Target target) {
        BlockState state = this.mc.world.getBlockState(target.pos);

        if (state.isAir()) {
            this.remove(target, true);
            return false;
        }

        if (!this.reachable(target.pos) || !state.equals(target.state)) {
            this.fail(target);
            return false;
        }

        return true;
    }

    /**
     * Waits until the tool is ready before starting a target.
     *
     * @param target target waiting to start
     */
    private void arm(Target target) {
        int slot = this.best(target.state, target.pos);
        int selected = Hotbar.selected();

        if (slot != target.slot || selected != slot) {
            target.slot = slot;
            this.select(slot);

            this.delay(target);
            return;
        }

        if (this.tick >= target.ready) this.start(target);
    }

    /**
     * Schedules the tool synchronization delay.
     *
     * @param target target waiting to start
     */
    private void delay(Target target) {
        target.ready = this.tick + this.arming.get();
    }

    /**
     * Initializes mining progress by sending destroy packets.
     *
     * @param target target to start
     */
    private void start(Target target) {
        target.delta = Math.max(0.0F, this.delta(target));
        target.work = target.delta;
        target.ready = -1;

        boolean instant = target.delta >= 1.0F;
        BlockPos pos = instant ? null : this.decoy(target.slot);

        target.limit = this.threshold(pos);
        target.normal = this.normal(pos);

        this.packet(Action.START_DESTROY_BLOCK, target.pos, target.side);

        if (target.normal) target.sample = System.nanoTime();
        if (pos != null) this.divert(pos);

        this.mc.player.swingHand(Hand.MAIN_HAND);
        if (instant) target.finish = System.currentTimeMillis();
    }

    /**
     * Advances mining progress for the current target.
     *
     * @param target active mining target
     */
    private void work(Target target) {
        BlockPos pos = this.assist(target);
        if (this.advance(target)) {
            this.finish(target, pos);
        }
    }

    //endregion

    //region Target lifecycle

    /**
     * Marks a target finished and sends its stop action.
     *
     * @param target target to finish
     * @param pos active decoy position, if available
     */
    private void finish(Target target, BlockPos pos) {
        target.finish = System.currentTimeMillis();
        if (target != this.primary) return;

        this.select(target.slot);
        this.divert(target, pos);
        this.packet(Action.STOP_DESTROY_BLOCK, target.pos, target.side);

        if (this.normal(target)) {
            target.finish = System.currentTimeMillis();
            this.resume = target.finish + space;
        }
    }

    /**
     * Handles a failed target and schedules a retry.
     *
     * @param target failed target
     */
    private void fail(Target target) {
        BlockState state = this.mc.world.getBlockState(target.pos);

        this.cancel(target);

        if (this.normal(target) && !target.arming()) {
            long timer = System.currentTimeMillis() + 50L;
            this.resume = Math.max(this.resume, timer);
        }

        this.remove(target, false);
        this.retry(target, state);
    }

    /**
     * Queues attempt when the target can still be mined.
     *
     * @param target failed target
     * @param state current block state
     */
    private void retry(Target target, BlockState state) {
        if (!this.reachable(target.pos) ||
            !state.equals(target.state) ||
            target.retry >= this.retries.get()) {
            return;
        }

        long ready = System.currentTimeMillis();
        ready += this.cooldown.get() * 50L;

        this.queue.addFirst(new Request(target.pos,
            target.side, target.retry + 1, ready
        ));
    }

    /**
     * Aborts an unfinished target by cancelling it.
     *
     * @param target target to abort
     */
    private void abort(Target target) {
        if (target != null && !target.finished()) {
            this.cancel(target);
        }
    }

    /**
     * Cancels a started mining attempt immediately.
     *
     * @param target target to cancel
     */
    private void cancel(Target target) {
        if (target.arming()) return;

        this.select(target.slot);
        this.packet(Action.ABORT_DESTROY_BLOCK, target.pos, target.side);
    }

    /**
     * Removes an active target and updates secondary one.
     *
     * @param target target to remove
     * @param confirmed whether the target was broken
     */
    private void remove(Target target, boolean confirmed) {
        if (target == this.primary) {
            this.primary = null;
        } else if (target == this.secondary) {
            this.secondary = null;
            this.ready = System.currentTimeMillis();
            this.ready += (confirmed ? 50L : pause);
        }
    }

    //endregion

    //region Progress calculation

    /**
     * Returns the threshold for the current mining mode.
     *
     * @param pos active decoy position
     * @return mining threshold
     */
    private double threshold(BlockPos pos) {
        return pos != null ? threshold : standard;
    }

    /**
     * Checks whether a new target requires standard mining.
     *
     * @param pos active decoy position
     * @return true when mining without decoy assistance
     */
    private boolean normal(BlockPos pos) {
        boolean ground = this.mc.player.isOnGround();
        return pos == null && this.secondary == null
            && (this.decoy == null || ground);
    }

    /**
     * Checks whether a target is using standard packet mining.
     *
     * @param target mining target
     * @return true when mining without decoy assistance
     */
    private boolean normal(Target target) {
        return target == this.primary && target.normal;
    }

    /**
     * Advances mining progress for the target.
     *
     * @param target active mining target
     * @return true when the target reaches its work limit
     */
    private boolean advance(Target target) {
        boolean normal = this.normal(target);
        target.delta = this.speed(target, normal);

        if (normal && !this.sample(target)) {
            return false;
        }

        target.work += target.delta;
        target.updated = this.tick;

        return target.work >= this.limit(target);
    }

    /**
     * Returns the breaking delta for the current mining mode.
     *
     * @param target target to evaluate
     * @param normal whether to use the current breaking delta
     * @return block breaking delta per tick
     */
    private float speed(Target target, boolean normal) {
        if (normal) return this.delta(target.state, target.pos);
        return Math.max(target.delta, this.delta(target));
    }

    /**
     * Checks whether the next mining tick has elapsed.
     *
     * @param target active mining target
     * @return true when another mining tick has elapsed
     */
    private boolean sample(Target target) {
        long time = System.nanoTime();
        if (time - target.sample < 50000000L) {
            return false;
        } else {
            target.sample += 50000000L;
            return true;
        }
    }

    /**
     * Calculates block breaking delta using the tool.
     *
     * @param target target to evaluate
     * @return block breaking delta per tick
     */
    private float delta(Target target) {
        int selected = Hotbar.selected();
        Hotbar.set(target.slot);

        try {
            return this.delta(target.state, target.pos);
        } finally {
            Hotbar.set(selected);
        }
    }

    /**
     * Calculates breaking speed using the selected item.
     *
     * @param state block state
     * @param pos block position
     * @return block breaking delta per tick
     */
    private float delta(BlockState state, BlockPos pos) {
        return state.calcBlockBreakingDelta(
            this.mc.player, this.mc.world, pos
        );
    }

    /**
     * Returns the work limit including the tick margin.
     *
     * @param target target to evaluate
     * @return adjusted mining threshold
     */
    private double limit(Target target) {
        int mod = this.normal(target) ? 2 : 1;
        return target.limit + target.delta * mod;
    }

    /**
     * Calculates smooth mining progress between client ticks.
     *
     * @param target target being rendered
     * @param tick partial tick progress
     * @return interpolated mining progress
     */
    private double visual(Target target, float tick) {
        if (target.finished()) return 1.0;

        double work = target.work;
        if (!target.arming() && !Player.consuming()) {
            work += target.delta * tick;
        }

        return Math.min(1.0, work / this.limit(target));
    }

    /**
     * Renders mining progress as a shrinking box.
     *
     * @param event active 3D render event
     * @param target target being rendered
     * @param side fill color
     * @param line outline color
     */
    private void box(Render3DEvent event, Target target,
        SettingColor side, SettingColor line) {

        double time = this.visual(target, event.tickDelta);
        double inset = (1.0 - time) / 2.0;

        Box box = new Box(target.pos);
        box = box.contract(inset, inset, inset);

        Render.box(event, box, side, line, this.shape.get());
    }

    //endregion

    //region Tool handling

    /**
     * Finds the fastest suitable hotbar tool for a block.
     *
     * @param state block state to mine
     * @param pos block position to mine
     * @return best hotbar slot
     */
    private int best(BlockState state, BlockPos pos) {
        boolean required = state.isToolRequired();
        int selected = Hotbar.selected();

        try {
            Tool result = IntStream.range(0, 9)
                .filter(slot -> slot != selected)
                .mapToObj(slot -> this.tool(state, pos, slot))
                .reduce(
                    this.tool(state, pos, selected),
                    (best, tool) -> this.better(best, tool, required)
                );
            return result.slot();
        } finally {
            Hotbar.set(selected);
        }
    }

    /**
     * Evaluates a hotbar tool for the target block.
     *
     * @param state block state to mine
     * @param pos block position to mine
     * @param slot hotbar slot
     * @return evaluated tool
     */
    private Tool tool(BlockState state, BlockPos pos, int slot) {
        Hotbar.set(slot);

        ItemStack stack = Hotbar.stack(slot);
        boolean good = stack.isSuitableFor(state);
        float speed = this.delta(state, pos);

        return new Tool(slot, good, speed);
    }

    /**
     * Selects the preferred tool between two candidates.
     *
     * @param best current best tool
     * @param tool candidate tool
     * @param required whether the block requires a suitable tool
     * @return preferred tool
     */
    private Tool better(Tool best, Tool tool, boolean required) {
        if (!required || tool.suitable == best.suitable) {
            return tool.speed > best.speed ? tool : best;
        } else {
            return tool.suitable ? tool : best;
        }
    }

    /**
     * Synchronizes a selected hotbar slot with the server.
     *
     * @param slot hotbar slot to select
     */
    private void select(int slot) {
        int selected = Hotbar.selected();
        if (selected == slot) return;

        if (this.swapback.get() && this.slot == -1) {
            this.slot = selected;
        }

        Hotbar.select(slot);
    }

    /**
     * Returns to the original hotbar slot after mining.
     */
    private void restore() {
        if (this.slot == -1) return;

        if (this.swapback.get() && Client.ready()) {
            Hotbar.select(this.slot);
        }

        this.slot = -1;
    }

    //endregion

    //region Packet handling

    /**
     * Sends a sequenced player action packet.
     *
     * @param action mining action to send
     * @param pos packet block position
     * @param side block face used by the packet
     */
    private void packet(Action action, BlockPos pos, Direction side) {
        if (Client.ready() && Client.interaction()) {
            Packets.action(action, pos, this.face(pos, side));
        }
    }

    /**
     * Diverts mining to a decoy before stopping the target.
     *
     * @param target active mining target
     * @param pos active decoy position, if available
     */
    private void divert(Target target, BlockPos pos) {
        if (pos == null) pos = this.decoy(target.slot);
        if (pos == null) return;

        target.normal = false;
        this.divert(pos);
    }

    /**
     * Sends a start action for the cached decoy.
     *
     * @param pos decoy position
     */
    private void divert(BlockPos pos) {
        this.packet(Action.START_DESTROY_BLOCK, pos, Direction.DOWN);
    }

    /**
     * Finds a block face exposed to the player's eyes.
     *
     * @param pos block position
     * @param side preferred block face
     * @return selected block face
     */
    private Direction face(BlockPos pos, Direction side) {
        Vec3d eye = this.mc.player.getEyePos();
        if (side == null) side = Direction.UP;

        if (new Box(pos).contains(eye) ||
            this.visible(pos, side, eye)) {
            return side;
        }

        return Arrays.stream(Direction.values())
            .filter(face -> this.visible(pos, face, eye))
            .findFirst().orElse(side);
    }

    /**
     * Checks whether the eyes are outside a block face.
     *
     * @param pos block position
     * @param side block face
     * @param eye player eye position
     * @return true when the face is exposed to the player
     */
    private boolean visible(BlockPos pos, Direction side, Vec3d eye) {
        return switch (side) {
            case UP -> eye.y >= pos.getY() + 1.0;
            case DOWN -> eye.y <= pos.getY();
            case EAST -> eye.x >= pos.getX() + 1.0;
            case WEST -> eye.x <= pos.getX();
            case SOUTH -> eye.z >= pos.getZ() + 1.0;
            case NORTH -> eye.z <= pos.getZ();
        };
    }

    //endregion

    //region Decoy selection

    /**
     * Checks the cached decoy and refreshes it when needed.
     */
    private void refresh() {
        boolean wait = this.tick < this.scan;
        if (wait && this.decoy == null) return;

        int slot = Hotbar.selected();
        if (this.primary != null) {
            slot = this.primary.slot;
        } else if (this.secondary != null) {
            slot = this.secondary.slot;
        }

        this.decoy(slot);
    }

    /**
     * Updates the target's mining mode and returns its decoy.
     *
     * @param target active mining target
     * @return usable decoy position, or null when unavailable
     */
    private BlockPos assist(Target target) {
        BlockPos pos = target == this.primary
            ? this.decoy(target.slot) : null;

        target.limit = this.threshold(pos);
        if (pos != null) target.normal = false;

        return pos;
    }

    /**
     * Returns a suitable decoy, searching only when needed.
     *
     * @param slot mining tool slot
     * @return decoy position, or null when unavailable
     */
    private BlockPos decoy(int slot) {
        BlockPos origin = this.mc.player.getBlockPos();
        int selected = Hotbar.selected();

        try {
            if (this.cached(origin, slot)) {
                this.scan = this.tick;
                return this.decoy;
            }

            if (this.tick < this.scan || this.decoy !=
                null && !this.mc.player.isOnGround()) {
                return null;
            }

            BlockPos pos = this.search(origin, slot);
            if (pos != null) {
                this.scan = this.tick;
                this.decoy = pos;
            } else {
                this.scan = this.tick + interval;
            }

            return pos;
        } finally {
            Hotbar.set(selected);
        }
    }

    /**
     * Validates the cached decoy and its mining tools.
     *
     * @param origin player block position
     * @param slot mining tool slot
     * @return true when the cached decoy can be used
     */
    private boolean cached(BlockPos origin, int slot) {
        if (this.decoy == null) return false;

        BlockState state = this.state(this.decoy);
        if (state == null) {
            this.scan = this.tick;
            this.decoy = null;
            return false;
        }

        double length = origin.getSquaredDistance(this.decoy);
        if (length < (double) (limit * limit)) return false;

        return this.suitable(state, this.decoy, slot);
    }

    /**
     * Searches nearby blocks for a suitable decoy.
     *
     * @param origin player block position
     * @param slot mining tool slot
     * @return decoy position, or null when unavailable
     */
    private BlockPos search(BlockPos origin, int slot) {
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int px = -haxis; px <= haxis; px++)
        for (int py = -yaxis; py <= yaxis; py++)
        for (int pz = -haxis; pz <= haxis; pz++) {

            int length = px * px + py * py + pz * pz;
            if (length < limit * limit) continue;

            int nx = origin.getX() + px;
            int ny = origin.getY() + py;
            int nz = origin.getZ() + pz;
            pos.set(nx, ny, nz);

            BlockState state = this.state(pos);
            if (state == null) continue;

            if (this.suitable(state, pos, slot)) {
                return pos.toImmutable();
            }
        }

        return null;
    }

    /**
     * Returns the state of a breakable decoy block.
     *
     * @param pos decoy position
     * @return block state, or null when unavailable
     */
    private BlockState state(BlockPos pos) {
        if (this.mc.world.isOutOfHeightLimit(pos)) return null;
        int px = pos.getX() >> 4, pz = pos.getZ() >> 4;

        ClientChunkManager manager = this.mc.world.getChunkManager();
        WorldChunk chunk = manager.getWorldChunk(px, pz, false);
        if (chunk == null) return null;

        BlockState state = chunk.getBlockState(pos);
        if (state.isAir() || state.getBlock() instanceof FluidBlock ||
            state.getHardness(this.mc.world, pos) < 0.0F) return null;

        return state;
    }

    /**
     * Checks the decoy block and available tools.
     *
     * @param state known decoy block state
     * @param pos decoy position
     * @param slot mining tool slot
     * @return true when the decoy can be used
     */
    private boolean suitable(BlockState state, BlockPos pos, int slot) {
        Hotbar.set(slot);

        float delta = this.delta(state, pos);
        if (delta >= 1.0F) return false;

        for (int index = 0; index < 9; index++) {
            if (index == slot) continue;

            if (!Hotbar.stack(index).isEmpty()) {
                Hotbar.set(index);

                delta = this.delta(state, pos);
                if (delta >= 1.0F) return true;
            }
        }

        return false;
    }

    //endregion

    //region Target validation

    /**
     * Checks whether a block can be mined by the player.
     *
     * @param pos block position
     * @param state block state to check
     * @return true when the block is within reach and can be mined
     */
    private boolean breakable(BlockPos pos, BlockState state) {
        return this.reachable(pos) && !state.isAir()
            && !(state.getBlock() instanceof FluidBlock)
            && state.getHardness(this.mc.world, pos) >= 0.0F;
    }

    /**
     * Checks whether a block is within normal mining reach.
     *
     * @param pos block position to check
     * @return true when the block is within reach
     */
    private boolean reachable(BlockPos pos) {
        return this.reachable(pos, reach);
    }

    /**
     * Checks whether a block is within a given mining reach.
     *
     * @param pos block position to check
     * @param reach maximum mining reach
     * @return true when the block is within reach
     */
    public boolean reachable(BlockPos pos, double reach) {
        if (!Client.ready() || pos == null) return false;

        Vec3d eye = this.mc.player.getEyePos();

        double dx = this.offset(eye.x, pos.getX());
        double dy = this.offset(eye.y, pos.getY());
        double dz = this.offset(eye.z, pos.getZ());

        double length = dx * dx + dy * dy + dz * dz;
        return reach >= 0.0 && length <= reach * reach;
    }

    /**
     * Returns the offset to the nearest point on a block axis.
     *
     * @param eye player eye coordinate
     * @param pos block coordinate
     * @return distance along the axis
     */
    private double offset(double eye, int pos) {
        return Math.max(pos, Math.min(eye, pos + 1.0)) - eye;
    }

    //endregion

    //region Data structures

    /**
     * Represents an evaluated hotbar tool.
     *
     * @param slot hotbar slot
     * @param suitable whether the tool is suitable for the block
     * @param speed block breaking speed
     */
    private record Tool(int slot, boolean suitable, float speed) {}

    /**
     * Represents a queued mining request.
     *
     * @param pos block position
     * @param side preferred block face
     * @param retry retry count
     * @param ready earliest time to begin mining
     */
    private record Request(BlockPos pos, Direction side, int retry, long ready) {
        private Request {
            pos = pos.toImmutable();
        }
    }

    /**
     * Tracks the state of an active mining target.
     */
    private static class Target {
        private final BlockPos pos;
        private final BlockState state;
        private final int retry;

        private Direction side;
        private boolean normal;

        private float delta;
        private double work;
        private double limit = standard;

        private int slot;
        private int ready = -1;
        private int updated = -1;

        private long sample;
        private long finish = -1;

        /**
         * Creates a mining target from a queued request.
         *
         * @param request source mining request
         * @param state initial block state
         * @param side selected block face
         */
        private Target(Request request, BlockState state, Direction side) {
            this.retry = request.retry;
            this.pos = request.pos;
            this.state = state;
            this.side = side;
        }

        /**
         * Checks whether the tool is synchronizing.
         *
         * @return true while waiting to start
         */
        private boolean arming() {
            return this.ready >= 0;
        }

        /**
         * Checks whether mining has finished.
         *
         * @return true when awaiting confirmation
         */
        private boolean finished() {
            return this.finish >= 0;
        }
    }

    //endregion
}
