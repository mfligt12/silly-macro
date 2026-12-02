package com.iipxp.beemacro;

import android.os.SystemClock;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;

/**
 * The farming cycle (same order as Natro): respawn -> verify own hive -> convert -> walk to Pine Tree -> Skillet
 * until the backpack threshold -> repeat. Decisions are only made on confident vision; otherwise it pauses.
 */
final class Engine implements Runnable {
    static volatile Engine inst;

    final MacroService in;
    final Profile p;
    final Stats stats = new Stats();
    volatile String phase = "Starting", nav = "—", step = "—", reason = "";
    volatile boolean paused, stopped, done;
    private int recoveries;

    static final class Stopped extends RuntimeException { }
    static final class Recover extends RuntimeException { Recover(String m) { super(m); } }

    private Engine(MacroService s) { in = s; p = App.profile(s); }
    /** Tap targets for this screen's layout (S23 or tablet; see Remap). */
    private Remap.Taps T() { android.graphics.Point z = in.screen(); return Remap.taps(Math.max(z.x, z.y), Math.min(z.x, z.y)); }
    boolean finished() { return done; }

    /** Returns null when started, otherwise what needs attention. */
    static synchronized String start(MacroService s) {
        // One run at a time: the app's Start and the panel's Start a second apart started two engines that both pressed
        // Esc, so Roblox's menu opened and closed and each one gave up ("Couldn't respawn: Roblox didn't react to the
        // keyboard"; Silly Admin report, S25+, 2026-11-23). This method is synchronized, so a second Start waits here
        // for the first one's checks and then sees it running.
        Engine cur = inst;
        if (cur != null && !cur.finished()) { Log.add("start: a run is already going, not starting a second one"); return cur.paused ? "A run is already going (paused): press Resume." : "A run is already going."; }
        String acc = Account.check(s, true);   // signed in and not disabled by the admin
        if (acc != null) { Log.add("preflight: " + acc); return acc; }
        String why = preflight(s);
        Log.add(why == null ? "preflight: all checks passed" : "preflight: " + why);
        if (why != null) return why;
        Engine e = new Engine(s);
        inst = e;
        Music.runStarted(s);   // background music: keeps playing only if "Keep playing during runs" is on
        new Thread(e, "engine").start();
        return null;
    }

    static String preflight(MacroService s) {
        Profile p = App.profile(s);
        if (CaptureService.inst == null) {   // automatic now: start it here, give it a moment
            CaptureService.ensure(s);
            for (int i = 0; i < 30 && CaptureService.inst == null; i++) SystemClock.sleep(100);
            if (CaptureService.inst == null) return "Screen reading isn't running yet — open the Silly Macro app once (it starts there), then press Start.";
        }
        if (!Profile.NAME.equals("PINE_TREE_MASTER_PROFILE")) return "Wrong profile loaded.";
        if (!p.hiveConfirmed) return "Confirm your hive slot once in the Silly Macro app.";
        if (Moves.skillet(Profile.DW_FDC, Profile.HW_FDC, Profile.CR_FDC, Profile.DW_ALIGN, Profile.HW_ALIGN).size() < 50
                || Moves.recorded("TO_FIELD").length == 0 || Moves.recorded("TO_HIVE").length == 0) return "Pattern/route data missing.";
        Vision.Result r = Monitor.fresh(SystemClock.uptimeMillis() - 1, 3000);
        if (r == null) return "No screen frames yet — the key sender provides them: Home → step 2 (start it with Shizuku), then try again. (" + ShellFrames.status + ")";
        if (r.screen == Vision.Screen.UNKNOWN && !p.noHudForced) {   // don't send people to a button: re-measure and wait for the HUD (up to 20 s)
            MacroService.startWhy = "Reading this screen's Bee Swarm HUD…"; MacroService.startWhyAt = SystemClock.uptimeMillis();
            Monitor.hurry();
            for (long until = SystemClock.uptimeMillis() + 20_000; r.screen == Vision.Screen.UNKNOWN && SystemClock.uptimeMillis() < until; ) {
                SystemClock.sleep(500);
                Vision.Result q = Monitor.fresh(SystemClock.uptimeMillis() - 1, 1500); if (q != null) r = q;
            }
            MacroService.startWhy = null;
        }
        android.graphics.Point z = s.screen();
        Vision.Mode mode = Vision.startMode(p.noHudForced, r, p.minConfidence, z.x > z.y);
        if (mode == Vision.Mode.BLOCKED) {
            if (z.y > z.x) return "Turn the device sideways: Bee Swarm must be in landscape.";
            if (r.screen == Vision.Screen.DARK)
                return "Screen reading only sees a black screen. Open Bee Swarm, or restart the key sender (Home → step 2) and try again.";
            return "The Roblox menu is open: close it, then press Start.";
        }
        // The counter reader is optional: a screen it can't read starts in no-HUD mode instead of refusing to start
        startNoHud = mode == Vision.Mode.NO_HUD;
        if (startNoHud) Log.add("preflight: " + (p.noHudForced ? "no-HUD mode is switched on" : "Honey/Pollen counters not read (" + Monitor.calState + ")") + " - starting in no-HUD mode");
        s.arm();
        if (p.keyboard()) {
            if (!Keys.connect(s) || !Keys.ping()) return "Keyboard mode: the key sender isn't running on this device (" + Keys.status + "). Start it with Shizuku in Silly Macro (or start_keys from a PC) and try again.";
            String emu = Keys.emulatorState();
            for (int i = 0; i < 30 && "starting".equals(emu); i++) { SystemClock.sleep(500); emu = Keys.emulatorState(); }   // just started: give it the time to create the keyboard
            if ("starting".equals(emu)) return "The key sender is still creating its keyboard + mouse. Wait a few seconds and press Start again.";
            if (emu != null && emu.startsWith("none")) return "Keyboard mode: the key sender runs, but this device has no emulated keyboard/mouse (" + emu + "). Roblox ignores keys without one: plug in a USB/Bluetooth keyboard and mouse.";
            // A key sender from an older Silly Macro keeps running after an update and sends the sprinkler key the old
            // way, which Roblox ignores on phones (sprinkler never placed). Restart it from this version.
            if (Keys.senderProto < SenderStatus.PROTO) {
                Log.add("preflight: the key sender is from an older Silly Macro (protocol " + Keys.senderProto + ", this app " + SenderStatus.PROTO + "): restarting it");
                if (!ShizukuKeys.ready()) return "Your key sender is from an older Silly Macro, so the sprinkler key won't work. Open Shizuku and press Start, then Home → step 2, then press Start again.";
                MacroService.startWhy = "Updating the key sender…"; MacroService.startWhyAt = SystemClock.uptimeMillis();
                String m = ShizukuKeys.start(s);
                Log.add("preflight: key sender restart: " + m);
                if (!Keys.connect(s)) return "The key sender didn't come back after the update (" + m + "). Home → step 2, then press Start again.";
                emu = Keys.emulatorState();
                for (int i = 0; i < 30 && "starting".equals(emu); i++) { SystemClock.sleep(500); emu = Keys.emulatorState(); }
                if (Keys.senderProto < SenderStatus.PROTO) return "The key sender is still the old one after restarting it. Restart Shizuku, then Home → step 2, then press Start.";
                if (emu == null || emu.startsWith("none") || "starting".equals(emu)) return "The new key sender has no keyboard + mouse yet (" + emu + "). Wait a few seconds and press Start again.";
            }
        } else if (!s.tap(p.idleX, p.idleY)) return "Input test failed: accessibility gestures were not accepted.";
        // Required: Smallest width 360 on phones (Roblox draws an unreadable HUD otherwise). Set it, then Roblox has to
        // start again to draw at the new size.
        if (ScreenWidth.needed(s)) {
            int was = ScreenWidth.current(s);
            String why = ScreenWidth.apply(s);
            if (why != null) return "Smallest width must be 360 (yours is " + was + " dp) and it couldn't be set: " + why + ". Or set it yourself: Developer options → Smallest width (Minimum width) → 360.";
            String link = p.joinLink();
            boolean rj = link != null && !link.isEmpty() && Keys.rejoin(link);
            return "Smallest width was " + was + " dp: set to 360 for you. " + (rj ? "Roblox is restarting on your server: press ▶ Start once Bee Swarm is back." : "Close Roblox completely, open Bee Swarm again, then press ▶ Start.");
        }
        return null;
    }

    // ------------------------------------------------------------------ control (any thread)
    void pause(String why) {
        if (done) return;
        // overnight, the macro's own pauses become "recover and carry on" (only on its own thread: your Pause button
        // runs on the screen thread, where that throw crashed the app, 2026-11-21 02:53 / 03:30 / 04:05)
        // "Never pause by itself" (Profile.noAutoPause, keyboard mode) does the same during the day: the macro's own
        // pauses became random stops mid-run (shift lock misreads, a menu for a few seconds, a slow conversion)
        if (unattended() && !why.startsWith("Battery") && Thread.currentThread() == worker) { Log.add((night() ? "overnight" : "never-pause mode") + ", not pausing: " + why); throw new Recover("not pausing: " + why); }
        pauseNow(why);
    }
    /** A pause that waits for you even in overnight / never-pause mode: only for things you set up or must decide
     *  (auto return off, pollen in the bag at Start), never for something the macro can retry. */
    void pauseForYou(String why) { if (done) return; pauseNow(why); }
    private void pauseNow(String why) {
        reason = why; paused = true; stats.interruptions++; pausedAt = SystemClock.uptimeMillis();
        in.emergencyRelease();
        Log.add("PAUSED: " + why);
        hook("problem", "⏸ Paused", why, Webhook.GOLD, true);
    }
    void resume() {
        if (done) return;
        if (paused && pausedAt > 0) interfere("pause: " + shortWhy(reason), SystemClock.uptimeMillis() - pausedAt);
        reason = ""; paused = false; pausedAt = 0; Log.add("resumed");
    }
    private volatile long pausedAt;
    /** A recovery started (respawn, new trip): its cost is measured until the next farming starts. */
    private long recoverAt; private String recoverWhy = "";
    /** Farming Interference Monitor: one entry per thing that took time away from farming (Stats.interference). */
    private void interfere(String what, long ms) { stats.interfere(what, ms); if (ms >= 1000) Log.add(String.format(Locale.US, "interference: %s (%.1f s)", what, ms / 1000.0)); }
    private static String shortWhy(String w) { if (w == null) return "?"; int c = w.indexOf(':'); String s = c > 0 && c < 40 ? w.substring(0, c) : w; return s.length() > 48 ? s.substring(0, 48) + "…" : s; }
    void stop(String why) { reason = why; stopped = true; paused = false; in.emergencyRelease(); Log.add("STOP: " + why); }

    private void checkpoint() {
        if (stopped) throw new Stopped();
        if (paused) {
            String ph = phase; phase = "Paused";
            while (paused && !stopped) SystemClock.sleep(50);
            if (stopped) throw new Stopped();
            phase = ph;
        }
        in.arm();
    }
    private void sleep(long ms) { long end = SystemClock.uptimeMillis() + ms; while (SystemClock.uptimeMillis() < end) { checkpoint(); SystemClock.sleep(Math.min(50, ms)); } }
    private void phase(String name, String bucket) { phase = name; stats.enter(bucket); decide(name, "farming cycle step", 1); Log.add("phase: " + name); }

    // ------------------------------------------------------------------ main loop
    private volatile Thread worker;
    @Override public void run() {
        worker = Thread.currentThread();
        final int userSlot = p.hiveSlot;   // an auto-picked free hive is for this run only
        noHudNow = startNoHud;
        if (noHudNow) noHudNote(p.noHudForced ? "switched on in Settings" : "the Honey/Pollen counters weren't read on this screen");
        Log.add("engine: start (" + p.field + " — " + p.pattern + ", hive slot " + p.hiveSlot + ", threshold " + p.backpackThreshold + "%)");
        lastHourly = SystemClock.uptimeMillis();
        hook("session", "▶ Macro started", Routes.name(p.field) + " · " + p.pattern + "\nHive slot " + p.hiveSlot + " · bag limit " + p.backpackThreshold + "% · " + p.fieldMinutes + " min"
                + (Monitor.honey > 0 ? "\nHoney: " + Stats.big(Monitor.honey) : ""), Webhook.PURPLE, true);
        if (p.fieldTour) tourStart();
        try {
            while (true) {
                try { cycle(); recoveries = 0; tourTripDone(null); afterTrip(); }
                catch (Recover r) {
                    tourTripDone(r.getMessage());
                    stats.navFailures++; recoveries++;
                    if (phase.equals("Farming")) stats.patternRestarts++;
                    in.emergencyRelease();
                    Log.add("recover #" + recoveries + ": " + r.getMessage());
                    recoverAt = SystemClock.uptimeMillis(); recoverWhy = shortWhy(r.getMessage());
                    hook("problem", "↺ Reset #" + recoveries, r.getMessage(), Webhook.GOLD, true);
                    if (!p.recovery || recoveries > p.maxRecoveries) {
                        if (unattended()) { checkpoint(); rejoinUntilBack("recoveries kept failing: " + r.getMessage()); }
                        else { pause("Navigation failed " + recoveries + "×: " + r.getMessage()); checkpoint(); }
                        recoveries = 0;
                    }
                    checkpoint();   // emergencyRelease blocks all input: re-arm so the reset's first key isn't dropped
                    afterTrip();
                }
                catch (Stopped s) { throw s; }
                catch (RuntimeException crash) {
                    if (!unattended()) throw crash;
                    stats.errors++; Log.add("engine error, carrying on overnight: " + android.util.Log.getStackTraceString(crash));
                    in.emergencyRelease(); sleep(30_000);
                }
            }
        } catch (Stopped s) {
            // normal stop
        } catch (Throwable t) {
            stats.errors++; reason = "error: " + t; Log.add("engine crash: " + android.util.Log.getStackTraceString(t));
        } finally {
            in.emergencyRelease();
            if (p.hiveSlot != userSlot) { p.hiveSlot = userSlot; App.save(in); }
            tourEnd();
            noHudNow = false;
            stats.finish(reason.isEmpty() ? "stopped" : reason);
            Stats.save(in, stats);
            phase = "Stopped"; done = true;
            Log.add("engine: end — " + stats.summary().replace('\n', ' '));
            Music.runEnded();   // outside the app, the music stops with the run
            hook("session", "■ Macro stopped", (reason.isEmpty() ? "stopped" : reason) + "\n\n" + stats.summary(), Webhook.GREY, false);
        }
    }

    /** One trip, same order as the reference video (Natro GoGather): respawn at the hive (known spot + camera
     *  facing the hive) → convert → your recorded cannon route to Pine Tree → Skillet until the bag is full → your
     *  recorded route back → walk along the hives to the one showing YOUR prompt → convert. Next trip respawns first. */
    /** Keyboard trip (tablet), Natro Macro's flow (NatroTeam/NatroMacro, GPL-3.0): reset at the hive, convert, put
     *  the camera in the known pose, walk to the ramp and on to Pine Tree, Skillet until the bag
     *  is full, walk home (no respawn: a respawn empties the bag), convert at the hive. */
    private boolean firstKbTrip = true;
    private boolean night() { return p.overnight && p.keyboard(); }
    /** Nobody should have to press Resume: overnight, or "Never pause by itself" (on by default, keyboard mode).
     *  The macro retries, resets or rejoins instead of pausing. */
    private boolean unattended() { return night() || (p.keyboard() && p.noAutoPause); }

    // ------------------------------------------------------------------ field tour (test mode, Profile.fieldTour)
    // Visits every field in Routes.FIELDS order with Natro's recommended pattern for it (Profile.fieldDefaults), farms
    // tourMinutes, walks home on foot (walk paths, never the cannon), converts, and moves on. A field gets 2 tries; one
    // "tour: RESULT" log line per field. Your own field/pattern are put back when the tour ends or is stopped.
    private String[] tourSaved; private int tourLeft, tourTries; private final java.util.List<String> tourIssues = new java.util.ArrayList<>();
    private final StringBuilder tourReport = new StringBuilder();
    private boolean touring() { return tourSaved != null; }
    private void tourStart() {
        tourSaved = new String[]{p.field, p.pattern, p.patternSize, String.valueOf(p.patternWidth), String.valueOf(p.fieldRotate), p.sprinklerLoc};
        tourLeft = Routes.FIELDS.length; tourTries = 0; tourIssues.clear(); tourReport.setLength(0);
        tourSetup();
        Log.add("tour: START — " + tourLeft + " fields, " + p.tourMinutes + " min each, Natro's pattern per field, walk paths only");
        tourAnnounce();
    }
    /** Natro's pattern for the field, and a neutral setup: your field camera turn and corner sprinkler spot are Pine Tree
     *  settings, and on other fields they walked the character out into neighbouring red fields (tour 2026-11-27, Bamboo,
     *  Blue Flower). Pine Tree keeps your own. */
    private void tourSetup() {
        p.fieldDefaults();
        boolean pine = p.field.equals("pinetree");
        p.fieldRotate = pine ? Integer.parseInt(tourSaved[4]) : 0;
        p.sprinklerLoc = pine ? tourSaved[5] : "Center";
        App.save(in);
    }
    private void tourAnnounce() {
        Log.add("tour: FIELD " + (Routes.FIELDS.length - tourLeft + 1) + "/" + Routes.FIELDS.length + " " + Routes.name(p.field)
                + " — " + p.pattern + " " + p.patternSize + " ×" + p.patternWidth + (p.fieldRotate != 0 ? ", camera turn " + p.fieldRotate : "") + ", sprinkler " + p.sprinklerLoc);
        decide("Field tour", "Testing " + Routes.name(p.field) + " with Natro's pattern " + p.pattern + ".", "tour field " + (Routes.FIELDS.length - tourLeft + 1) + "/" + Routes.FIELDS.length, "farm " + p.tourMinutes + " min, convert, next field", 1);
    }
    /** After each trip (problem = the Recover message, null when the trip went through). */
    private void tourTripDone(String problem) {
        if (!touring()) return;
        tourTries++;
        if (problem != null) tourIssues.add(problem);
        if (problem != null && tourTries < 2) { Log.add("tour: " + Routes.name(p.field) + " try " + tourTries + " failed (" + problem + "), trying it once more"); return; }
        String line = String.format(Locale.US, "%s · %s %s ×%d · %s", Routes.name(p.field), p.pattern, p.patternSize, p.patternWidth,
                problem == null ? (tourIssues.isEmpty() ? "OK" : "OK after: " + String.join(" | ", tourIssues)) : "FAILED: " + String.join(" | ", tourIssues));
        Log.add("tour: RESULT " + line);
        tourReport.append("\n").append(line);
        tourLeft--;
        if (tourLeft <= 0) {
            Log.add("tour: DONE —" + tourReport.toString().replace("\n", "\n  "));
            hook("session", "🧭 Field tour finished", tourReport.toString(), Webhook.CYAN, false);
            stop("Field tour finished"); throw new Stopped();
        }
        int i = Routes.index(p.field);
        p.field = Routes.FIELDS[(i + 1) % Routes.FIELDS.length][0]; tourSetup();
        tourTries = 0; tourIssues.clear(); recoveries = 0;
        tourAnnounce();
    }
    private void tourEnd() {
        if (!touring()) return;
        p.field = tourSaved[0]; p.pattern = tourSaved[1]; p.patternSize = tourSaved[2]; p.patternWidth = Integer.parseInt(tourSaved[3]); p.fieldRotate = Integer.parseInt(tourSaved[4]); p.sprinklerLoc = tourSaved[5];
        p.fieldTour = false; App.save(in);
        if (tourReport.length() > 0) Log.add("tour: report so far —" + tourReport.toString().replace("\n", "\n  "));
        Log.add("tour: ended, your field and pattern are back (" + p.field + " — " + p.pattern + ")");
        tourSaved = null;
    }

    /** After every trip: honey stats, the running report, and the battery check. */
    private long lastHourly;
    /** Discord report (Settings → Discord). Never blocks the macro. */
    private void hook(String kind, String title, String text, int color, boolean shot) { Webhook.send(in, kind, title, text, color, shot); }

