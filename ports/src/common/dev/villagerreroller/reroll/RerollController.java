package dev.villagerreroller.reroll;

import dev.villagerreroller.game.GameActions;
import dev.villagerreroller.game.Msg;
import dev.villagerreroller.logic.Tr;
import dev.villagerreroller.game.Sounds;
import dev.villagerreroller.game.VillagerReader;
import dev.villagerreroller.logic.BookOffer;
import dev.villagerreroller.logic.DayCycle;
import dev.villagerreroller.logic.OfferMatcher;
import dev.villagerreroller.logic.RerollStats;
import dev.villagerreroller.logic.RerollerConfig;
import dev.villagerreroller.port.V;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Optional;

/**
 * The reroll loop:
 *
 *   break lectern -> (pick it up) -> place lectern -> wait for the villager to take the job
 *   -> open trades -> read the book -> good enough? stop : repeat
 *
 * At night (villagers sleep instead of taking jobs) it pauses, sleeps in the calibrated bed if there is one,
 * walks back to where you were standing, and carries on.
 *
 * With several calibrated villagers it works through them in order: when one offers a wanted book, its lectern is
 * left in place (so the villager keeps that trade) and the next villager is rerolled.
 *
 * The camera is never moved: blocks and the villager are used straight from the positions recorded during
 * calibration, and walking is done with the movement keys relative to wherever you happen to be facing.
 */
public final class RerollController {

    private enum State {
        BREAK_PREP, BREAKING, PICKUP, PLACE_PREP, PLACE, PLACE_CONFIRM, CLAIM_WAIT, INTERACT, WAIT_SCREEN,
        NIGHT_WAIT, WALK_TO_BED, USE_BED, SLEEPING, WALK_BACK
    }

    private static final int BREAK_TIMEOUT_TICKS = 20 * 15;
    private static final int BREAK_CONFIRM_TICKS = 20;
    private static final int MAX_BREAK_RETRIES = 5;
    private static final int PICKUP_GRACE_TICKS = 15;
    private static final int PICKUP_TIMEOUT_TICKS = 20 * 5;
    private static final int PLACE_CONFIRM_TICKS = 10;
    private static final int MAX_PLACE_RETRIES = 5;
    private static final int SCREEN_WAIT_TICKS = 12;
    private static final int INTERACT_RETRY_TICKS = 20;
    private static final int MAX_CLAIM_FAILS = 5;
    private static final int SAME_OFFER_LIMIT = 6;
    private static final int WALK_TIMEOUT_TICKS = 20 * 15;
    private static final int WALK_STUCK_TICKS = 20 * 3;
    private static final int SLEEP_CONFIRM_TICKS = 40;
    private static final int SLEEP_RETRY_TICKS = 100;
    private static final int MAX_SLEEP_TRIES = 6;
    private static final double ARRIVE_DISTANCE = 0.25;

    private final Calibration cal;
    private final RerollerConfigSupplier configSupplier;

    @FunctionalInterface
    public interface RerollerConfigSupplier {
        RerollerConfig get();
    }

    private boolean running;
    private State state = State.BREAK_PREP;
    private int cooldown;
    private int stateTicks;
    private long ticks;

    // breaking
    private boolean breakStarted;
    private boolean breakStopSent;
    private float breakProgress;
    private int breakRetries;
    private int lecternsBeforeBreak;

    private int placeRetries;
    private long claimStartTick;
    private int claimFails;
    private int rerolls;
    private int sameOfferStreak;
    private int station;
    /** What the on-screen panel shows. */
    public final RerollStats stats = new RerollStats();
    private String lastSignature = "";
    private String lastSummary = "";
    private long startedAtMs;

    // night
    private Vec3 returnPos;
    private State resumeState = State.INTERACT;
    private boolean movedForNight;
    private int sleepTries;
    private double walkBestDist;
    private int walkStuckTicks;

    public RerollController(Calibration cal, RerollerConfigSupplier configSupplier) {
        this.cal = cal;
        this.configSupplier = configSupplier;
    }

    public boolean isRunning() {
        return running;
    }

    public int rerolls() {
        return rerolls;
    }

    public String lastSummary() {
        return lastSummary;
    }

    /** Which calibrated villager is being rerolled (0-based). */
    public int station() {
        return station;
    }

    public boolean isNightPaused() {
        return running && state.ordinal() >= State.NIGHT_WAIT.ordinal();
    }

    // ------------------------------------------------------------------ start / stop

