package hyperglide.modules;

import hyperglide.Hyperglide;
import hyperglide.utilities.Client;
import hyperglide.utilities.Elytra;
import hyperglide.utilities.Flight;
import hyperglide.utilities.Hotbar;
import hyperglide.utilities.Hover;
import hyperglide.utilities.Player;
import hyperglide.utilities.Takeoff;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.projectile.FireworkRocketEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

public class ControlFly extends Module {
    private static final int timeout = 4;

    private static final double epsilon = 1.0E-3;
    private static final double floor = -128.0;

    private static final double gain = 4.0;
    private static final double damping = 16.0;
    private static final double integral = 0.1;

    private static final float angle = 8.0F;
    private static final float ceiling = 8.0F;
    private static final double shift = 0.15;

    private final SettingGroup movement = this.settings.createGroup("Movement");
    private final SettingGroup automation = this.settings.createGroup("Automation");

    private final Setting<Mode> mode = this.movement.add(new EnumSetting.Builder<Mode>()
        .name("control-mode")
        .description("Controls how flight responds to camera pitch.")
        .defaultValue(Mode.Horizontal)
        .build()
    );

    private final Setting<Integer> ascent = this.movement.add(new IntSetting.Builder()
        .name("ascent-angle")
        .description("Climb angle when flying upward and horizontally.")
        .defaultValue(45)
        .min(0)
        .sliderMax(90)
        .build()
    );

    private final Setting<Integer> descent = this.movement.add(new IntSetting.Builder()
        .name("descent-angle")
        .description("Descent angle when flying downward and horizontally.")
        .defaultValue(45)
        .min(0)
        .sliderMax(90)
        .build()
    );

    private final Setting<Integer> offset = this.movement.add(new IntSetting.Builder()
        .name("latency-offset")
        .description("Reduces boost time by milliseconds for ping variation.")
        .defaultValue(50)
        .min(0)
        .sliderMax(200)
        .build()
    );