    private void afterTrip() {
        String acc = Account.check(in, false);   // every few minutes: the admin may have disabled this account
        if (acc != null) { stop(acc); in.toast(acc); throw new Stopped(); }
        if (Monitor.honey > 0) stats.honey(Monitor.honey);
        timedReport();
        stats.fieldExits = fieldOuts;
        Stats.saveCurrent(in, stats);
        afterTripRest();
    }
    /** The timed Discord report (Settings → Discord → Send it every N min), like Natro's hourly one. Checked after
     *  every trip and every farming step, so a short interval isn't held back by a long trip. */
    private void timedReport() {
        if (SystemClock.uptimeMillis() - lastHourly >= Math.max(10, p.whEveryMins) * 60_000L) {
            lastHourly = SystemClock.uptimeMillis();
            if (Monitor.honey > 0) stats.honey(Monitor.honey);
            hook("hourly", "⏱ " + (p.whEveryMins == 60 ? "Hourly" : p.whEveryMins + "-minute") + " report", "Session " + Stats.fmt(stats.elapsed()) + " · conversions " + stats.conversions
                    + (stats.honeyStart > 0 && stats.honeyNow > stats.honeyStart ? "\nHoney made: +" + Stats.big(stats.honeyNow - stats.honeyStart) : "")
                    + (stats.honeyRate().isEmpty() ? "" : "\nRate: " + stats.honeyRate().replace("🍯 ", "")) + (Monitor.honey > 0 ? "\nHoney: " + Stats.big(Monitor.honey) : ""), Webhook.CYAN, true);
        }
    }
    private void afterTripRest() {
        if (!night()) return;
        android.content.Intent b = in.registerReceiver(null, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return;
        int level = b.getIntExtra("level", -1) * 100 / Math.max(1, b.getIntExtra("scale", 100)), plugged = b.getIntExtra("plugged", 0);
        if (level >= 0 && level <= p.lowBatteryStop && plugged == 0) { stop("Battery " + level + "% and not charging: stopped overnight run"); checkpoint(); }
    }

    /** Close Roblox and open your server again, until the game is back (waits longer between failed tries). */
    private void rejoinUntilBack(String why) {
        for (int attempt = 1; ; attempt++) {
            checkpoint();
            Log.add("rejoin #" + attempt + ": " + why);
            hook("problem", "🔌 Rejoining (#" + attempt + ")", why, Webhook.RED, true);
            phase = "Rejoining"; decide("Rejoining", "The game is gone or stuck; opening your server again.", why, "claim the hive and carry on", 0.9);
            in.emergencyRelease(); in.arm();
            if (!Keys.connect(in) || !Keys.rejoin(p.joinLink())) Log.add("rejoin: key sender refused (" + Keys.status + ")");
            stats.rejoins++;
            long end = SystemClock.uptimeMillis() + 180_000; int good = 0;
            while (SystemClock.uptimeMillis() < end && good < 5) { sleep(1000); Vision.Result r = Monitor.last; good = r != null && sure(r) ? good + 1 : 0; }
            if (good >= 5) { Log.add("rejoin: back in the game"); sleep(8000); firstKbTrip = false; ownsHive = false; return; }   // a new server: no hive until the claim
            Log.add("rejoin: game not back after 3 min"); sleep(Math.min(10, attempt) * 60_000L);
        }
    }

    /** After the camera faces a hive: claim it if it is free (after a rejoin you own no hive). Overnight, if this
     *  slot is taken, try the others from the central spawn. */
    private void ensureHive() { ensureHive(true); }
    /** @param mayWalk the "E found no hive, so this is the spawn" case may walk from the spawn once (not again after it) */
    private void ensureHive(boolean mayWalk) {
        // the pad's prompt can take a moment after the camera reset: wait for one before deciding (an early NONE with the
        // auto-slot switch off went to the field with no hive, and the next trips reset over and over)
        Vision.Result r = waitFor(x -> promptKnown(x) && x.prompt != Vision.Prompt.NONE, 4000);
        if (r == null) r = waitFor(x -> promptKnown(x), 1000);
        // A blue banner alone isn't proof before we've claimed anything: Tab S9 FE 2026-11-24 with no hive read one at
        // the central spawn (taken for our pad by a wrongly learned zoom step), never pressed E and walked to Pepper
        // from the spawn. Check with E like an unreadable prompt: our pad answers, the spawn doesn't.
        if (r != null && r.prompt == Vision.Prompt.BANNER_BLUE && !ownsHive) { Log.add("hive: only a blue banner here and no hive claimed yet, checking with E"); r = null; }
        if (r != null && ownHive(r)) { if (r.prompt != Vision.Prompt.BANNER_BLUE) ownsHive = true; return; }
        if (r != null && r.prompt == Vision.Prompt.TAP_CLAIM) { claimHere(); return; }
        // Unreadable prompt and no hive yet: it went straight to the field with none (Discord 2026-11-24: "camera reset
        // then straight to Pine Tree with no hive claimed"). E claims a free pad and does nothing harmful on our own, so
        // press it; with the counters readable, confirm it or start over rather than farm with nowhere to convert.
        if (r == null && !ownsHive) {
            Log.add("hive: no prompt in sight at slot " + p.hiveSlot + ", pressing E to claim it if it's free");
            prompt(); sleep(2500);
            Vision.Result last = Monitor.last;
            if (last == null || last.screen != Vision.Screen.GAME) return;   // counters unreadable: prompts can't be read, carry on
            Vision.Result c = waitFor(x -> promptKnown(x) && x.prompt != Vision.Prompt.NONE, 5000);
            if (c != null && ownHive(c)) { ownsHive = true; stats.hiveClaims++; Log.add("hive: claimed slot " + p.hiveSlot); return; }
            if (c != null && c.prompt == Vision.Prompt.TAP_CLAIM) { claimHere(); return; }
            if (c == null) {
                // No prompt with the counters readable = not on a pad. With no hive the respawn put us at the central
                // spawn, which this device's learned pad zoom step mistook for the pad (S23 2026-11-24: walked the Pine
                // route from the spawn into Mushroom field). We know where we stand now, so walk from the spawn right
                // here: this used to forget the pad step and respawn + reset the camera, every start in a new server,
                // and on some phones over and over (Discord 2026-11-25: "looping cam reset and character resets").
                if (mayWalk) {
                    Log.add("hive: no hive prompt after E, so this is the central spawn: walking to slot " + p.hiveSlot + " from here (no respawn)");
                    double f = walkSpawnToHive();
                    if (f < FACING_PAD) {
                        // The hive-view score is only a stand-in for "at the hives": hives full of gifted bees show
                        // little of the gold comb it measures. Discord 2026-12-02 (1.0.25-beta, moto g 5G): "walked from
                        // the spawn but the hives aren't in view (0.29)" with Tap Claim Hive on screen, reset after reset.
                        Vision.Result pp = padPrompt(3000);
                        if (pp == null) throw new Recover(String.format(Locale.US, "walked from the spawn but the hives aren't in view (%.2f)", f));
                        Log.add(String.format(Locale.US, "hive: hive view only %.2f after walking from the spawn, but %s is up: on a pad", f, pp.prompt));
                    }
                    learnPadStep(zoomStep, "after walking from the spawn (E found no hive at the start)");
                    ensureHive(false);
                    return;
                }
                if (p.padZoomStep > 0) { Log.add("camera: no hive here, so that was the spawn: forgetting this device's pad step " + p.padZoomStep); p.padZoomStep = 0; App.save(in); }
                throw new Recover("no hive prompt at slot " + p.hiveSlot + " after the camera reset: starting over instead of farming with no hive");
            }
            r = c;   // readable now: fall through to the taken-slot handling
        }
        if (!p.autoHiveSlot || ownsHive) return;   // we own one elsewhere: respawning brings us to it
        // Taken = the prompt is readable and it's neither our hive nor Claim Hive, on a second look too (a walk that
        // missed the pad reads NONE once; give the banner time).
        if (r == null) return;
        sleep(2000);
        Vision.Result r2 = waitFor(x -> promptKnown(x), 3000);
        if (r2 == null || ownHive(r2) || r2.prompt == Vision.Prompt.TAP_CLAIM) { if (r2 != null && r2.prompt == Vision.Prompt.TAP_CLAIM) claimHere(); return; }
        int start = p.hiveSlot;
        int[] order = Profile.slotOrder(start);
        for (int i = 1; i < order.length; i++) {
            int s = order[i];
            Log.add("hive: slot " + p.hiveSlot + " is taken, walking along to slot " + s);
            decide("Finding a free hive", "Hive slot " + start + " belongs to someone else", "no Claim Hive / own-hive prompt at slot " + p.hiveSlot, "walk to slot " + s, 0.8);
            // walk pad to pad with the camera as it is: a respawn + camera reset per slot made one claim take minutes
            run(Moves.natroHiveToHive(p.hiveSlot, s, p.moveSpeed), "to hive slot " + s);
            p.hiveSlot = s;   // not saved: your chosen slot is tried first again next run / server
            sleep(600);
            Vision.Result q = waitFor(x -> promptKnown(x) && x.prompt != Vision.Prompt.NONE, 4000);
            if (q == null) q = waitFor(x -> promptKnown(x), 1500);
            if (q != null && ownHive(q)) { autoSlotNote(start, s); return; }
            if (q != null && q.prompt == Vision.Prompt.TAP_CLAIM) { claimHere(); autoSlotNote(start, s); return; }
        }
        p.hiveSlot = start;
        throw new Recover("no free hive found");
    }
    /** Panel + log + webhook: which slot was taken instead of the chosen one. */
    private void autoSlotNote(int wanted, int got) {
        String m = "Hive slot " + wanted + " was taken, using slot " + got + " instead (this run only)";
        Log.add("hive: " + m); decide("Using hive slot " + got, m, 1); nav = m;
        hook("problem", "🐝 Hive slot changed", m, Webhook.GOLD, true);
    }
    private void claimHere() {
        prompt(); sleep(2500);
        stats.hiveClaims++; ownsHive = true; Log.add("hive: claimed slot " + p.hiveSlot);
        if (waitFor(x -> promptKnown(x) && ownHive(x), 8000) == null) Log.add("hive: claim not confirmed yet");
    }

    private void cycleKb() {
        if (firstKbTrip) {   // a reset empties the bag: never throw away pollen the player already has
            firstKbTrip = false;
            Vision.Result r = waitFor(this::bagKnown, 3000);
            if (r != null && r.pollen >= 5) {   // live: paused over 1%, not worth stopping for
                if (promptKnown(r) && (r.prompt == Vision.Prompt.TAP_BLUE || r.prompt == Vision.Prompt.TAP_RED)) { Log.add(String.format(Locale.US, "start: bag at %.0f%% and at the hive, converting before the first reset", r.pollen)); phase("Converting", "convert"); convert(); }
                else { pauseForYou(String.format(Locale.US, "Your bag has %.0f%% pollen and you are not at your hive. Starting resets the character and empties the bag. Convert first, or press Resume to continue anyway.", r.pollen)); checkpoint(); }
            }
        }
        phase("Respawn → hive", "nav"); nav = "Reset → own hive";
        respawn();
        phase("Verify hive", "nav");
        verifyHive();
        if (!p.autoReturn) { pauseForYou("Auto return to field is off"); checkpoint(); }
        phase("Camera reset", "nav");
        alignCamera();
        ensureHive();
        // After a reset that didn't follow our own convert (the hive search missed, the character died...), the bag
        // still holds the pollen and the respawn put us on our pad: convert here first. Without this the full bag went
        // straight back to the field, filled at once and headed home again (Discord 2026-11-25: "when my capacity is
        // full, trying to get to my hive it's resetting"). "Make Honey" on our pad only shows with pollen in the bag.
        if (!tripConverted && p.autoConvert) {
            Vision.Result pr = waitFor(x -> promptKnown(x) && x.prompt != Vision.Prompt.NONE, 2500);
            if (pr != null && (pr.prompt == Vision.Prompt.TAP_BLUE || pr.prompt == Vision.Prompt.TAP_RED)) {
                Log.add("hive: pollen still in the bag after the reset (Make Honey is up): converting before going out");
                phase("Converting", "convert"); convert(); tripConverted = true;
            }
        }
        if (!tripConverted && !p.balloonMode.equals("Never")) balloonAfterReset();   // a reset that didn't follow our own convert
        tripConverted = false;
        waitHasteClear();   // Haste changes every distance on the route: start at base speed when possible
        if (mondoDue()) {   // Natro nm_Mondo (Buff mode): stand beside Mountain Top, then the next trip resets as usual
            lastMondo = SystemClock.elapsedRealtime();
            phase("Mondo buff", "nav"); nav = "Natro path: hive → ramp → Mountain Top (Mondo Chick)";
            try {
                run(Moves.natroToRamp(p.hiveSlot, p.moveSpeed), "to the ramp");
                run(Moves.natroToMondo(p.moveSpeed), "walk to Mountain Top");
            } catch (Recover r) {   // already marked as tried: the reset goes back to normal farming, no retry loop
                Log.add("mondo: walk failed (" + r.getMessage() + "), skipping Mondo this hour");
                throw r;
            }
            saveGuardFrame("mondo_arrival");   // for checking where the walk ends
            Log.add("mondo: waiting " + p.mondoSecs + " s off the field");
            hook("field", "🐥 Mondo buff", "Standing by Mountain Top for " + p.mondoSecs + " s", Webhook.PURPLE, true);
            sleep(p.mondoSecs * 1000L);
            return;
        }
        String fname = Routes.name(p.field);
        boolean pine = p.field.equals("pinetree");
        phase("To " + fname, "nav"); nav = "Natro path: hive → ramp → on foot to " + fname;
        String gtf = routeSource("gtf-" + p.field);
        boolean cannon = p.cannonRoutes && !cannonFailed && Routes.hasCannon(gtf);
        cannonTrip = cannon;
        if (cannon) {   // Natro's cannon branch: ramp → up to the Red Cannon (until its prompt) → launch + timed glide
            nav = "Natro path: hive → ramp → Red Cannon → glide to " + fname;
            try {
                // up to the cannon, fire it and check it really fired, then Natro's glide. Live (S23, Pumpkin, 2026-11-25)
                // "reached cannon" + E did not launch: the glide keys walked it around by the hives and it farmed there.
                List<Moves.Step> cs = Routes.steps(gtf, p.hiveSlot, p.moveSpeed, true);
                List<Moves.Step>[] parts = Routes.cannonParts(cs);
                if (parts == null) run(cs, "cannon to " + fname);
                else {
                    Log.add("cannon: approach (ramp → Red Cannon) for " + fname);
                    run(parts[0], "to the Red Cannon");
                    Log.add("cannon: at the cannon (its Fire prompt is up)");
                    // Natro turns the camera on the cannon before E for some fields (Rose, Cactus, Clover): the glide keys
                    // are camera-relative, so without the turn those glides went off at the wrong angle
                    if (!parts[1].isEmpty()) { Log.add("cannon: " + parts[1].size() + " step(s) on the cannon before firing (camera turn)"); run(parts[1], "on the Red Cannon"); }
                    // Fire standing still and confirm the launch by its prompt going away, then glide. (Pressing E and
                    // gliding straight on, S23 2026-11-26: the first E often doesn't fire, and holding forward walked
                    // off the cannon, so its prompt vanished without a launch: Clover/Pumpkin "landed" by the hives.)
                    sleep(250);   // stop on the cannon: an E while still sliding was often ignored
                    long t0 = 0; boolean launched = false;
                    for (int t = 1; t <= 3 && !launched; t++) {
                        checkpoint();
                        t0 = SystemClock.uptimeMillis();
                        in.key(android.view.KeyEvent.KEYCODE_E, 120);
                        while (SystemClock.uptimeMillis() - t0 < 700) {
                            Vision.Result r = Monitor.last;
                            if (r != null && Monitor.lastTime > t0 + 80 && !(promptKnown(r) && r.prompt == Vision.Prompt.TAP_CANNON)) { launched = true; break; }
                            SystemClock.sleep(25);
                        }
                        if (!launched) Log.add("cannon: still on the cannon after E (press " + t + ")");
                        else if (t > 1) Log.add("cannon: fired on press " + t);
                    }
                    if (!launched) { cannonFailed = true; throw new Recover("cannon didn't fire after 3 presses of E: walking to the field from now on"); }
                    // Natro's glide is timed from the E press: give back the time spent seeing the launch
                    int trim = Routes.trimFor(p.cannonTrim, p.field);
                    List<Moves.Step> rest = Routes.trimmed(minusMs(parts[3], SystemClock.uptimeMillis() - t0), trim);
                    Log.add(String.format(Locale.US, "cannon: fired (E), launch seen after %d ms%s", SystemClock.uptimeMillis() - t0, trim != 0 ? ", glide trim " + (trim > 0 ? "+" : "") + trim + " ms" : ""));
                    int k = 0;
                    flight = true;
                    try { run(new java.util.ArrayList<>(rest.subList(k, rest.size())), "glide to " + fname); } finally { flight = false; }
                    Log.add("cannon: glide done (" + fname + ")");
                }
            }
            catch (Recover r) {   // didn't reach the cannon: walk from the next trip on (it retried the cannon 3 times live)
                if (r.getMessage() != null && r.getMessage().startsWith("cannon")) { cannonFailed = true; Log.add("cannon: couldn't reach the Red Cannon, walking to the field from now on (this run)"); }
                throw r;
            }
        } else if (pine) {   // our live-tuned Pine Tree route (identical to Natro's gtf-pinetree walk branch; the self-test checks that)
            run(Moves.natroToRamp(p.hiveSlot, p.moveSpeed), "to the ramp");
            run(Moves.natroToPine(p.moveSpeed), "walk to Pine Tree");
        } else run(Routes.steps(gtf, p.hiveSlot, p.moveSpeed), "walk to " + fname);
        in.tilt(FIELD_TILT);
        sleep(800);
        // blue/white fields only: the flower check knows Pine Tree-like flowers
        arrivalOk = false;
        if (p.navGuard && Routes.blueField(p.field) && !seekPine(10_000, "arrival")) {
            // twice in a row from what we took for the pad: the learned pad zoom step may be wrong, learn it again
            if (++arrivalFails >= 2 && p.padZoomStep > 0 && !ownsHive) { Log.add("camera: two walks found no field, forgetting this device's pad step " + p.padZoomStep); p.padZoomStep = 0; App.save(in); arrivalFails = 0; }
            if (cannon) { cannonFailed = true; Log.add("cannon: the glide missed " + fname + ": walking to the field from now on (this run)"); }
            throw new Recover("no " + fname + " flowers in sight after the " + (cannon ? "cannon glide" : "walk"));
        }
        // The cannon glide is timed, so it can land in the next field: red fields are checked for red flowers too.
        // One miss = walk for the rest of this run.
        if (cannon) Log.add("cannon: landing check for " + fname);
        if (cannon && !Routes.blueField(p.field) && Routes.redField(p.field) && redFrames() < 3) {
            cannonFailed = true; Log.add("cannon: landed without " + fname + "'s red flowers around: walking to the field from now on (this run)");
            throw new Recover("the cannon glide missed " + fname);
        }
        arrivalOk = true; arrivalFails = 0;
        // The walk ends near the middle of the field: place the sprinkler here (Natro's walk to a corner climbs the hedge).
        // Corner mode places it later, at the pattern's start in the corner.
        if (!cornerWanted()) placeSprinkler();
        if (p.fieldRotate != 0) in.rotate(p.fieldRotate);   // Natro: field camera turns before the pattern
        phase("Farming", "farm"); nav = fname + " (verifying)";
        if (p.toolHold) in.toolHold(true);
        try { farm(); } finally { if (p.toolHold) in.toolHold(false); }
        if (p.fieldRotate != 0) in.rotate(-p.fieldRotate);  // Natro: rotate back before walking home
        waitHasteClear();
        phase("To hive", "nav"); nav = "Natro path: " + fname + " → hive pads (walk)";
        // the walk ends the moment our own pad's "Make Honey" shows (only our hive shows it): live, a speed boost the
        // buff row didn't show made the route run on past the pad, and the search then went the wrong way
        stopKeys = null; padSeenAt = 0;
        java.util.function.BooleanSupplier atPad = () -> { Vision.Result r = Monitor.last; long ft = Monitor.lastTime; boolean ok = r != null && SystemClock.uptimeMillis() - ft < 400 && ownPadWithPollen(r); if (ok) padSeenAt = ft; return ok; };
        String wf = routeSource("wf-" + p.field);
        boolean cHome = p.cannonHome && !cannonHomeFailed && Routes.hasCannonHome(wf);
        if (cHome) nav = "Natro path: " + fname + " → cannon → glide → hive pads";
        List<Moves.Step> home = cHome ? Routes.steps(wf, p.hiveSlot, p.moveSpeed, true) : pine ? Moves.natroPineHome(p.hiveSlot, p.moveSpeed) : Routes.steps(wf, p.hiveSlot, p.moveSpeed);
        if (run(home, cHome ? "cannon home" : "walk home", atPad)) Log.add("hive: own pad's prompt seen on the way, stopped the walk there");
        nav = "Finding own hive pad";
        try { natroFindHive(); }
        catch (Recover r) { if (cHome) { cannonHomeFailed = true; Log.add("cannon home: didn't land by the hives, walking home from now on (this run)"); } throw r; }
        if (p.autoConvert) { phase("Converting", "convert"); convert(); tripConverted = true; }
    }

    /** The character must be standing still on the ground: settle, press the slot key long enough for a frame to
     *  see it, then once more (a second press just re-places it on the same spot, so a missed first press is covered). */
    private void placeSprinkler() { placeSprinkler(true, inwardKeys()); }
    /** Keys that lead from the sprinkler spot back into the field (before the field camera turns). */
    private Moves.Key[] inwardKeys() {
        String l = p.sprinklerLoc; java.util.List<Moves.Key> k = new java.util.ArrayList<>();
        if (l.contains("Upper")) k.add(Moves.Key.S); else if (l.contains("Lower")) k.add(Moves.Key.W);
        if (l.contains("Left")) k.add(Moves.Key.D); else if (l.contains("Right")) k.add(Moves.Key.A);
        return k.isEmpty() ? new Moves.Key[]{Moves.Key.S} : k.toArray(new Moves.Key[0]);
    }
    /** Press the sprinkler key; if Bee Swarm answers with its red "You must be standing in a field" banner, step
     *  further into the field and try again (up to 3 times). Returns whether it was placed (no banner seen). */
    private boolean pressSprinkler(Moves.Key[] inward) {
        for (int attempt = 1; attempt <= 4; attempt++) {
            sleep(600);
            boolean a = in.key(android.view.KeyEvent.KEYCODE_1 + p.sprinklerSlot - 1, 150); sleep(800);
            int rows = redBanner();
            if (rows < 4) {
                int n = p.sprinklerCount();
                // a second press re-places a single sprinkler on the same spot; with Silver+ it would stack two on one spot
                boolean b = n == 1 && in.key(android.view.KeyEvent.KEYCODE_1 + p.sprinklerSlot - 1, 150); sleep(400);
                Log.add("sprinkler: placed with key " + p.sprinklerSlot + (attempt > 1 ? " on try " + attempt : "") + " (" + (a ? "sent" : "NOT sent") + (n == 1 ? ", " + (b ? "sent" : "NOT sent") : "") + ")");
                sprinklerPlaced = true;
                if (n > 1) placeMore(n - 1, inward);
                return true;
            }
            stats.corrections++; saveGuardFrame("sprinkler_refused");
            double in2 = 1 + attempt;   // 2, 3, 4, 5 tiles: live, 3×2 tiles weren't enough after the route came in off-line
            Log.add(String.format(Locale.US, "sprinkler: Bee Swarm says we're not standing in the field (try %d), stepping %.0f tiles in", attempt, in2));
            walkHold(new Moves.Step('H', inward, 1.0, (int) Moves.tileMs(in2, p.moveSpeed), null));
            long t0 = SystemClock.uptimeMillis();   // let the old banner fade so it isn't read as a new refusal
            while (redBanner() >= 4 && SystemClock.uptimeMillis() - t0 < 6000) sleep(400);
        }
        Log.add("sprinkler: still refused after 4 tries, farming without it");
        return false;
    }
    /** Silver / Golden / Diamond (Discord: "placed once", silver sprinkler): the extras go on the corners of a square
     *  reaching into the field, then back to the first spot so the pattern starts where it always does. Bee Swarm says
     *  "Cannot place sprinklers this close to eachother." (S23 Diamond 11-24: 6 tiles refused, ~10 accepted; a line of 4
     *  that far apart doesn't fit a field). A refusal steps 2 tiles further and tries again (twice). */
    static final double SPRINKLER_GAP = 8;   // ponytail: measured bounds 6 < gap <= 10 on Pine Tree; tune from the refusal log
    private void placeMore(int extra, Moves.Key[] inward) {
        Moves.Key a = inward[0], b = inward.length > 1 ? inward[1] : (a == Moves.Key.W || a == Moves.Key.S ? Moves.Key.D : Moves.Key.S);
        Moves.Key[] path = {a, b, Moves.flip(a)};   // square: (gap,0) → (gap,gap) → (0,gap)
        double da = 0, db = 0;                     // how far we are from the first sprinkler along a and b
        for (int k = 1; k <= Math.min(extra, 3); k++) {
            Moves.Key dir = path[k - 1];
            for (int attempt = 1; attempt <= 3; attempt++) {
                double step = attempt == 1 ? SPRINKLER_GAP : 2;
                walkHold(new Moves.Step('H', new Moves.Key[]{dir}, 1.0, (int) Moves.tileMs(step, p.moveSpeed), null));
                if (dir == a) da += step; else if (dir == b) db += step; else da -= step;
                sleep(500);
                boolean ok = in.key(android.view.KeyEvent.KEYCODE_1 + p.sprinklerSlot - 1, 150); sleep(800);
                boolean refused = redBanner() >= 4;
                Log.add(String.format(Locale.US, "sprinkler: extra %d/%d at %.0f,%.0f tiles%s (%s%s)", k, extra, da, db, attempt > 1 ? " on try " + attempt : "",
                        ok ? "sent" : "NOT sent", refused ? ", refused by Bee Swarm" : ""));
                if (!refused) break;
                stats.corrections++; saveGuardFrame("sprinkler_extra_refused");
                long t0 = SystemClock.uptimeMillis();   // let the banner fade so the retry isn't read as refused too
                while (redBanner() >= 4 && SystemClock.uptimeMillis() - t0 < 6000) sleep(400);
            }
        }
        if (da > 0.5) walkHold(new Moves.Step('H', new Moves.Key[]{Moves.flip(a)}, 1.0, (int) Moves.tileMs(da, p.moveSpeed), null));
        if (da < -0.5) walkHold(new Moves.Step('H', new Moves.Key[]{a}, 1.0, (int) Moves.tileMs(-da, p.moveSpeed), null));
        if (db > 0.5) walkHold(new Moves.Step('H', new Moves.Key[]{Moves.flip(b)}, 1.0, (int) Moves.tileMs(db, p.moveSpeed), null));
    }
    /** Rows of a red error banner on the next frame (0 if none or no frame in 1.5 s). */
    private int redBanner() {
        long since = Monitor.bannerTime; Monitor.bannerWanted = true;
        long end = SystemClock.uptimeMillis() + 1500;
        while (Monitor.bannerTime == since && SystemClock.uptimeMillis() < end) SystemClock.sleep(40);
        return Monitor.bannerTime == since ? 0 : Monitor.bannerRows;
    }
    private boolean sprinklerPlaced, arrivalOk;
    private int sprinklerLearnFails;
    private int arrivalFails;
    private void placeSprinkler(boolean walk, Moves.Key[] inward) {
        sprinkler = null; sprinklerPlaced = false;
        if (walk) walkToSprinklerSpot();   // also where the pattern starts, so it runs with "None" too
        if (p.sprinklerCount() == 0) { Log.add("sprinkler: none set, not placing"); return; }
        // Learning the sprinkler's look walks 12 tiles and grabs 6 frames (~3-4 s per trip). Corner mode never uses it
        // (it lines up on the walls, correctDrift is skipped), and after 3 failed tries in a run it isn't worth retrying.
        boolean learn = p.sprinklerAnchor && p.keyboard() && corner == null && sprinklerLearnFails < 3;
        if (p.sprinklerAnchor && p.keyboard() && sprinklerLearnFails == 3) { sprinklerLearnFails++; Log.add("sprinkler: couldn't learn its look 3 times this run, not trying again until the next run"); }
        int[] before = null;
        if (learn) { in.hold(MacroService.set(new Moves.Key[]{Moves.Key.S}), Moves.tileMs(3, p.moveSpeed)); sleep(500); before = frames3(); in.hold(MacroService.set(new Moves.Key[]{Moves.Key.W}), Moves.tileMs(3, p.moveSpeed)); }
        if (!pressSprinkler(inward) || !learn) return;
        // step back 3 tiles again: the sprinkler is now on the spot just photographed empty
        in.hold(MacroService.set(new Moves.Key[]{Moves.Key.S}), Moves.tileMs(3, p.moveSpeed)); sleep(500);
        int[] after = frames3();
        Remap.Out ro = Monitor.remap;
        if (before != null && after != null && ro != null && before.length == after.length) {
            int w = ro.w, h = ro.h, py = Math.round(p.playerY * h), half = (int) (0.54 * h);   // ±0.54 x height around the centre = the tablet's box, any shape
            sprinkler = SprinklerFinder.learn(before, after, w, h, Math.max(0, w / 2 - half), (int) (0.18 * h), Math.min(w, w / 2 + half), Math.max((int) (0.3 * h), py - 20));
            // live: 445×423 px under the tree = leaves that moved, not a sprinkler (0.41 x 0.39 of the height). The big
            // sprinklers are big too: a Supreme placed on the S23 showed up as 339×309 (0.31) and was thrown away
            // (2026-11-23, confirmed in the game), so they get a little more room, still well under the leaves
            double maxSize = "Golden Diamond Supreme".contains(p.sprinklerType) ? 0.36 : 0.3;
            if (sprinkler != null && (sprinkler.learnedW > maxSize * h || sprinkler.learnedH > maxSize * h)) {
                Log.add("sprinkler: the change ahead was " + sprinkler.learnedW + "×" + sprinkler.learnedH + " px, far too big for a sprinkler (leaves moving?) - not used");
                sprinkler = null;
            }
            saveGuardFrame("sprinkler");
            sprinklerLearnFails = sprinkler == null ? sprinklerLearnFails + 1 : 0;
            Log.add(sprinkler == null ? "sprinkler: couldn't learn its look (no single new object ahead) - no sprinkler anchor this trip"
                    : "sprinkler: learned (" + sprinkler.learnedW + "×" + sprinkler.learnedH + " px at " + sprinkler.learnedX + "," + sprinkler.learnedY + ")");
        } else Log.add("sprinkler: no frames to learn from");
        in.hold(MacroService.set(new Moves.Key[]{Moves.Key.W}), Moves.tileMs(3, p.moveSpeed));   // back onto the sprinkler
    }

    private SprinklerFinder sprinkler;
    /** Median of three fresh frames (moving bees drop out), or null. Tablet frames come remapped, phone frames as they are. */
    private int[] frames3() {
        int[][] f = new int[3][];
        long since = SystemClock.uptimeMillis();
        for (int i = 0; i < 3; i++) {
            if (Monitor.fresh(since, 1500) == null) return null;
            since = Monitor.lastTime;
            Remap.Out ro = Monitor.remap;
            if (ro == null || (i > 0 && ro.px.length != f[0].length)) return null;   // any screen shape; all three the same size
            f[i] = ro.px.clone();
            sleep(120);
        }
        return SprinklerFinder.median(f[0], f[1], f[2]);
    }
    /** Where the sprinkler is now, {x, y} on the remapped frame, or null when it isn't in view. */
    private double[] sprinklerNow() {
        Remap.Out ro = Monitor.remap;
        if (sprinkler == null || ro == null || ro.px.length != ro.w * ro.h) return null;
        return sprinkler.locate(ro.px, ro.w, ro.h, (int) (0.16 * ro.h), ro.h - 60, 0.8);   // real 0.94 in tests; hive look-alikes up to 0.72
    }

    /** Natro nm_setSprinkler: from the field entry walk to the chosen spot (e.g. Upper Left, distance 7). On blue
     *  fields the walk stops early when the field map shows that edge coming close (the old full walk climbed the hedge). */
    private void walkToSprinklerSpot() {
        String loc = p.sprinklerLoc;
        if (loc.equalsIgnoreCase("Center")) return;
        double[] t = Routes.sprinklerTiles(p.field, p.sprinklerDist);
        Moves.Key fb = loc.contains("Upper") ? Moves.Key.W : loc.contains("Lower") ? Moves.Key.S : null;
        Moves.Key lr = loc.contains("Left") ? Moves.Key.A : loc.contains("Right") ? Moves.Key.D : null;
        // Pine Tree's upper corners are under the leaves: the field map reads the shade as the edge and stopped this walk
        // halfway (5 of 7.9 tiles), so Skillet never started in its corner. There the hedges are the limit instead.
        boolean shadeLies = p.field.equals("pinetree");
        for (Moves.Key k : new Moves.Key[]{fb, lr}) {
            if (k == null) continue;
            double tiles = k == fb ? t[0] : t[1];
            double[] w = walkUntilWall(k, tiles, !shadeLies);
            Log.add(String.format(Locale.US, "sprinkler: walked %s %.1f of %.1f tiles%s", k, w[0], tiles, w[1] == 1 ? " (stopped at the hedge)" : w[1] == 2 ? " (field edge close)" : ""));
        }
    }

    /** Walk one key a distance (Haste-corrected, like the patterns) but stop at a wall (the world stops moving) or, if
     *  asked, where the field map shows the edge close. Returns {tiles walked, 0 done / 1 wall / 2 edge}. Never jumps. */
    private double[] walkUntilWall(Moves.Key k, double tiles, boolean edgeStop) {
        final double total = Moves.tileMs(tiles, p.moveSpeed);
        final double[] left = {total}, cur = {liveSpeed}; final long t0 = SystemClock.uptimeMillis(); final long[] last = {t0}, still = {0};
        final int[] why = {0};
        in.holdUntil(MacroService.set(new Moves.Key[]{k}), (long) (total / Math.max(0.5, cur[0])) + 4000, () -> {
            long now = SystemClock.uptimeMillis();
            left[0] -= (now - last[0]) * cur[0]; last[0] = now;
            double nv = speedNow(cur[0]); if (nv > 0) cur[0] = nv;
            if (left[0] <= 150 * cur[0]) return true;
            if (now - t0 > 700 && now - Monitor.motionTime < 1500) {
                if (Monitor.motion >= STILL) still[0] = 0;
                else { if (still[0] == 0) still[0] = now; if (now - still[0] > 450) { why[0] = 1; return true; } }
            }
            if (edgeStop && fieldOn()) {
                FieldMap.Read r = Monitor.fieldRead;
                if (r != null && r.state == FieldMap.State.INSIDE) {
                    int edge = k == Moves.Key.W ? r.up : k == Moves.Key.S ? r.down : k == Moves.Key.A ? r.left : r.right;
                    if (edge <= p.fieldMargin) { why[0] = 2; return true; }
                }
            }
            return false;
        });
        if (why[0] == 0 && left[0] > 20) { in.hold(MacroService.set(new Moves.Key[]{k}), Math.round(left[0] / cur[0])); left[0] = 0; }
        liveSpeed = cur[0];
        checkpoint();
        return new double[]{Math.max(0, total - Math.max(0, left[0])) / Moves.tileMs(1, p.moveSpeed), why[0]};
    }

    private long lastMondo = -1_000_000_000L;
    /** Natro's rule: Mondo Chick appears at the top of each hour; go during minutes 0-13, at most once per 16 min. */
    private boolean mondoDue() {
        return p.mondoBuff && p.keyboard() && System.currentTimeMillis() / 60_000 % 60 < 14
                && SystemClock.elapsedRealtime() - lastMondo > 960_000;
    }

    /** A hive pad's prompt within ms: Claim Hive, Make Honey / Stop Making Honey, or (only once we own a hive: it read
     *  "yes" at the spawn on the tablet) the empty-bag banner. Proof we stand on a pad, whatever the hive-view score says. */
    private Vision.Result padPrompt(long ms) {
        return waitFor(x -> promptKnown(x) && (x.prompt == Vision.Prompt.TAP_CLAIM || x.prompt == Vision.Prompt.TAP_BLUE || x.prompt == Vision.Prompt.TAP_RED
                || (ownsHive && x.prompt == Vision.Prompt.BANNER_BLUE)), ms);
    }
    private boolean ownHive(Vision.Result x) { return promptKnown(x) && (x.prompt == Vision.Prompt.TAP_BLUE || x.prompt == Vision.Prompt.TAP_RED || x.prompt == Vision.Prompt.BANNER_BLUE); }
    /** Our pad after farming: "Make Honey" / "Stop Making Honey". The blue empty-bag banner counts only when the bag
     *  really reads empty: S23 2026-11-23 (no-HUD test) the hive sweep stopped at a pad showing the banner with pollen
     *  in the bag, skipped converting and respawned, losing the bag. In no-HUD mode (bag unknown) only Make Honey counts. */
    private boolean ownPadWithPollen(Vision.Result x) {
        return promptKnown(x) && (x.prompt == Vision.Prompt.TAP_BLUE || x.prompt == Vision.Prompt.TAP_RED
                || (x.prompt == Vision.Prompt.BANNER_BLUE && bagKnown(x) && x.pollen < 1));
    }

    /** Walk `steps` × 2 tiles along the hive row, stopping each time long enough for a pad's prompt to appear. */
    private boolean stepSearch(Moves.Key k, int steps) {
        decide("Finding hive", "Fast sweep missed the pad; checking the row 2 tiles at a time.", "no hive prompt while walking", "stop on our pad", 0.6);
        Log.add("hive: fast sweep missed it, searching the row 2 tiles at a time");
        for (int i = 0; i < steps; i++) {
            checkpoint();
            if (waitFor(this::ownPadWithPollen, 900) != null) { Log.add("hive: found own pad on the step-by-step search (" + i + " steps)"); return true; }
            in.hold(MacroService.set(new Moves.Key[]{k}), Moves.tileMs(2, p.moveSpeed));   // 0.9 s per stop: frames are 0.2-0.4 s old and the prompt shows a moment after stepping on (suspected: with 0.5 s it walked hive 1 to 6 without stopping, Discord 11-30)
        }
        return waitFor(this::ownPadWithPollen, 600) != null;
    }

    /** Natro nm_findHiveSlot: if our hive prompt isn't up, walk Left up to 15 s until it is; confirm 0.5 s later and
     *  step back Right 1.5 tiles if overrun (≤10 times). */
    private void natroFindHive() {
        // a frame older than 0.4 s doesn't count: at walking speed that is 3 tiles of hive row ago
        java.util.function.BooleanSupplier at = () -> { Vision.Result r = Monitor.last; long ft = Monitor.lastTime; boolean ok = r != null && SystemClock.uptimeMillis() - ft < 400 && ownPadWithPollen(r); if (ok) padSeenAt = ft; return ok; };
        Vision.Result now = waitFor(this::sure, 2000);
        if (now == null || !ownPadWithPollen(now)) {
            // Natro holds Left up to 15 s; the walk home ends at the ramp end of the row, so hold Left long enough to
            // reach this slot at the typed speed (+1 hive), then back right and on: a pad passed is found from the
            // other side. A fixed 6 s was ~42 tiles at speed 28, short of slot 5 (42) and 6 (51): Discord 2026-11-28/30
            // "converts in hive 2-4 but not 5 or 6", "goes from hive 1 to hive 6 and respawns".
            boolean found = in.holdUntil(MacroService.set(new Moves.Key[]{Moves.Key.A}), Moves.hiveRowSearchMs(p.hiveSlot, p.moveSpeed), at);
            if (found) { stopKeys = new Moves.Key[]{Moves.Key.A}; stoppedAt = SystemClock.uptimeMillis(); }
            checkpoint();
            if (!found && p.navGuard) {
                decide("Finding hive", "Own hive not found to the left; searching right.", "no hive prompt for 6 s", "reset if not found", 0.5);
                found = in.holdUntil(MacroService.set(new Moves.Key[]{Moves.Key.D}), 16_000, at);
                if (found) { stopKeys = new Moves.Key[]{Moves.Key.D}; stoppedAt = SystemClock.uptimeMillis(); }
                checkpoint();
            }
            // The prompt only shows a moment after stepping on a pad: walking past at full speed missed our own pad
            // with "Make Honey" in plain view (S23 2026-11-25, Rose: stopped on the pad afterwards, prompt read 100%).
            // Stop and look: 2 tiles at a time back along the row, waiting for the prompt each time.
            if (!found) found = stepSearch(Moves.Key.A, 32);
            if (!found) throw new Recover("own hive not found along the hive row");
        }
        if (padHere()) { Log.add("hive: found own pad"); return; }
        if (backToPad()) return;
        // Slid past the pad before the key came up (screen frames arrive ~8 a second, so the stop is late; with Haste
        // later still). Natro steps back 1.5 tiles at a time, which here jumped over the pad both ways until it gave
        // up. Sweep back in short Haste-corrected steps instead, checking a fresh frame after each, then the other way.
        // Live: it had stopped SHORT of the pad (found after 6.6 tiles further left), which is also why Natro's
        // right-only steps used to end in "pad overrun". So: a little further left first, then right, then left again.
        double moved = 0;
        // start back the way we came when we know it (we overshot); otherwise the old order (stopped short: further on)
        boolean cameLeft = stopKeys != null && java.util.Arrays.asList(stopKeys).contains(Moves.Key.A), cameRight = stopKeys != null && java.util.Arrays.asList(stopKeys).contains(Moves.Key.D);
        Moves.Key first = cameLeft ? Moves.Key.D : cameRight ? Moves.Key.A : Moves.Key.A;
        Moves.Key[] legs = {first, Moves.flip(first), first}; double[] reaches = {3, 8, 10};
        for (int leg = 0; leg < legs.length; leg++) {
            Moves.Key k = legs[leg]; double reach = reaches[leg];
            for (double d = 0; d < reach; d += 0.6) {
                walkHold(new Moves.Step('H', new Moves.Key[]{k}, 1.0, (int) Moves.tileMs(0.6, p.moveSpeed), null));
                moved += 0.6;
                if (padHere()) { Log.add(String.format(Locale.US, "hive: found own pad after sweeping %s %.1f tiles", k, d + 0.6)); return; }
            }
        }
        throw new Recover("own hive pad overrun");
    }
    /** We stopped because a frame showed our pad's prompt, but that frame was taken 0.2-0.4 s before the keys came up,
     *  so we kept walking past the pad, and the 0.6-tile sweep then stuttered along the hives (Discord). Walk straight
     *  back for exactly that long (same speed both ways), then check the pad once. */
    private boolean backToPad() {
        if (stopKeys == null || padSeenAt <= 0 || stoppedAt <= padSeenAt) return false;
        long over = Math.min(1200, stoppedAt - padSeenAt);
        if (over < 80) return false;
        java.util.List<Moves.Key> back = new java.util.ArrayList<>();   // walking keys only (a route step may hold Space)
        for (Moves.Key k : stopKeys) if (k == Moves.Key.W || k == Moves.Key.A || k == Moves.Key.S || k == Moves.Key.D) back.add(Moves.flip(k));
        if (back.isEmpty()) return false;
        Log.add("hive: walked on " + over + " ms past our pad's prompt, stepping straight back " + back);
        in.hold(MacroService.set(back.toArray(new Moves.Key[0])), over);
        checkpoint();
        if (padHere()) { Log.add("hive: back on our pad"); return true; }
        return false;
    }
    /** Standing on our pad: the prompt on a frame taken after we stopped (two tries, frames arrive ~8 a second). */
    private boolean padHere() {
        // let the character stop sliding first (live: the prompt showed on arrival, then the slide carried it off the
        // pad and converting found no "Make Honey"), then the prompt must be there on 2 frames in a row
        sleep(350);
        int hits = 0;
        for (int i = 0; i < 3 && hits < 2; i++) {
            Vision.Result r = Monitor.fresh(SystemClock.uptimeMillis(), 900);
            if (r != null && sure(r) && ownPadWithPollen(r)) hits++; else hits = 0;
        }
        return hits >= 2;
    }

    static final double FACING_PAD = 0.35;     // straight on from the hive pad: 0.40-0.74 live
    static final double FACING_SPAWN = 0.18;   // straight on from the central spawn: about 0.25; any other angle at most 0.14
    static final int FIELD_TILT = 6;           // PgUp steps: looks down over Pine Tree's hedges, so the flowers are in view

    /** Camera pose for Natro's paths: Shift Lock on (without it the tablet's camera swings round while strafing), fixed
     *  tilt and zoom, then turn in 45° steps until the hives are straight ahead. A respawn can land on the hive pad or on
     *  the central spawn in front of the hives; from the spawn, walk to the pad as Natro does. */
    private void alignCamera() {
        ensureShiftLock();
        in.tilt(-11); in.tilt(5);
        if (p.camGuided) { guidedCamera(); return; }   // this device's camera needs the guided reset (found earlier)
        for (int i = 0; i < 15; i++) { in.key(android.view.KeyEvent.KEYCODE_I, 60); SystemClock.sleep(70); }
        for (int i = 0; i < 3; i++) { in.key(android.view.KeyEvent.KEYCODE_O, 60); SystemClock.sleep(70); }
        sleep(600);
        int best = 0; double top = -1;
        for (int turn = 0; turn < 8; turn++) {     // a full circle ends where it began
            double s = readFacing();
            if (s > top) { top = s; best = turn; }
            if (s >= 0.6) { decideFacing(s, turn); return; }
            in.rotate(1);
            sleep(450);
        }
        if (top < FACING_SPAWN) {   // the fixed tablet zoom doesn't suit this device's camera: find the view by eye
            Log.add(String.format(Locale.US, "camera: fixed zoom found no hive view here (best %.2f), searching by eye", top));
            guidedCamera();
            p.camGuided = true; App.save(in);   // next resets go straight to the guided search on this device
            Log.add("camera: guided reset works on this device, using it from now on");
            return;
        }
        if (best != 0) { in.rotate(best > 4 ? best - 8 : best); sleep(450); }
        double s = readFacing();
        if (s < FACING_PAD) {
            // The fixed zoom can't tell the spawn from our own pad: it took "hives not close" as the spawn, walked the
            // spawn route from the pad and reset, three times in a row (S23 live 2026-11-23, hive already claimed).
            // The guided reset knows when we own a hive and learns this device's pad zoom: use it from now on.
            Log.add(String.format(Locale.US, "camera: fixed zoom hive view %.2f is not close enough to tell spawn from pad, using the guided reset on this device", s));
            p.camGuided = true; App.save(in);
            guidedCamera();
            return;
        }
        decideFacing(s, best);
    }

    /** Screen-guided camera reset (any device): zoom all the way out (the same start everywhere), turn to where the
     *  hive row's gold is, then zoom in a step at a time while the hive view improves and stop at its best. Measured
     *  on the S23: 5 zoom-ins from far out gave hive view 0.57 (pad threshold 0.35); the tablet's fixed 15 in / 3 out
     *  left it far out and level (best 0.15). */
    private void guidedCamera() {
        for (int i = 0; i < 20; i++) { in.key(android.view.KeyEvent.KEYCODE_O, 60); SystemClock.sleep(70); }
        sleep(600);
        int bestTurn = 0; double topRow = -1;
        for (int turn = 0; turn < 8; turn++) {
            double g = 0;
            for (int i = 0; i < 2; i++) { checkpoint(); Monitor.fresh(SystemClock.uptimeMillis(), 1000); g = Math.max(g, Monitor.goldRow); }
            if (g > topRow) { topRow = g; bestTurn = turn; }
            in.rotate(1); sleep(450);
        }
        if (bestTurn != 0) { in.rotate(bestTurn > 4 ? bestTurn - 8 : bestTurn); sleep(450); }
        Log.add(String.format(Locale.US, "camera: hive row %.2f after %d turns, zooming in by eye", topRow, bestTurn));
        // Fast path: we own a hive (respawns land on its pad) and this device's pad zoom is known: go straight to it
        // instead of searching every zoom step again (the search took ~25 s of every trip, recorded on the S23)
        if (ownsHive && p.padZoomStep > 0) {
            for (int k = 0; k < p.padZoomStep; k++) { in.key(android.view.KeyEvent.KEYCODE_I, 60); sleep(250); }
            sleep(400);
            double q = readFacing();
            if (q < FACING_PAD) { sleep(300); q = Math.max(q, readFacing()); }
            if (q >= FACING_PAD) {
                zoomStep = p.padZoomStep;
                Log.add(String.format(Locale.US, "camera: at our hive pad, learned zoom step %d (view %.2f), no search needed", zoomStep, q));
                decideFacing(q, bestTurn);
                return;
            }
            Log.add(String.format(Locale.US, "camera: learned pad zoom step %d only gave view %.2f, searching", p.padZoomStep, q));
            for (int i = 0; i < 20; i++) { in.key(android.view.KeyEvent.KEYCODE_O, 60); SystemClock.sleep(70); }
            sleep(900);
        }
        double f = zoomToHive();
        if (f < FACING_SPAWN && zoomPeak >= FACING_PAD) {
            // the view after stepping back to the best zoom read nothing (S23 live: best 0.67, "now 0.00") and the whole
            // reset was thrown away with a respawn: zoom in to the hives once more first
            Log.add(String.format(Locale.US, "camera: best view %.2f was lost stepping back to it, zooming in again", zoomPeak));
            for (int i = 0; i < 20; i++) { in.key(android.view.KeyEvent.KEYCODE_O, 60); SystemClock.sleep(70); }
            sleep(900);
            f = zoomToHive();
        }
        // Where did the respawn put us? Bee Swarm respawns you on your hive's pad when you own one, else at the central
        // spawn (live: every spawn landing came before "claimed slot 3"). Far hives = the spawn, but how far depends on
        // the device: tablet pad step 1 / spawn step 3, the S23's pad ~5. A fixed "step 3+" sent phones standing on
        // their own pad on the spawn walk, then reset, over and over (Discord, Galaxy A26: "respawn loops once it
        // verifies my hive"). So: owning a hive this session = the pad; else this device's learned pad step + 2;
        // else (first time here) the tablet's rule plus "no Make Honey prompt", and the walk teaches the pad step.
        int step0 = zoomStep;
        Vision.Result pr = !ownsHive && p.padZoomStep <= 0 && step0 >= 3
                ? waitFor(x -> promptKnown(x) && (x.prompt == Vision.Prompt.TAP_BLUE || x.prompt == Vision.Prompt.TAP_RED), 2500) : null;   // the tap prompt only: the blue banner read "yes" at the spawn live
        boolean far = ownsHive ? false : p.padZoomStep > 0 ? step0 >= p.padZoomStep + 2 : step0 >= 3 && pr == null;
        boolean spawn = f >= FACING_SPAWN && (f < FACING_PAD || far);
        Log.add("camera: " + (spawn ? "at the central spawn" : "at our hive pad") + String.format(Locale.US, " (view %.2f, zoom step %d%s%s)", f, step0,
                ownsHive ? ", we own a hive" : p.padZoomStep > 0 ? ", this device's pad step " + p.padZoomStep : "", pr != null ? ", " + pr.prompt + " prompt" : ""));
        if (spawn) {
            decide("Walking to hive", "Respawned at the central spawn; walking to the hive pad.", String.format(Locale.US, "hive view %.2f", f), "face the hive from the pad", 0.8);
            f = walkSpawnToHive();
            if (f >= FACING_PAD && zoomStep < step0) learnPadStep(zoomStep, "after walking from the spawn");   // closer now: it was the spawn
            else if (far && f < FACING_PAD && padPrompt(1500) == null) {   // the walk lost the hives: the respawn had put us on our pad after all
                learnPadStep(step0, "the spawn walk lost the hives, so the respawn was on our pad");
                throw new Recover(String.format(Locale.US, "walked from the spawn but was on the pad (zoom step %d is this device's pad)", step0));
            }
        } else if (f >= FACING_PAD && (ownsHive || pr != null)) learnPadStep(step0, ownsHive ? "we own a hive" : "our Make Honey prompt is up");
        if (f < FACING_PAD) {
            // A weak hive view isn't proof we're lost (gifted bees cover the gold comb the score reads; Discord
            // 2026-12-02 reset loop "could not find the hives with the camera (guided, best 0.18)"). A pad prompt says we
            // are on a pad; with no hive owned the respawn put us at the spawn, and ensureHive() presses E and walks
            // from there. Only a hive owner with no prompt at all starts over.
            Vision.Result pp = padPrompt(2500);
            if (pp != null) Log.add(String.format(Locale.US, "camera: hive view only %.2f, but %s is up: on a pad, carrying on", f, pp.prompt));
            else if (!ownsHive) Log.add(String.format(Locale.US, "camera: hive view only %.2f and no hive owned yet: letting the hive check (E, walk from the spawn) decide", f));
            else throw new Recover(String.format(Locale.US, "could not find the hives with the camera (guided, best %.2f)", f));
        }
        decideFacing(f, bestTurn);
    }

    /** Natro's walk from the central spawn to our slot, then zoom out and back in to the best hive view. */
    private double walkSpawnToHive() {
        run(Moves.natroSpawnToHive(p.hiveSlot, p.moveSpeed), "spawn to hive");
        sleep(500);
        for (int i = 0; i < 20; i++) { in.key(android.view.KeyEvent.KEYCODE_O, 60); SystemClock.sleep(70); }
        sleep(500);
        return zoomToHive();
    }

    /** We own a hive in this server (claimed it, saw its prompt, or converted at it): respawns land on its pad. A
     *  rejoin puts us in a new server, where we own nothing until the claim. */
    private boolean ownsHive;
    private void learnPadStep(int step, String why) {
        if (step <= 0 || step == p.padZoomStep) return;
        Log.add("camera: this device's pad is at zoom step " + step + " (was " + (p.padZoomStep > 0 ? p.padZoomStep : "unknown") + "): " + why);
        p.padZoomStep = step; App.save(in);
    }

    /** Zoom in one step at a time while the hive view gets better; stop just after its peak and step back to it. */
    private int zoomStep;   // zoom-in steps from fully out to the best hive view, set by zoomToHive
    private double zoomPeak;   // the best hive view zoomToHive saw on the way in
    private double zoomToHive() {
        double best = -1; int bestStep = 0, step = 0;
        for (step = 1; step <= 16; step++) {
            in.key(android.view.KeyEvent.KEYCODE_I, 60);
            sleep(250);
            double f = readFacing();
            if (f > best) { best = f; bestStep = step; }
            if (best >= FACING_PAD && f < 0.8 * best) break;   // past the best view
        }
        // zooming in stops at Roblox's closest zoom, so stepping back out the same count overshot (0.55 at step 3 read
        // 0.20 after, live): go all the way out, the same start as above, and back in exactly bestStep times
        for (int k = 0; k < 20; k++) { in.key(android.view.KeyEvent.KEYCODE_O, 60); SystemClock.sleep(70); }
        sleep(900);   // the zoom-out keeps animating: zooming in at 400 ms landed far out (0.71 read 0.01, live)
        for (int k = 0; k < bestStep; k++) { in.key(android.view.KeyEvent.KEYCODE_I, 60); sleep(250); }
        zoomStep = bestStep;
        sleep(400);
        // one re-check after stepping back read a bit under the peak (0.40 → 0.33, bees/balloon in front) and threw a
        // good view away: reset twice in a row live (2026-11-22). Re-check up to 3 times; near the peak = the peak.
        double f = readFacing();
        for (int i = 0; i < 2 && f < 0.8 * best; i++) { sleep(300); f = Math.max(f, readFacing()); }
        Log.add(String.format(Locale.US, "camera: best hive view %.2f at zoom step %d (now %.2f)", best, bestStep, f));
        zoomPeak = best;
        return f >= 0.8 * best ? Math.max(f, best) : f;
    }

    private double readFacing() {
        double top = 0;
        for (int i = 0; i < 2; i++) { checkpoint(); Monitor.fresh(SystemClock.uptimeMillis(), 1000); top = Math.max(top, Monitor.facing); }
        return top;
    }

    private void decideFacing(double score, int turns) {
        decide("Camera reset", "Camera faces the hive, the pose Natro's paths expect.", String.format(Locale.US, "hive view %.2f after %d turns", score, turns), "walk to the ramp", 1);
    }



    private void cycle() {
        if (p.keyboard()) { cycleKb(); return; }
        phase("Respawn → hive", "nav"); nav = "Respawn → own hive";
        respawn();
        phase("Verify hive", "nav");
        verifyHive();
        if (p.autoConvert) { phase("Converting", "convert"); convert(); }
        if (!p.autoReturn) { pauseForYou("Auto return to field is off"); checkpoint(); }
        ensureShiftLock();
        waitHasteClear();
        phase("To Pine Tree", "nav"); nav = "Your route: hive → cannon → glide to Pine Tree";
        run(p.keyboard() ? Moves.toPineTreeKb() : Moves.toPineTree(), "your route to Pine Tree");
        phase("Farming", "farm"); nav = "Pine Tree Forest (verifying)";
        farm();
        if (!p.returnByCannon) return;                           // next cycle() respawns at the hive with the pollen
        phase("To hive", "nav"); nav = "Your route: Pine Tree → cannon → glide → hive";
        run(Moves.toHive(), "your route to the hive");
        nav = "At own hive (found by its prompt)";
        if (p.autoConvert) { phase("Converting", "convert"); convert(); }
    }

    private void run(List<Moves.Step> steps, String what) { run(steps, what, null); }
    /** stopAt: checked while walking; when true the route ends there (e.g. our hive pad's prompt is up). Returns
     *  whether it stopped early. */
    private boolean run(List<Moves.Step> steps, String what, java.util.function.BooleanSupplier stopAt) {
        walkStop = stopAt; walkStopped = false;
        try {
            for (int i = 0; i < steps.size(); i++) {
                checkpoint();
                Moves.Step s = steps.get(i);
                step = what + " " + (i + 1) + "/" + steps.size() + ": " + s;
                exec(s);
                if (walkStopped || (stopAt != null && stopAt.getAsBoolean())) { in.emergencyRelease(); in.arm(); stopKeys = s.keys; stoppedAt = SystemClock.uptimeMillis(); return true; }
                guardBag(watchScreen());
            }
            return false;
        } finally { walkStop = null; }
    }
    private volatile java.util.function.BooleanSupplier walkStop; private volatile boolean walkStopped;
    /** The last walk that stopped on our pad's prompt: the keys it held, when the keys came up, and the time of the frame
     *  that showed the prompt (Monitor.lastTime). The frame is 0.2-0.4 s old by then, so we stand past the pad. */
    private Moves.Key[] stopKeys; private long stoppedAt, padSeenAt;

    // ------------------------------------------------------------------ screen guard (keyboard trip)
    static final double STILL = 6;          // motion below this = the world isn't moving (walking measured 39-93)
    private double bagSeen = -1, bagBest = -1; private int bagDrops; private long lastRise, outsideSince;

    /** Pollen only falls at the hive. A big drop elsewhere (3 readings) means we died or were reset: start over. */
    private void guardBag(Vision.Result r) {
        if (Monitor.pollenChanged > lastRise && (phase.startsWith("Farming") || fieldRecovering)) lastRise = Monitor.pollenChanged;   // the counter's digits moved: pollen is coming in
        if (!p.navGuard || !p.keyboard() || r == null || !bagKnown(r)) return;
        // pollen also reads near 0 during normal farming (honey-making effects, bigger bag): only an empty bag AT the hive is a death
        if (bagSeen >= 0 && NavGuard.bagEmptied(bagSeen, r.pollen) && ownHive(r)) {
            if (++bagDrops >= 3) { String msg = String.format(Locale.US, "bag fell from %.0f%% to %.0f%%: character died or was reset", bagSeen, r.pollen); resetBagWatch(); throw new Recover(msg); }
            return;
        }
        bagDrops = 0; bagSeen = r.pollen;
        if (bagBest < 0) bagBest = r.pollen;
        if (NavGuard.bagRose(bagBest, r.pollen)) lastRise = SystemClock.uptimeMillis();
        bagBest = NavGuard.bagBase(bagBest, r.pollen);
    }
    private void resetBagWatch() { bagSeen = bagBest = -1; bagDrops = 0; lastRise = SystemClock.uptimeMillis(); outsideSince = 0; }

    private static Moves.Key keyFor(NavGuard.Dir d) { return d == NavGuard.Dir.LEFT ? Moves.Key.A : d == NavGuard.Dir.RIGHT ? Moves.Key.D : Moves.Key.W; }
    private NavGuard.View nextView() { Monitor.fresh(SystemClock.uptimeMillis(), 1500); return Monitor.view; }

    /** Find Pine Tree by sight: walk toward the side showing its flowers; if none are visible, look around in 90°
     *  steps (the camera is put back afterwards). True once two frames in a row show the field all around. */
    private boolean seekPine(long budgetMs, String why) {
        long walked = 0; int yaw = 0, looks = 0, inRow = 0;
        try {
            while (walked <= budgetMs) {
                checkpoint();
                NavGuard.View v = nextView();
                if (v == null) return false;
                if (v.state == NavGuard.State.IN_FIELD || v.state == NavGuard.State.NEAR_EDGE) { if (++inRow >= 2) { if (walked > 0) { stats.corrections++; Log.add("guard: back in Pine Tree after " + walked + " ms (" + why + ")"); } return true; } continue; }
                inRow = 0;
                if (v.toward == NavGuard.Dir.NONE) {
                    if (++looks > 3) break;
                    decide("Looking for the field", "No Pine Tree flowers in view; turning the camera to search.", v.toString(), "walk toward flowers, or reset", 0.5);
                    in.rotate(2); yaw += 2; sleep(500);
                    continue;
                }
                decide("Returning to the field", "Pine Tree flowers seen " + v.toward + "; walking to them.", v.toString(), "resume when surrounded by flowers", 0.7);
                in.hold(MacroService.set(new Moves.Key[]{keyFor(v.toward)}), 350); walked += 350;
                sleep(120);
            }
            Log.add("guard: Pine Tree not found (" + why + ", walked " + walked + " ms, looked " + looks + "×)");
            return false;
        } finally { if (yaw % 8 != 0) in.rotate(-yaw); }
    }

    // ------------------------------------------------------------------ staying inside the field
    private final FieldMap.Controller fieldCtl = new FieldMap.Controller();
    private volatile boolean fieldRecovering; private volatile String moveDir = "—";
    private volatile int fieldOuts, stepsSkipped;
    private long farmStart;
    // where the field middle was on the last good reading, and the camera turn (45° steps) at that moment
    private double lastInX, lastInY; private int lastInYaw, patYaw; private boolean haveLastIn;

    private static int stepX(Moves.Key[] k) { int x = 0; for (Moves.Key c : k) { if (c == Moves.Key.D) x++; else if (c == Moves.Key.A) x--; } return x; }
    private static int stepY(Moves.Key[] k) { int y = 0; for (Moves.Key c : k) { if (c == Moves.Key.W) y++; else if (c == Moves.Key.S) y--; } return y; }
    private static String dirName(int x, int y) { String s = (y > 0 ? "forward " : y < 0 ? "back " : "") + (x > 0 ? "right" : x < 0 ? "left" : ""); return s.isEmpty() ? "—" : s.trim(); }
    private boolean fieldOn() { return p.navGuard && p.keyboard() && p.edgeCorrect && Routes.blueField(p.field); }   // the field map reads blue/white fields

    private void walkField(int x, int y, long ms) {
        java.util.List<Moves.Key> k = new java.util.ArrayList<>();
        if (x > 0) k.add(Moves.Key.D); else if (x < 0) k.add(Moves.Key.A);
        if (y > 0) k.add(Moves.Key.W); else if (y < 0) k.add(Moves.Key.S);
        if (k.isEmpty()) return;
        moveDir = dirName(x, y);
        in.hold(MacroService.set(k.toArray(new Moves.Key[0])), ms);
        Monitor.fieldTrack.clear();                 // judge the result on new frames only
    }

    /** A pattern step that would run into a nearby edge is skipped; the correction below then turns us back. */
    private boolean stepBlocked(Moves.Step s) {
        if (!fieldOn() || s.type != 'W' || s.keys == null || wallBound()) return false;   // corner mode / Skillet: the walls keep the pattern in
        int x = stepX(s.keys), y = stepY(s.keys);
        moveDir = dirName(x, y);
        FieldMap.Read r = Monitor.fieldTrack.steady(SystemClock.uptimeMillis());
        if (r == null || r.state != FieldMap.State.INSIDE || !FieldMap.blocked(r, x, y, FieldMap.stepLimit(s.tiles))) return false;
        stepsSkipped++;
        return true;
    }

    /** After each pattern step: gentle steering near an edge, full recovery once really outside. */
    private void fieldControl() {
        if (!fieldOn()) return;
        long now = SystemClock.uptimeMillis();
        FieldMap.Read r = Monitor.fieldTrack.steady(now);
        if (r == null) return;
        if (r.state == FieldMap.State.OUTSIDE) {
            if (outsideSince == 0) outsideSince = now;
            if (now - outsideSince >= 2500 && (now - lastRise >= 8000 || r.wrongField)) recoverField();   // pollen still rising = still in the field (unless it is another field's)
            return;
        }
        outsideSince = 0;
        if (r.state == FieldMap.State.INSIDE && r.fieldCells >= 40) { lastInX = r.cx; lastInY = r.cy; lastInYaw = patYaw; haveLastIn = true; }
        if (wallBound()) return;   // no edge steering at a walled corner (it pulled patterns out from under the tree); outside = recovery above
        fieldCtl.margin = p.fieldMargin;
        double v = speedNow(1.0);
        FieldMap.Controller.Move m = fieldCtl.update(r, now, v > 0 ? v : 1);
        if (m == null) return;
        stats.corrections++; interfere("correction: field edge", m.ms);
        prevResult = "field correction: " + dirName(m.x, m.y) + " (" + r + ")";
        Log.add("field: " + prevResult);
        walkField(m.x, m.y, m.ms);
    }

    private long wrongSince; private int wrongSeen; private long wrongSample, wrongVetoLog;
    /** While farming: another field all around for 8 s (pollen rises there too, so that is no excuse), or no pollen
     *  at all for 60 s (stuck somewhere) = reset and start the trip over. */
    private void checkLost() {
        long now = SystemClock.uptimeMillis();
        // The game names the field we gather in ("+N Honey (from Spider Field)"): another field named for 6 s with no
        // Pine Tree Forest in between = wrong field, whatever the flower colours say (live: blue bubbles passed Spider)
        if (p.field.equals("pinetree") && Monitor.msgOtherSince > 0 && now - Monitor.msgOther < 2500 && now - Monitor.msgOtherSince > 6000) {
            saveGuardFrame("wrongfield_msg"); stats.fieldExits++; Monitor.msgOtherSince = 0;
            throw new Recover("the game says we're gathering in another field (its messages name a Field, not Pine Tree Forest)");
        }
        FieldMap.Read r = Monitor.fieldRead;
        if (r != null && Routes.blueField(p.field) && now - wrongSample >= 400) {   // red flowers are only "wrong" around blue fields
            wrongSample = now;
            if (r.wrongField) { if (wrongSince == 0) wrongSince = now; wrongSeen++; }
            else if (r.state == FieldMap.State.INSIDE && r.fieldCells >= 40) { wrongSince = 0; wrongSeen = 0; }
            // The game's own message wins: "+N Honey (from Pine Tree Forest)" in the last 20 s = we ARE in Pine Tree. Red-hive
            // flame tokens, red bees and particles read as "red flowers all around" and reset two good trips in a row
            // (recorded on the Tab S9 FE, 2026-11-27 01:13 and 01:18, message on screen both times).
            if (wrongSince > 0 && p.field.equals("pinetree") && Monitor.msgPine > 0 && now - Monitor.msgPine < 20_000) {
                if (now - wrongVetoLog > 60_000) { wrongVetoLog = now; Log.add("field: red all around, but the game says Pine Tree Forest - staying (red effects, not a field)"); }
                wrongSince = 0; wrongSeen = 0;
            }
            if (wrongSince > 0 && now - wrongSince > 8000 && wrongSeen >= 8) {
                saveGuardFrame("wrongfield"); stats.fieldExits++;
                wrongSince = 0; wrongSeen = 0;
                throw new Recover("in another field (red flowers all around for 8 s): resetting to start over");
            }
        }
        if (stalledFull()) return;   // farmLoop walks home with it
        if (!noHudNow && now - farmStart > 60_000 && now - lastRise > 60_000) {   // no-HUD: nothing tells pollen is coming in
            saveGuardFrame("nopollen");
            throw new Recover("no pollen for 60 s while farming (stuck or not in a field): resetting to start over");
        }
    }

    /** A full bag stops the pollen too. When the bar reads a bit under the limit (93% vs 95%), the 60 s "no pollen"
     *  reset fired and threw away a full bag (Discord: "when I get full the macro tries to reset"). Near the limit
     *  with nothing coming in for 30 s = full. ponytail: fixed 15-point window, make it a setting if bags vary more */
    private boolean stalledFull() {
        long now = SystemClock.uptimeMillis();
        return lastPct >= 60 && lastPct >= p.backpackThreshold - 15 && now - farmStart > 30_000 && now - lastRise > 30_000;
    }

    /** Pattern is suspended until several frames in a row confirm we are back on the field. */
    private void recoverField() {
        fieldRecovering = true; fieldOuts++;
        String back = phase; phase = "Recovering field";
        saveGuardFrame("outside");
        Log.add("field: outside the field, recovering (#" + fieldOuts + ")");
        decide("Recovering", "Left the field; the pattern is on hold until we are back inside.", String.valueOf(Monitor.fieldRead), "resume " + patName(), 0.8);
        int good = 0, yaw = 0, looks = 0, memoryTries = 0; boolean sawSprinkler = false; long t0 = SystemClock.uptimeMillis();
        try {
            while (true) {
                checkpoint();
                long now = SystemClock.uptimeMillis();
                if (now - farmStart > p.fieldMinutes * 60_000L) { Log.add("field: time limit reached during recovery"); return; }
                Vision.Result at = Monitor.last;
                if (now - t0 > 30_000 && now - lastRise > 30_000 && at != null && ownHive(at)) throw new Recover("back at the hive during farming: the character died");
                if (now - t0 > 90_000) throw new Recover("could not get back to Pine Tree in 90 s");   // lost in another part of the map: the route from the hive is the sure way back
                sleep(250);
                guardBag(Monitor.last);
                checkLost();
                FieldMap.Read raw = Monitor.fieldRead;
                if (lastRise > t0 + 1000 && !(raw != null && raw.wrongField)) { Log.add("field: pollen still coming in, so we are on the field: resuming"); return; }
                FieldMap.Read r = Monitor.fieldTrack.steady(SystemClock.uptimeMillis());
                if (r == null) continue;
                if (r.state == FieldMap.State.INSIDE && r.nearest() >= 2) {
                    if (++good >= 3) { Log.add("field: back inside after " + (SystemClock.uptimeMillis() - t0) / 1000 + " s"); lastRise = SystemClock.uptimeMillis(); return; }
                    Monitor.fieldTrack.clear(); continue;
                }
                good = 0;
                double[] sp = sprinklerNow();   // our sprinkler in view = the field is right there
                if (sp != null) {
                    int[] a = anchor(); double dx = sp[0] - a[0], dy = sp[1] - a[1];
                    if (Math.hypot(dx, dy) / a[2] > p.driftTolerance) {
                        walkField(Math.abs(dx) > 0.4 * Math.abs(dy) ? (dx > 0 ? 1 : -1) : 0, Math.abs(dy) > 0.4 * Math.abs(dx) ? (dy > 0 ? -1 : 1) : 0, 350);
                        if (!sawSprinkler) { sawSprinkler = true; Log.add("field: heading back to the sprinkler"); }
                        continue;
                    }
                }
                int[] to = r.fieldCells >= 3 ? FieldMap.toField(r) : new int[]{0, 0};
                if (to[0] != 0 || to[1] != 0) { walkField(to[0], to[1], 350); continue; }
                if (haveLastIn && memoryTries < 4) {   // nothing in view (e.g. up on the hedge): head back the way the field was
                    memoryTries++;
                    double a = Math.toRadians(45.0 * (patYaw + yaw - lastInYaw)), x = lastInX * Math.cos(a) - lastInY * Math.sin(a), y = lastInX * Math.sin(a) + lastInY * Math.cos(a);   // camera turned right by a: things appear turned left
                    walkField(Math.abs(x) < .5 ? 0 : x > 0 ? 1 : -1, Math.abs(y) < .5 ? 0 : y > 0 ? 1 : -1, 500); continue;
                }
                if (looks < 3) { looks++; in.rotate(2); yaw += 2; Monitor.fieldTrack.clear(); sleep(450); continue; }   // nothing in view: look around
                if (yaw != 0) { in.rotate(-yaw); yaw = 0; Monitor.fieldTrack.clear(); }
                looks = 0; walkField(0, -1, 500);
            }
        } finally {
            if (yaw != 0) in.rotate(-yaw);
            fieldRecovering = false; outsideSince = 0; phase = back; Monitor.fieldTrack.clear();
        }
    }

    /** Readout for the panel's expanded view. */
    String fieldDebug() {
        FieldMap.Read r = Monitor.fieldTrack.steady(SystemClock.uptimeMillis());
        if (r == null) return "  waiting for steady frames";
        String edge = r.nearest() == FieldMap.NO_EDGE ? "none in view" : r.nearest() + " cells";
        return String.format(Locale.US, "  %s · from visible field middle: %+.0f right, %+.0f forward\n  edges (cells): left %s, right %s, forward %s, back %s · nearest %s\n  moving: %s · correcting: %s · recovering: %s\n  left the field: %d× · corrections: %d · pattern steps skipped: %d",
                r.state, -r.cx, -r.cy, cell(r.left), cell(r.right), cell(r.up), cell(r.down), edge, moveDir, fieldCtl.correcting ? "yes" : "no", fieldRecovering ? "yes" : "no", fieldOuts, fieldCtl.corrections, stepsSkipped);
    }
    private static String cell(int v) { return v == FieldMap.NO_EDGE ? "—" : "" + v; }

    private int guardFrames;
    private void saveGuardFrame(String why) { Monitor.saveFrame = "guard_" + (guardFrames++ % 8) + "_" + why; }

    private void exec(Moves.Step s) {
        int interrupts = stats.interruptions;   // a user/vision pause cancels the gesture on purpose; that is not an error
        boolean ok;
        switch (s.type) {
            case 'W': {
                long ms = Math.round(s.ms(p.moveSpeed) * p.moveScale);
                // Farming: the same distance, covered at the live Haste speed (shorter press), so the pattern keeps its shape.
                if (hasteFix) { ok = walkHold(new Moves.Step('H', s.keys, 1.0, (int) ms, null)); break; }
                ok = in.hold(MacroService.set(s.keys), ms); break;
            }
            case 'Y': ok = in.replay(Moves.recorded(s.label)); break;
            case 'Q': ok = in.keyScript(RecordedKeys.get(s.label)); break;
            case 'H': ok = walkHold(s); break;
            case 'K': { String[] xy = s.label.split(","); ok = in.hotbar(Moves.hotbarSlot(Integer.parseInt(xy[0])), Integer.parseInt(xy[0]) / 2340f, Integer.parseInt(xy[1]) / 1080f); break; }
            case 'U': ok = walkUntil(s); break;
            case 'R': ok = in.rotate(s.count); patYaw += s.count; Monitor.fieldTrack.clear(); break;
            case 'T': ok = in.tilt(s.count); Monitor.fieldTrack.clear(); break;
            case 'X': ok = in.key(s.count, 80); break;   // a key tap on a route (Natro's E at the blue portal)
            default: sleep(s.count); ok = true;
        }
        checkpoint();
        if (!ok && interrupts == stats.interruptions) { stats.errors++; pause("Input gesture was rejected during: " + s); checkpoint(); }
    }

    /** Current walk speed as a multiple of base 33.35 (BSS Haste: +10% per stack, x10 = 2x), from the stack count
     *  on the Haste icon. Returns -1 when Haste is on but the count can't be read; keeps `prev` on unsure frames. */
    private double speedNow(double prev) {
        Vision.Result r = Monitor.last;
        if (r == null || !sure(r)) return prev;
        double h = !r.haste ? 1.0 : r.hasteStacks > 0 ? 1 + 0.1 * Math.min(10, r.hasteStacks) : -1;
        if (r.haste && h > 0 && h < hasteMul) h = hasteMul;   // stacks don't fall while Haste stays on: a lower number is a misread
        double v = h < 0 ? -1 : Math.round(speedFactor(r, h) * 1000) / 1000.0;
        // A new speed must be read on 2 different frames in a row (live: 1-stack Haste flickered x1.0/x1.1 every
        // ~0.3 s, which skews a 35 s distance-based walk by several tiles).
        // live: 1-stack Haste still flipped x1.0/x1.1 every second on 2-frame confirmation, so 3 different frames now
        long t = Monitor.lastTime;
        if (v != prev) {
            if (v == candSpeed && t != candTime) { candTime = t; if (++candCount >= 2) { candSpeed = Double.NaN; candCount = 0; if (h > 0) hasteMul = h; return v; } return prev; }
            if (v != candSpeed) { candSpeed = v; candTime = t; candCount = 0; }
            return prev;
        }
        candSpeed = Double.NaN; candCount = 0; if (h > 0) hasteMul = h;
        return prev;
    }
    private double candSpeed = Double.NaN, hasteMul = 1; private long candTime; private int candCount;
    /** Walk speed confirmed on the last walk, carried into the next one. */
    private double liveSpeed = 1.0;
    /** Live speed multiple: Haste stacks plus Coconut Haste, Bear Morph, Oil and Super Smoothie (Natro's formula, Moves.speedFactor). */
    private double speedFactor(Vision.Result r, double hasteMul) {
        boolean bear = false, oil = false, smoothie = false;
        for (Buffs.Effect e : Monitor.activeBuffs()) { bear |= e.name.endsWith("Bear Morph"); oil |= e.name.equals("Oil"); smoothie |= e.name.equals("Super Smoothie"); }
        return Moves.speedFactor(p.moveSpeed, p.hastyGuard, p.giftedHasty, hasteMul, r.coconutHaste, bear, false, oil, smoothie);
    }
    /** Which speed buffs are counted right now, for the log. */
    private String speedWhy() {
        Vision.Result r = Monitor.last; StringBuilder b = new StringBuilder();
        if (hasteMul > 1) b.append("Haste x").append(Math.round((hasteMul - 1) * 10)).append(" ");
        if (r != null && r.coconutHaste) b.append("Coconut Haste ");
        for (Buffs.Effect e : Monitor.activeBuffs()) if (e.name.endsWith("Bear Morph") || e.name.equals("Oil") || e.name.equals("Super Smoothie")) b.append(e.name).append(" ");
        return b.length() == 0 ? "base speed" : b.toString().trim();
    }

    /** The hive→field route was recorded at base speed. Over ~35 s of walking (~290 tiles) a 3% speed error is ~9
     *  tiles, i.e. the wrong field, so leave only once Haste (20 s max) has worn off. */
    private void waitHasteClear() {
        long w0 = SystemClock.uptimeMillis();
        try { waitHasteClear0(); } finally { long d = SystemClock.uptimeMillis() - w0; if (d >= 1500) interfere("wait: Haste before walking", d); }
    }
    private void waitHasteClear0() {
        long t0 = SystemClock.uptimeMillis(); int same = 0, stacks = -2; long seen = 0;
        while (SystemClock.uptimeMillis() - t0 < 6_000) {   // was 25 s: walks are distance-corrected for Haste now
            Vision.Result r = waitFor(this::sure, 2000);
            if (r == null || !r.haste) { if (SystemClock.uptimeMillis() - t0 > 500) Log.add("haste: cleared after " + (SystemClock.uptimeMillis() - t0) / 1000 + " s, starting the walk"); return; }
            // Walks are Haste-corrected by distance now: only an unreadable or flickering stack count is worth waiting
            // out. The same count on 4 different frames in a row (~2 s) is trusted, and the walk starts at that speed.
            if (Monitor.lastTime != seen) {
                seen = Monitor.lastTime;
                if (r.hasteStacks > 0 && r.hasteStacks == stacks) same++; else { same = r.hasteStacks > 0 ? 1 : 0; stacks = r.hasteStacks; }
            }
            if (same >= 2) {
                liveSpeed = Math.round(speedFactor(r, 1 + 0.1 * Math.min(10, stacks)) * 1000) / 1000.0; hasteMul = 1 + 0.1 * Math.min(10, stacks);
                Log.add(String.format(Locale.US, "haste: x%d read steadily, walking now at x%.2f (distance-corrected) instead of waiting", stacks, liveSpeed));
                return;
            }
            decide("Waiting for Haste", "Haste is active; the route distances assume base speed, so walking now could overshoot.",
                    "buff row: Haste" + (r.hasteStacks > 0 ? " x" + r.hasteStacks : ""), "read the Haste stacks (≤6 s), then walk at that speed", r.hasteConf);
            step = "Waiting for Haste to end before the walk (" + (SystemClock.uptimeMillis() - t0) / 1000 + " s)";
            sleep(500);
        }
        Log.add("haste: still on after 6 s, walking with live-speed correction");
    }

    /** A recorded D-pad press, replayed by DISTANCE: s.count ms at the recorded speed s.tiles = count*tiles ms of
     *  base-speed walking. The key stays pressed (holdUntil) while distance is integrated every 150 ms at the live
     *  Haste speed, and lifts when the distance is covered — so Haste gained or lost mid-walk is matched. If the stack
     *  count can't be read for >1 s, it stops and waits (max 60 s) until it can, or Haste wears off. */
    /** Cannon launch + glide: keys are held for exactly Natro's times. No Haste distance correction (in the air the
     *  waits are time, not distance: live, Haste x1.1-1.7 stretched them and landings changed run to run) and no
     *  stuck-guard (the sky barely moves on screen; its jump opened/closed the glider mid-flight, S23 2026-11-25). */
    private volatile boolean flight;
    private boolean walkHold(Moves.Step s) {
        java.util.EnumSet<Moves.Key> keys = MacroService.set(s.keys);
        if (flight || Routes.TIMED.equals(s.label)) { checkpoint(); return in.hold(keys, Math.round(s.count * s.tiles)); }
        final double[] left = {s.count * s.tiles};          // ms of base-speed walking still to go
        final double total = s.count * s.tiles; final double[] moved = {0};   // ms of base-speed walking seen to move
        final boolean[] walled = {false};
        double v = liveSpeed;   // the speed read on the last step: a new step must not start at x1.0 and overshoot
        while (left[0] > 20) {
            checkpoint();
            v = waitForReadableSpeed(v);
            final double[] cur = {v};
            final long[] last = {SystemClock.uptimeMillis()}, unreadSince = {0};
            final boolean[] lost = {false}, hopped = {false};
            final long started = last[0]; final long[] stillSince = {0}, stillTotal = {0};
            final boolean guard = p.navGuard && p.keyboard() && !hasteFix;   // routes only: in the field the field guard decides (no jumps mid-pattern)
            final boolean[] lag = {false};
            Vision.Result bag0 = Monitor.last;
            final boolean emptyBag = bag0 != null && bagKnown(bag0) && bag0.pollen < 1   // a reset costs nothing yet
                    && !phase.startsWith("Farming") && !fieldRecovering;                      // routes only: in the field the field guard decides
            if (left[0] > 150 * v) {
                // time limit at base speed or slower: sized at the Haste speed, Haste running out mid-walk left the rest
                // of the press too little time, the hold timed out and the run paused as "gesture rejected" (S23 live
                // 2026-11-24: walking home at x1.5, Haste expired, paused 27 s in)
                final long maxMs = (long) (left[0] / Math.min(v, 1.0)) + 3000, t0 = SystemClock.uptimeMillis();
                boolean hit = in.holdUntil(keys, maxMs, () -> {
                    long now = SystemClock.uptimeMillis();
                    java.util.function.BooleanSupplier stopAt = walkStop;
                    if (stopAt != null && stopAt.getAsBoolean()) { walkStopped = true; left[0] = 0; return true; }
                    long dt = now - last[0];
                    left[0] -= dt * cur[0]; last[0] = now;
                    if (now - started <= 1200) moved[0] += dt * cur[0];   // motion is not judged yet: count it as walked
                    if (guard && now - started > 1200 && now - Monitor.motionTime < 1500) {
                        // Natro routes walk into walls on purpose to line up (e.g. Mountain Top's 60 tiles right): stopping
                        // after a good part of the step was really walked = at the wall, keep holding like Natro (a jump
                        // there threw the Mondo walk off course, 2026-11-21). Stopping early in a step = stuck or lag.
                        boolean atWall = moved[0] >= 0.3 * total;
                        if (Monitor.motion >= STILL) { stillSince[0] = 0; moved[0] += dt * cur[0]; }
                        else { if (!atWall) stillTotal[0] += dt; if (stillSince[0] == 0) stillSince[0] = now; }
                        if (atWall && stillSince[0] > 0) { if (!walled[0] && now - stillSince[0] > 1200) { walled[0] = true; Log.add("guard: at a wall after " + Math.round(100 * moved[0] / total) + "% of the step: holding on (Natro lines up on walls)"); } }
                        // lag (the game froze) or stuck: every later step of the route would start from the wrong spot
                        else if (emptyBag && stillSince[0] > 0 && (now - stillSince[0] > 4000 || stillTotal[0] > 5000)) { lag[0] = true; return true; }   // the jump at 2.5 s gets a chance first
                        if (stillSince[0] == 0 || atWall) { /* moving, or lined up on a wall */ }
                        else if (now - stillSince[0] > 8000) {   // blocked: end this step, the next checkpoint judges where we are
                            Log.add("guard: blocked for 8 s, ending step with " + Math.round(left[0]) + " ms left"); stats.corrections++; left[0] = 0; return true;
                        } else if (now - stillSince[0] > 2500 && !hopped[0]) { hopped[0] = true; Log.add("guard: not moving, jumping"); Keys.tap(Keys.SPACE, 80); }
                    }
                    double nv = speedNow(cur[0]);
                    if (nv < 0) { if (unreadSince[0] == 0) unreadSince[0] = now; else if (now - unreadSince[0] > 1000) { lost[0] = true; return true; } }
                    else { unreadSince[0] = 0; if (nv != cur[0]) { Log.add(String.format(Locale.US, "speed: x%.2f → x%.2f mid-walk (%s)", cur[0], nv, speedWhy())); cur[0] = nv; } }
                    step = String.format(Locale.US, "Walking %s at x%.2f speed · %.1f tiles left", Moves.Step.k(s.keys), cur[0], left[0] / Moves.tileMs(1, p.moveSpeed));
                    return left[0] <= 150 * cur[0];             // next 150 ms would overshoot: finish with a short press
                });
                if (lag[0]) {
                    in.emergencyRelease(); in.arm();
                    stats.navFailures++; saveGuardFrame("walklag");
                    throw new Recover(String.format(Locale.US, "walk: not moving for %.1f s (lag or stuck): resetting to start over", stillTotal[0] / 1000.0));
                }
                if (!hit && !lost[0]) {
                    if (!stopped && !paused) {
                        // ran the whole time limit (still walking, just slower than planned): walk what's left. A press
                        // that fails at once is a real rejection (no key sender, Android refused the gesture).
                        if (SystemClock.uptimeMillis() - t0 >= maxMs - 200 && left[0] > 20) { v = cur[0]; Log.add(String.format(Locale.US, "walk: slower than planned, walking the last %.1f tiles", left[0] / Moves.tileMs(1, p.moveSpeed))); continue; }
                        return false;                           // gesture rejected
                    }
                    checkpoint();                               // waits out a pause (throws on stop), then
                    continue;                                   // walks the rest of this press
                }
                v = cur[0];
                if (lost[0]) continue;                          // wait until the count is readable, then go on
            }
            if (left[0] > 20) { long ms = Math.round(left[0] / v); if (!in.hold(keys, ms)) return false; left[0] = 0; }
        }
        liveSpeed = v;
        return true;
    }

    /** Stop (finger up) while Haste is on but its stack count is unreadable — the speed is unknown, so walking would
     *  miss the distance. Up to 60 s (Haste wears off), then assume the worst-case known speed and log it. */
    private double waitForReadableSpeed(double prev) {
        long t0 = SystemClock.uptimeMillis();
        boolean said = false;
        while (true) {
            checkpoint();
            double v = speedNow(prev);
            if (v > 0) { if (said) Log.add("haste readable again after " + (SystemClock.uptimeMillis() - t0) / 1000 + " s (x" + v + ")"); return v; }
            if (!said && SystemClock.uptimeMillis() - t0 > 1000) { Log.add("haste on but stack count unreadable — pausing the walk"); said = true; }
            step = "Waiting: Haste stack count unreadable (keeps walk distance exact)";
            if (SystemClock.uptimeMillis() - t0 > (p.keyboard() ? 20_000 : 60_000)) { Log.add("haste count unreadable — walking at x" + prev); return prev; }
            SystemClock.sleep(250);
        }
    }

    /** Shift lock keeps the camera from auto-turning when strafing (Roblox mobile's default Follow camera does),
     *  which is what makes PC Natro paths valid here. Measured: on = blue ring, off = gray ring. */
    /** Decided by a VOTE over several fresh frames. It used to act on a single frame: one misread of the thin ring
     *  (it is translucent, over a bright or yellow floor) pressed Shift and turned a working lock OFF, the next tries
     *  flipped it back and forth, and after 3 the run paused. Now: Shift is pressed only when most frames clearly say
     *  off and none say on, at most once, and checked afterwards; if the ring reads "off" both before and after the
     *  press, the reading can't be trusted here, so the press is undone (the lock stays as you had it). Never pauses. */
    private void ensureShiftLock() {
        int[] v = shiftVotes();
        if (shiftOn(v)) return;
        if (!shiftOff(v)) { shiftNote("ring not readable (" + votes(v) + "), leaving Shift Lock as it is"); return; }
        shiftToggle();
        Log.add("shift lock: off (" + votes(v) + "), pressed Shift");
        sleep(900);
        int[] after = shiftVotes();
        if (shiftOn(after)) { Log.add("shift lock: now on (" + votes(after) + ")"); return; }
        if (shiftOff(after)) {
            shiftToggle(); sleep(600);
            shiftNote("ring read off before and after pressing Shift (" + votes(after) + "): reading unreliable here, undid the press. "
                    + (p.keyboard() ? "If paths drift, check Roblox Settings → Shift Lock Switch is On." : "If paths drift, turn shift lock on (bottom-left button)."));
            return;
        }
        shiftNote("pressed Shift, can't confirm the result (" + votes(after) + ")");
    }
    private void shiftToggle() { if (p.keyboard()) in.key(Keys.SHIFT, 60); else in.tap(p.shiftTapX, p.shiftTapY); }
    /** {off, on, frames read}: up to 6 fresh, confident frames within 4 s. */
    private int[] shiftVotes() {
        int off = 0, on = 0, n = 0;
        long end = SystemClock.uptimeMillis() + 4000, since = SystemClock.uptimeMillis();
        while (n < 6 && SystemClock.uptimeMillis() < end) {
            checkpoint();
            Vision.Result r = Monitor.fresh(since, 1500);
            if (r == null) continue;
            since = Monitor.lastTime;
            if (!sure(r)) continue;
            n++;
            if (r.shiftLock == 1) on++; else if (r.shiftLock == 0) off++;
        }
        return new int[]{off, on, n};
    }
    private static boolean shiftOn(int[] v) { return v[1] >= 2 && v[1] > v[0]; }
    private static boolean shiftOff(int[] v) { return v[0] >= 4 && v[1] == 0; }
    private static String votes(int[] v) { return "on " + v[1] + ", off " + v[0] + " of " + v[2] + " frames"; }
    private long lastShiftNote;
    private void shiftNote(String m) {
        decide(decision, "Shift Lock: " + m, 0.6);
        if (SystemClock.uptimeMillis() - lastShiftNote > 120_000) { lastShiftNote = SystemClock.uptimeMillis(); Log.add("shift lock: " + m); }
    }

    /** Vision-ended walk (Natro nm_gotoCannon / nm_findHiveSlot): hold until the target prompt shows, then check it
     *  is still there after 500 ms; if we overran, step back 1.5 tiles and re-check (up to 10 times). */
    private boolean walkUntil(Moves.Step s) {
        boolean cannon = s.label.equals("cannon");
        java.util.function.Predicate<Vision.Result> at = r -> promptKnown(r) && (cannon
                ? r.prompt == Vision.Prompt.TAP_CANNON   // "Fire the Red Cannon" (measured), never a hive prompt
                : r.prompt == Vision.Prompt.TAP_BLUE || r.prompt == Vision.Prompt.BANNER_BLUE || r.prompt == Vision.Prompt.TAP_RED);
        java.util.function.BooleanSupplier seen = () -> {
            Vision.Result r = Monitor.last;
            return r != null && SystemClock.uptimeMillis() - Monitor.lastTime < 800 && at.test(r);
        };
        if (!in.holdUntil(MacroService.set(s.keys), s.count, seen)) {
            if (stopped || paused) return true;   // interrupted on purpose; checkpoint() handles it
            throw new Recover(s.label + " not found within " + s.count / 1000 + " s");
        }
        Moves.Key[] back = Moves.flip(s.keys);
        for (int i = 0; i < 10; i++) {
            sleep(500);
            Vision.Result r = waitFor(x -> true, 1500);
            if (r != null && at.test(r)) { Log.add("route: reached " + s.label + " (" + r.prompt + ")"); return true; }
            in.hold(MacroService.set(back), Moves.tileMs(1.5, p.moveSpeed));
        }
        throw new Recover(s.label + " overrun — prompt lost");
    }

    // ------------------------------------------------------------------ vision helpers
    private long unexpectedSince;
    /** Pauses on menus / disconnect / loading that last too long. */
    // ---- no-HUD mode: farm on timers when the Honey/Pollen counters can't be read (Monitor's world readers use it too)
    static volatile boolean noHudNow; private static volatile boolean startNoHud;
    private int hudBackFrames; private long hudFrameSeen;
    private void noHudNote(String why) {
        String m = "No-HUD mode: converting every " + p.fieldMinutes + " min (" + why + ")";
        Log.add(m); decide("No-HUD mode", m, "Honey/Pollen counters not read", "farm " + p.fieldMinutes + " min, convert " + p.noHudConvertSec + " s", 0.7);
        hook("problem", "🙈 No-HUD mode", m, Webhook.GOLD, false);
    }
    /** Counters readable again for 5 frames: back to full HUD mode (not when no-HUD mode is switched on by hand). */
    private void hudModeCheck(Vision.Result r) {
        if (!noHudNow || p.noHudForced || r == null || Monitor.lastTime == hudFrameSeen) return;
        hudFrameSeen = Monitor.lastTime;
        hudBackFrames = r.screen == Vision.Screen.GAME && r.screenConf >= p.minConfidence && r.pollenConf >= p.minConfidence ? hudBackFrames + 1 : 0;
        if (hudBackFrames >= 5) { noHudNow = false; hudBackFrames = 0; Log.add("hud: Honey/Pollen counters readable again - back to full HUD mode"); decide("Farming", "The counters are readable again: bag-full and prompt checks are back on.", 1); }
    }
    private Vision.Result watchScreen() {
        Vision.Result r = Monitor.last;
        hudModeCheck(r);
        if (r == null || Vision.playable(r, noHudNow)) { unexpectedSince = 0; return r; }
        if (unexpectedSince == 0) unexpectedSince = SystemClock.uptimeMillis();
        if (p.navGuard && p.keyboard() && (r.screen == Vision.Screen.MENU || r.screen == Vision.Screen.RESPAWN_DIALOG) && SystemClock.uptimeMillis() - unexpectedSince > 1000) {
            Log.add("guard: closing unexpected " + r.screen); in.key(Keys.ESC, 60); unexpectedSince = 0; sleep(700); return Monitor.last;
        }
        // the game is on screen, only the counters aren't read (30 s: a Bee Swarm window or the chat closes by itself
        // before that): carry on in no-HUD mode instead of pausing or rejoining
        if (r.screen == Vision.Screen.UNKNOWN && Vision.playable(r, true) && SystemClock.uptimeMillis() - unexpectedSince > 30_000) {
            unexpectedSince = 0; noHudNow = true; hudBackFrames = 0; noHudNote("the counters stopped being readable"); return r;
        }
        if (unattended() && SystemClock.uptimeMillis() - unexpectedSince > p.rejoinAfterSec * 1000L) {
            unexpectedSince = 0; rejoinUntilBack("game screen gone for " + p.rejoinAfterSec + " s (" + r.screen + ")");
            throw new Recover("rejoined the server");
        }
        if (!unattended() && SystemClock.uptimeMillis() - unexpectedSince > (r.screen == Vision.Screen.DARK ? 10000 : 4000)) {
            final long since = unexpectedSince; unexpectedSince = 0;
            // A Bee Swarm window, the chat or a notification over the counters is usually gone in a few seconds:
            // wait for the game to come back before pausing (Discord: "stops by itself", then "works again").
            String was = step; step = "Waiting for the Bee Swarm screen to come back (" + r.screen + ")";
            Vision.Result back = waitFor(x -> sure(x) || (x.screen == Vision.Screen.UNKNOWN && Vision.playable(x, true) && SystemClock.uptimeMillis() - since > 30_000), 30_000);
            if (back != null && !sure(back)) { noHudNow = true; hudBackFrames = 0; noHudNote("the counters stopped being readable"); step = was; return back; }
            step = was;
            if (back != null) { Log.add("screen: game back after " + r.screen + ", carrying on"); return back; }
            pause("Unexpected screen: " + r.screen + " — Roblox menu, loading or disconnected?");
            checkpoint();
        }
        return r;
    }

    interface Want { boolean ok(Vision.Result r); }
    private Vision.Result waitFor(Want w, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs, since = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() < end) {
            checkpoint();
            Vision.Result r = Monitor.fresh(since, 1500);
            if (r != null) { since = Monitor.lastTime; if (w.ok(r)) return r; }
        }
        return null;
    }
    private boolean sure(Vision.Result r) { return Vision.sure(r, noHudNow, p.minConfidence); }
    private boolean bagKnown(Vision.Result r) { return sure(r) && r.pollenConf >= p.minConfidence; }
    private boolean promptKnown(Vision.Result r) { return sure(r) && r.promptConf >= p.minConfidence; }

