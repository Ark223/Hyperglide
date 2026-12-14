package hyperglide.utilities;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.player.PlayerMoveEvent;
import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import java.util.function.BooleanSupplier;

/**
 * Keeps the player stationary while gliding in the air.
 */
public final class Hover {
    private static final MinecraftClient mc = MinecraftClient.getInstance();

    private final BooleanSupplier condition;

    private Vec3d snapshot;
    private volatile boolean corrected;

    /**
     * Creates a hover controller for the supplied condition.
     *
     * @param condition whether hovering should remain active
     */
    public Hover(BooleanSupplier condition) {
        this.condition = condition;
        MeteorClient.EVENT_BUS.subscribe(this);
    }

    //region Event handlers

    /**
     * Tracks player position corrections caused by the server.
     *
     * @param event incoming packet
     */
    @EventHandler
    private void receive(PacketEvent.Receive event) {
        if (event.packet instanceof PlayerPositionLookS2CPacket) {
            this.corrected = true;
        }
    }

    /**
     * Prevents local movement while hovering.
     *
     * @param event player movement event
     */
    @EventHandler(priority = -200)
    private void move(PlayerMoveEvent event) {
        if (this.holding()) Player.velocity(event, Vec3d.ZERO);
    }

    /**
     * Handles movement packets while the player is stationary.
     *
     * @param event outgoing packet
     */
    @EventHandler(priority = 200)
    private void movement(PacketEvent.Send event) {
        if (!event.isCancelled() &&
            event.packet instanceof PlayerMoveC2SPacket packet &&
            this.holding() && this.suppress(packet)) event.cancel();
    }

    /**
     * Holds the saved position after movement.
     *
     * @param event post-tick event
     */
    @EventHandler(priority = -200)
    private void post(TickEvent.Post event) {
        if (this.corrected) {
            this.release();
            this.corrected = false;
            return;
        }

        if (this.snapshot == null) return;

        if (!this.ready()) {
            this.release();
        } else if (this.condition.getAsBoolean()) {
            mc.player.setVelocity(Vec3d.ZERO);
            this.hold();
        }
    }

    /**
     * Clears the held position when leaving a world.
     *
     * @param event game disconnect event
     */
    @EventHandler
    private void leave(GameLeftEvent event) {
        this.reset();
    }

    //endregion

    //region Hover control

    /**
     * Checks whether a position is currently held.
     *
     * @return true while hovering
     */
    public boolean active() {
        return this.snapshot != null && !this.corrected;
    }

    /**
     * Checks whether a server position correction is pending.
     *
     * @return true when the saved position must be discarded
     */
    public boolean corrected() {
        return this.corrected;
    }

    /**
     * Captures the current position and stops movement.
     *
     * @return true when hovering is possible
     */
    public boolean pause() {
        if (this.corrected || !this.ready()) {
            this.release();
            return false;
        }

        if (!this.condition.getAsBoolean()) {
            return false;
        }

        if (this.snapshot == null) {
            this.snapshot = API.pos(mc.player);
        }

        mc.player.setVelocity(Vec3d.ZERO);
        return true;
    }

    /**
     * Starts hovering with the supplied rotation.
     *
     * @param yaw yaw offset in degrees
     * @param pitch requested pitch
     * @return true when hovering is possible
     */
    public boolean pause(float yaw, float pitch) {
        boolean active = this.active();
        if (!this.pause()) return false;

        if (!active) rotate(yaw, pitch);
        return true;
    }

    /**
     * Holds the saved position after player movement.
     */
    public void hold() {
        if (!this.holding()) return;

        Vec3d pos = this.snapshot;
        if (!API.pos(mc.player).equals(pos)) {
            mc.player.setPosition(pos.x, pos.y, pos.z);
        }
    }

    /**
     * Continues flight from the saved position.
     */
    public void resume() {
        if (this.active() && this.ready()) {
            Vec3d pos = this.snapshot;
            mc.player.setPosition(pos.x, pos.y, pos.z);
            mc.player.setVelocity(Vec3d.ZERO);
        }
        this.release();
    }

    /**
     * Stops holding the current position in the air.
     */
    public void release() {
        this.snapshot = null;
    }

    /**
     * Clears the held position and correction state.
     */
    public void reset() {
        this.release();
        this.corrected = false;
    }

    //endregion

    //region Utilities and validation

    /**
     * Turns the player before stopping flight.
     *
     * @param yaw yaw offset in degrees
     * @param pitch requested pitch
     */
    public static void rotate(float yaw, float pitch) {
        yaw += mc.player.getYaw();
        yaw = MathHelper.wrapDegrees(yaw);

        Player.rotate(yaw);
        mc.player.setPitch(pitch);
    }

    /**
     * Checks whether the player can hover.
     *
     * @return true while gliding in open air
     */
    private boolean ready() {
        return Client.ready() && !mc.player.isOnGround()
            && !Player.liquid() && mc.player.isGliding();
    }

    /**
     * Checks whether the saved position should still be held.
     *
     * @return true while hovering is requested
     */
    private boolean holding() {
        return this.active() && this.ready()
            && this.condition.getAsBoolean();
    }

    /**
     * Suppresses position updates while preserving camera rotation.
     *
     * @param packet outgoing movement packet
     * @return true when the original packet should be cancelled
     */
    private boolean suppress(PlayerMoveC2SPacket packet) {
        if (!packet.changesPosition()) return false;
        if (packet.changesLook()) Packets.look(packet);
        return true;
    }

    //endregion
}