    public boolean start(Minecraft mc) {
        RerollerConfig cfg = configSupplier.get();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) {
            return false;
        }
        if (running) {
            Msg.info(mc, Tr.t("villagerreroller.run.already"));
            return false;
        }
        if (!cal.isDone()) {
            Msg.warn(mc, Tr.t("villagerreroller.run.not_calibrated"));
            return false;
        }
        if (!cfg.hasAnyTarget()) {
            Msg.warn(mc, Tr.t("villagerreroller.run.nothing_selected"));
            return false;
        }
        cal.select(0);
        Entity villager = villager(mc);
        if (villager == null) {
            Msg.warn(mc, Tr.t("villagerreroller.run.villager_missing"));
            return false;
        }
        cal.skipBed(mc); // starting means "no bed" if the bed step was still open

        State first = firstState(mc, p);
        if (first == null) {
            Msg.warn(mc, Tr.t("villagerreroller.run.no_lectern"));
            return false;
        }
        state = first;
        station = 0;
        stats.start(cal.stationCount());

        running = true;
        cooldown = 0;
        stateTicks = 0;
        breakRetries = 0;
        placeRetries = 0;
        claimFails = 0;
        rerolls = 0;
        sameOfferStreak = 0;
        lastSignature = "";
        lastSummary = "";
        returnPos = null;
        movedForNight = false;
        startedAtMs = System.currentTimeMillis();
        Msg.ok(mc, cal.stationCount() > 1 ? Tr.t("villagerreroller.run.started_many", cal.stationCount()) : Tr.t("villagerreroller.run.started"));
        Sounds.started(mc);
        return true;
    }

    /** Where to begin at the current station: break its lectern if it's there, else place one. null = can't. */
    private State firstState(Minecraft mc, LocalPlayer p) {
        if (mc.level.getBlockState(cal.lecternPos).getBlock() == Blocks.LECTERN) {
            return State.BREAK_PREP;
        }
        return GameActions.countHotbar(p, Items.LECTERN) > 0 ? State.PLACE_PREP : null;
    }

    public void stop(Minecraft mc, String reason, boolean success) {
        if (!running) {
            return;
        }
        running = false;
        stats.stop(reason, success);
        cleanup(mc);
        long secs = Math.max(1, (System.currentTimeMillis() - startedAtMs) / 1000);
        String stats = " " + Tr.t("villagerreroller.run.stats", Tr.n("villagerreroller.count.rerolls", rerolls), secs);
        if (success) {
            Msg.ok(mc, reason + stats);
            Sounds.found(mc);
        } else {
            Msg.warn(mc, Tr.t("villagerreroller.run.stopped", reason) + stats);
            Sounds.stopped(mc);
        }
    }

    /** Used on disconnect, when there's no player left to message. */
    public void stopSilently() {
        running = false;
        stats.clear();
        GameActions.releaseMovement(Minecraft.getInstance());
    }

    private void cleanup(Minecraft mc) {
        GameActions.releaseMovement(mc);
        if (breakStarted && !breakStopSent && cal.lecternPos != null) {
            GameActions.abortBreak(mc, cal.lecternPos, cal.breakFace);
        }
        breakStarted = false;
        breakStopSent = false;
    }

    // ------------------------------------------------------------------ the loop

    public void tick(Minecraft mc) {
        if (!running) {
            return;
        }
        ticks++;
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null || mc.gameMode == null) {
            stopSilently();
            return;
        }
        boolean inBedPhase = state == State.USE_BED || state == State.SLEEPING;
        if (V.screen(mc) != null && !(V.screen(mc) instanceof MerchantScreen) && !inBedPhase) {
            stop(mc, Tr.t("villagerreroller.stop.menu_opened"), false);
            return;
        }
        if (p.hurtTime > 0 && !inBedPhase) {
            stop(mc, Tr.t("villagerreroller.stop.damage"), false);
            return;
        }
        if (cooldown > 0) {
            cooldown--;
            return;
        }

        RerollerConfig cfg = configSupplier.get();
        if (cfg.handleNight && isSafeNightPoint() && DayCycle.villagersResting(GameActions.dayTime(mc))) {
            enterNight(mc, p);
            return;
        }

        switch (state) {
            case BREAK_PREP -> tickBreakPrep(mc, p);
            case BREAKING -> tickBreaking(mc, p);
            case PICKUP -> tickPickup(mc, p, cfg);
            case PLACE_PREP -> tickPlacePrep(mc, p);
            case PLACE -> tickPlace(mc, p);
            case PLACE_CONFIRM -> tickPlaceConfirm(mc, cfg);
            case CLAIM_WAIT -> tickClaimWait(mc);
            case INTERACT -> tickInteract(mc, p);
            case WAIT_SCREEN -> tickWaitScreen(mc, cfg);
            case NIGHT_WAIT -> tickNightWait(mc, p);
            case WALK_TO_BED -> tickWalkToBed(mc, p);
            case USE_BED -> tickUseBed(mc, p);
            case SLEEPING -> tickSleeping(mc, p);
            case WALK_BACK -> tickWalkBack(mc, p, cfg);
        }
    }

    private void go(State next, int cooldownTicks) {
        state = next;
        stateTicks = 0;
        cooldown = cooldownTicks;
    }

    private Entity villager(Minecraft mc) {
        Entity v = mc.level.getEntity(cal.villagerId);
        if (v == null || !v.getUUID().equals(cal.villagerUuid)) {
            return null;
        }
        return v;
    }

    // ---- breaking: a real "held" break, without turning the camera

    private void tickBreakPrep(Minecraft mc, LocalPlayer p) {
        BlockPos pos = cal.lecternPos;
        if (mc.level.getBlockState(pos).getBlock() != Blocks.LECTERN) {
            go(State.PICKUP, 0);
            return;
        }
        if (!GameActions.inBlockReach(p, new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5))) {
            stop(mc, Tr.t("villagerreroller.stop.lectern_reach"), false);
            return;
        }
        GameActions.selectSlot(p, cal.breakSlot);
        lecternsBeforeBreak = GameActions.countHotbar(p, Items.LECTERN);
        breakStarted = false;
        breakStopSent = false;
        breakProgress = 0;
        go(State.BREAKING, 1); // one tick so the server knows which tool we hold before we start
    }

    private void tickBreaking(Minecraft mc, LocalPlayer p) {
        BlockPos pos = cal.lecternPos;
        if (mc.level.getBlockState(pos).getBlock() != Blocks.LECTERN) {
            breakStarted = false;
            breakStopSent = false;
            breakRetries = 0;
            go(State.PICKUP, 0);
            return;
        }
        if (++stateTicks > BREAK_TIMEOUT_TICKS) {
            stop(mc, Tr.t("villagerreroller.stop.break_failed"), false);
            return;
        }
        GameActions.selectSlot(p, cal.breakSlot);
        if (!breakStarted) {
            GameActions.startBreak(mc, pos, cal.breakFace);
            breakStarted = true;
        }
        if (stateTicks % 4 == 1) {
            GameActions.swing(mc);
        }
        if (!breakStopSent) {
            if (breakProgress >= 1.0F) {
                // a full tick after reaching 100%, so the server's own count is surely past the line
                GameActions.finishBreak(mc, pos, cal.breakFace);
                breakStopSent = true;
                stateTicks = BREAK_TIMEOUT_TICKS - BREAK_CONFIRM_TICKS; // give the server a second to remove it
            } else {
                breakProgress += GameActions.destroyProgress(mc, p, pos);
            }
        } else if (stateTicks >= BREAK_TIMEOUT_TICKS) {
            // server refused (lag, tool swapped...): start over
            breakStarted = false;
            breakStopSent = false;
            if (++breakRetries > MAX_BREAK_RETRIES) {
                stop(mc, Tr.t("villagerreroller.stop.break_refused"), false);
            } else {
                go(State.BREAK_PREP, 2);
            }
        }
    }

    // ---- placing

    private void tickPickup(Minecraft mc, LocalPlayer p, RerollerConfig cfg) {
        stateTicks++;
        int have = GameActions.countHotbar(p, Items.LECTERN);
        // give the dropped lectern a moment to fly back; if it got stuck somewhere, just use a spare one
        if (have > 0 && (have >= lecternsBeforeBreak + 1 || stateTicks >= PICKUP_GRACE_TICKS)) {
            go(State.PLACE_PREP, cfg.actionDelayTicks);
            return;
        }
        if (stateTicks > PICKUP_TIMEOUT_TICKS) {
            stop(mc, Tr.t("villagerreroller.stop.no_lecterns"), false);
        }
    }

    private void tickPlacePrep(Minecraft mc, LocalPlayer p) {
        int slot = GameActions.findHotbarSlot(p, Items.LECTERN);
        if (slot < 0) {
            go(State.PICKUP, 0);
            return;
        }
        GameActions.selectSlot(p, slot);
        go(State.PLACE, 1);
    }

    private void tickPlace(Minecraft mc, LocalPlayer p) {
        if (GameActions.findHotbarSlot(p, Items.LECTERN) != GameActions.selectedSlot(p)) {
            go(State.PLACE_PREP, 0);
            return;
        }
        if (!GameActions.inBlockReach(p, cal.placeHit.getLocation())) {
            stop(mc, Tr.t("villagerreroller.stop.spot_reach"), false);
            return;
        }
        GameActions.useBlock(mc, cal.placeHit);
        go(State.PLACE_CONFIRM, 0);
    }

    private void tickPlaceConfirm(Minecraft mc, RerollerConfig cfg) {
        if (mc.level.getBlockState(cal.lecternPos).getBlock() == Blocks.LECTERN) {
            placeRetries = 0;
            claimStartTick = ticks;
            go(State.CLAIM_WAIT, cfg.claimWaitTicks);
            return;
        }
        if (++stateTicks > PLACE_CONFIRM_TICKS) {
            if (++placeRetries > MAX_PLACE_RETRIES) {
                stop(mc, Tr.t("villagerreroller.stop.place_failed"), false);
            } else {
                go(State.PLACE_PREP, cfg.actionDelayTicks);
            }
        }
    }

    // ---- waiting for the villager to take the job

    private void tickClaimWait(Minecraft mc) {
        if (mc.level.getBlockState(cal.lecternPos).getBlock() != Blocks.LECTERN) {
            go(State.PLACE_PREP, 2); // placement was rolled back by the server
            return;
        }
        go(State.INTERACT, 0);
    }

    private void tickInteract(Minecraft mc, LocalPlayer p) {
        Entity villager = villager(mc);
        if (villager == null) {
            stop(mc, Tr.t("villagerreroller.stop.villager_gone"), false);
            return;
        }
        if (!GameActions.inEntityReach(p, villager)) {
            stop(mc, Tr.t("villagerreroller.stop.villager_reach"), false);
            return;
        }
        if (mc.level.getBlockState(cal.lecternPos).getBlock() != Blocks.LECTERN) {
            go(State.PLACE_PREP, 0);
            return;
        }
        GameActions.useEntity(mc, villager);
        go(State.WAIT_SCREEN, 0);
    }

    private void tickWaitScreen(Minecraft mc, RerollerConfig cfg) {
        VillagerReader.Scan scan = VillagerReader.scan(mc);
        if (scan != null) {
            claimFails = 0;
            handleOffers(mc, scan, cfg);
            return;
        }
        if (++stateTicks <= SCREEN_WAIT_TICKS) {
            return;
        }
        long waited = (ticks - claimStartTick) / 20;
        if (waited >= cfg.claimTimeoutSeconds) {
            if (++claimFails >= MAX_CLAIM_FAILS) {
                stop(mc, Tr.t("villagerreroller.stop.no_job", MAX_CLAIM_FAILS), false);
            } else {
                Msg.info(mc, Tr.t("villagerreroller.run.job_retry", waited));
                go(State.BREAK_PREP, cfg.actionDelayTicks);
            }
            return;
        }
        Msg.bar(mc, Tr.t("villagerreroller.run.job_wait", waited, cfg.claimTimeoutSeconds));
        go(State.INTERACT, INTERACT_RETRY_TICKS);
    }

    private void handleOffers(Minecraft mc, VillagerReader.Scan scan, RerollerConfig cfg) {
        rerolls++;
        List<BookOffer> books = scan.books();

        if (books.isEmpty()) {
            // Librarians often roll paper / bookshelves / glass with no book at all: that's just another miss.
            lastSummary = Tr.t("villagerreroller.run.no_book_offered");
            Msg.bar(mc, Tr.t("villagerreroller.run.reroll_no_book", rerolls));
        }

        Optional<OfferMatcher.MatchResult> hit = OfferMatcher.firstAccepted(books, cfg);
        if (hit.isPresent()) {
            OfferMatcher.MatchResult m = hit.get();
            lastSummary = describe(m);
            stats.found(shortDescribe(m));
            if (station + 1 < cal.stationCount()) {
                nextStation(mc, m, cfg);
                return;
            }
            // The trade screen is deliberately left open so you can buy the book right away.
            String all = cal.stationCount() > 1 ? " " + Tr.t("villagerreroller.run.all_done", cal.stationCount(), String.join(", ", stats.foundList())) : "";
            stop(mc, Tr.t("villagerreroller.run.found", m.offer().displayName(), m.offer().price(), m.percent(), m.best()) + all, true);
            return;
        }

        if (!books.isEmpty()) {
            OfferMatcher.MatchResult first = OfferMatcher.evaluate(books.get(0), cfg);
            lastSummary = describe(first);
            stats.reroll(shortDescribe(first));
            Msg.bar(mc, Tr.t("villagerreroller.run.reroll", rerolls, describe(first)));
        } else {
            stats.reroll(null);
        }

        if (scan.signature().equals(lastSignature)) {
            sameOfferStreak++;
            if (sameOfferStreak >= SAME_OFFER_LIMIT) {
                stop(mc, Tr.t("villagerreroller.stop.locked", SAME_OFFER_LIMIT), false);
                return;
            }
        } else {
            sameOfferStreak = 1;
            lastSignature = scan.signature();
        }

        GameActions.closeScreenAndContainer(mc);
        go(State.BREAK_PREP, cfg.actionDelayTicks);
    }

    /** A wanted book at this villager: keep its lectern (so it keeps the trade) and move on to the next villager. */
    private void nextStation(Minecraft mc, OfferMatcher.MatchResult m, RerollerConfig cfg) {
        int n = cal.stationCount();
        Msg.ok(mc, Tr.t("villagerreroller.run.station_found", station + 1, n, m.offer().displayName(), m.offer().price(), station + 2));
        Sounds.found(mc);
        GameActions.closeScreenAndContainer(mc);
        station++;
        cal.select(station);
        stats.station(station);
        breakRetries = 0;
        placeRetries = 0;
        claimFails = 0;
        sameOfferStreak = 0;
        lastSignature = "";
        State first = firstState(mc, mc.player);
        if (first == null) {
            stop(mc, Tr.t("villagerreroller.stop.no_lecterns_station", station + 1), false);
            return;
        }
        go(first, cfg.actionDelayTicks + 10);
    }

    private static String shortDescribe(OfferMatcher.MatchResult m) {
        return m.offer().displayName() + " - " + m.offer().price() + " (" + m.percent() + "%)";
    }

    private static String describe(OfferMatcher.MatchResult m) {
        return Tr.t("villagerreroller.run.describe", m.offer().displayName(), m.offer().price(), m.percent(), m.best());
    }

    // ------------------------------------------------------------------ night

    /** Points in the loop where pausing is harmless (never in the middle of breaking or placing). */
    private boolean isSafeNightPoint() {
        return state == State.BREAK_PREP || state == State.PLACE_PREP || state == State.INTERACT
                || state == State.CLAIM_WAIT || (state == State.WAIT_SCREEN && stateTicks > SCREEN_WAIT_TICKS);
    }

    private void enterNight(Minecraft mc, LocalPlayer p) {
        if (V.screen(mc) instanceof MerchantScreen) {
            GameActions.closeScreenAndContainer(mc);
        }
        GameActions.releaseMovement(mc);
        boolean lecternPlaced = mc.level.getBlockState(cal.lecternPos).getBlock() == Blocks.LECTERN;
        resumeState = lecternPlaced ? State.INTERACT : State.PLACE_PREP;
        returnPos = p.position();
        movedForNight = false;
        sleepTries = 0;
        if (cal.hasBed()) {
            Msg.info(mc, Tr.t("villagerreroller.night.sleep"));
            go(State.WALK_TO_BED, 0);
        } else {
            Msg.info(mc, Tr.t("villagerreroller.night.wait"));
            go(State.NIGHT_WAIT, 0);
        }
        walkBestDist = Double.MAX_VALUE;
        walkStuckTicks = 0;
    }

    private void tickNightWait(Minecraft mc, LocalPlayer p) {
        if (DayCycle.villagersResting(GameActions.dayTime(mc))) {
            if (++stateTicks % 100 == 1) {
                Msg.bar(mc, Tr.t("villagerreroller.night.wake_wait"));
            }
            return;
        }
        Msg.info(mc, Tr.t("villagerreroller.night.morning"));
        startWalkBackOrResume(mc, p);
    }

    private void tickWalkToBed(Minecraft mc, LocalPlayer p) {
        if (!DayCycle.villagersResting(GameActions.dayTime(mc))) {
            startWalkBackOrResume(mc, p);
            return;
        }
        Vec3 bed = cal.bedHit.getLocation();
        Vec3 bedCenter = new Vec3(cal.bedPos.getX() + 0.5, cal.bedPos.getY() + 0.5, cal.bedPos.getZ() + 0.5);
        // vanilla only lets you sleep when the bed is close (about 3 blocks), not just within arm's reach
        boolean closeEnough = Math.hypot(bedCenter.x - V.x(p), bedCenter.z - V.z(p)) <= 2.0;
        if (closeEnough && GameActions.inBlockReach(p, bed)) {
            GameActions.releaseMovement(mc);
            if (!DayCycle.canSleep(GameActions.dayTime(mc), GameActions.thundering(mc))) {
                if (++stateTicks % 100 == 1) {
                    Msg.bar(mc, Tr.t("villagerreroller.night.too_early"));
                }
                return;
            }
            go(State.USE_BED, 0);
            return;
        }
        movedForNight = true;
        if (!walkStep(mc, p, new Vec3(cal.bedPos.getX() + 0.5, cal.bedPos.getY() + 0.5, cal.bedPos.getZ() + 0.5))) {
            GameActions.releaseMovement(mc);
            Msg.warn(mc, Tr.t("villagerreroller.night.bed_reach"));
            go(State.NIGHT_WAIT, 0);
        }
    }

    private void tickUseBed(Minecraft mc, LocalPlayer p) {
        if (GameActions.isSleeping(p)) {
            go(State.SLEEPING, 0);
            return;
        }
        if (stateTicks == 0) {
            sleepTries++;
            GameActions.useBlock(mc, cal.bedHit);
        }
        stateTicks++;
        if (stateTicks == SLEEP_CONFIRM_TICKS) {
            if (sleepTries >= MAX_SLEEP_TRIES) {
                Msg.warn(mc, Tr.t("villagerreroller.night.sleep_failed"));
                go(State.NIGHT_WAIT, 0);
            } else {
                go(State.USE_BED, SLEEP_RETRY_TICKS);
            }
        }
    }

    private void tickSleeping(Minecraft mc, LocalPlayer p) {
        if (GameActions.isSleeping(p)) {
            if (++stateTicks % 200 == 1) {
                Msg.bar(mc, Tr.t("villagerreroller.night.sleeping"));
            }
            return;
        }
        // woke up (morning, or someone left the bed)
        movedForNight = true;
        if (DayCycle.villagersResting(GameActions.dayTime(mc))) {
            go(State.NIGHT_WAIT, 20);
        } else {
            Msg.info(mc, Tr.t("villagerreroller.night.walk_back"));
            beginWalk();
            go(State.WALK_BACK, 20);
        }
    }

    private void startWalkBackOrResume(Minecraft mc, LocalPlayer p) {
        if (returnPos != null && (movedForNight || p.position().distanceTo(returnPos) > 0.6)) {
            beginWalk();
            go(State.WALK_BACK, 0);
        } else {
            resume(mc);
        }
    }

    private void tickWalkBack(Minecraft mc, LocalPlayer p, RerollerConfig cfg) {
        if (returnPos == null) {
            resume(mc);
            return;
        }
        double d = Math.hypot(returnPos.x - V.x(p), returnPos.z - V.z(p));
        if (d <= ARRIVE_DISTANCE) {
            GameActions.releaseMovement(mc);
            if (cfg.handleNight && DayCycle.villagersResting(GameActions.dayTime(mc))) {
                go(State.NIGHT_WAIT, 0);
            } else {
                resume(mc);
            }
            return;
        }
        if (!walkStep(mc, p, returnPos)) {
            GameActions.releaseMovement(mc);
            stop(mc, Tr.t("villagerreroller.stop.walk_failed"), false);
        }
    }

    private void resume(Minecraft mc) {
        GameActions.releaseMovement(mc);
        movedForNight = false;
        returnPos = null;
        claimStartTick = ticks;
        go(resumeState, 10);
    }

    private void beginWalk() {
        walkBestDist = Double.MAX_VALUE;
        walkStuckTicks = 0;
        stateTicks = 0;
    }

    /** Holds the right movement keys for one tick. Returns false when stuck or out of time. */
    private boolean walkStep(Minecraft mc, LocalPlayer p, Vec3 target) {
        stateTicks++;
        double d = Math.hypot(target.x - V.x(p), target.z - V.z(p));
        if (d < walkBestDist - 0.05) {
            walkBestDist = d;
            walkStuckTicks = 0;
        } else if (++walkStuckTicks > WALK_STUCK_TICKS) {
            return false;
        }
        if (stateTicks > WALK_TIMEOUT_TICKS) {
            return false;
        }
        GameActions.walkTowards(mc, p, target);
        return true;
    }
}