    // ------------------------------------------------------------------ phases
    /** The hive/cannon prompt: E on the keyboard, a tap otherwise. */
    private void prompt() { if (p.keyboard()) in.key(Keys.E, 60); else in.tap(T().promptX, T().promptY); }

    /** Roblox's blue button on the screen right now, as a tap point (screen fractions), or null. menu=true: Respawn,
     *  just left of the blue Resume (right half, upper part); menu=false: the dialog's blue Respawn (left of centre).
     *  Found by sight on every screen shape; the fixed spots hit Leave / Invite Friends on some devices (Discord). */
    private float[] blueTap(boolean menu) {
        long t = SystemClock.uptimeMillis(); Monitor.shotWanted = true;
        while (Monitor.shotTime < t && SystemClock.uptimeMillis() - t < 1500) SystemClock.sleep(40);
        int[] px = Monitor.shotPx; int w = Monitor.shotW, h = Monitor.shotH;
        if (px == null || Monitor.shotTime < t) return null;
        int[] b = Vision.blueButton(px, w, h); if (b == null) return null;
        double bw = b[1] - b[0], cx = (b[0] + b[1]) / 2.0, cy = (b[2] + b[3]) / 2.0;
        if (menu) { if (cx < 0.55 * w || cy > 0.6 * h) return null; cx = b[0] - 0.52 * bw; }   // Leave | Respawn | Resume, equal widths
        else if (cx > 0.5 * w || cy < 0.35 * h) return null;                                   // Respawn | Don't Respawn
        return cx < 0 ? null : new float[]{(float) (cx / w), (float) (cy / h)};
    }
    /** Is the "Are you sure you want to respawn?" dialog up? (recognised, or its blue Respawn button found) */
    private boolean dialogUp() { Vision.Result r = Monitor.last; return (r != null && r.screen == Vision.Screen.RESPAWN_DIALOG) || blueTap(false) != null; }