    private final Setting<Boolean> forward = this.automation.add(new BoolSetting.Builder()
        .name("keep-forward")
        .description("Moves forward when no movement key is held.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> starter = this.automation.add(new BoolSetting.Builder()
        .name("auto-takeoff")
        .description("Starts gliding after holding jump while airborne.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> timer = this.automation.add(new IntSetting.Builder()
        .name("takeoff-timer")
        .description("Jump hold ticks required before starting flight.")
        .defaultValue(5)
        .min(1)
        .sliderMax(10)
        .visible(this.starter::get)
        .build()
    );

    private final Flight flight = Flight.get();
    private final Takeoff input = new Takeoff();
    private final Hover hover = new Hover(this::hovering);

    private final Boost boost = new Boost();
    private final View view = new View();

    private int jump;
    private double height = floor;
    private double total = 0.0;

    /**
     * Controls whether forward flight follows camera pitch.
     */
    private enum Mode {
        Horizontal,
        Directional
    }

    public ControlFly() {
        super(Hyperglide.CATEGORY, "control-fly-",
            "Provides controlled flight with hovering and rocket boosts."
        );
    }

    /**
     * Resets flight state.
     */
    @Override
    public void onActivate() {
        this.reset();
    }

    /**
     * Restores orientation and resets flight state.
     */
    @Override
    public void onDeactivate() {
        this.restore();
        this.reset();
    }

    //region Event handlers

    /**
     * Updates takeoff, flight steering and rocket boosts.
     *
     * @param event tick event
     */
    @EventHandler
    private void tick(TickEvent.Pre event) {
        if (!Client.ready()) {
            this.reset();
            return;
        }

        if (this.hover.corrected()) {
            return;
        }

        this.update();

        if (this.tweaks()) {
            this.input.reset();
        } else {
            this.input.pulse();
        }

        if (!this.mc.player.isGliding()) {
            this.prepare();
        } else {
            this.glide();
        }
    }

    /**
     * Matches player rotation to the camera while hovering.
     *
     * @param event post-tick event
     */
    @EventHandler
    private void post(TickEvent.Post event) {
        if (this.hover.active()) this.pause();
    }

    /**
     * Tracks firework rockets launched by the player.
     *
     * @param event outgoing packet
     */
    @EventHandler
    private void packet(PacketEvent.Send event) {
        if (!Client.ready() || !this.mc.player.isGliding() ||
            this.boost.automatic || !(event.packet instanceof
            PlayerInteractItemC2SPacket packet)) return;

        Hand hand = packet.getHand();
        ItemStack stack = this.mc.player.getStackInHand(hand);
        if (!stack.isOf(Items.FIREWORK_ROCKET)) return;

        this.await();
        this.duration(stack);
    }

    //endregion

    //region State management

    /**
     * Checks whether Control Fly handles automatic takeoff.
     *
     * @return true when automatic takeoff is enabled
     */
    public boolean automatic() {
        return this.isActive() && this.starter.get();
    }

    /**
     * Returns the configured takeoff delay.
     *
     * @return jump hold ticks
     */
    public int delay() {
        return this.timer.get();
    }

    /**
     * Checks whether automatic takeoff is in progress.
     *
     * @return true while takeoff input is active
     */
    public boolean deploying() {
        if (!this.isActive()) return false;
        return this.input.active() && !this.tweaks();
    }

    /**
     * Checks whether takeoff is holding the jump key.
     *
     * @return forced jump state
     */
    public boolean jumping() {
        return this.input.pressed();
    }

    /**
     * Resets flight state and camera control.
     */
    private void reset() {
        this.clear();
        this.hover.reset();

        this.jump = 0;
        this.height = floor;
        this.total = 0.0;

        this.input.reset();
        this.view.active = false;
    }

    /**
     * Clears active and pending rocket boosts.
     */
    private void clear() {
        this.boost.endtime = 0;
        this.boost.expiry = 0;

        this.boost.pending = false;
        this.boost.automatic = false;
        this.boost.rocket = null;
    }

    //endregion

    //region Takeoff control

    /**
     * Resets the glide state while preparing for takeoff.
     */
    private void prepare() {
        this.hover.release();

        this.height = floor;
        this.total = 0.0;

        this.clear();
        this.restore();
        this.takeoff();
    }

    /**
     * Starts takeoff after jump is held long enough.
     */
    private void takeoff() {
        if (!this.starter.get() || this.tweaks()) {
            this.jump = 0;
            this.input.reset();
            return;
        }

        if (this.input.active()) return;

        if (!this.mc.options.jumpKey.isPressed() ||
            !this.ready() || this.mc.player.isOnGround()) {
            this.jump = 0;
            return;
        }

        if (++this.jump >= this.timer.get()) {
            this.input.start();
        }
    }

    /**
     * Prepares the elytra for automatic takeoff.
     *
     * @return true when flight is available
     */
    private boolean ready() {
        if (this.flight.available()) return true;
        if (!this.flight.spoof()) this.flight.normal();
        return false;
    }

    /**
     * Checks whether Elytra Tweaks handles takeoff.
     *
     * @return true when Elytra Tweaks is active
     */
    private boolean tweaks() {
        ElytraTweaks module = Modules.get().get(ElytraTweaks.class);
        return module != null && module.isActive();
    }

    //endregion

    //region Flight control

    /**
     * Updates steering and boosts during an active glide.
     */
    private void glide() {
        this.jump = 0;
        this.input.reset();

        if (this.halted()) {
            this.hover.release();
            return;
        }

        this.view();
        this.altitude();

        if (this.state() == 0) {
            if (!this.pause()) return;
        } else {
            this.hover.resume();
            this.control(this.direction());
        }

        if (!this.busy() && this.stocked()) {
            this.await();
            this.rocket();
        }
    }

    /**
     * Steers the player according to movement input.
     *
     * @param direction flight direction
     */
    private void control(Vec3d direction) {
        Vec3d vector = Vec3d.ZERO;

        if (direction.lengthSquared() >= epsilon) {
            vector = direction.normalize();
        }

        Player.rotate(this.heading(vector));
        this.mc.player.setPitch(this.tilt(vector));
    }

    /**
     * Calculates the camera relative flight yaw.
     *
     * @param dir flight direction
     * @return flight yaw
     */
    private float heading(Vec3d dir) {
        float yaw = this.yaw();

        if (dir.horizontalLength() >= epsilon) {
            double angle = Math.atan2(dir.z, dir.x);
            yaw = (float) (Math.toDegrees(angle) - 90.0);
        }

        float value = this.mc.player.getYaw();
        return value + MathHelper.wrapDegrees(yaw - value);
    }

    /**
     * Calculates pitch and adjusts for ceiling collisions.
     *
     * @param vector normalized flight direction
     * @return flight pitch
     */
    private float tilt(Vec3d vector) {
        int state = this.state() & 48;
        double length = vector.horizontalLength();

        boolean vertical = state == 16 || state == 32;
        boolean angled = vertical && length >= epsilon;

        if (!angled && Math.abs(vector.y) < epsilon) {
            return this.level();
        }

        float pitch = angled ? state == 16 ? -this.ascent.get()
            : this.descent.get() : Player.pitch(vector);

        if (state == 16 && this.mc.player.verticalCollision &&
            !this.mc.player.isOnGround() && pitch < 0.0F) {
            pitch = Math.min(0.0F, pitch + ceiling);
        }

        return pitch;
    }

    /**
     * Updates the target altitude while moving vertically.
     */
    private void altitude() {
        int state = this.state() & 48;
        if (state == 16 || state == 32) {
            this.height = floor;
            this.total = 0.0;
        } else if (this.height == floor) {
            this.height = this.mc.player.getY();
        }
    }

    /**
     * Holds the selected altitude during horizontal flight.
     *
     * @return corrected flight pitch
     */
    private float level() {
        double rate = this.mc.player.getVelocity().y;
        double error = this.height - this.mc.player.getY();

        double sum = MathHelper.clamp(this.total + error, -20.0, 20.0);
        double pitch = 1.0 + error * gain - rate * damping + sum * integral;
        if (Math.abs(pitch) <= angle || error * pitch < 0.0) this.total = sum;

        return (float) MathHelper.clamp(-pitch, -angle, angle);
    }

    /**
     * Calculates movement relative to the camera view.
     *
     * @return combined movement direction
     */
    public Vec3d direction() {
        int state = this.state();
        float yaw = this.yaw();

        Mode mode = this.mode.get();
        boolean free = mode == Mode.Directional;
        float pitch = free ? this.pitch() : 0.0F;

        Vec3d dir = Vec3d.ZERO;
        Vec3d front = Vec3d.fromPolar(pitch, yaw);
        Vec3d right = Vec3d.fromPolar(0.0F, yaw + 90.0F);

        if ((state & 1) != 0) dir = dir.add(front);
        if ((state & 2) != 0) dir = dir.subtract(front);
        if ((state & 4) != 0) dir = dir.add(right);
        if ((state & 8) != 0) dir = dir.subtract(right);
        if ((state & 16) != 0) dir = dir.add(0.0, 1.0, 0.0);
        if ((state & 32) != 0) dir = dir.add(0.0, -1.0, 0.0);

        return dir;
    }

    /**
     * Reads movement keys and optional forward input.
     *
     * @return movement input bitmask
     */
    private int state() {
        int state = 0;

        state |= this.mc.options.forwardKey.isPressed() ? 1 : 0;
        state |= this.mc.options.backKey.isPressed() ? 2 : 0;
        state |= this.mc.options.rightKey.isPressed() ? 4 : 0;
        state |= this.mc.options.leftKey.isPressed() ? 8 : 0;
        state |= this.mc.options.jumpKey.isPressed() ? 16 : 0;
        state |= this.mc.options.sneakKey.isPressed() ? 32 : 0;

        return state != 0 ? state : this.forward.get() ? 1 : 0;
    }

    //endregion

    //region Hover control

    /**
     * Stops movement while the player is stationary.
     *
     * @return true while movement is paused
     */
    public boolean pause() {
        boolean active = this.hover.active();
        if (!this.hover.pause()) return false;

        if (active) {
            this.aim();
        } else {
            this.mc.player.setPitch(-90.0F);
        }

        return true;
    }

    /**
     * Restores the saved position before sending packets.
     */
    public void hold() {
        if (this.hover.active() && this.hover.pause()) {
            this.hover.hold();
        }
    }

    /**
     * Checks whether Control Fly should hold its position.
     *
     * @return true when stationary flight is requested
     */
    private boolean hovering() {
        if (!this.isActive()) return false;
        return this.state() == 0 && !this.halted();
    }

    /**
     * Checks whether another module is holding flight.
     *
     * @return true while movement is halted
     */
    private boolean halted() {
        AutoPilot pilot = Modules.get().get(AutoPilot.class);
        if (pilot != null && pilot.halted()) return true;

        ElytraTweaks tweaks = Modules.get().get(ElytraTweaks.class);
        return tweaks != null && tweaks.halted();
    }

    //endregion

    //region Boost management

    /**
     * Tracks the rocket currently boosting the player.
     *
     * @param rocket player rocket entity
     */
    public void track(FireworkRocketEntity rocket) {
        if (!Client.ready() || !this.mc.player.isGliding() ||
            !rocket.isAlive() || this.boost.rocket == rocket) {
            return;
        }

        if (this.boost.rocket != null &&
            this.boost.rocket.isAlive() &&
            rocket.age >= this.boost.rocket.age) {
            return;
        }

        this.boost.rocket = rocket;
        this.boost.pending = false;
    }

    /**
     * Clears expired rocket requests and inactive rockets.
     */
    private void update() {
        if (this.boost.pending &&
            this.mc.player.age > this.boost.expiry) {
            this.boost.pending = false;
        }

        if (this.boost.rocket != null &&
            !this.boost.rocket.isAlive()) {
            this.boost.rocket = null;
        }

        if (this.boost.rocket == null && !this.boost.pending &&
            this.boost.endtime <= this.mc.player.age) {
            this.boost.endtime = 0;
        }
    }

    /**
     * Marks a firework launch as the pending action.
     */
    private void await() {
        this.boost.pending = true;
        this.boost.expiry = this.mc.player.age + timeout;
    }

    /**
     * Records the expected duration of a rocket boost.
     *
     * @param stack firework stack
     */
    private void duration(ItemStack stack) {
        var rockets = stack.get(DataComponentTypes.FIREWORKS);

        int duration = rockets != null ? rockets.flightDuration() : 1;
        int ticks = (duration + 1) * 10 - this.offset.get() / 50;

        this.boost.endtime = this.mc.player.age + Math.max(1, ticks);
    }

    /**
     * Checks whether the current boost window is still active.
     *
     * @return true while the boost window is active
     */
    private boolean boosting() {
        if (this.boost.endtime > this.mc.player.age) {
            return true;
        } else if (this.boost.rocket == null) {
            return false;
        }

        boolean active = this.boost.rocket.isAlive();
        return active && this.boost.endtime == 0;
    }

    /**
     * Checks whether a rocket boost or launch request is active.
     *
     * @return true while a request or boost window is active
     */
    private boolean busy() {
        return this.boost.pending || this.boosting();
    }

    //endregion

    //region Rocket handling

    /**
     * Requests a firework using the current flight rotation.
     */
    private void rocket() {
        if (!Client.ready() || !Client.interaction()) {
            this.cancel();
            return;
        }

        if (!this.flight.request(this::firework)) {
            this.cancel();
        }
    }

    /**
     * Launches a firework and records its boost duration.
     *
     * @return true when the request completed
     */
    private boolean firework() {
        if (!this.isActive() || !Client.ready() ||
            this.boosting() || this.state() == 0 &&
            !this.hover.active() || this.halted() ||
            !this.mc.player.isGliding()) {
            this.cancel();
            return true;
        }

        ItemStack stack = this.stack();
        Item rocket = Items.FIREWORK_ROCKET;

        if (!stack.isOf(rocket) || !this.send()) {
            this.cancel();
            return true;
        }

        this.await();
        this.duration(stack);
        return true;
    }

    /**
     * Sends a firework using the player's current rotation.
     *
     * @return true when the firework packet was sent
     */
    private boolean send() {
        float yaw = this.mc.player.getYaw();
        float pitch = this.mc.player.getPitch();
        return this.send(yaw, pitch);
    }

    /**
     * Sends a firework without triggering boost detection.
     *
     * @param yaw flight yaw
     * @param pitch flight pitch
     * @return true when the firework packet was sent
     */
    private boolean send(float yaw, float pitch) {
        this.boost.automatic = true;

        try {
            return Elytra.firework(yaw, pitch);
        } finally {
            this.boost.automatic = false;
        }
    }

    /**
     * Cancels the pending request to launch a rocket.
     */
    private void cancel() {
        this.boost.pending = false;
    }

    /**
     * Checks whether a firework rocket is available.
     *
     * @return true when a rocket can be used
     */
    private boolean stocked() {
        return this.stack().isOf(Items.FIREWORK_ROCKET);
    }

    /**
     * Finds an available firework rocket stack.
     *
     * @return available firework stack, or empty when unavailable
     */
    private ItemStack stack() {
        Item rocket = Items.FIREWORK_ROCKET;

        int slot = Hotbar.first(stack -> stack.isOf(rocket));
        if (slot >= 0) return Hotbar.stack(slot);

        ItemStack offhand = this.mc.player.getOffHandStack();
        return offhand.isOf(rocket) ? offhand : ItemStack.EMPTY;
    }

    //endregion

    //region Camera control

    /**
     * Enables independent camera control while gliding.
     *
     * @return true when camera control is enabled
     */
    public boolean view() {
        if (!this.isActive() || this.mc.player == null ||
            !this.mc.player.isGliding()) return false;

        if (!this.view.active) {
            this.view.yaw = this.mc.player.getYaw();
            this.view.pitch = this.mc.player.getPitch();
            this.view.active = true;
        }

        return true;
    }

    /**
     * Updates the camera rotation from mouse movement.
     *
     * @param mx horizontal mouse movement
     * @param my vertical mouse movement
     */
    public void look(double mx, double my) {
        float pitch = this.view.pitch + (float) (my * shift);

        this.view.pitch = MathHelper.clamp(pitch, -90.0F, 90.0F);
        this.view.yaw += (float) (mx * shift);

        if (this.halted()) return;

        if (this.state() == 0) {
            if (!this.hover.corrected()) this.aim();
        } else {
            Player.rotate(this.heading(this.direction()));
        }
    }

    /**
     * Matches the actual player rotation to the virtual camera.
     */
    private void aim() {
        Player.rotate(this.yaw());
        this.mc.player.setPitch(this.pitch());
    }

    /**
     * Restores the player's original camera orientation.
     */
    private void restore() {
        if (!this.view.active) return;

        if (this.mc.player != null) {
            this.mc.player.setYaw(this.view.yaw);
            this.mc.player.setPitch(this.view.pitch);
        }

        this.view.active = false;
    }

    /**
     * Checks whether independent camera control is active.
     *
     * @return true while independent camera control is active
     */
    public boolean camera() {
        return this.isActive() && this.mc.player != null
            && this.mc.getCameraEntity() == this.mc.player
            && this.view.active && this.mc.player.isGliding();
    }

    /**
     * Returns the camera yaw used during active flight mode.
     *
     * @return camera yaw
     */
    public float yaw() {
        if (this.view.active) return this.view.yaw;
        return this.mc.player.getYaw();
    }

    /**
     * Returns the camera pitch used during active flight mode.
     *
     * @return camera pitch
     */
    public float pitch() {
        if (this.view.active) return this.view.pitch;
        return this.mc.player.getPitch();
    }

    //endregion

    //region Data structures

    /**
     * Stores the current independent camera rotation.
     */
    private static class View {
        private boolean active;
        private float yaw, pitch;
    }

    /**
     * Tracks the active rocket and pending boost.
     */
    private static class Boost {
        private int endtime, expiry;
        private boolean automatic, pending;
        private FireworkRocketEntity rocket;
    }

    //endregion
}
