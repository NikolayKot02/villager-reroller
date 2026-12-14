package dev.villagerreroller.reroll;

import dev.villagerreroller.game.GameActions;
import dev.villagerreroller.game.Msg;
import dev.villagerreroller.logic.Tr;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Walks the player through doing the routine once by hand so the mod can copy it:
 *   1. place the lectern  2. right-click the villager  3. break the lectern  4. (optional) right-click a bed
 *
 * More villagers can be added afterwards ("+ Villager" in the menu, /vr addvillager): each one is a "station"
 * (its lectern spot and villager). Rerolling works through them in order. The public fields below always hold the
 * station being worked on; {@link #select} switches them.
 *
 * Everything recorded here lives in memory only (positions are specific to one world) and is
 * forgotten when you leave the world.
 */
public final class Calibration {

    public enum Step {
        IDLE, WAIT_PLACE, WAIT_PLACE_CONFIRM, WAIT_VILLAGER, WAIT_BREAK, WAIT_BREAK_CONFIRM, DONE
    }

    private static final int CONFIRM_TIMEOUT_TICKS = 40;
    private static final int BREAK_TIMEOUT_TICKS = 20 * 30;

    private Step step = Step.IDLE;
    private int timer;
    private BlockPos candidateA;
    private BlockPos candidateB;

    // ---- recorded data, read by RerollController ----
    public BlockPos lecternPos;
    public BlockHitResult placeHit;
    public int lecternSlot = -1;
    public int villagerId = -1;
    public UUID villagerUuid;
    public Direction breakFace = Direction.UP;
    public int breakSlot = 0;

    /** One calibrated villager and its lectern. */
    public static final class Station {
        final BlockPos lecternPos;
        final BlockHitResult placeHit;
        final int lecternSlot;
        final int villagerId;
        final UUID villagerUuid;
        final Direction breakFace;
        final int breakSlot;

        Station(BlockPos lecternPos, BlockHitResult placeHit, int lecternSlot, int villagerId, UUID villagerUuid,
                Direction breakFace, int breakSlot) {
            this.lecternPos = lecternPos;
            this.placeHit = placeHit;
            this.lecternSlot = lecternSlot;
            this.villagerId = villagerId;
            this.villagerUuid = villagerUuid;
            this.breakFace = breakFace;
            this.breakSlot = breakSlot;
        }
    }

    private final List<Station> stations = new ArrayList<>();
    private boolean adding;

    // ---- optional bed, used at night ----
    public BlockPos bedPos;
    public BlockHitResult bedHit;
    private boolean awaitingBed;

    public Step step() {
        return step;
    }

    public boolean isDone() {
        return step == Step.DONE;
    }

    public boolean isActive() {
        return step != Step.IDLE && step != Step.DONE;
    }

    public void reset() {
        stations.clear();
        adding = false;
        clearCurrent();
        bedPos = null;
        bedHit = null;
        awaitingBed = false;
    }

    private void clearCurrent() {
        step = Step.IDLE;
        timer = 0;
        candidateA = null;
        candidateB = null;
        lecternPos = null;
        placeHit = null;
        lecternSlot = -1;
        villagerId = -1;
        villagerUuid = null;
        breakFace = Direction.UP;
        breakSlot = 0;
    }

    /** How many villagers are calibrated. */
    public int stationCount() {
        return stations.size();
    }

    /** Makes station i the one the public fields describe (the one being rerolled). */
    public void select(int i) {
        Station st = stations.get(i);
        lecternPos = st.lecternPos;
        placeHit = st.placeHit;
        lecternSlot = st.lecternSlot;
        villagerId = st.villagerId;
        villagerUuid = st.villagerUuid;
        breakFace = st.breakFace;
        breakSlot = st.breakSlot;
    }

    /** Calibrate one more villager, keeping the ones already done. */
    public void beginAnother(Minecraft mc) {
        if (!isDone() || stations.isEmpty()) {
            begin(mc);
            return;
        }
        clearCurrent();
        adding = true;
        step = Step.WAIT_PLACE;
        Msg.ok(mc, Tr.t("villagerreroller.cal.adding", stations.size() + 1));
        Msg.step(mc, Tr.t("villagerreroller.cal.add_step1"));
    }

    public boolean hasBed() {
        return bedPos != null && bedHit != null;
    }

    public boolean isAwaitingBed() {
        return awaitingBed;
    }

    /** Ask the player to right-click the bed to use at night (can be done any time after calibration). */
    public void askForBed(Minecraft mc) {
        awaitingBed = true;
        Msg.step(mc, Tr.t("villagerreroller.cal.ask_bed"));
    }

    public void skipBed(Minecraft mc) {
        if (awaitingBed) {
            awaitingBed = false;
            Msg.info(mc, Tr.t("villagerreroller.cal.no_bed"));
        }
    }

    public void begin(Minecraft mc) {
        BlockPos keepBedPos = bedPos;
        BlockHitResult keepBedHit = bedHit;
        reset();
        bedPos = keepBedPos; // recalibrating keeps the bed you already set
        bedHit = keepBedHit;
        step = Step.WAIT_PLACE;
        Msg.ok(mc, Tr.t("villagerreroller.cal.started"));
        Msg.info(mc, Tr.t("villagerreroller.cal.stand"));
        Msg.step(mc, Tr.t("villagerreroller.cal.step1"));
    }

    /** CI showcase only: sets what calibration would record, without doing the routine by hand. */
    public void preset(BlockPos lectern, BlockHitResult place, int slot, Entity villager, Direction face, int toolSlot) {
        BlockPos keepBedPos = bedPos;
        BlockHitResult keepBedHit = bedHit;
        reset();
        bedPos = keepBedPos;
        bedHit = keepBedHit;
        lecternPos = lectern;
        placeHit = place;
        lecternSlot = slot;
        villagerId = villager.getId();
        villagerUuid = villager.getUUID();
        breakFace = face;
        breakSlot = toolSlot;
        step = Step.DONE;
        stations.add(new Station(lecternPos, placeHit, lecternSlot, villagerId, villagerUuid, breakFace, breakSlot));
    }

    public void cancel(Minecraft mc) {
        if (adding && !stations.isEmpty()) {
            adding = false;
            clearCurrent();
            select(0);
            step = Step.DONE;
            Msg.info(mc, Tr.n("villagerreroller.cal.add_cancelled", stations.size()));
            return;
        }
        BlockPos keepBedPos = bedPos;
        BlockHitResult keepBedHit = bedHit;
        reset();
        bedPos = keepBedPos;
        bedHit = keepBedHit;
        Msg.info(mc, Tr.t("villagerreroller.cal.cancelled"));
    }

    // ------------------------------------------------------------------ input hooks

    /**
     * Called from Fabric's UseBlockCallback.
     *
     * @return true if the click was a bed being recorded (the caller then cancels it so you don't
     *         get "You can only sleep at night" during the day)
     */
    public boolean onUseBlock(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
        if (!(player instanceof LocalPlayer)) {
            return false;
        }
        if (awaitingBed && level.getBlockState(hit.getBlockPos()).getBlock() instanceof BedBlock) {
            bedPos = hit.getBlockPos();
            bedHit = hit;
            awaitingBed = false;
            Msg.ok(Minecraft.getInstance(), Tr.t("villagerreroller.cal.bed_recorded"));
            return true;
        }
        if (step != Step.WAIT_PLACE) {
            return false;
        }
        if (player.getItemInHand(hand).getItem() != Items.LECTERN) {
            return false;
        }
        placeHit = hit;
        lecternSlot = GameActions.selectedSlot(player);
        candidateA = hit.getBlockPos().relative(hit.getDirection());
        candidateB = hit.getBlockPos(); // in case the clicked block (grass, snow...) got replaced
        timer = 0;
        step = Step.WAIT_PLACE_CONFIRM;
        return false;
    }

    /** Called from Fabric's UseEntityCallback. */
    public void onUseEntity(Player player, Entity entity) {
        if (!(player instanceof LocalPlayer) || step != Step.WAIT_VILLAGER) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!"villager".equals(EntityType.getKey(entity.getType()).getPath())) {
            Msg.warn(mc, Tr.t("villagerreroller.cal.not_villager"));
            return;
        }
        for (Station st : stations) {
            if (st.villagerUuid.equals(entity.getUUID())) {
                Msg.warn(mc, Tr.t("villagerreroller.cal.already"));
                return;
            }
        }
        villagerId = entity.getId();
        villagerUuid = entity.getUUID();
        step = Step.WAIT_BREAK;
        Msg.ok(mc, Tr.t("villagerreroller.cal.villager_recorded"));
        Msg.step(mc, Tr.t(adding ? "villagerreroller.cal.add_step3" : "villagerreroller.cal.step3"));
    }

    /** Called from Fabric's AttackBlockCallback. */
    public void onAttackBlock(Player player, BlockPos pos, Direction face) {
        if (!(player instanceof LocalPlayer) || step != Step.WAIT_BREAK || !pos.equals(lecternPos)) {
            return;
        }
        breakFace = face;
        breakSlot = GameActions.selectedSlot(player);
        timer = 0;
        step = Step.WAIT_BREAK_CONFIRM;
    }

    // ------------------------------------------------------------------ per tick

    public void tick(Minecraft mc) {
        if (!isActive() || mc.level == null || mc.player == null) {
            return;
        }
        switch (step) {
            case WAIT_PLACE_CONFIRM -> {
                if (mc.level.getBlockState(candidateA).getBlock() == Blocks.LECTERN) {
                    lecternPos = candidateA;
                } else if (mc.level.getBlockState(candidateB).getBlock() == Blocks.LECTERN) {
                    lecternPos = candidateB;
                }
                if (lecternPos != null) {
                    step = Step.WAIT_VILLAGER;
                    Msg.ok(mc, Tr.t("villagerreroller.cal.lectern_recorded"));
                    Msg.step(mc, Tr.t(adding ? "villagerreroller.cal.add_step2" : "villagerreroller.cal.step2"));
                } else if (++timer > CONFIRM_TIMEOUT_TICKS) {
                    step = Step.WAIT_PLACE;
                    Msg.warn(mc, Tr.t("villagerreroller.cal.no_lectern"));
                }
            }
            case WAIT_BREAK_CONFIRM -> {
                if (mc.level.getBlockState(lecternPos).getBlock() != Blocks.LECTERN) {
                    step = Step.DONE;
                    stations.add(new Station(lecternPos, placeHit, lecternSlot, villagerId, villagerUuid, breakFace, breakSlot));
                    if (adding) {
                        adding = false;
                        select(0);
                        Msg.ok(mc, Tr.t("villagerreroller.cal.added", stations.size()));
                        return;
                    }
                    Msg.ok(mc, Tr.t("villagerreroller.cal.complete"));
                    Msg.info(mc, Tr.t("villagerreroller.cal.more"));
                    awaitingBed = !hasBed();
                    if (hasBed()) {
                        Msg.info(mc, Tr.t("villagerreroller.cal.bed_kept"));
                    } else {
                        Msg.step(mc, Tr.t("villagerreroller.cal.step4"));
                    }
                } else if (++timer > BREAK_TIMEOUT_TICKS) {
                    step = Step.WAIT_BREAK;
                    Msg.warn(mc, Tr.t("villagerreroller.cal.still_there"));
                }
            }
            default -> {
            }
        }
    }
}