    /** Keyboard respawn: Esc opens the menu, then Respawn and its confirmation, by key where Roblox takes it and by a
     *  tap on the button found on screen where it doesn't (phones and tablets alike since Roblox's 2026 menu). */
    private boolean respawnKeys() {
        // Continue from whatever is already open: pressing Esc on an open menu would close it again.
        Vision.Screen now = Monitor.last == null ? null : Monitor.last.screen;
        if (now != Vision.Screen.RESPAWN_DIALOG && !dialogUp()) {
            if (now != Vision.Screen.MENU) {
                in.key(Keys.ESC, 60);
                if (waitFor(r -> r.screen == Vision.Screen.MENU, 3000) == null && blueTap(true) == null) return false;
            }
            sleep(400);
            // Roblox reopens the menu on the last tab used (Settings, after setting Camera Mode): Respawn is on People
            Vision.Result m = Monitor.last;
            if (m != null && m.screen == Vision.Screen.MENU && !m.menuPeople && T().peopleX >= 0) {
                Log.add("respawn: menu opened on another tab, going to People");
                in.tap(T().peopleX, T().peopleY); sleep(700);
            }
            boolean dlg = false;
            if (!p.respawnByClick) {   // learned per device: R is no shortcut in Roblox's newer menu (cost ~1.5 s every respawn)
                in.key(Keys.R, 60);
                // 2 s, not 1.2: a slow frame after R must not teach "R doesn't work" on a device where it does (the Tab S9 FE
                // learned it wrongly, then clicked an empty spot in its menu on every respawn, 2026-11-27 13:13)
                dlg = waitFor(r -> r.screen == Vision.Screen.RESPAWN_DIALOG, 2000) != null || dialogUp();
                if (!dlg) { p.respawnByClick = true; App.save(in); Log.add("respawn: R isn't a Respawn shortcut in this menu - clicking Respawn directly from now on"); }
            } else Log.add("respawn: clicking Respawn directly (learned on this device)");
            if (!dlg) {   // R is no shortcut in Roblox's newer menu: click its Respawn button
                float[] b = blueTap(true);
                // The "usual spot" is only safe on the menu we measured (Leave | Respawn | Resume with the blue Resume
                // where we expect it). Roblox's older menu is Reset | Leave | Resume: there the middle is Leave, and
                // the Leave dialog looks like the respawn one, so Enter then left the game (Discord: "it leaves the game").
                Vision.Result mm = Monitor.last;
                if (b == null && !(mm != null && mm.screen == Vision.Screen.MENU && mm.menuPeople)) {
                    if (p.respawnByClick) { p.respawnByClick = false; App.save(in); }   // this menu may take R after all: try it next time
                    Log.add("respawn: R gave no dialog and Respawn wasn't found on this menu - not clicking blind (could be Leave)");
                    int[] sp = Monitor.shotPx;   // for the next report: what sits where Resume's blue should be
                    if (sp != null) { int c = Vision.at(sp, Monitor.shotW, Monitor.shotH, 1540 / 2340.0, 450 / 1080.0, 0, 0), c2 = Vision.at(sp, Monitor.shotW, Monitor.shotH, 0.5, 450 / 1080.0, 0, 0);
                        Log.add(String.format(Locale.US, "respawn: Resume spot %d,%d,%d · middle %d,%d,%d on %dx%d", Vision.r(c), Vision.g(c), Vision.b(c), Vision.r(c2), Vision.g(c2), Vision.b(c2), Monitor.shotW, Monitor.shotH)); }
                    in.key(Keys.ESC, 60); sleep(800); return false;
                }
                Log.add("respawn: R gave no dialog, clicking Respawn in the menu" + (b != null ? " (found next to Resume)" : " (usual spot)"));
                in.tap(b != null ? b[0] : T().respawnX, b != null ? b[1] : T().respawnY);
                long t0 = SystemClock.uptimeMillis();
                while (!(dlg = dialogUp()) && SystemClock.uptimeMillis() - t0 < 3000) sleep(200);
                if (!dlg && p.respawnByClick) {
                    // the learned click did nothing here: forget it and try R right away, the menu is still open
                    p.respawnByClick = false; App.save(in);
                    Log.add("respawn: clicking Respawn opened nothing - trying R (and using R from now on)");
                    in.key(Keys.R, 60);
                    dlg = waitFor(r -> r.screen == Vision.Screen.RESPAWN_DIALOG, 2000) != null || dialogUp();
                }
            }
            if (!dlg) { in.key(Keys.ESC, 60); sleep(800); return false; }
        }
        sleep(300);
        if (!p.confirmByClick) {   // learned per device: Enter doesn't confirm this dialog (cost ~0.9 s every respawn)
            in.key(Keys.ENTER, 60);
            sleep(900);
            if (dialogUp()) { p.confirmByClick = true; App.save(in); Log.add("respawn: Enter doesn't confirm here - clicking the dialog's Respawn directly from now on"); }
        }
        if (dialogUp()) {   // Enter didn't confirm: click the dialog's blue Respawn
            float[] b = blueTap(false);
            Log.add("respawn: Enter didn't confirm, clicking the dialog's Respawn" + (b != null ? " (found)" : " (usual spot)"));
            in.tap(b != null ? b[0] : T().confirmX, b != null ? b[1] : T().confirmY);
            if (p.confirmByClick) {   // the learned click must work too, or Enter comes back
                sleep(1200);
                if (dialogUp()) { p.confirmByClick = false; App.save(in); Log.add("respawn: clicking the dialog's Respawn did nothing - pressing Enter (and from now on)"); in.key(Keys.ENTER, 60); sleep(900); }
            }
        }
        if (waitFor(this::sure, 8000) == null) return false;
        sleep(2500);
        return true;
    }

    private int respawnFails;
    private void respawn() {
        resetBagWatch();
        if (p.keyboard()) {
            for (int attempt = 0; attempt < 3; attempt++) if (respawnKeys()) { respawnFails = 0; return; }
            // Is the key sender still there? It dies with Shizuku / Wireless debugging (Discord 2026-11-26: "can't reach
            // the keyboard (Esc)", stops after 16 s). Restart it through Shizuku and try once more before giving up.
            if (!Keys.ping()) {
                boolean sh = ShizukuKeys.ready();
                Log.add("respawn: the key sender isn't answering" + (sh ? ", restarting it through Shizuku: " + ShizukuKeys.start(in) : " and Shizuku isn't running"));
                if (sh && Keys.connect(in) && respawnKeys()) { respawnFails = 0; return; }
                if (!sh) { String m = "Shizuku stopped (it stops when Wireless debugging turns off), so the keyboard is gone. Open Shizuku, start it, then Silly Macro Home → step 2 and press Start."; stop(m); checkpoint(); }
            }
            // keys not reaching Roblox looks like this too ("won't move, keeps trying to respawn"): stop with the fix
            // instead of looping forever (overnight turns pauses into retries)
            String fix = "Couldn't respawn: Roblox didn't react to the keyboard (Esc). Check Shizuku is running and press Home step 2, "
                    + "then close Roblox completely and open Bee Swarm again before pressing Start.";
            if (++respawnFails >= 3) { stop(fix); checkpoint(); }   // checkpoint() ends the run (Stopped)
            pause(fix); checkpoint(); throw new Recover("respawn failed");
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            in.tap(T().menuX, T().menuY);
            if (waitFor(r -> r.screen == Vision.Screen.MENU && r.screenConf >= p.minConfidence, 3000) == null) { sleep(800); continue; }
            sleep(700);   // let the menu finish sliding in: an early tap falls through to a hive cell and opens a bee window
            // Roblox reopens the menu on the last tab; Respawn only sits at this spot on the People tab
            // (on Settings that spot is the Graphics Quality slider), so switch tabs and confirm first.
            if (waitFor(r -> r.menuPeople, 800) == null) {
                if (T().peopleX < 0) { sleep(800); continue; }    // tablet dropdown has no People tab
                in.tap(T().peopleX, T().peopleY);
                if (waitFor(r -> r.menuPeople, 2500) == null) { in.tap(T().menuX, T().menuY); sleep(800); continue; }
                sleep(400);
            }
            in.tap(T().respawnX, T().respawnY);
            if (waitFor(r -> r.screen == Vision.Screen.RESPAWN_DIALOG && r.screenConf >= p.minConfidence, 3000) == null) {
                in.tap(T().menuX, T().menuY); sleep(800); continue;   // close menu, retry
            }
            sleep(500);
            in.tap(T().confirmX, T().confirmY);
            if (waitFor(this::sure, 8000) == null) continue;
            sleep(2500);                                                   // character respawn
            return;
        }
        pause("Could not open the Roblox menu to respawn (3 tries)");
        checkpoint();
        throw new Recover("respawn failed");
    }

    private void verifyHive() {
        if (p.keyboard()) {   // the camera alignment that follows finds the hive or resets; the banner can take 20+ s
            if (waitFor(this::sure, 8000) == null) throw new Recover("game screen not readable after respawn");
            nav = "Respawned"; return;
        }
        Vision.Result r = waitFor(x -> promptKnown(x) && x.prompt != Vision.Prompt.NONE && x.prompt != Vision.Prompt.TAP_CLAIM, 20000);   // live: banner took ~17 s after a respawn
        if (r != null) { nav = "At own hive (hive prompt visible, " + Math.round(r.promptConf * 100) + "%)"; Log.add("hive: verified " + r.prompt); return; }
        if (p.hiveSlot == 3) {   // no hive owned yet: respawn put us at spawn, which faces pad 3 (measured)
            nav = "No hive owned → claiming slot 3 from spawn";
            run(Moves.spawnToHive3(p.moveSpeed), "spawn→hive");
            r = waitFor(x -> promptKnown(x) && (x.prompt == Vision.Prompt.TAP_CLAIM || x.prompt == Vision.Prompt.TAP_BLUE), 3000);
            if (r != null) {
                prompt(); sleep(1500);
                Log.add("hive: tapped Claim Hive on slot 3 — respawning at the new hive");
                respawn();
                r = waitFor(x -> promptKnown(x) && x.prompt != Vision.Prompt.NONE, 10000);
                if (r != null) { nav = "At own hive (just claimed slot 3)"; Log.add("hive: verified after claim " + r.prompt); return; }
            }
        }
        if (!p.keyboard()) { pause("Not at your hive after respawn — hive prompt not visible. Check the hive slot in the app."); checkpoint(); }
        throw new Recover("hive not verified");
    }

    private int[] fieldFrames() {
        int pine = 0, other = 0;
        long since = SystemClock.uptimeMillis();
        for (int i = 0; i < 6; i++) {
            Vision.Result fr = Monitor.fresh(since, 1500);
            if (fr == null) break;
            since = Monitor.lastTime;
            NavGuard.View v = Monitor.view;
            FieldMap.Read fm = Monitor.fieldRead;
            if (fr.field == Vision.Field.OTHER_FIELD || (fm != null && fm.wrongField)) other++;
            else if (fr.field == Vision.Field.PINE_TREE || (v != null && v.best() >= NavGuard.IN && v.red < NavGuard.RED)) pine++;
        }
        return new int[]{pine, other};
    }

    private void convert() {
        if (noHudNow && (p.noHudForced || waitFor(x -> bagKnown(x) && promptKnown(x), 2000) == null)) { convertTimed(); return; }
        Vision.Result r = waitFor(x -> bagKnown(x) && promptKnown(x), 4000);
        // Discord (Meiks, 1.0.19): "if I convert it pauses". The two pauses below stopped the whole run until Resume; a
        // popup over the counters or a slow prompt is enough. Now: convert by E + waiting (the no-HUD way) instead.
        if (r == null) { Log.add("convert: bag/prompt not readable at the hive, converting the no-HUD way"); convertTimed(true, true); return; }
        // the bag bar rounds a big bag down to 0%; the game's own "Make Honey" prompt means there is pollen to convert
        if (r.pollen < 1 && r.prompt != Vision.Prompt.TAP_RED && r.prompt != Vision.Prompt.TAP_BLUE) { Log.add("convert: backpack empty, nothing to convert"); return; }
        // "To Make Honey, Collect Pollen From Flower Fields" = the game says the bag is empty (field conversions -
        // Token Link, Diamond Drain, the balloon - often leave it at 0%): we're on our pad and there's nothing to do
        if (r.prompt == Vision.Prompt.BANNER_BLUE) { Log.add("convert: the game says the bag is empty (pollen was converted in the field)"); return; }
        double startPct = r.pollen;
        resetBagWatch();
        if (r.prompt != Vision.Prompt.TAP_BLUE && r.prompt != Vision.Prompt.TAP_RED) {   // slid off the pad: find it again first
            Log.add("convert: no 'Make Honey' prompt (" + r.prompt + "), finding the pad again");
            natroFindHive();
            Vision.Result again = waitFor(x -> promptKnown(x), 2000);
            if (again != null) r = again;
        }
        if (r.prompt == Vision.Prompt.TAP_BLUE) prompt();
        Vision.Result started = waitFor(x -> promptKnown(x) && x.prompt == Vision.Prompt.TAP_RED, 5000);
        if (started == null) {   // E missed or the prompt was slow: once more, then the no-HUD way (never a pause)
            Vision.Result now = Monitor.last;
            if (now != null && promptKnown(now) && now.prompt == Vision.Prompt.TAP_BLUE) { Log.add("convert: honey making didn't start, pressing E again"); prompt(); }
            started = waitFor(x -> promptKnown(x) && x.prompt == Vision.Prompt.TAP_RED, 5000);
            if (started == null) { Log.add("convert: no 'Stop Making Honey' seen, converting the no-HUD way"); convertTimed(true, false); return; }
        }
        stats.conversions++;
        ownsHive = true;   // only our own hive converts
        Log.add(String.format(Locale.US, "convert: started at %.0f%%", startPct));
        long honeyBefore = Monitor.honey;
        hook("convert", "🍯 Converting", String.format(Locale.US, "Backpack %.0f%% at hive slot %d", startPct, p.hiveSlot), Webhook.CYAN, true);
        long t0 = SystemClock.uptimeMillis();
        int doneFrames = 0;
        int need = p.keyboard() ? 4 : 2;
        double lowPct = startPct; long lowAt = t0;
        while (doneFrames < need) {
            // Big bags convert for longer than the time limit: carry on while the bag is still going down (Discord
            // 2026-11-26: "always pauses/stops after convert"); stop when it hasn't dropped for 60 s or after 20 min.
            long nowC = SystemClock.uptimeMillis();
            if (p.keyboard() && nowC - t0 > p.convertTimeoutSec * 1000L && (nowC - lowAt > 60_000 || nowC - t0 > 1_200_000)) { Log.add(String.format(Locale.US, "convert: time limit reached (bag not dropping for %d s), moving on", (nowC - lowAt) / 1000)); break; }
            if (SystemClock.uptimeMillis() - t0 > p.convertTimeoutSec * 1000L) { pause("Conversion not finished after " + p.convertTimeoutSec + " s"); checkpoint(); t0 = SystemClock.uptimeMillis(); }
            Vision.Result x = waitFor(this::bagKnown, 3000);
            watchScreen();
            if (x == null) continue;
            step = String.format(Locale.US, "Converting… backpack %.0f%%", x.pollen);
            if (x.pollen < lowPct - 0.4) { lowPct = x.pollen; lowAt = SystemClock.uptimeMillis(); }
            doneFrames = x.pollen <= 0.5 && (p.keyboard() || (x.prompt != Vision.Prompt.TAP_RED && x.promptConf >= p.minConfidence)) ? doneFrames + 1 : 0;
        }
        stats.backpackPctCollected += startPct;
        Log.add("convert: complete in " + Stats.fmt(SystemClock.uptimeMillis() - t0));
        long honeyAfter = Monitor.honey;
        hook("convert", "✅ Converted", "Done in " + Stats.fmt(SystemClock.uptimeMillis() - t0)
                + (honeyAfter > 0 ? "\nHoney: " + Stats.big(honeyAfter) + (honeyBefore > 0 && honeyAfter > honeyBefore ? " (+" + Stats.big(honeyAfter - honeyBefore) + " this trip)" : "") : "")
                + (stats.honeyStart > 0 && honeyAfter > stats.honeyStart ? "\nThis session: +" + Stats.big(honeyAfter - stats.honeyStart) : "")
                + (stats.honeyRate().isEmpty() ? "" : "\nRate: " + stats.honeyRate().replace("🍯 ", "")), Webhook.GREEN, true);
        if (balloonDue()) convertBalloon();
        long hv = Monitor.honey; stats.honey(hv);
        stats.trip(String.format(Locale.US, "converted %.0f%% bag in %s · honey %s", startPct, Stats.fmt(SystemClock.uptimeMillis() - t0), Stats.big(hv)));
    }

    private long lastBalloon = -1_000_000_000L;
    private boolean tripConverted;
    /** After a reset that didn't come right after our own convert (first trip, recovery, rejoin): we stand at our
     *  hive with an empty bag. Press E: "Stop Making Honey" with nothing in the bag = the hive balloon is converting. */
    private void balloonAfterReset() {
        Vision.Result r = waitFor(this::promptKnown, 3000);
        if (r == null || !ownHive(r) || r.prompt != Vision.Prompt.TAP_BLUE || !bagKnown(r) || r.pollen >= 1) return;
        phase("Converting", "convert");
        Log.add("balloon: checking the hive balloon after the reset");
        prompt();
        Vision.Result c = waitFor(x -> promptKnown(x) && x.prompt == Vision.Prompt.TAP_RED, 4000);
        if (c == null) { Log.add("balloon: nothing converting (no balloon)"); return; }
        convertBalloon();
    }

    private boolean balloonDue() {
        if (p.balloonMode.equals("Always")) return true;
        return p.balloonMode.equals("Every") && SystemClock.elapsedRealtime() - lastBalloon > p.balloonMins * 60_000L;
    }

    /** Natro nm_convert "empty balloon": with the backpack empty, a hive balloon keeps the game converting
     *  ("Stop Making Honey" stays up). Wait for it to finish, up to 10 min; stop early if honey stops rising. */
    private void convertBalloon() {
        Vision.Result r = waitFor(this::promptKnown, 3000);
        lastBalloon = SystemClock.elapsedRealtime();
        if (r == null || r.prompt != Vision.Prompt.TAP_RED) { Log.add("balloon: no hive balloon converting"); return; }
        Log.add("balloon: hive balloon found, converting it");
        long t0 = SystemClock.uptimeMillis(), rise = t0, h = Monitor.honey;
        int ended = 0;
        while (SystemClock.uptimeMillis() - t0 < 600_000) {
            Vision.Result x = waitFor(this::promptKnown, 2000);
            watchScreen();
            long now = SystemClock.uptimeMillis();
            if (Monitor.honey > h) { h = Monitor.honey; rise = now; }
            step = "Converting hive balloon (" + (now - t0) / 1000 + " s)";
            if (h > 0 && now - t0 > 60_000 && now - rise > 30_000) { Log.add("balloon: honey stopped rising, moving on"); break; }
            ended = x != null && x.prompt != Vision.Prompt.TAP_RED ? ended + 1 : 0;
            if (ended >= 3) break;
            if (x != null) sleep(1000);
        }
        lastBalloon = SystemClock.elapsedRealtime();
        stats.balloons++;
        Log.add("balloon: done in " + Stats.fmt(SystemClock.uptimeMillis() - t0));
        hook("convert", "🎈 Hive balloon converted", "In " + Stats.fmt(SystemClock.uptimeMillis() - t0) + (Monitor.honey > 0 ? "\nHoney: " + Stats.big(Monitor.honey) : ""), Webhook.GREEN, true);
    }

    /** No-HUD conversion: E on the pad, then stand there for the set time (nothing reads the bag). Bee Swarm stops
     *  making honey by itself when the bag is empty, so waiting longer only costs time. */
    private void convertTimed() { convertTimed(false, true); }
    /** fallback = called from the normal conversion (counters readable): don't stop because they're readable. */
    private void convertTimed(boolean fallback, boolean press) {   // press = E first (not when E was just pressed: it would stop honey making)
        resetBagWatch();
        if (press) prompt();
        stats.conversions++;
        Log.add("convert: no-HUD, pressed E and converting for " + p.noHudConvertSec + " s (longer while 'Stop Making Honey' shows)");
        hook("convert", "🍯 Converting (no-HUD)", "Hive slot " + p.hiveSlot + " · " + p.noHudConvertSec + " s", Webhook.CYAN, true);
        // The timer alone cut big bags short: the next trip's reset walked off the pad mid-conversion (Discord: "it
        // resets after it starts converting"). Where the prompt can be read (no-HUD switched on, counters fine), wait
        // while "Stop Making Honey" shows and finish when "Make Honey" / the empty-bag banner is back; the timer
        // remains for screens where nothing can be read.
        long t0 = SystemClock.uptimeMillis(); boolean sawRed = false, pressedAgain = false; int doneFrames = 0;
        while (true) {
            long el = SystemClock.uptimeMillis() - t0;
            Vision.Result r = Monitor.last;
            boolean fresh = r != null && SystemClock.uptimeMillis() - Monitor.lastTime < 1500 && promptKnown(r);
            if (fresh && r.prompt == Vision.Prompt.TAP_RED) { sawRed = true; doneFrames = 0; }
            else if (fresh && sawRed && (r.prompt == Vision.Prompt.TAP_BLUE || r.prompt == Vision.Prompt.BANNER_BLUE)) doneFrames++;
            else if (fresh && !sawRed && !pressedAgain && el > 5000 && r.prompt == Vision.Prompt.TAP_BLUE) { pressedAgain = true; Log.add("convert: no-HUD, honey making didn't start, pressing E again"); prompt(); }
            if (sawRed && doneFrames >= 3) { Log.add("convert: no-HUD, done in " + Stats.fmt(el) + " ('Make Honey' is back)"); break; }
            boolean stillMaking = sawRed && doneFrames == 0;
            if (el >= p.noHudConvertSec * 1000L && !stillMaking) break;
            if (el >= p.convertTimeoutSec * 1000L) { Log.add("convert: no-HUD, time limit reached while still making honey, moving on"); break; }
            step = stillMaking && el >= p.noHudConvertSec * 1000L ? "Converting (no-HUD) · still making honey, waiting"
                 : "Converting (no-HUD) · " + Math.max(0, p.noHudConvertSec - el / 1000) + " s left";
            watchScreen(); sleep(1000);
            if (!fallback && !noHudNow && !p.noHudForced) { Log.add("convert: counters readable again, checking the bag"); break; }
        }
        if (balloonDue()) convertBalloon();
    }

    /** The chosen farming pattern: Skillet, or a Natro Macro pattern read from assets/patterns (falls back to Skillet). */
    private boolean natroPattern;   // the last farmPattern() is a Natro pattern (not Skillet or the Skillet fallback)
    /** The pattern really running, for the panel (it said "Skillet" during every pattern: Discord "using CornerXSnake but it still uses Skillet"). */
    private String patName() { return aiTokens ? Patterns.AI : natroPattern ? pat() : "Skillet"; }
    /** The pattern this trip: the AI's pick (AiBrain) when pattern learning is on, otherwise the one set in the app. */
    private volatile String patOverride;
    private String pat() { String o = patOverride; return o != null ? o : p.pattern; }

    // ------------------------------------------------------------------ AI pattern learning (AiBrain)
    private List<String> aiCandidates = new java.util.ArrayList<>();
    private String aiPickPattern() {
        patOverride = null;
        if (!p.aiPatternLearn || (Profile.AI_GATHERING && p.pattern.equals(Patterns.AI))) return null;
        List<String> avail = new java.util.ArrayList<>(); avail.add("Skillet");
        try { for (String f : in.getAssets().list("patterns")) if (f.endsWith(".ahk")) avail.add(f.substring(0, f.length() - 4)); } catch (Exception ignored) { }
        aiCandidates = AiBrain.shortlist(p.aiPatterns, avail);
        AiBrain b = AiBrain.get(in.getFilesDir());
        String pick = b.pickPattern(p.field, aiCandidates, p.aiExplore);
        if (pick == null) { Log.add("ai: pattern learning is on but the shortlist has no known pattern (" + p.aiPatterns + ")"); return null; }
        patOverride = pick;
        decide("Farming", "AI picked " + pick + " for this trip: " + b.lastWhy + ".", "shortlist " + aiCandidates, "farm " + Routes.name(p.field) + " with " + pick, 0.8);
        Log.add("ai: pattern " + pick + " for " + p.field + " (" + b.lastWhy + ")");
        return pick;
    }
    private void aiScore(String pick, double startPct, long t0) {
        Vision.Result r = Monitor.last;
        double end = r != null && bagKnown(r) ? r.pollen : -1;
        AiBrain b = AiBrain.get(in.getFilesDir());
        float rw = b.reportTrip(p.field, pick, startPct, end, SystemClock.uptimeMillis() - t0);
        if (Float.isNaN(rw)) Log.add("ai: trip not scored (bag unreadable, under a minute, or the bag % fell)");
        else Log.add(String.format(Locale.US, "ai: %s scored %.2f%% bag/min on %s%s", pick, rw, p.field, b.summary(p.field, aiCandidates)));
    }

    /** "AI Tokens" pattern: token collection is always on, wider reach, several tokens per step (Patterns.AI). */
    private boolean aiTokens;
    private List<Moves.Step> farmPattern() {
        natroPattern = false; aiTokens = Profile.AI_GATHERING && pat().equals(Patterns.AI);
        if (!pat().equals("Skillet")) {
            // AI Tokens: walk all over the field with that field's own Natro pattern (corner patterns become Snake:
            // no corner line-up), chasing tokens as they pop up
            String[] fd = Routes.DEFAULTS[Routes.index(p.field)];
            String file = aiTokens ? (fd[0].startsWith("Corner") ? "Snake" : fd[0]) : pat();
            try (java.io.InputStream is = in.getAssets().open("patterns/" + file + ".ahk")) {
                String src = new String(readAll(is), java.nio.charset.StandardCharsets.UTF_8);
                List<Moves.Step> st = Patterns.steps(src, Patterns.size(aiTokens ? fd[1] : p.patternSize), aiTokens ? Integer.parseInt(fd[2]) : p.patternWidth, false, p.patternInvertFB, p.patternInvertLR, p.moveSpeed);
                if (aiTokens) { Log.add("farm: AI Tokens: " + file + " " + fd[1] + " over " + Routes.name(p.field) + " (" + st.size() + " steps), collecting tokens after every step"); nav = Routes.name(p.field) + " · " + Patterns.AI; natroPattern = true; return st; }
                Log.add("farm: pattern " + pat() + " " + p.patternSize + " ×" + p.patternWidth + " (" + st.size() + " steps)");
                nav = Routes.name(p.field) + " · " + pat();
                natroPattern = true;
                return st;
            } catch (Exception e) { Log.add("farm: pattern " + pat() + " unreadable (" + e.getMessage() + "), using Skillet"); }
        }
        return Moves.skillet(Profile.DW_FDC, Profile.HW_FDC, Profile.CR_FDC, Profile.DW_ALIGN, Profile.HW_ALIGN);
    }
    private static byte[] readAll(java.io.InputStream is) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] b = new byte[4096];
        for (int n; (n = is.read(b)) > 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }

    /** A Natro walking route from assets/paths (walk branch), for this hive slot and speed. */
    /** E at the Red Cannon, until its "Fire" prompt goes away (= launched); 3 tries, else walk from now on. */
    /** Steps with their first `ms` of waiting/holding removed (already spent), keeping each step's keys. */
    static List<Moves.Step> minusMs(List<Moves.Step> steps, long ms) {
        List<Moves.Step> o = new java.util.ArrayList<>();
        for (Moves.Step s : steps) {
            if (ms > 0 && (s.type == 'H' || s.type == 'P') && s.count > 0) {
                long cut = Math.min(ms, s.count); ms -= cut;
                if (s.count - cut >= 10) o.add(new Moves.Step(s.type, s.keys, s.tiles, (int) (s.count - cut), s.label));
                continue;
            }
            o.add(s);
        }
        return o;
    }

    /** Cannon routes: the glide missed once this run (walk from then on); this trip went by cannon. */
    private boolean cannonFailed, cannonTrip, cannonHomeFailed;
    /** Of 6 fresh frames, how many show red flowers under the player. */
    private int redFrames() {
        int n = 0; long since = SystemClock.uptimeMillis();
        for (int i = 0; i < 6; i++) { Vision.Result r = Monitor.fresh(since, 800); if (r == null) break; since = Monitor.lastTime; if (r.field == Vision.Field.OTHER_FIELD) n++; }
        return n;
    }
    private String routeSource(String file) {
        try (java.io.InputStream is = in.getAssets().open("paths/" + file + ".ahk")) { return new String(readAll(is), java.nio.charset.StandardCharsets.UTF_8); }
        catch (Exception e) { throw new Recover("route " + file + " unreadable: " + e.getMessage()); }
    }
    private List<Moves.Step> route(String file) {
        try (java.io.InputStream is = in.getAssets().open("paths/" + file + ".ahk")) {
            return Routes.steps(new String(readAll(is), java.nio.charset.StandardCharsets.UTF_8), p.hiveSlot, p.moveSpeed);
        } catch (Exception e) { throw new Recover("route " + file + " unreadable: " + e.getMessage()); }
    }

    /** Farm walks are corrected for Haste (set per pattern in farm(), off for every other walk). */
    private boolean hasteFix;
    private void farm() {
        String aiPick = aiPickPattern();
        Vision.Result rs = Monitor.last;
        double aiStart = rs != null && bagKnown(rs) ? rs.pollen : -1; long aiT0 = SystemClock.uptimeMillis();
        try { farmTrip(); if (aiPick != null) aiScore(aiPick, aiStart, aiT0); }
        finally { patOverride = null; }
    }
    private void farmTrip() {
        List<Moves.Step> sk = farmPattern();
        hasteFix = natroPattern ? p.hastePatterns : p.hasteAdjustSkillet;
        corner = natroPattern && !aiTokens && cornerPlanned() ? cornerPlan(sk) : null;
        if (corner == null && cornerWanted()) {   // corner mode was planned but can't run: place the sprinkler the normal way (before the camera turn, like Natro)
            if (p.fieldRotate != 0) in.rotate(-p.fieldRotate);
            placeSprinkler();
            if (p.fieldRotate != 0) in.rotate(p.fieldRotate);
        }
        // Pine Tree's corner is under the leaves: look up under them like Skillet does (RotUp 4), or the screen is all leaves
        int tilt = corner != null && p.field.equals("pinetree") ? 4 : 0;
        if (tilt != 0) { in.tilt(tilt); Log.add("corner: camera tilted up " + tilt + " to see under the tree"); }
        try { farmLoop(sk); } finally { hasteFix = false; corner = null; anchorRef = null; if (tilt != 0) in.tilt(-tilt); }
    }
    /** Corner mode will be used this trip: corner sprinkler spot and a Natro pattern (Skillet lines up by itself). */
    private boolean cornerWanted() {
        if (!cornerPlanned() || pat().equals("Skillet")) return false;
        try (java.io.InputStream is = in.getAssets().open("patterns/" + pat() + ".ahk")) { return true; } catch (Exception e) { return false; }
    }
    /** The hedges keep us in: corner mode, or Skillet at a corner spot (it walks into them on purpose). No edge steering then. */
    private boolean wallBound() { return corner != null || (!natroPattern && cornerSpot()); }

    // ---- drift by sight: loop closure against the view where farming started (VisualAnchor)
    private VisualAnchor anchorRef; private int anchorMiss;
    /** The view now as an anchor (median of 3 frames when steady, else one fresh frame), or null. */
    private VisualAnchor view(boolean steady) {
        Remap.Out ro = Monitor.remap;
        int[] px;
        if (steady) px = frames3();
        else { Vision.Result f = Monitor.fresh(SystemClock.uptimeMillis(), 900); ro = Monitor.remap; px = f == null || ro == null ? null : ro.px.clone(); }
        if (px == null || ro == null || px.length != ro.w * ro.h) return null;
        return new VisualAnchor(px, ro.w, ro.h, p.playerX, p.playerY);
    }
    private void setAnchor() {
        anchorRef = null; anchorMiss = 0;
        if (!p.visualAnchor) return;
        VisualAnchor a = view(true);
        if (a == null || !a.usable()) { Log.add("anchor: view too plain to remember" + (a == null ? " (no frames)" : String.format(Locale.US, " (texture %.1f)", a.texture))); return; }
        anchorRef = a;
        Log.add(String.format(Locale.US, "anchor: remembered the view where farming starts (texture %.1f)", a.texture));
    }
    /** After a loop: how far has the scene slid from the remembered view? Walk back until it lines up again, re-measuring
     *  after every short press; stop if it gets worse twice (never trust a wrong direction) or the match is lost.
     *  Returns false when the view no longer matches (the caller falls back to the sprinkler check). */
    private int anchorSignX = 1, anchorSignY = 1; private boolean anchorSignKnown;
    /** A slide reading worth acting on: a clear match, clearly better than "no slide", and not at the edge of the
     *  search (live under the trees: false locks sat exactly at the edge, 44%, and walked the character out). */
    private boolean trustSlide(double[] s, int h, double maxFrac) {
        double edge = 0.9 * maxFrac * h;
        return s[2] >= 0.6 && s[2] - s[3] >= 0.08 && Math.abs(s[0]) < edge && Math.abs(s[1]) < edge;
    }
    private boolean anchorCorrect() {
        VisualAnchor now = view(true);
        if (now == null) return false;
        final double max = 0.25;
        double[] s = anchorRef.shiftTo(now, max);
        int h = now.h; double tol = 0.035;
        double off0 = Math.hypot(s[0], s[1]) / h;
        if (off0 <= tol && s[2] >= 0.6) { anchorMiss = 0; prevResult = String.format(Locale.US, "on the start spot (view %.1f%% off, match %.2f)", off0 * 100, s[2]); return true; }
        if (!trustSlide(s, h, max)) {
            if (++anchorMiss >= 3) { Log.add(String.format(Locale.US, "anchor: no trustworthy match for 3 loops (%.2f vs %.2f still), remembering this spot instead", s[2], s[3])); setAnchor(); }
            else Log.add(String.format(Locale.US, "anchor: no trustworthy match this loop (%.2f, still %.2f, slide %+.0f/%+.0f)", s[2], s[3], s[0], s[1]));
            return false;
        }
        anchorMiss = 0;
        double off = off0;
        String was = phase; phase = "Correcting drift";
        decide("Correcting drift", "The view has slid since the start of farming: walking back to where the pattern started.",
                String.format(Locale.US, "scene moved %+.0f / %+.0f px (match %.2f)", s[0], s[1], s[2]), "resume the pattern", s[2]);
        double first = off, last = off; long walked = 0; boolean flipped = false; String end = "";
        while (walked < 2500) {
            checkpoint();
            EnumSet<Moves.Key> ks = EnumSet.noneOf(Moves.Key.class);
            // the scene slid right = we went left: walk right; slid down = we went forward: walk back
            // (sign learned live: if the first press makes it worse, the camera sees it the other way round)
            double sx = s[0] * anchorSignX, sy = s[1] * anchorSignY;
            if (Math.abs(sx) > 0.4 * Math.abs(sy)) ks.add(sx > 0 ? Moves.Key.D : Moves.Key.A);
            if (Math.abs(sy) > 0.4 * Math.abs(sx)) ks.add(sy > 0 ? Moves.Key.S : Moves.Key.W);
            long press = off > 0.12 ? 200 : 130;
            if (!in.hold(ks, press)) break;
            walked += press; sleep(90);
            VisualAnchor v = view(false);
            if (v == null) { end = " (no frame)"; break; }
            double[] n = anchorRef.shiftTo(v, max);
            if (!trustSlide(n, h, max) && Math.hypot(n[0], n[1]) / h > tol) { end = String.format(Locale.US, " (match lost %.2f)", n[2]); break; }
            double o = Math.hypot(n[0], n[1]) / h;
            if (o > last + 0.004) {   // worse
                if (!anchorSignKnown && !flipped) {
                    flipped = true; anchorSignX = -anchorSignX; anchorSignY = -anchorSignY;
                    Log.add("anchor: the first press went the wrong way, flipping direction");
                } else { end = " (getting further away, stopped)"; s = n; off = o; break; }
            } else if (o < last - 0.004) anchorSignKnown = true;   // it worked: this direction is right from now on
            s = n; off = o; last = o;
            if (off <= tol * 0.6) break;
        }
        stats.corrections++;
        phase = was; Monitor.fieldTrack.clear();
        prevResult = String.format(Locale.US, "drift by sight: %.1f%% → %.1f%% of the screen in %d ms%s", first * 100, off * 100, walked, end);
        Log.add("drift: " + prevResult);
        return true;
    }


    // ---- corner mode: a Natro pattern lined up in the sprinkler's corner every loop (like Skillet's wall alignment)
    /** {towards-corner key left/right, towards-corner key forward/back, tiles out from the side wall, tiles out from the end wall} */
    private Object[] corner;
    private boolean cornerPlanned() {
        String l = p.sprinklerLoc;
        return false;   // corner line-up removed (2026-11-27): patterns run from where the sprinkler walk ends, no wall walks
    }
    /** The sprinkler spot is a corner (Skillet walks into the hedges there on purpose: no edge steering). */
    private boolean cornerSpot() {
        String l = p.sprinklerLoc;
        return p.keyboard() && (l.contains("Upper") || l.contains("Lower")) && (l.contains("Left") || l.contains("Right"));
    }
    /** The corner in the pattern's view (after the field camera turns) and how far out the pattern has to start to fit. */
    private Object[] cornerPlan(List<Moves.Step> sk) {
        if (Math.floorMod(p.fieldRotate, 2) != 0) { Log.add("corner: field camera turned by 45°, corner mode off"); return null; }
        double[] e = Patterns.extent(sk);
        if (e == null) { Log.add("corner: pattern turns by 45°, corner mode off"); return null; }
        int cx = p.sprinklerLoc.contains("Left") ? -1 : 1, cy = p.sprinklerLoc.contains("Upper") ? 1 : -1;
        for (int q = Math.floorMod(p.fieldRotate / 2, 4); q > 0; q--) { int t = cx; cx = -cy; cy = t; }   // camera turned right: the field's forward is now on the screen's left
        // start far enough from each wall that the pattern's furthest reach towards it stays 1 tile short of it
        double outX = 1 + (cx < 0 ? -e[0] : e[1]), outY = 1 + (cy > 0 ? e[3] : -e[2]);
        Log.add(String.format(Locale.US, "corner: %s in view %s%s, pattern reach %.1f×%.1f tiles, starting %.1f / %.1f tiles out",
                p.sprinklerLoc, cy > 0 ? "W" : "S", cx < 0 ? "A" : "D", e[1] - e[0], e[3] - e[2], outX, outY));
        return new Object[]{cx < 0 ? Moves.Key.A : Moves.Key.D, cy > 0 ? Moves.Key.W : Moves.Key.S, outX, outY};
    }
    /** Walk into both walls of the corner (until the world stops moving), then step out to the pattern's start. */
    private void cornerAlign(boolean first) {
        Moves.Key kx = (Moves.Key) corner[0], ky = (Moves.Key) corner[1];
        String was = phase; phase = "Lining up in the corner";
        long[] a = wallWalk(ky), b = wallWalk(kx);
        if (first || a[0] != WALL || b[0] != WALL) Log.add("corner: " + ky + " " + wallWhy(a) + " / " + kx + " " + wallWhy(b));
        stepOut(ky, a, (double) corner[3]);
        stepOut(kx, b, (double) corner[2]);
        checkpoint();
        phase = was; Monitor.fieldTrack.clear();
        if (first) { placeSprinkler(false, new Moves.Key[]{Moves.flip(ky), Moves.flip(kx)}); Monitor.fieldTrack.clear(); }   // the sprinkler sits where the pattern starts
    }
    /** wallWalk results: {how, ms walked}. */
    static final long NOT_REACHED = 0, WALL = 1, EDGE = 2, LEFT_FIELD = 3;
    private static String wallWhy(long[] w) {
        return (w[0] == WALL ? "wall" : w[0] == EDGE ? "field edge (no hedge)" : w[0] == LEFT_FIELD ? "LEFT THE FIELD, stepped back in" : "nothing within the field's length") + " at " + w[1] + " ms";
    }
    /** How far a wall can be along this key, in tiles: the whole field along that axis (Natro's field size) + 2.
     *  The camera may be turned a quarter (fieldRotate), then the view's W/S runs along the field's width. */
    private double fieldSpan(Moves.Key k) {
        double[] t = Routes.sprinklerTiles(p.field, 10);   // field entry (middle) to its edge: {forward/back, left/right}
        boolean viewFB = k == Moves.Key.W || k == Moves.Key.S;
        boolean quarter = Math.floorMod(p.fieldRotate / 2, 4) % 2 == 1;
        return 2 * (viewFB != quarter ? t[0] : t[1]) + 2;
    }
    /** Hold one key until the character stands still against a wall. Where that side has no hedge, it stops at the
     *  field's edge (field map) or as soon as it is outside the field, and steps back in. It never walks further than
     *  the field is long: it used to hold for 30 tiles, left the field on an open side and lined up on some other
     *  wall outside it ("Lining up in the corner" -> walks into a wall not even in the field). Never jumps: a jump at
     *  the hedge is what climbed it. Returns {NOT_REACHED/WALL/EDGE/LEFT_FIELD, ms walked}. */
    private long[] wallWalk(Moves.Key k) {
        final long t0 = SystemClock.uptimeMillis(); final long[] still = {0}, outSince = {0}, leftAt = {t0}; final long[] why = {NOT_REACHED};
        // the pollen counter was rising just before (so "stopped rising" means something here; a full bag never rises)
        final boolean pollenLive = t0 - Monitor.pollenChanged < 1500;
        // the field map reads blue/white fields; under Pine Tree's leaves the shade reads as an edge, so no edge stop there
        final boolean map = fieldOn(), edges = map && !p.field.equals("pinetree");
        double span = fieldSpan(k);
        // + the time the stillness check needs to see the wall: it skips the first 0.7 s, motion is measured every 0.8 s,
        // then 0.45 s of stillness. Without it the walk ended against Pepper's wall before the check could fire
        // (recorded 2026-11-26 22:49: camera pressed into the pepper, logged "nothing within the field's length").
        long capMs = Moves.tileMs(span, p.moveSpeed) + 1600;
        in.holdUntil(MacroService.set(new Moves.Key[]{k}), capMs, () -> {
            long now = SystemClock.uptimeMillis();
            if (now - t0 < 700) return false;
            FieldMap.Read r = Monitor.fieldRead;
            if (map && r != null) {
                if (r.state == FieldMap.State.OUTSIDE || r.wrongField) { if (outSince[0] == 0) outSince[0] = now; if (now - outSince[0] > 600) { why[0] = LEFT_FIELD; return true; } }
                else outSince[0] = 0;
                if (edges && r.state == FieldMap.State.INSIDE) {
                    int edge = k == Moves.Key.W ? r.up : k == Moves.Key.S ? r.down : k == Moves.Key.A ? r.left : r.right;
                    if (edge <= p.fieldMargin) { why[0] = EDGE; return true; }
                }
            }
            // Any field (red ones too, where there is no field map): pollen stops coming in once we step off the flowers.
            // Recorded on Pepper: its S side has gaps between the giant peppers and the walk went out onto the grass.
            if (pollenLive && now - t0 > 1200 && now - Monitor.pollenChanged > 1100) { leftAt[0] = Monitor.pollenChanged; why[0] = LEFT_FIELD; return true; }
            if (now - Monitor.motionTime > 1500) return false;
            if (Monitor.motion >= STILL) { still[0] = 0; return false; }
            if (still[0] == 0) still[0] = now;
            if (now - still[0] > 450) { why[0] = WALL; return true; }
            return false;
        });
        long ms = SystemClock.uptimeMillis() - t0;
        // time ran out while already standing still (fresh motion reading under STILL): that is the wall
        if (why[0] == NOT_REACHED && SystemClock.uptimeMillis() - Monitor.motionTime < 1500 && Monitor.motion < STILL) why[0] = WALL;
        checkpoint();
        if (why[0] == LEFT_FIELD) {   // back over the edge we just crossed: as long as we walked since leaving, plus a bit
            long back = Math.max(Moves.tileMs(1.5, p.moveSpeed), Math.min(3000, SystemClock.uptimeMillis() - leftAt[0] + 400));
            walkHold(new Moves.Step('H', new Moves.Key[]{Moves.flip(k)}, 1.0, (int) back, null));
            Monitor.fieldTrack.clear();
        }
        return new long[]{why[0], ms};
    }
    /** From the wall (or edge) step out to the pattern's start. If neither was found within the field's length the
     *  character is probably past the field: walk back half that length instead of stepping out from out there. */
    private void stepOut(Moves.Key towards, long[] w, double tiles) {
        if (w[0] == NOT_REACHED) {
            Log.add("corner: no wall or edge towards " + towards + " within the field's length, walking back to the middle");
            walkHold(new Moves.Step('H', new Moves.Key[]{Moves.flip(towards)}, 1.0, (int) (w[1] / 2), null));
            return;
        }
        double back = w[0] == LEFT_FIELD ? Math.max(0, tiles - 1.5) : tiles;   // already stepped 1.5 tiles back in
        if (back > 0.05) walkHold(new Moves.Step('H', new Moves.Key[]{Moves.flip(towards)}, 1.0, (int) Moves.tileMs(back, p.moveSpeed), null));
    }
    private void farmLoop(List<Moves.Step> sk) {
        if (recoverAt > 0) { interfere("recovery: " + recoverWhy, SystemClock.uptimeMillis() - recoverAt); recoverAt = 0; }
        Vision.Result r0 = waitFor(this::bagKnown, 4000);
        // After a cannon trip, any field: the Pollen counter must start rising once the tool swings (white/yellow fields
        // have no colour check, and a failed launch farmed by the hives at 0 pollen, S23 2026-11-25)
        if (cannonTrip) {
            long t0 = SystemClock.uptimeMillis();
            while (SystemClock.uptimeMillis() - t0 < 8000 && Monitor.pollenChanged <= t0) { checkpoint(); sleep(300); }
            if (Monitor.pollenChanged <= t0) {
                cannonFailed = true; Log.add("cannon: no pollen coming in after the glide: not in " + Routes.name(p.field) + ", walking from now on (this run)");
                throw new Recover("no pollen after the cannon glide");
            }
            Log.add("cannon: destination verified (pollen coming in on " + Routes.name(p.field) + ") - cannon route complete");
        }
        if (r0 == null && !noHudNow) { pause("Backpack unreadable on arrival"); checkpoint(); throw new Recover("unreadable"); }
        // Make sure we landed in PINE TREE (blue/white flowers), not a neighbouring field, before farming.
        int[] seen = Routes.blueField(p.field) ? fieldFrames() : new int[]{6, 0};   // other fields: no colour check (the 60 s no-pollen reset still applies)
        // at the field's edge a hedge can block the view: look for the flowers before giving up
        if (p.navGuard && p.keyboard() && seen[0] < 3 && seen[1] <= seen[0] && seekPine(8000, "field check")) seen = fieldFrames();
        int pine = seen[0], other = seen[1];
        Log.add("field check: pine=" + pine + " other=" + other + " of 6 frames");
        // Under Pine Tree's leaves no flowers show at all (pine=0 other=0). The field was confirmed on arrival and Bee
        // Swarm accepted the sprinkler (it refuses outside a field), so that is trusted; another field's flowers are not.
        long nowMs = SystemClock.uptimeMillis();
        if (p.field.equals("pinetree") && Monitor.msgOtherSince > 0 && nowMs - Monitor.msgOther < 3000)
            throw new Recover("the game's messages name another field, not Pine Tree Forest");
        boolean hidden = pine < 3 && other == 0 && arrivalOk && sprinklerPlaced;
        if (hidden) Log.add("field check: flowers hidden here (under the leaves); trusting the arrival check and the placed sprinkler");
        else if (pine < 3 || other > pine) throw new Recover(other > pine ? "landed in another field (red flowers), not " + Routes.name(p.field) : "not standing in " + Routes.name(p.field));
        nav = Routes.name(p.field) + (Routes.blueField(p.field) ? " (flowers confirmed " + pine + "/6)" : "");
        double startPct = r0 == null ? 0 : r0.pollen;
        long t0 = SystemClock.uptimeMillis();
        if (Monitor.honey > 0) stats.honey(Monitor.honey);
        lastRise = t0; outsideSince = 0; farmStart = t0; lastPct = -1; patYaw = 0; haveLastIn = false; Monitor.fieldTrack.clear(); wrongSince = 0; wrongSeen = 0;
        boolean extendNoted = false; int alignedOuts = fieldOuts;
        for (int loop = 1; ; loop++) {
            // Corner mode: line up on loop 1, then every cornerEvery loops, or sooner when pollen stopped rising for 15 s
            // or we left the field since the last line-up. Every loop cost ~5 s of a 10 s loop (recorded, Pepper XS).
            if (corner != null) {
                long noPollen = SystemClock.uptimeMillis() - Math.max(lastRise, Monitor.pollenChanged);
                String due = loop == 1 ? "start" : (loop - 1) % Math.max(1, p.cornerEvery) == 0 ? "every " + p.cornerEvery + " loops"
                        : noPollen > 20_000 ? "no pollen for " + noPollen / 1000 + " s" : fieldOuts != alignedOuts ? "left the field" : null;
                if (due != null) { Log.add("corner: lining up (loop " + loop + ", " + due + ")"); cornerAlign(loop == 1); alignedOuts = fieldOuts; }
            }
            // Drift by sight only where the pattern really closes: Skillet and corner mode line up on the hedges every
            // loop, so they end where the walls put them, not where they began (live: the anchor fought Skillet, 30%→44%)
            if (loop == 1 && corner == null) { if (!sprinklerPlaced) Log.add("farm: no sprinkler placed this trip"); if (aiTokens) Log.add("anchor: off for AI Tokens - every token walk is walked back"); else if (!wallBound()) setAnchor(); else Log.add("anchor: off here - the hedges line this pattern up every loop"); }
            for (int i = 0; i < sk.size(); i++) {
                checkpoint();
                Moves.Step s = sk.get(i);
                step = patName() + " loop " + loop + " · " + (i + 1) + "/" + sk.size() + ": " + s;
                decide("Farming", patName() + " step " + (i + 1) + "/" + sk.size(), 1);
                if (stepBlocked(s)) { fieldControl(); continue; }
                exec(s);
                timedReport();
                Vision.Result r = watchScreen();
                guardBag(r);
                rate(r);
                checkLost();
                if (s.type == 'W' && !(r != null && bagKnown(r) && r.pollen >= p.backpackThreshold)) {
                    if (aiTokens) { for (int k = 0; k < 4 && maybeCollect(); k++) { } }   // AI Tokens: token to token, up to 4 per step
                    else maybeCollect();
                }
                boolean stall = stalledFull();
                if (stall || (r != null && bagKnown(r) && r.pollen >= p.backpackThreshold)) {
                    double pct = r != null && bagKnown(r) && r.pollen >= p.backpackThreshold ? r.pollen : lastPct;
                    if (stall) Log.add(String.format(Locale.US, "farm: no pollen for 30 s at %.0f%%: the bag is full", lastPct));
                    in.emergencyRelease(); in.arm();
                    stats.fill(pct);
                    Log.add(String.format(Locale.US, "farm: backpack %.0f%% ≥ %d%% after %s", pct, p.backpackThreshold, Stats.fmt(SystemClock.uptimeMillis() - t0)));
                    hook("field", "🎒 Backpack full", String.format(Locale.US, "%.0f%% after %s in %s", pct, Stats.fmt(SystemClock.uptimeMillis() - t0), Routes.name(p.field)), Webhook.GOLD, true);
                    if (i < sk.size() - 1) unwindCamera(sk, i);
                    return;
                }
                if (s.type == 'W') fieldControl();
            }
            stats.loops++;
            if (Monitor.honey > 0) stats.honey(Monitor.honey);
            if (stats.loops % 5 == 0) Stats.saveCurrent(in, stats);
            // corner mode re-lines up on the walls every loop instead; otherwise loop closure by sight, then the sprinkler
            if (corner == null && !(anchorRef != null && anchorCorrect())) correctDrift();
            if (loop == 2) {   // 1 bar pixel ≈ 0.24%; a big bag can need ~2 loops to show any rise
                Vision.Result r = waitFor(this::bagKnown, 3000);
                if (p.keyboard()) { /* the bag % can fall when capacity grows: the field guard watches this instead */ }
                else if (r == null || r.pollen - startPct < 0.2) throw new Recover("pollen did not rise during two pattern loops — not in a field");
                if (r != null) nav = String.format(Locale.US, "Pine Tree Forest (pollen %.1f%% → %.1f%%)", startPct, r.pollen);
            }
            long inField = SystemClock.uptimeMillis() - t0;
            if (touring() && inField > p.tourMinutes * 60_000L) { Log.add("tour: " + p.tourMinutes + " min farmed on " + Routes.name(p.field) + ", heading home"); return; }
            if (inField > p.fieldMinutes * 60_000L) {
                // A big bag never reaches the threshold in fieldMinutes: every trip then ended on the timer and paid ~80 s
                // of travel for a few % (recorded: 115M bag, +26k/s). Stay while the bag is under half full, up to
                // fieldMaxMinutes; the timer still ends the trip after that, and a full bag always does.
                Vision.Result rb = Monitor.last;
                double bag = rb != null && bagKnown(rb) ? rb.pollen : -1;
                if (p.fieldExtend && bag >= 0 && bag < 50 && inField < p.fieldMaxMinutes * 60_000L) {
                    if (!extendNoted) {
                        extendNoted = true;
                        Log.add(String.format(Locale.US, "farm: bag only %.0f%% after %d min, staying (up to %d min): the trip home costs more than it brings", bag, p.fieldMinutes, p.fieldMaxMinutes));
                        decide("Farming", "Bag far from full at the field time limit: farming on instead of walking home for a few %.", String.format(Locale.US, "bag %.0f%%", bag), "convert at " + p.backpackThreshold + "% or after " + p.fieldMaxMinutes + " min", 0.9);
                    }
                } else { Log.add("farm: field time limit " + (extendNoted ? p.fieldMaxMinutes : p.fieldMinutes) + " min"); return; }
            }
            if (mondoDue()) { Log.add("farm: Mondo Chick time, heading home early"); return; }
        }
    }

    // ------------------------------------------------------------------ AI decisions (visible in the panel)
    volatile String decision = "—", why = "", evidence = "", nextAction = "", prevDecision = "—", prevResult = "";
    volatile double decisionConf;
    /** What the AI is doing, a short reason, the visual evidence it used, what comes next. (No hidden reasoning.) */
    private void decide(String what, String because, String ev, String next, double conf) {
        if (!what.equals(decision)) prevDecision = decision;
        decision = what; why = because; evidence = ev; nextAction = next; decisionConf = conf;
    }
    private void decide(String what, String because, double conf) { decide(what, because, "", "", conf); }

    /** Pollen gained per minute, split by the buffs active at the time (compares boost states), and buff reactions. */
    private double lastPct = -1; private long lastPctT; private String lastBuffKey = "";
    private void rate(Vision.Result r) {
        StringBuilder k = new StringBuilder();
        for (Buffs.Effect b : Monitor.activeBuffs()) k.append(k.length() == 0 ? "" : "+").append(b.name);
        String key = k.length() == 0 ? "no buffs" : k.toString();
        if (!key.equals(lastBuffKey)) {
            boolean haste = key.contains("Haste"), hadHaste = lastBuffKey.contains("Haste");
            if (haste != hadHaste) decide("Farming", haste ? "Detected Haste. Player movement is faster than baseline. " + (hasteFix ? "Pattern walks are covered by distance at the live speed." : "Haste correction is off: pattern timing unchanged.")
                    : "Haste ended. Back to base movement timing.", "buff row: " + key, "continue " + patName(), 1);
            else if (key.contains("Bear Morph") && !lastBuffKey.contains("Bear Morph")) decide("Farming", "Bear Morph detected. Added it to the active boost tracker.", "buff row: " + key, "continue " + patName(), 1);
            lastBuffKey = key;
        }
        if (r == null || !bagKnown(r)) return;
        long now = SystemClock.uptimeMillis();
        if (lastPct >= 0 && r.pollen >= lastPct && now - lastPctT < 10_000) stats.rate(key, r.pollen - lastPct, now - lastPctT);
        if (r.pollen >= p.backpackThreshold - 5 && lastPct < p.backpackThreshold - 5)
            decide("Farming", "Backpack approaching threshold. Preparing return-to-hive sequence.", String.format(Locale.US, "bag %.0f%% (threshold %d%%)", r.pollen, p.backpackThreshold), "return to hive at threshold", r.pollenConf);
        lastPct = r.pollen; lastPctT = now;
    }

    /** Where the character stands on screen (shift lock keeps it there). */
    private int[] anchor() { Vision.Result r = Monitor.last; int w = r == null ? 2340 : r.w, h = r == null ? 1080 : r.h; return new int[]{Math.round(p.playerX * w), Math.round(p.playerY * h), h}; }

    static int prioOf(Profile p, Detector.Det d) { return Detector.priority(p, d.cat, d.label); }
    /** Per-name collection results of this run (adaptive target choice, Profile.adaptiveTokens). */
    final Detector.Outcomes outcomes = new Detector.Outcomes();
    /** Tokens (track ids) walked toward and not reached in the walk budget: not chased again (they float out of reach). */
    private final java.util.Set<Integer> gaveUp = new java.util.HashSet<>();

    /** Best worthwhile token: CONFIRMED name (≥3 of 4 frames), not renamed, confident, visible now, in range;
     *  priority (red hive: flame / marks / red boosts by name) weighted by how often that token was really collected
     *  this run, then distance. Returns {track, number of candidates}. */
    private Object[] target() {
        int[] a = anchor(); long now = SystemClock.uptimeMillis();
        Detector.Tracker.Track best = null; double bs = -Double.MAX_VALUE; int n = 0;
        java.util.Set<String> buffs = new java.util.HashSet<>(); for (Buffs.Effect b : Monitor.activeBuffs()) buffs.add(b.name);
        double range = (aiTokens ? Math.max(p.collectRange, 0.45f) : p.collectRange) * a[2];
        java.util.List<Detector.Tracker.Track> cand = new java.util.ArrayList<>(); java.util.List<Integer> prs = new java.util.ArrayList<>();
        for (Detector.Tracker.Track t : Monitor.tracker.snapshot()) {
            Detector.Det d = t.d; int pr = Detector.priority(p, d.cat, d.label, buffs);
            if (d.buff || pr <= 0 || t.confirmed() == null || t.renamed || now - t.last > 300 || d.conf < p.boxMinConf || gaveUp.contains(t.id)) continue;
            if (Math.hypot(d.cx() - a[0], d.cy() - a[1]) > range) continue;
            cand.add(t); prs.add(pr);
        }
        n = cand.size();
        for (int i = 0; i < n; i++) {
            Detector.Det d = cand.get(i).d; int near = 0;
            for (Detector.Tracker.Track o : cand) if (o != cand.get(i) && Math.hypot(o.d.cx() - d.cx(), o.d.cy() - d.cy()) < 0.08 * a[2]) near++;
            double s = Detector.score(prs.get(i), p.adaptiveTokens ? outcomes.weight(cand.get(i).confirmed()) : 1, Math.hypot(d.cx() - a[0], d.cy() - a[1]), range, near);
            if (s > bs) { bs = s; best = cand.get(i); }
        }
        return new Object[]{best, n};
    }

    /** Collect one token if worth it: steer toward it in short D-pad presses (re-aimed every frame), then walk the
     *  same presses back reversed so Skillet resumes where it left off. Outcome: collected (vanished at the player
     *  after we reached it), still visible, disappeared (away from the player), unverified. Only "collected" counts. */
    /** @return true if a token was chased (whatever the outcome), false if there was nothing worth it. */
    private boolean maybeCollect() {
        if (!Profile.AI_GATHERING || (!p.collectTokens && !aiTokens)) return false;   // AI token gathering held back (Profile)
        Object[] tg = target();
        Detector.Tracker.Track t = (Detector.Tracker.Track) tg[0];
        if (t == null) return false;
        String name = t.confirmed(); int id = t.id; double conf = t.d.conf;
        int[] a = anchor();
        int dist = (int) Math.hypot(t.d.cx() - a[0], t.d.cy() - a[1]);
        decide("Collecting token", ((int) tg[1] > 1 ? tg[1] + " nearby tokens detected. Prioritizing the reachable high-value token." : "Reachable token in range."),
                String.format(Locale.US, "%s %.2f, track #%d, %d px away, priority %d, success weight %.2f", name, conf, id, dist, prioOf(p, t.d), outcomes.weight(name)), "walk at most " + p.maxCollectMs + " ms, then return to route", conf);
        phase = "Collecting " + name;
        long t0 = SystemClock.uptimeMillis(), walked = 0;
        java.util.List<Object[]> path = new java.util.ArrayList<>();
        boolean reached = false, gone = false;
        long budget = aiTokens ? Math.max(p.maxCollectMs, 2500) : p.maxCollectMs;
        while (walked < budget) {
            checkpoint();
            Detector.Tracker.Track cur = null;
            for (Detector.Tracker.Track x : Monitor.tracker.snapshot()) if (x.id == id) cur = x;
            if (cur == null) { gone = true; break; }
            double dx = cur.d.cx() - a[0], dy = cur.d.cy() - a[1];
            if (Math.hypot(dx, dy) < 0.06 * a[2]) { reached = true; sleep(250); continue; }
            EnumSet<Moves.Key> ks = EnumSet.noneOf(Moves.Key.class);
            if (Math.abs(dx) > 0.4 * Math.abs(dy)) ks.add(dx > 0 ? Moves.Key.D : Moves.Key.A);
            if (Math.abs(dy) > 0.4 * Math.abs(dx)) ks.add(dy > 0 ? Moves.Key.S : Moves.Key.W);
            if (!in.hold(ks, 150)) break;
            path.add(new Object[]{ks, 150L}); walked += 150;
            sleep(60);
        }
        Detector.Tracker.Ended end = null;
        synchronized (Monitor.tracker) { for (Detector.Tracker.Ended e : Monitor.tracker.history) if (e.id == id) { end = e; break; } }
        String outcome;
        if (!gone) outcome = "still visible";
        else if (end == null) outcome = "unverified";
        else if (end.how.equals("vanished at the player")) outcome = reached ? "collected" : "unverified (vanished near the player before we reached it)";
        else outcome = "disappeared (away from the player: despawned or unknown)";
        if (end != null && end.renamed) outcome += ", recognition changed during tracking";
        decide("Returning to route", "Token " + outcome + ". Returning to farming route.", "walked " + walked + " ms in " + path.size() + " presses", "reverse " + path.size() + " presses, resume " + patName(), 1);
        for (int i = path.size() - 1; i >= 0; i--) {
            checkpoint();
            @SuppressWarnings("unchecked") EnumSet<Moves.Key> ks = (EnumSet<Moves.Key>) path.get(i)[0];
            EnumSet<Moves.Key> back = EnumSet.noneOf(Moves.Key.class);
            for (Moves.Key k : ks) back.add(Moves.flip(k));
            in.hold(back, (Long) path.get(i)[1]);
        }
        long ms = SystemClock.uptimeMillis() - t0;
        stats.token(name, outcome.equals("collected"), ms);
        interfere("token chase: " + (outcome.equals("collected") ? "collected" : "not collected"), ms);
        if (!outcome.startsWith("unverified")) outcomes.add(name, outcome.equals("collected"));   // unverified teaches nothing
        if (outcome.startsWith("still visible")) gaveUp.add(id);   // out of reach: don't pick this one again
        prevResult = name + ": " + outcome + " (" + ms + " ms)";
        Log.add("token: " + prevResult + String.format(Locale.US, " conf %.2f", conf));
        phase = "Farming";
        return true;
    }

    /** End of a Skillet loop (camera back to its start angle): if your labelled landmark (sprinkler, placed at the
     *  pattern's start) is off-centre by more than the tolerance, walk toward it, re-checking every frame. No landmark
     *  visible = position unknown, so nothing is moved (logged). */
    private void correctDrift() {
        if (sprinkler != null) { sprinklerDrift(); return; }
        if (!p.driftCorrect) return;
        int[] a = anchor();
        Detector.Tracker.Track lm = null;
        for (int tries = 0; tries < 4 && lm == null; tries++) {
            for (Detector.Tracker.Track t : Monitor.tracker.snapshot())
                if (t.d.cat == Detector.Cat.LANDMARK && !t.d.buff && t.confirmed() != null && t.d.conf >= p.boxMinConf && SystemClock.uptimeMillis() - t.last < 400) lm = t;
            if (lm == null) sleep(150);
        }
        if (lm == null) { decide("Farming", "Position unknown, so no correction (safer than guessing).", "no confirmed landmark visible", "continue " + patName(), 0); Log.add("drift: landmark not visible, no correction"); return; }
        double off = Math.hypot(lm.d.cx() - a[0], lm.d.cy() - a[1]) / a[2];
        if (off <= p.driftTolerance) { prevResult = String.format(Locale.US, "on route (landmark %.0f%% off)", off * 100); return; }
        decide("Correcting drift", "Movement deviation detected. Pausing pattern for position correction.", String.format(Locale.US, "%s %.0f%% of screen off-centre", lm.d.label, off * 100), "walk toward it, then resume " + patName(), lm.d.conf);
        phase = "Correcting drift";
        long walked = 0; int id = lm.id;
        while (walked < p.maxCorrectMs) {
            checkpoint();
            Detector.Tracker.Track cur = null;
            for (Detector.Tracker.Track x : Monitor.tracker.snapshot()) if (x.id == id) cur = x;
            if (cur == null) break;                                     // lost it: stop, don't guess
            double dx = cur.d.cx() - a[0], dy = cur.d.cy() - a[1];
            if (Math.hypot(dx, dy) / a[2] <= p.driftTolerance * 0.5) break;
            EnumSet<Moves.Key> ks = EnumSet.noneOf(Moves.Key.class);
            if (Math.abs(dx) > 0.4 * Math.abs(dy)) ks.add(dx > 0 ? Moves.Key.D : Moves.Key.A);
            if (Math.abs(dy) > 0.4 * Math.abs(dx)) ks.add(dy > 0 ? Moves.Key.S : Moves.Key.W);
            if (!in.hold(ks, 150)) break;
            walked += 150; sleep(60);
        }
        stats.corrections++; interfere("correction: drift (landmark)", walked);
        prevResult = "drift correction: walked " + walked + " ms";
        Log.add("drift: " + String.format(Locale.US, "%.0f%%", off * 100) + " off → " + prevResult);
        phase = "Farming";
    }

    /** The sprinkler over 3 fresh frames (bees fly over it): the median spot when seen in at least 2, else null. */
    private double[] sprinklerSteady() {
        List<double[]> seen = new java.util.ArrayList<>();
        long since = SystemClock.uptimeMillis();
        for (int i = 0; i < 3; i++) {
            if (Monitor.fresh(since, 800) == null) break;
            since = Monitor.lastTime;
            double[] s = sprinklerNow(); if (s != null) seen.add(s);
        }
        if (seen.size() < 2) return null;
        seen.sort((x, y) -> Double.compare(x[0], y[0])); double mx = seen.get(seen.size() / 2)[0];
        seen.sort((x, y) -> Double.compare(x[1], y[1])); double my = seen.get(seen.size() / 2)[1];
        return new double[]{mx, my};
    }

    /** Natro nm_fieldDriftCompensation with the learned sprinkler: if it is off-centre, walk toward it until it is
     *  back under the character (re-found every step; out of sight = stop, don't guess). Up to 5 s. */
    private void sprinklerDrift() {
        int[] a = anchor();
        double[] s = sprinklerSteady();
        if (s == null) { prevResult = "sprinkler not in view (likely under the character)"; return; }
        double off = Math.hypot(s[0] - a[0], s[1] - a[1]) / a[2];
        if (off <= p.driftTolerance) { prevResult = String.format(Locale.US, "near the sprinkler (%.0f%% off)", off * 100); return; }
        phase = "Correcting drift";
        long walked = 0;
        while (walked < 5000 && s != null) {
            checkpoint();
            double dx = s[0] - a[0], dy = s[1] - a[1];
            if (Math.hypot(dx, dy) / a[2] <= p.driftTolerance * 0.5) break;
            EnumSet<Moves.Key> ks = EnumSet.noneOf(Moves.Key.class);
            if (Math.abs(dx) > 0.4 * Math.abs(dy)) ks.add(dx > 0 ? Moves.Key.D : Moves.Key.A);
            if (Math.abs(dy) > 0.4 * Math.abs(dx)) ks.add(dy > 0 ? Moves.Key.S : Moves.Key.W);
            if (!in.hold(ks, 180)) break;
            walked += 180; sleep(80);
            s = sprinklerNow();
        }
        stats.corrections++; interfere("correction: drift (sprinkler)", walked);
        prevResult = String.format(Locale.US, "sprinkler drift: %.0f%% off, walked %d ms back", off * 100, walked);
        Log.add("drift: " + prevResult);
        phase = "Farming";
    }

    /** The pattern's camera moves net to zero over a full loop; if we leave mid-loop, undo the partial rotation. */
    private void unwindCamera(List<Moves.Step> sk, int last) {
        int yaw = 0, pitch = 0;
        for (int i = 0; i <= last; i++) { if (sk.get(i).type == 'R') yaw += sk.get(i).count; if (sk.get(i).type == 'T') pitch += sk.get(i).count; }
        if (yaw != 0) in.rotate(-yaw);
        if (pitch != 0) in.tilt(-pitch);
    }

    String detail() {
        return "Preset: " + Profile.PRESET + "\nNav: " + nav + "\nStep: " + step + (reason.isEmpty() ? "" : "\nNote: " + reason)
                + String.format(Locale.US, "\nAI THINKING / DECISIONS\n  Action: %s (%.2f)\n  Why: %s%s%s\n  Previous: %s%s", decision, decisionConf, why,
                        evidence.isEmpty() ? "" : "\n  Evidence: " + evidence, nextAction.isEmpty() ? "" : "\n  Next: " + nextAction, prevDecision, prevResult.isEmpty() ? "" : " · " + prevResult)
                + "\n" + stats.summary();
    }
}
