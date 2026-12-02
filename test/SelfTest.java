import com.iipxp.beemacro.HidKeys;
import com.iipxp.beemacro.Report;
import com.iipxp.beemacro.VisualAnchor;
import com.iipxp.beemacro.FieldMessages;
import com.iipxp.beemacro.Buffs;
import com.iipxp.beemacro.Catalog;
import com.iipxp.beemacro.Detector;
import com.iipxp.beemacro.StackOcr;
import com.iipxp.beemacro.FieldMap;
import com.iipxp.beemacro.Moves;
import com.iipxp.beemacro.Patterns;
import com.iipxp.beemacro.NavGuard;
import com.iipxp.beemacro.Profile;
import com.iipxp.beemacro.Remap;
import com.iipxp.beemacro.Vision;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Desktop tests: vision on real S23 screenshots, Skillet port vs the original .ahk, profile round-trip. */
public class SelfTest {
    static int fails = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "PASS  " : "FAIL  ") + what); if (!ok) fails++; }
    /** Net {right, forward} of a walk's held keys (diagonals split evenly between the two axes). */
    static double[] net(java.util.List<Moves.Step> steps) {
        double x = 0, y = 0;
        for (Moves.Step s : steps) {
            if (s.keys == null || s.keys.length == 0) continue;
            double share = s.count / Math.sqrt(s.keys.length);
            for (Moves.Key k : s.keys) { if (k == Moves.Key.D) x += share; if (k == Moves.Key.A) x -= share; if (k == Moves.Key.W) y += share; if (k == Moves.Key.S) y -= share; }
        }
        return new double[]{x, y};
    }

    static Vision.Result see(String f) throws Exception {
        BufferedImage im = ImageIO.read(new File("test/fixtures/" + f));
        int w = im.getWidth(), h = im.getHeight();
        Vision.Result r = Vision.analyze(im.getRGB(0, 0, w, h, null, 0, w), w, h);
        System.out.println("      " + f + ": " + r.summary());
        return r;
    }

    public static void main(String[] a) throws Exception {
        // ---- Vision on real screenshots
        Vision.Result s3 = see("s3.png"), s4 = see("s4.png"), s5 = see("s5.png"), s6 = see("s6.png"),
                s7 = see("s7.png"), m1 = see("m1.png"), m2 = see("m2.png"), r1 = see("r1.png");
        check(s3.screen == Vision.Screen.GAME && Math.abs(s3.pollen - 38.9) < 2.5 && s3.pollenConf > 0.8, "backpack 38.9% (39,046,220/100,347,000) at spawn");
        check(s3.prompt == Vision.Prompt.NONE, "no prompt at spawn");
        check(s4.prompt == Vision.Prompt.TAP_CLAIM && s4.promptConf > 0.8, "'Tap Claim Hive' recognized as an unowned hive (text position)");
        check(s5.prompt == Vision.Prompt.TAP_BLUE && s5.promptConf > 0.8, "'Tap Make Honey' prompt");
        check(s6.prompt == Vision.Prompt.TAP_RED && s6.promptConf > 0.8, "'Tap Stop Making Honey' = converting");
        check(Math.abs(s6.pollen - 26.6) < 2.5 && s6.pollenConf > 0.8, "backpack 26.6% mid-conversion");
        check(s7.prompt == Vision.Prompt.BANNER_BLUE && s7.pollen < 1 && s7.pollenConf > 0.8, "conversion complete: banner + 0%");
        check(r1.prompt == Vision.Prompt.BANNER_BLUE, "after respawn: at own hive (banner)");
        check(see("menu_with_panel.png").screen == Vision.Screen.MENU, "Roblox menu recognized with the floating panel docked");
        Vision.Result st = see("menu_settings_tab.png");
        check(st.screen == Vision.Screen.MENU && !st.menuPeople, "menu open on the Settings tab recognized (and known not to be People)");
        check(m1.menuPeople, "menu People tab (Respawn button) recognized");
        check(m1.screen == Vision.Screen.MENU && m1.screenConf > 0.8, "Roblox menu open");
        check(m2.screen == Vision.Screen.RESPAWN_DIALOG && m2.screenConf > 0.8, "respawn confirm dialog");
        Vision.Result bw = see("hud_bright_wall.png");
        check(bw.screen == Vision.Screen.GAME && bw.pollen < 1 && bw.pollenConf > 0.8, "HUD read over bright hive wall (translucent pills)");
        check(see("roblox_settings.png").screen != Vision.Screen.GAME, "Roblox settings page is not gameplay");
        check(see("hud_with_panel.png").screen != Vision.Screen.GAME, "expanded panel covering HUD is not trusted as gameplay");
        check(see("shiftlock_off.png").shiftLock == 0, "shift lock OFF recognized (gray ring)");
        check(see("shiftlock_on.png").shiftLock == 1, "shift lock ON recognized (blue ring)");
        check(see("shiftlock_off_hive.png").shiftLock == 0, "shift lock OFF recognized over the yellow hive floor (translucent ring; live failure 2026-11-17)");
        check(see("field_pinetree.png").field == Vision.Field.PINE_TREE && see("field_pinetree2.png").field == Vision.Field.PINE_TREE, "Pine Tree Forest recognized (blue+white flowers, no red)");
        check(see("field_other.png").field == Vision.Field.OTHER_FIELD, "wrong field (red+blue flowers) recognized as not Pine Tree");
        check(see("r1.png").field == Vision.Field.UNKNOWN, "hive area is not a field");
        check(see("cannon_prompt.png").prompt == Vision.Prompt.TAP_CANNON, "'Tap Fire the Red Cannon' recognized (text width) and not mistaken for Make Honey");
        Vision.Result ds = see("dark_scene_cannon.png");
        check(ds.screen == Vision.Screen.GAME && ds.prompt == Vision.Prompt.TAP_CANNON, "dark game scene is gameplay, not the Roblox menu (live false alarm fixed)");
        check(s5.prompt == Vision.Prompt.TAP_BLUE, "Make Honey stays Make Honey (not cannon)");
        int hOn = 0, hOff = 0;
        for (String f : new String[]{"hasteon1.png", "hasteon2.png"}) if (see(f).haste) hOn++;
        for (String f : new String[]{"hasteoff1.png", "hasteoff2.png", "hasteoff3.png", "hasteoff4.png", "s3.png", "r1.png"}) if (!see(f).haste) hOff++;
        check(hOn == 2 && hOff == 6, "Haste buff: found in 2/2 frames that have it, absent in " + hOff + "/6 that don't (scenery + other icons)");
        String stacks = see("hasteon1.png").hasteStacks + "," + see("hasteon2.png").hasteStacks + "," + see("haste_x4.png").hasteStacks + ","
                + see("haste_x5.png").hasteStacks + "," + see("haste_x7.png").hasteStacks + "," + see("hasteoff1.png").hasteStacks + "," + see("haste_sliding.png").hasteStacks;
        check(stacks.equals("1,1,4,5,7,0,-1"), "Haste stack count read from the icon: no text = x1, x4, x5, x7, none = 0, buff bar mid-slide = unreadable (-1)  [" + stacks + "]");
        Vision.Result dc = see("disconnected.png");
        check(dc.screen != Vision.Screen.GAME, "Disconnected/kicked dialog is not treated as gameplay");
        int[] black = new int[2340 * 1080];
        check(Vision.analyze(black, 2340, 1080).screen == Vision.Screen.DARK, "black/loading frame");
        int[] portrait = new int[1080 * 2340];
        check(Vision.analyze(portrait, 1080, 2340).screen == Vision.Screen.UNKNOWN, "portrait (not in game) = UNKNOWN");

        // ---- Skillet port vs original source, step by step
        String src = new String(Files.readAllBytes(new File("test/fixtures/Skillet.ahk").toPath()), "UTF-8");
        List<String> want = new ArrayList<>();
        double dw = 0.2, hw = 0.3, cr = 0.3, dwa = 1.5;
        Matcher m = Pattern.compile("dy_Walk\\(([^,]+),\\s*(\\w+)(?:,\\s*(\\w+))?\\)|nm_cameraRotation\\(\"(\\w+)\", (\\d)\\)|\\{\" Rot(Up|Down) \" (\\d)\\}").matcher(src);
        while (m.find()) {
            if (m.group(1) != null) {
                String e = m.group(1).replace("dwFDC", "" + dw).replace("hwFDC", "" + hw).replace("crFDC", "" + cr)
                        .replace("dwAlign", "" + dwa).replace("hwAlign", "1.5");
                if (e.equals("t")) continue; // the dy_Walk definition line
                double t = 0; for (String part : e.split("\\+")) t += Double.parseDouble(part.trim());
                String k = key(m.group(2)) + (m.group(3) != null ? "+" + key(m.group(3)) : "");
                want.add(k + " " + Math.round(t * 1000) / 1000.0 + "t");
            } else if (m.group(4) != null) want.add("Rot" + (m.group(4).equals("left") ? "Left " : "Right ") + m.group(5));
            else want.add("Rot" + m.group(6) + " " + m.group(7));
        }
        List<String> got = new ArrayList<>();
        for (Moves.Step s : Moves.skillet(Profile.DW_FDC, Profile.HW_FDC, Profile.CR_FDC, Profile.DW_ALIGN, Profile.HW_ALIGN))
            if (s.type != 'P') got.add(s.type == 'W' ? s.toString().replaceAll("([0-9.]+)t$", "") + Math.round(s.tiles * 1000) / 1000.0 + "t" : s.toString());
        boolean same = want.equals(got);
        if (!same) for (int i = 0; i < Math.max(want.size(), got.size()); i++)
            System.out.println("   " + i + " want=" + (i < want.size() ? want.get(i) : "-") + "  got=" + (i < got.size() ? got.get(i) : "-"));
        check(same && want.size() == 52, "Skillet: " + got.size() + " moves identical to Skillet.ahk (order, keys, tiles, rotations)");
        double loopMs = Moves.totalMs(Moves.skillet(.2, .3, .3, 1.5, 1.5), 33.35, 0);
        System.out.printf("      one Skillet loop at movespeed 33.35 = %.1f s (walk + sleeps, excluding camera swipes)%n", loopMs / 1000);
        check(Moves.tileMs(1, 33.35) == 120, "1 tile = 4000/33.35 ms = 120 ms");
        // Recorded routes (the user's own touches, adb getevent → test/recordings/Export.java)
        List<Moves.Step> rt = Moves.toPineTree(), back = Moves.toHive();
        System.out.println("      to field: " + rt + "\n      to hive:  " + back);
        int[][] tf = Moves.recorded("TO_FIELD"), th = Moves.recorded("TO_HIVE");
        int tfEnd = 0, thEnd = 0; for (int[] s : Moves.recorded("TO_FIELD")) tfEnd = Math.max(tfEnd, s[0] + s[s.length - 1]); for (int[] s : Moves.recorded("TO_HIVE")) thEnd = Math.max(thEnd, s[0] + s[s.length - 1]);
        check(Math.abs(tfEnd / 1000.0 - 35.4) < 0.3 && Math.abs(thEnd - 18697) < 50,
              "recorded walking routes (2nd D-pad take): to field " + tfEnd / 1000.0 + " s, to hive " + thEnd / 1000.0 + " s");
        boolean onPad = true, cannonTap = false;
        for (int[][] r : new int[][][]{tf, th}) for (int[] s : r) {
            if (s[1] > 1250 && s[1] < 1550 && s[2] > 150 && s[2] < 320) cannonTap = true;
            boolean pad = s[1] > 120 && s[1] < 720 && s[2] > 380 && s[2] < 980, hotbar = s[2] > 880 && s[1] >= 700 && s[1] < 1650;
            if (!pad && !hotbar) onPad = false;
        }
        long holdsF = rt.stream().filter(s -> s.type == 'H').count(), holdsH = back.stream().filter(s -> s.type == 'H').count();
        System.out.println("      to field as key holds: " + rt);
        StringBuilder spd = new StringBuilder();
        for (Moves.Step s : back) if (s.type == 'H') spd.append(s.tiles).append(' ');
        check(holdsF >= 12 && holdsH == 7 && rt.stream().noneMatch(s -> s.type == 'Y') && rt.stream().allMatch(s -> s.type != 'H' || s.tiles == 1.0)
                && back.get(0).type == 'H' && back.get(0).tiles > 1.0 && back.get(0).tiles < 1.4 && Moves.recordedSpeed("TO_HIVE", 17000, 500) == 1.7,
              "recordings → D-pad key holds; to-field at base speed, return holds carry the Haste read from the recording (x4→x5→x7): " + spd);
        check(onPad && !cannonTap,
              "both routes are pure D-pad walking (+ hotbar sprinkler), no cannon, no camera swipes");
        check(back.get(back.size() - 1).type == 'U' && back.get(back.size() - 1).label.equals("own hive"),
              "to-hive route ends by finding OUR hive prompt");
        float[] mid = Moves.at(new int[]{0, 100, 200, 0, 300, 400, 100}, 50, 1, 1), end = Moves.at(new int[]{0, 100, 200, 0, 300, 400, 100}, 500, 1, 1);
        check(Math.abs(mid[0] - 200) < 0.01 && Math.abs(mid[1] - 300) < 0.01 && end[0] == 300 && end[1] == 400,
              "replay interpolates a finger's position between recorded samples and holds the last one");

        // ---- Reference catalog, buff row, stack OCR, world detector, tracker
        Catalog cat = Catalog.load(new java.io.FileInputStream("assets/catalog.tsv"), new java.io.FileInputStream("assets/catalog.bin"));
        java.util.Map<String, Integer> kinds = new java.util.TreeMap<>();
        for (Catalog.Entry e : cat.entries) kinds.merge(e.kind, 1, Integer::sum);
        check(cat.entries.size() >= 130 && cat.entries.stream().allMatch(e -> !e.url.isEmpty() && (e.status.equals("wiki-reference") || e.status.equals("verified-in-game"))),
              "catalog: " + cat.entries.size() + " entries " + kinds + ", every one with its source, wiki icons marked unverified until seen in-game");
        {   // the black-bear Bear Morph icon cut from your buff row is found there again (box 1 px off, as live slots are)
            BufferedImage br = ImageIO.read(new File("test/fixtures/buffrow_bear_black.png"));
            int rw = br.getWidth(), rh = br.getHeight();
            Catalog.Match bm = cat.match(br.getRGB(0, 0, rw, rh, null, 0, rw), rw, rh, 414, 5, 36, 36, true, e -> e.buffRow(), null);
            check(bm.best != null && bm.best.name.equals("Bear Morph") && bm.score - bm.second >= 0.1,
                  String.format("buff row: Bear Morph (black bear) recognised (%.2f vs next %s %.2f)", bm.score, bm.secondName, bm.second));
        }

        // Buff row vs hand-checked ground truth (test/buff_truth.txt; live frames are in test/report/frames)
        int tp = 0, fp = 0, fn = 0, tn = 0;
        for (String line : Files.readAllLines(new File("test/buff_truth.txt").toPath())) {
            if (line.startsWith("#") || line.trim().isEmpty()) continue;
            String[] pr = line.trim().split("[ ]{2,}"), truth = pr[1].split("[|]");
            String file = pr[0].startsWith("live/") ? "test/report/frames/" + pr[0].substring(5) : "test/" + pr[0];
            BufferedImage im = ImageIO.read(new File(file)); int w = im.getWidth(), h = im.getHeight(); int[] px = im.getRGB(0, 0, w, h, null, 0, w);
            Vision.Result vr = Vision.analyze(px, w, h);
            Buffs bb = new Buffs(cat);
            bb.update(px, w, h, vr, null, 0, null);                       // same frame twice = "held still" (offline only)
            List<Buffs.Effect> seenFx = bb.update(px, w, h, vr, null, 200, null);
            for (int k = 0; k < truth.length; k++) {
                String t = truth[k]; if (t.equals("?")) continue;
                String g = null; for (Buffs.Effect e : seenFx) if (e.slot == k) g = e.name;
                boolean isBuff = !(t.equals("X") || t.equals("-"));
                if (g == null) { if (isBuff) fn++; else tn++; }
                else if (g.equals(t) || g.startsWith(t + " /")) tp++;
                else { fp++; if (isBuff) fn++; System.out.println("      wrong: " + pr[0] + " slot " + k + " truth=" + t + " got=" + g); }
            }
        }
        double prec = tp / (double) Math.max(1, tp + fp), rec = tp / (double) Math.max(1, tp + fn);
        System.out.printf("      buff row (6 frames, single-frame, no motion check): TP %d FP %d FN %d TN %d precision %.2f recall %.2f%n", tp, fp, fn, tn, prec, rec);
        check(prec >= 0.60 && rec >= 0.45, String.format("buff row identification measured: precision %.2f, recall %.2f (regression floor 0.60 / 0.45)", prec, rec));

        // Stack text OCR on frames NOT used to build the glyph templates
        String[][] held = {{"test/report/frames/f1.png", "0", "x31"}, {"test/report/frames/f1.png", "1", "x1000"}, {"test/report/frames/f1.png", "3", "x289"},
                {"test/report/frames/f1.png", "17", "x10"}, {"test/report/frames/f1.png", "20", "x2"}, {"test/report/frames/v2.png", "0", "x31"},
                {"test/report/frames/v2.png", "1", "x1000"}, {"test/report/frames/v2.png", "3", "x289"}, {"test/report/frames/v2.png", "17", "x36"}, {"test/report/frames/v2.png", "19", "11%"}};
        int ocrOk = 0, ocrWrong = 0;
        for (String[] hcase : held) {
            BufferedImage im = ImageIO.read(new File(hcase[0])); int w = im.getWidth(), h = im.getHeight(); int[] px = im.getRGB(0, 0, w, h, null, 0, w);
            double s = w / 2340.0; int k = Integer.parseInt(hcase[1]);
            String g = StackOcr.read(px, w, h, (100 + 60 * k) * s, 179 * h / 1080.0, 58 * s);
            if (hcase[2].equals(g)) ocrOk++; else if (g != null) ocrWrong++;
        }
        check(ocrOk >= 5 && ocrWrong <= 1, "stack text on held-out frames: " + ocrOk + "/10 exact, " + ocrWrong + " wrong (rest unread = reported as unknown, not guessed)");

        // World detector: no names without evidence; verified example recognised; Ignore; duplicates; ignore rects
        BufferedImage fp2 = ImageIO.read(new File("test/fixtures/field_pinetree2.png"));
        int fw = fp2.getWidth(), fh = fp2.getHeight(); int[] fpx = fp2.getRGB(0, 0, fw, fh, null, 0, fw);
        Detector.Library lib = new Detector.Library();
        List<Detector.Det> dets = Detector.detect(fpx, fw, fh, cat, lib, 0.8, null);
        long namedNoLabels = dets.stream().filter(d -> !d.label.equals("Unknown")).count();
        boolean noHud = dets.stream().allMatch(d -> d.y0 >= 0.27 * fh - 8 && !Detector.inHud(d.cx(), d.cy(), fw, fh));
        System.out.println("      wiki-only names in this frame: " + dets.stream().filter(d -> !d.label.equals("Unknown")).map(Detector.Det::text).collect(java.util.stream.Collectors.toList()));
        check(dets.size() >= 5 && noHud, "detector: " + dets.size() + " objects in a Pine Tree frame, none in the HUD; " + namedNoLabels + " named from wiki images alone");
        Detector.Det a0 = dets.get(0);
        lib.add("Test Token", Detector.Cat.TOKEN, false, a0.tpl);
        Detector.Det again = Detector.detect(fpx, fw, fh, cat, lib, 0.8, null).stream().filter(d -> d.x0 == a0.x0 && d.y0 == a0.y0).findFirst().orElse(null);
        check(again != null && again.label.equals("Test Token") && again.conf > 0.95, "verified in-game example recognised again (" + (again == null ? "-" : again.text()) + ")");
        Detector.Library ig = new Detector.Library(); ig.add("Ignore", Detector.Cat.IGNORE, false, a0.tpl);
        check(Detector.detect(fpx, fw, fh, cat, ig, 0.8, null).stream().noneMatch(d -> d.x0 == a0.x0 && d.y0 == a0.y0), "marked false detection (Ignore) -> no longer detected");
        List<int[]> ign = new java.util.ArrayList<>(); ign.add(new int[]{a0.x0 - 8, a0.y0 - 8, a0.x1 + 8, a0.y1 + 8});
        check(Detector.detect(fpx, fw, fh, cat, null, 0.8, ign).stream().noneMatch(d -> d.x0 == a0.x0 && d.y0 == a0.y0), "ignore rects (our own drawn boxes) are not detected");
        // Red hive: red petals + yellow centres are ground in red fields only; priorities by name; adaptive weights
        check(!Detector.ground(0xFFD82020) && Detector.ground(0xFFD82020, true) && Detector.ground(0xFF7A1A1A, true) && Detector.ground(0xFFF5DC40, true)
                && !Detector.ground(0xFFFF7A00, true) && !Detector.ground(0xFFFF9A20, true) && !Detector.ground(0xFF202020, true), "red-field ground model: red/harvested petals and yellow centres are ground, orange flames and dark token rims are not");
        {
            BufferedImage ro = ImageIO.read(new File("test/fixtures/field_other.png")); int rw = ro.getWidth(), rh = ro.getHeight(); int[] rpx = ro.getRGB(0, 0, rw, rh, null, 0, rw);
            List<Detector.Det> blueM = Detector.detect(rpx, rw, rh, cat, null, 0.8, null, true, false), redM = Detector.detect(rpx, rw, rh, cat, null, 0.8, null, true, true);
            check(redM.size() < blueM.size() && redM.stream().allMatch(d -> d.label.equals("Unknown")), "red field frame: red ground model proposes fewer blobs (" + redM.size() + " vs " + blueM.size() + ") and names none without evidence");
        }
        {   // live Rose frames (S23 red account, 2026-11-24): the Flame Fuel ability button and flowers are never named;
            // the red token lying on the left (outside the old D-pad zone) is proposed for review
            int named = 0; boolean leftToken = false;
            for (String rf : new String[]{"s23_rose_tokens2.png", "s23_rose_tokens5.png"}) {
                BufferedImage ri = ImageIO.read(new File("test/fixtures/" + rf)); int rw2 = ri.getWidth(), rh2 = ri.getHeight();
                for (Detector.Det d : Detector.detect(ri.getRGB(0, 0, rw2, rh2, null, 0, rw2), rw2, rh2, cat, null, 0.8, null, true, true)) {
                    if (!d.label.equals("Unknown")) named++;
                    if (rf.endsWith("5.png") && Math.abs(d.cx() - 175) < 80 && Math.abs(d.cy() - 470) < 60) leftToken = true;
                }
            }
            check(named == 0 && leftToken, "live Rose frames: nothing named from wiki images alone (" + named + "), the red token on the left is proposed (" + leftToken + ")");
        }
        {   // cannon routes: the cannon branch reads for every field that has one (walk up to the cannon, launch, glide);
            // fields without one have none; the walk branch is unchanged
            int withCannon = 0, ok = 0; boolean walkSame = true;
            for (String[] fl : com.iipxp.beemacro.Routes.FIELDS) {
                String csrc = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/gtf-" + fl[0] + ".ahk")), "UTF-8");
                if (!com.iipxp.beemacro.Routes.hasCannon(csrc)) continue;
                withCannon++;
                java.util.List<Moves.Step> c = com.iipxp.beemacro.Routes.steps(csrc, 3, 33.35, true);
                boolean toCannon = c.stream().anyMatch(cs -> cs.type == 'U' && "cannon".equals(cs.label)), fire = c.stream().anyMatch(cs -> cs.type == 'X');
                if (toCannon && fire) ok++;
                walkSame &= com.iipxp.beemacro.Routes.steps(csrc, 3, 33.35).stream().noneMatch(cs -> cs.type == 'U');
            }
            String wp = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/wf-pinetree.ahk")), "UTF-8");
            java.util.List<Moves.Step> ph = com.iipxp.beemacro.Routes.steps(wp, 3, 33.35, true), pw = com.iipxp.beemacro.Routes.steps(wp, 3, 33.35);
            boolean pineCannonHome = ph.stream().filter(cs -> cs.type == 'X').count() >= 3 && pw.stream().noneMatch(cs -> cs.type == 'X');   // shift, E, shift
            String ws = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/wf-stump.ahk")), "UTF-8");
            boolean stumpOk = com.iipxp.beemacro.Routes.steps(ws, 3, 33.35, true).size() > 0 && com.iipxp.beemacro.Routes.steps(ws, 3, 33.35).size() > 0;
            check(pineCannonHome && stumpOk, "cannon home: Pine Tree cannon path reads (shift lock, fire E, glide), its walk branch has no cannon; Stump reads both ways");
            String trims = com.iipxp.beemacro.Routes.withTrim(com.iipxp.beemacro.Routes.withTrim("", "rose", 150), "pinetree", -100);
            java.util.List<Moves.Step> rc = com.iipxp.beemacro.Routes.steps(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/gtf-rose.ahk")), "UTF-8"), 3, 33.35, true);
            int longest = rc.stream().filter(cs -> cs.type == 'P' || com.iipxp.beemacro.Routes.TIMED.equals(cs.label)).mapToInt(cs -> cs.count).max().orElse(0);
            int longestT = com.iipxp.beemacro.Routes.trimmed(rc, 150).stream().filter(cs -> cs.type == 'P' || com.iipxp.beemacro.Routes.TIMED.equals(cs.label)).mapToInt(cs -> cs.count).max().orElse(0);
            boolean walkUntimed = com.iipxp.beemacro.Routes.steps(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/gtf-rose.ahk")), "UTF-8"), 3, 33.35).stream().noneMatch(cs -> com.iipxp.beemacro.Routes.TIMED.equals(cs.label));
            check(com.iipxp.beemacro.Routes.trimFor(trims, "rose") == 150 && com.iipxp.beemacro.Routes.trimFor(trims, "pinetree") == -100 && com.iipxp.beemacro.Routes.trimFor(trims, "clover") == 0
                    && com.iipxp.beemacro.Routes.withTrim(trims, "rose", 0).equals("pinetree:-100") && longestT == longest + 150 && walkUntimed,
                    "cannon glide trim: per-field values save/clear, add to the longest timed glide wait; walking paths have no timed steps");
            check(withCannon == 12 && ok == 12 && walkSame, "cannon routes: " + ok + "/" + withCannon + " cannon paths read (walk up to the Red Cannon, fire with E); the walk branch never uses the cannon");
            // every step of a cannon path is played: the camera turn Natro makes on the cannon before E (Rose +2,
            // Cactus +3, Clover -1) used to be skipped, so those glides went off at the wrong angle
            StringBuilder turns = new StringBuilder(); boolean whole = true, onlyTurns = true; int split = 0;
            java.util.Map<String, Integer> wantTurn = new java.util.HashMap<>(); wantTurn.put("rose", 2); wantTurn.put("cactus", 3); wantTurn.put("clover", -1);
            boolean turnsRight = true;
            for (String[] fl : com.iipxp.beemacro.Routes.FIELDS) {
                String csrc = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/gtf-" + fl[0] + ".ahk")), "UTF-8");
                if (!com.iipxp.beemacro.Routes.hasCannon(csrc)) continue;
                java.util.List<Moves.Step> c = com.iipxp.beemacro.Routes.steps(csrc, 3, 33.35, true);
                java.util.List<Moves.Step>[] pt = com.iipxp.beemacro.Routes.cannonParts(c);
                if (pt == null) continue;
                split++;
                whole &= pt[0].size() + pt[1].size() + pt[2].size() + pt[3].size() == c.size() && pt[2].get(0).type == 'X';
                int turn = 0; for (Moves.Step s : pt[1]) { if (s.type == 'R') turn += s.count; else onlyTurns = false; }
                turnsRight &= turn == wantTurn.getOrDefault(fl[0], 0);
                if (turn != 0) turns.append(fl[0]).append(turn > 0 ? " +" : " ").append(turn).append("  ");
            }
            check(split == 12 && whole && onlyTurns && turnsRight, "cannon paths split into approach / on-cannon turn / E / glide with no step lost (12/12): " + turns.toString().trim());
            // the walk home (wf-*) starts from the camera pose the way out left: cannon and walk branches must end turned alike
            StringBuilder netBad = new StringBuilder(); StringBuilder nets = new StringBuilder();
            for (String[] fl : com.iipxp.beemacro.Routes.FIELDS) {
                String csrc = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/gtf-" + fl[0] + ".ahk")), "UTF-8");
                if (!com.iipxp.beemacro.Routes.hasCannon(csrc)) continue;
                int nc = 0, nw = 0;
                for (Moves.Step s : com.iipxp.beemacro.Routes.steps(csrc, 3, 33.35, true)) if (s.type == 'R') nc += s.count;
                for (Moves.Step s : com.iipxp.beemacro.Routes.steps(csrc, 3, 33.35)) if (s.type == 'R') nw += s.count;
                nets.append(fl[0]).append(' ').append(nc).append('/').append(nw).append("  ");
                if (Math.floorMod(nc - nw, 8) != 0) netBad.append(fl[0]).append(' ');
            }
            System.out.println("      camera turn at arrival, cannon/walk: " + nets);
            check(netBad.length() == 0, "cannon and walk branches leave the camera turned the same way (the walk home expects it)" + (netBad.length() > 0 ? ": differs on " + netBad : ""));
            boolean reach = true;
            for (int slot = 1; slot <= 6; slot++) for (double sp = 18; sp <= 45; sp += 1) {
                double tiles = Moves.hiveRowSearchMs(slot, sp) / (4000.0 / sp);   // what the Left hold walks at the typed speed
                reach &= tiles >= 9.2 * slot - 4 + 4.5;                            // past the slot's pad by half a hive
            }
            check(reach && Moves.hiveRowSearchMs(1, 33.35) == 6000, "hive search from the ramp end reaches slots 1-6 at move speed 18-45 (slot 6 at speed 28: "
                    + Moves.hiveRowSearchMs(6, 28) + " ms; it was a flat 6 s = 42 tiles, short of slots 5/6)");
            check(com.iipxp.beemacro.Routes.hasCannon("if (MoveMethod\t=\t\"Cannon\") {") && !com.iipxp.beemacro.Routes.hasCannon("if (MoveMethod = \"Walk\") {"), "cannon branch found with tabs too (regex \\s, not a literal space)");
        }
        {   // recommended pattern: blue Pine Tree = Skillet, otherwise Natro's field default; mismatched hive/field gets a note
            String[] ra = Patterns.recommend(false, "pinetree"), rb = Patterns.recommend(true, "rose"), rc2 = Patterns.recommend(true, "pinetree"), re2 = Patterns.recommend(false, "strawberry");
            String[] rd = com.iipxp.beemacro.Routes.DEFAULTS[com.iipxp.beemacro.Routes.index("rose")];
            check(ra[0].equals("Skillet") && rb[0].equals(rd[0]) && rb[1].equals(rd[1]) && rb[2].equals(rd[2]) && !rb[3].contains("much less")
                    && rc2[3].contains("red field") && re2[3].contains("blue hive gathers much less"), "recommended pattern: Skillet for blue Pine Tree, Natro's per field, hive/field mismatch noted");
        }
        Profile rp = new Profile();
        check(Detector.priority(rp, Detector.Cat.TOKEN, "Inferno") == rp.prioToken, "blue hive: Inferno uses the token category priority");
        rp.applyRedHive();
        check(rp.redHive() && rp.collectTokens == Profile.AI_GATHERING && !com.iipxp.beemacro.Routes.blueField(rp.field) && Detector.priority(rp, Detector.Cat.TOKEN, "Inferno") == rp.prioFlame
                && Detector.priority(rp, Detector.Cat.MARK, "Pollen Mark") == rp.prioMarks && Detector.priority(rp, Detector.Cat.BOOST, "Rage") == rp.prioRedBoost
                && Detector.priority(rp, Detector.Cat.BOOST, "Blue Boost") == 0, "red hive preset: red field, collection on, flame/marks/red boosts by name, blue boosts skipped");
        rp.applyBlueHive(); check(!rp.redHive() && rp.field.equals("pinetree") && rp.pattern.equals("Skillet"), "back to blue hive: Pine Tree Skillet");
        // Music: repeat/shuffle rules, playlist editing + file round trip, original built-in tracks
        java.util.Random mr = new java.util.Random(3);
        check(com.iipxp.beemacro.Playlists.next(2, 3, "all", false, mr, false) == 0 && com.iipxp.beemacro.Playlists.next(2, 3, "off", false, mr, false) == -1
                && com.iipxp.beemacro.Playlists.next(1, 3, "one", false, mr, false) == 1 && com.iipxp.beemacro.Playlists.next(1, 3, "one", false, mr, true) == 2
                && com.iipxp.beemacro.Playlists.next(2, 3, "off", false, mr, true) == 0 && com.iipxp.beemacro.Playlists.prev(0, 3) == 2, "music: repeat all wraps, off ends, one stays (Next still skips), previous wraps");
        boolean noRepeat = true; for (int i = 0; i < 200; i++) if (com.iipxp.beemacro.Playlists.next(1, 4, "all", true, mr, false) == 1) noRepeat = false;
        check(noRepeat && com.iipxp.beemacro.Playlists.next(0, 1, "all", true, mr, false) == 0, "music: shuffle never repeats the same track when there is a choice");
        {
            com.iipxp.beemacro.Playlists pl = new com.iipxp.beemacro.Playlists(); pl.ensureDefault();
            com.iipxp.beemacro.Playlists.Playlist l2 = pl.create("Chill	mix"); l2.tracks.add(new com.iipxp.beemacro.Playlists.Track("content://x/1", "My song"));
            pl.rename(1, "Chill"); com.iipxp.beemacro.Playlists.move(pl.lists.get(0).tracks, 0, 2);
            File mf = File.createTempFile("music", ".txt"); pl.save(mf);
            com.iipxp.beemacro.Playlists plBack = com.iipxp.beemacro.Playlists.load(mf); mf.delete();
            check(plBack.lists.size() == 2 && plBack.lists.get(1).name.equals("Chill") && plBack.lists.get(1).tracks.get(0).uri.equals("content://x/1")
                    && plBack.lists.get(0).tracks.get(2).uri.equals("builtin:0") && !pl.remove(5) && pl.remove(1) && !pl.remove(0), "music: playlists create/rename/reorder/save/load; the last playlist can't be removed");
            short[] t0 = com.iipxp.beemacro.Playlists.synth(1, 8000, 4); int peak = 0; for (short v : t0) peak = Math.max(peak, Math.abs(v));
            byte[] wv = com.iipxp.beemacro.Playlists.wav(t0, 8000);
            check(peak > 3000 && peak < 32767 && wv.length == 44 + t0.length * 2 && new String(wv, 0, 4).equals("RIFF") && java.util.Arrays.equals(t0, com.iipxp.beemacro.Playlists.synth(1, 8000, 4)),
                    "music: built-in track is generated (audible, not clipping, valid WAV, same every time)");
        }
        check(Detector.redGround(true, "rose", Vision.Field.UNKNOWN, true) && Detector.redGround(true, "rose", Vision.Field.OTHER_FIELD, false)
                && !Detector.redGround(true, "rose", Vision.Field.UNKNOWN, false) && !Detector.redGround(false, "rose", Vision.Field.OTHER_FIELD, true)
                && !Detector.redGround(true, "rose", Vision.Field.PINE_TREE, true) && !Detector.redGround(true, "pinetree", Vision.Field.UNKNOWN, true),
                "red ground gate: red flowers seen, or farming a red field (mixed red/white Rose read UNKNOWN live); never blue hive / blue flowers");
        Detector.Outcomes oc = new Detector.Outcomes(); oc.add("Inferno", false); oc.add("Inferno", false); oc.add("Inferno", false); oc.add("Rage", true);
        check(Math.abs(oc.weight("Inferno") - 0.25) < 1e-9 && oc.weight("Rage") == 1 && oc.weight("Red Boost") == 1
                && Detector.score(5, oc.weight("Inferno"), 50, 300, 0) < Detector.score(4, oc.weight("Rage"), 100, 300, 0), "adaptive: three missed Infernos rank below a reliably collected Rage");
        check(Detector.score(5, 1, 280, 300, 0) > Detector.score(4, 1, 10, 300, 3) && Detector.score(3, 1, 30, 300, 0) > Detector.score(4, 1, 280, 300, 0)
                && Detector.score(3, 1, 100, 300, 2) > Detector.score(3, 1, 100, 300, 0), "token choice: top tier first, near beats far below it, clusters get a bonus");
        Profile tpr = new Profile(); tpr.applyRedHive();
        check(Detector.priority(tpr, Detector.Cat.TOKEN, "Target Practice", new java.util.HashSet<>()) == Math.min(5, tpr.prioMarks + 2)
                && Detector.priority(tpr, Detector.Cat.TOKEN, "Target Practice", new java.util.HashSet<>(java.util.Arrays.asList("Precision"))) == tpr.prioMarks, "buff-aware: Target Practice worth more while Precision is off");
        Detector.Det dA = new Detector.Det(); dA.x0 = 100; dA.y0 = 100; dA.x1 = 160; dA.y1 = 160; dA.conf = 0.9;
        Detector.Det dB = new Detector.Det(); dB.x0 = 110; dB.y0 = 105; dB.x1 = 165; dB.y1 = 158; dB.conf = 0.8;
        check(Detector.suppress(new java.util.ArrayList<>(java.util.Arrays.asList(dA, dB))).size() == 1, "one token found twice (overlapping boxes) -> one detection");
        File lf = Files.createTempFile("labels", ".txt").toFile();
        lib.save(lf); lib.save(lf);
        Detector.Library lib2 = Detector.Library.load(lf);
        check(lib2.ex.size() == 1 && lib2.count("Test Token") == 1 && new File(lf.getPath() + ".bak").exists(), "verified examples save/reload, previous file kept as .bak");
        // Temporal confirmation + tracking
        Detector.Tracker tr = new Detector.Tracker();
        int[][] pos = {{500, 500}, {520, 505}, {540, 510}, {560, 515}};
        String[] names = {"Honey Token", "Honey Token", "Unknown", "Honey Token"};
        String confirmedAt2 = null;
        for (int i = 0; i < pos.length; i++) {
            Detector.Det d = new Detector.Det(); d.x0 = pos[i][0]; d.y0 = pos[i][1]; d.x1 = d.x0 + 60; d.y1 = d.y0 + 60; d.label = names[i]; d.conf = 0.9;
            tr.update(java.util.Collections.singletonList(d), i * 100, null);
            if (i == 1) confirmedAt2 = tr.tracks.get(0).confirmed();
        }
        Detector.Tracker.Track tt = tr.tracks.get(0);
        check(tr.tracks.size() == 1 && confirmedAt2 == null && "Honey Token".equals(tt.confirmed()) && tt.vx > 0,
              "one ID across 4 frames; name confirmed only after 3 of 4 frames agree; velocity estimated");
        // per-object classification: a copied (cached) answer must not count as a new vote
        Detector.Tracker tc = new Detector.Tracker();
        for (int i = 0; i < 4; i++) {
            Detector.Det d = new Detector.Det(); d.x0 = 300 + i * 5; d.y0 = 300; d.x1 = d.x0 + 60; d.y1 = 360;
            final int fi = i;
            tc.update(java.util.Collections.singletonList(d), i * 100, null, (t, x) -> {
                if (fi == 0) { x.label = "Honey Token"; x.conf = 0.9; return true; }          // classified once
                x.label = t.d.label; x.conf = t.d.conf; return false;                         // then carried over
            });
        }
        check(tc.tracks.size() == 1 && tc.tracks.get(0).confirmed() == null && "Honey Token".equals(tc.tracks.get(0).d.label),
              "carried-over classifications keep the box named for the panel but never confirm a name on their own");
        tr.update(new java.util.ArrayList<>(), 700, null);
        check(tr.tracks.size() == 1, "box kept during the grace period");
        tr.update(new java.util.ArrayList<>(), 1000, (x, y) -> Math.abs(x - 590) < 50);
        check(tr.tracks.isEmpty() && tr.history.peek().how.equals("vanished at the player") && tr.history.peek().label.equals("Honey Token"),
              "box removed after grace; history: vanished at the player (counted as collected only if we also reached it)");
        // Natro DetectMovespeed formula: the flat bonuses are relative to the base before Hasty Guard / Gifted Hasty
        check(Math.abs(Moves.speedFactor(33.35, false, false, 1, false, false, false, false, false) - 1) < 1e-9
                && Math.abs(Moves.speedFactor(33.35, false, false, 1.5, false, false, false, false, false) - 1.5) < 1e-9
                && Math.abs(Moves.speedFactor(30, false, false, 1, true, false, false, false, false) - 40 / 30.0) < 1e-9
                && Math.abs(Moves.speedFactor(30 * 1.1 * 1.15, true, true, 1, false, true, false, false, false) - 34 / 30.0) < 1e-9
                && Math.abs(Moves.speedFactor(30, false, false, 1.2, false, false, true, true, true) - 1.2 * 2 * 1.2 * 1.25) < 1e-9,
                "speed factor: Haste, Coconut +10, Bear +4 before Hasty Guard/Gifted, Haste+ ×2, Oil ×1.2, Smoothie ×1.25");
        {   // no screenshot here has Coconut Haste: a 2nd Haste icon must never be seen on any of them
            int coco = 0, n = 0; StringBuilder which = new StringBuilder();
            for (File f : new File("test/fixtures").listFiles()) {
                if (!f.getName().endsWith(".png")) continue;
                n++;
                Vision.Result r = f.getName().startsWith("tab_") ? tab(f.getName()) : see(f.getName());
                if (r.coconutHaste) { coco++; which.append(f.getName()).append(' '); }
            }
            check(coco == 0, "Coconut Haste not seen on any of " + n + " screenshots without it " + which);
        }
        Vision.Result hv = see("haste_x5.png");
        check(hv.haste && hv.hasteSlot >= 0 && hv.hasteConf >= 0.6 && hv.hasteConf <= 1, "Haste box has a real match score (" + String.format("%.2f", hv.hasteConf) + ") and slot " + hv.hasteSlot);

        // ---- Galaxy Tab S9 FE (2304x1440): frames rebuilt into the S23 layout by Remap
        Vision.Result tg = tab("tab_hive_prompt.png"), tm = tab("tab_menu.png"), td = tab("tab_respawn_dialog.png");
        check(tg.screen == Vision.Screen.GAME && Math.abs(tg.pollen - 16.26) < 1.5 && tg.pollenConf > 0.8, "tablet: HUD + backpack " + String.format("%.1f", tg.pollen) + "% (16,320,218/100,347,000 = 16.3%)");
        check(tg.prompt == Vision.Prompt.TAP_BLUE && tg.promptConf > 0.8, "tablet: Tap Make Honey prompt");
        check(tg.shiftLock == 0, "tablet: shift lock OFF read from the remapped button");
        check(tm.screen == Vision.Screen.MENU && tm.menuPeople, "tablet: Roblox dropdown menu (with Respawn) recognised");
        check(tab("tab_menu_keyboard.png").screen == Vision.Screen.MENU, "tablet: the keyboard Esc menu (Leave / Respawn / Resume) recognised");
        check(tab("tab_respawn_keyboard.png").screen == Vision.Screen.RESPAWN_DIALOG, "tablet: respawn confirmation reached from the keyboard menu");
        int falseMenus = 0, gameFrames = 0;
        for (File f : new File("test/fixtures").listFiles((d, n) -> n.startsWith("tab_") && n.endsWith(".png") && !n.contains("menu") && !n.contains("respawn"))) {
            gameFrames++; if (tab(f.getName()).screen == Vision.Screen.MENU) { falseMenus++; System.out.println("      false menu: " + f.getName()); }
        }
        check(falseMenus == 0, "tablet: none of " + gameFrames + " gameplay frames reads as a menu");
        check(td.screen == Vision.Screen.RESPAWN_DIALOG, "tablet: respawn confirmation dialog recognised");
        BufferedImage s3i = ImageIO.read(new File("test/fixtures/s3.png")); int[] s3px = s3i.getRGB(0, 0, s3i.getWidth(), s3i.getHeight(), null, 0, s3i.getWidth());
        check(Remap.apply(s3px, s3i.getWidth(), s3i.getHeight()).px == s3px, "S23 frames pass through Remap untouched");
        int[] tback = Remap.toScreen(Remap.apply(new int[2304 * 1440], 2304, 1440), new int[]{1170, 540, 1170, 540}, false);
        check(Math.abs(tback[0] - 1152) <= 1 && Math.abs(tback[1] - 720) <= 1, "tablet: remapped world centre maps back to the screen centre");

        check(Moves.hotbarSlot(770) == 1 && Moves.hotbarSlot(1030) == 3 && Moves.hotbarSlot(1580) == 7, "recorded hotbar taps map to number keys 1..7 for keyboard mode");

        check(tab("tab_pinetree_zoomed.png").field == Vision.Field.PINE_TREE && tab("tab_other_field.png").field == Vision.Field.OTHER_FIELD, "tablet (zoomed-out keyboard route): Pine Tree recognised, the field before it is not");

        // ---- Natro-style keyboard trip (tablet)
        double ramp = 0, home = 0;
        for (Moves.Step s : Moves.natroToRamp(3, 33.35)) if (s.type == 'H') ramp += s.count;
        for (Moves.Step s : Moves.natroPineHome(3, 33.35)) if (s.type == 'H') home += s.count;
        check(Math.abs(ramp - Moves.tileMs(5 + 23.6, 33.35)) < 3 && Math.abs(home - (Moves.tileMs(31 + 75 + 20 + 3 + 18 + 6 + 10 + 2 + 6 + 108 + 2.7, 33.35) - 200)) < 40,
              "Natro paths ported tile for tile: hive→ramp " + Math.round(ramp) + " ms, Pine Tree→hive pad 3 " + Math.round(home) + " ms walking at movespeed 33.35");

        int[] spr = Moves.natroSprinklerMove("Upper Left", 7, 33.35);
        check(spr[0] == 945 && spr[1] == -661, "Natro sprinkler spot for Pine Tree, Upper Left 7 at movespeed 33.35: forward " + spr[0] + " ms, left " + (-spr[1]) + " ms (2500/1750 × 0.7 × 0.54)");

        BufferedImage dk = ImageIO.read(new File("test/fixtures/tab_dark_game.png"));
        Remap.Out dko = Remap.apply(dk.getRGB(0, 0, dk.getWidth(), dk.getHeight(), null, 0, dk.getWidth()), dk.getWidth(), dk.getHeight());
        check(!dko.menuOpen && Vision.analyze(dko).screen != Vision.Screen.MENU, "tablet: a dark game view (camera in a wall) is not the Roblox menu (menu button must show X)");

        // ---- "Screen capture only sees a black screen" only for a black capture, not for a dark game view or menu
        {
            int kw = 2340, kh = 1080; int[] blk = new int[kw * kh]; java.util.Arrays.fill(blk, 0xFF000000);
            for (int y = 300; y < 520; y++) for (int x = 1900; x < 2290; x++) blk[y * kw + x] = 0xFF2A2350;   // our floating panel stays visible
            for (int y = 400; y < 460; y++) for (int x = 1920; x < 2270; x++) blk[y * kw + x] = 0xFFFFFFFF;
            check(Vision.analyze(blk, kw, kh).screen == Vision.Screen.DARK, "black capture (only our panel showing) reads as DARK");
            BufferedImage gi = ImageIO.read(new File("test/fixtures/s23_newhud_hive.png"));
            int gw = gi.getWidth(), gh = gi.getHeight(); int[] g = gi.getRGB(0, 0, gw, gh, null, 0, gw);
            for (int i = 0; i < g.length; i++) { int x = i % gw, y = i / gw; if (y >= 140 || x < 700 || x > 1750) g[i] = 0xFF030404; }   // camera in a wall: world black, Honey/Pollen lit
            Vision.Result gr = Vision.analyze(g, gw, gh);
            check(gr.meanLum < 18 && gr.screen != Vision.Screen.DARK && Vision.playable(gr, true), "dark game view with the HUD lit (mean " + Math.round(gr.meanLum) + ") is not a black capture: " + gr.screen);
            check(!Vision.blackScreen(15, 0.30, 0.0) && !Vision.blackScreen(15, 0.95, 0.8) && Vision.blackScreen(2, 0.97, 0.0),
                  "black-screen rule: dark grey menu panel (30% pure black) and lit HUD are not black captures");
        }

        // ---- Screen guard on real frames
        check(guard("tab_pinetree_zoomed.png").state == NavGuard.State.IN_FIELD && guard("field_pinetree.png").state == NavGuard.State.IN_FIELD && guard("field_pinetree4.png").state == NavGuard.State.IN_FIELD, "guard: Pine Tree frames (tablet and S23) read as inside the field");
        check(guard("tab_other_field.png").state != NavGuard.State.IN_FIELD && guard("field_other.png").state != NavGuard.State.IN_FIELD, "guard: the red-flower field is not Pine Tree");
        check(guard("tab_hive_prompt.png").state == NavGuard.State.LOST && guard("s3.png").state == NavGuard.State.LOST, "guard: the hive area (white floor) has no Pine Tree flowers");
        NavGuard.View ed = guard("tab_field_edge.png");
        check(ed.state == NavGuard.State.NEAR_EDGE && ed.toward == NavGuard.Dir.LEFT, "guard: at the field's edge it points back to the flowers (" + ed + ")");
        int[] g1 = new int[NavGuard.GW * NavGuard.GH], g2 = g1.clone();
        for (int i = 0; i < g1.length; i++) { g1[i] = i % 200; g2[i] = (i + 37) % 200; }
        int[] g3 = g1.clone(); for (int i = 0; i < 40; i++) g3[i] += 120;   // bees crossing part of the view
        check(NavGuard.motion(g1, g1.clone()) == 0 && NavGuard.motion(g1, g3) == 0 && NavGuard.motion(g1, g2) > 6, "guard: motion ignores small moving things and sees the world shift");
        check(NavGuard.bagEmptied(60, 0.2) && !NavGuard.bagEmptied(60, 59) && !NavGuard.bagEmptied(1, 0), "guard: a sudden empty bag is detected, normal readings are not");

        // ---- Facing the hive, Shift Lock and the cannon prompt on real tablet frames
        check(facing("tab_facing_hive.png") >= 0.3 && tab("tab_facing_hive.png").shiftLock == 1, "tablet: facing the hive with Shift Lock on");
        check(facing("tab_turned_45.png") < 0.15 && facing("tab_turned_180.png") < 0.15, "tablet: turned away from the hive is not read as facing it");
        check(tab("tab_cannon_keyboard.png").prompt == Vision.Prompt.TAP_CANNON, "tablet: Fire the Red Cannon prompt");

        check(Moves.natroSpawnToHive(3, 33.35).size() == 2 && Moves.natroSpawnToHive(6, 33.35).size() == 3, "route: spawn-to-hive walk follows Natro's table for the slot");
        NavGuard.View fv = guard("tab_pine_high.png");
        check(fv.best() >= NavGuard.IN && fv.red < NavGuard.RED, "guard: raised camera at Pine Tree's corner sees its flowers (" + fv + ")");
        check(facing("tab_spawn_view.png") >= 0.18 && facing("tab_spawn_view.png") < 0.35, "tablet: the central spawn reads as a distant view of the hives");
        fieldMapTests();
        check(!NavGuard.bagEmptied(24, 12) && NavGuard.bagEmptied(24, 0.2), "guard: a capacity change is not a death, an empty bag is");
        double base = 30; base = NavGuard.bagBase(base, 20);
        check(base == 20 && NavGuard.bagRose(base, 20.5) && !NavGuard.bagRose(base, 20.1), "guard: pollen rise still seen after a capacity change lowers the bag %");
        // ---- farming pattern presets (Natro Macro's pattern files, read by Patterns)
        { StringBuilder bad = new StringBuilder(); int ok = 0;
          for (String n : Patterns.NAMES) { if (n.equals(Patterns.AI)) continue;   // built in, no .ahk file
              try {
                  String psrc = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/patterns/" + n + ".ahk")), "UTF-8");
                  java.util.List<Moves.Step> pst = Patterns.steps(psrc, 1, 3, false, false, false, 33.35);
                  double x = 0, y = 0;
                  for (Moves.Step s : pst) if (s.type == 'W') { double dx = 0, dy = 0; for (Moves.Key k : s.keys) { if (k == Moves.Key.W) dy++; if (k == Moves.Key.S) dy--; if (k == Moves.Key.A) dx--; if (k == Moves.Key.D) dx++; } double nn = Math.hypot(dx, dy); x += s.tiles * dx / nn; y += s.tiles * dy / nn; }
                  boolean closes = java.util.Arrays.asList("Snake", "Lines", "Squares", "Diamonds", "Fork").contains(n);
                  if (pst.isEmpty() || (closes && Math.hypot(x, y) > 0.01)) bad.append(n).append(' '); else ok++;
              } catch (Exception e) { bad.append(n).append("(").append(e.getMessage()).append(") "); }
          }
          check(bad.length() == 0, "patterns: all " + ok + " Natro patterns read; Snake/Lines/Squares/Diamonds/Fork end where they start " + bad); }
        { String psrc = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/patterns/CornerXSnake.ahk")), "UTF-8");
          java.util.List<Moves.Step> pst = Patterns.steps(psrc, 1.5, 3, false, false, true, 33.35);
          check(pst.get(0).toString().equals("D 6.0t") && pst.get(1).toString().equals("W 3.0t") && pst.get(2).toString().equals("A 12.0t") && pst.get(5).keys.length == 2,
                "patterns: CornerXSnake size L, left/right inverted = D 6, W 3, A 12 … then a diagonal (" + pst.get(0) + ", " + pst.get(1) + ", " + pst.get(2) + ")"); }
        { // pattern reach, for lining up in a corner: an L of 3 forward then 2 right reaches right 2 / forward 3; turned 180° it is mirrored
          java.util.List<Moves.Step> l = Patterns.steps("send \"{\" FwdKey \" down}\"\nWalk(3)\nsend \"{\" FwdKey \" up}{\" RightKey \" down}\"\nWalk(2)\nsend \"{\" RightKey \" up}\"", 1, 1, false, false, false, 33.35);
          double[] e = Patterns.extent(l);
          java.util.List<Moves.Step> t = new java.util.ArrayList<>(); t.add(new Moves.Step('R', null, 0, 4, null)); t.addAll(l);
          double[] et = Patterns.extent(t);
          java.util.List<Moves.Step> d = new java.util.ArrayList<>(); d.add(new Moves.Step('R', null, 0, 1, null)); d.addAll(l);
          check(e[0] == 0 && e[1] == 2 && e[2] == 0 && e[3] == 3 && Math.abs(et[0] + 2) < 1e-9 && Math.abs(et[2] + 3) < 1e-9 && et[1] == 0 && et[3] == 0 && Patterns.extent(d) == null,
                "patterns: reach from the start (corner line-up) " + java.util.Arrays.toString(e) + ", turned 180° " + java.util.Arrays.toString(et) + ", 45° = none"); }
        { // Bee Swarm's red "You must be standing in a field to build a Sprinkler" banner: found on that frame only
          int refused = 0, worst = 0; String worstF = "";
          for (File f : new File("test/fixtures").listFiles()) {
              if (!f.getName().startsWith("tab_") || !f.getName().endsWith(".png")) continue;
              BufferedImage im = ImageIO.read(f); int iw = im.getWidth(), ih = im.getHeight();
              int rows = Vision.redBannerRows(im.getRGB(0, 0, iw, ih, null, 0, iw), iw, ih);
              if (f.getName().equals("tab_sprinkler_refused.png")) refused = rows;
              else if (rows > worst) { worst = rows; worstF = f.getName(); }
          }
          check(refused >= 4 && worst < 4, "sprinkler refused: red banner rows " + refused + " on the refusal frame, at most " + worst + " elsewhere " + worstF + " (roses next to the field don't count)"); }
        { // drift by sight: a known slide of the world is measured back, with the HUD and the character left in place
          StringBuilder res = new StringBuilder(); boolean ok = true;
          for (String fx : new String[]{"tab_field_middle.png", "tab_under_tree.png", "tab_outside_grass.png"}) {
              BufferedImage fm = ImageIO.read(new File("test/fixtures/" + fx));
              Remap.Out o = Remap.apply(fm.getRGB(0, 0, fm.getWidth(), fm.getHeight(), null, 0, fm.getWidth()), fm.getWidth(), fm.getHeight());
              int W = o.w, H = o.h; double plx = 0.486, ply = 0.73;
              VisualAnchor anc = new VisualAnchor(o.px, W, H, plx, ply);
              double[] same0 = anc.shiftTo(new VisualAnchor(o.px, W, H, plx, ply), 0.30);
              ok &= same0[0] == 0 && same0[1] == 0 && same0[2] > 0.99;
              for (int[] d : new int[][]{{48, -32}, {-96, 40}, {16, 88}}) {
                  int[] b = slide(o.px, W, H, d[0], d[1], plx, ply, d[0] == 16 ? 0.7 : 1.0, d[0] == -96);
                  double[] s = anc.shiftTo(new VisualAnchor(b, W, H, plx, ply), 0.30);
                  boolean good = Math.abs(s[0] - d[0]) <= 8 && Math.abs(s[1] - d[1]) <= 8 && s[2] > 0.6;
                  ok &= good;
                  res.append(String.format(java.util.Locale.US, " %s %+d/%+d→%+.0f/%+.0f (%.2f)%s", fx.replace("tab_", "").replace(".png", ""), d[0], d[1], s[0], s[1], s[2], good ? "" : "!"));
              }
          }
          check(ok, "drift by sight: slides measured back within 8 px (HUD and character fixed, one dimmed, one with a bee swarm):" + res); }
        { // pollen coming in, read from the counter's digits: same frame = no change, the world moving = no change,
          // a different pollen number = change (tablet frames)
          BufferedImage pa = ImageIO.read(new File("test/fixtures/tab_under_tree.png")), pb = ImageIO.read(new File("test/fixtures/tab_sprinkler_refused.png"));
          int aw = pa.getWidth(), ah = pa.getHeight();
          int[] apx = pa.getRGB(0, 0, aw, ah, null, 0, aw), bpx = pb.getRGB(0, 0, pb.getWidth(), pb.getHeight(), null, 0, pb.getWidth());
          boolean[] sa = Vision.pollenText(apx, aw, ah);
          int unchanged = Vision.textDiff(sa, Vision.pollenText(apx.clone(), aw, ah));
          int world = Vision.textDiff(sa, Vision.pollenText(slide(apx, aw, ah, 40, 30, 0.486, 0.73, 1.0, true), aw, ah));
          int other = Vision.textDiff(sa, Vision.pollenText(bpx, pb.getWidth(), pb.getHeight()));
          int thr = Math.max(10, sa.length / 400);
          check(unchanged == 0 && world <= thr && other > thr, "pollen counter: unchanged " + unchanged + ", world moved " + world + ", other number " + other + " px differ (threshold " + thr + ")"); }
        { // other phones: find the HUD (pills + menu button) and rebuild the S23 layout; every reading must match the S23's
          String[] phoneFx = {"s23_kb_turn0.png", "s23_kb_turn1.png", "s23_pepper_field.png", "s23_kb_hive.png", "s23_zoomed_pad.png", "s23_far_turn0.png",
                  "field_pinetree.png", "field_pinetree2.png", "field_other.png", "hasteon1.png", "hasteon2.png", "haste_x4.png", "haste_x5.png", "haste_x7.png",
                  "hasteoff1.png", "hud_bright_wall.png", "hud_with_panel.png", "cannon_prompt.png"};
          double[][] shapes = {{0.6667, 1560, 720, 0}, {1.3333, 3120, 1440, 0}, {1.0, 2460, 1080, 60}, {1.0, 2400, 1080, 30}};
          int runs = 0, bad = 0, skipped = 0; StringBuilder why = new StringBuilder(); java.util.Set<String> seen = new java.util.HashSet<>();
          for (String fx : phoneFx) {
              File ff = new File("test/fixtures/" + fx); if (!ff.exists()) continue;
              BufferedImage im = ImageIO.read(ff); int iw = im.getWidth(), ih = im.getHeight();
              if (iw != 2340 || ih != 1080) continue;
              int[] px = im.getRGB(0, 0, iw, ih, null, 0, iw);
              Vision.Result o0 = Vision.analyze(px, iw, ih);
              if (o0.screen != Vision.Screen.GAME) continue;
              Remap.Phone self = Remap.locatePhone(px, iw, ih);
              if (self == null) { skipped++; continue; }   // pills merged with a bright hive wall: calibration uses other frames
              if (!self.s23(iw, ih)) { bad++; why.append(" ").append(fx).append(":S23-not-identity(").append(self).append(")"); continue; }
              for (double[] sh : shapes) {
                  int ow = (int) sh[1], oh = (int) sh[2];
                  int[] q = otherPhone(px, iw, ih, sh[0], ow, oh, (int) sh[3]);
                  Remap.Phone ph = Remap.locatePhone(q, ow, oh); runs++;
                  if (ph == null) { bad++; if (seen.add(fx + ow)) why.append(" ").append(fx).append("@").append(ow).append(":no-HUD"); continue; }
                  Remap.phoneCal = ph;
                  Vision.Result r = Vision.analyze(Remap.apply(q, ow, oh));
                  boolean match = r.screen == o0.screen && Math.abs(r.pollen - o0.pollen) <= 3 && r.prompt == o0.prompt && r.haste == o0.haste
                          && r.hasteSlot == o0.hasteSlot && r.shiftLock == o0.shiftLock;
                  if (!match) { bad++; if (seen.add(fx + ow)) why.append(String.format(" %s@%d:%s/%s bag %.0f/%.0f prompt %s/%s haste %s%d/%s%d lock %d/%d", fx, ow, r.screen, o0.screen, r.pollen, o0.pollen, r.prompt, o0.prompt, r.haste, r.hasteSlot, o0.haste, o0.hasteSlot, r.shiftLock, o0.shiftLock)); }
              }
          }
          Remap.phoneCal = null;
          check(bad == 0 && runs >= 40 && skipped <= 5, "other phones: HUD found and every reading matches the S23 on " + (runs - bad) + "/" + runs + " screen shapes (" + skipped + " bright-wall frames skipped)" + why); }
        { // every phone screen size on the supported list (Android 13+): HUD found, every reading the same as on the S23,
          // at the expected UI scale and ±15%, with no camera-cutout inset and with a large one
          Object[][] phones = {
              {"720p: Galaxy A03-A07, Moto E13-15/G04-G06", 1600, 720}, {"Moto G04s/G24 (20.1:9)", 1612, 720},
              {"Pixel 4/4 XL (19:9)", 2280, 1080}, {"S23, Pixel 4a/5", 2340, 1080}, {"Pixel 6/7/8/9a, Galaxy A/M/F, Moto G", 2400, 1080},
              {"Galaxy A5x/S2x FE, Nord CE", 2408, 1080}, {"OnePlus Nord, Moto Edge", 2412, 1080}, {"ROG Phone 6-9", 2448, 1080},
              {"Xperia 5/10, Moto Edge 30 (21:9)", 2520, 1080}, {"Z Flip inner, Razr (22:9)", 2640, 1080},
              {"Pixel 9 Pro", 2856, 1280}, {"Pixel 8 Pro/9 Pro XL", 2992, 1344}, {"S22-S26 Ultra", 3088, 1440},
              {"Pixel 6 Pro/7 Pro", 3120, 1440}, {"S20/S21 Ultra, Note 20 Ultra", 3200, 1440}, {"OnePlus 10 Pro-13", 3216, 1440},
              {"Xperia 1 III-VII (4K 21:9)", 3840, 1644}, {"Galaxy A 19.5:9 720p", 1560, 720},
              {"Pixel Fold outer (17.4:9)", 2092, 1080}, {"Z Fold3-6 outer (24.5:9)", 2316, 904},
              {"Pixel 9/10, 9-10 Pro Fold outer", 2424, 1080}, {"OnePlus 12R/13R", 2780, 1264}, {"OnePlus Nord 3/4", 2772, 1240},
              {"Moto Edge 50-60 Pro/Ultra, Edge 2025 (1.5K)", 2712, 1220}, {"OnePlus Open outer", 2484, 1116}, {"Razr 60 Ultra / Razr+ 2025", 2992, 1224},
              // #whats-your-android-phone-or-tablet: Galaxy A15/A16/S23 (2340), S21/Redmi Note 13 (2400), S25 Ultra (3120 or
              // 2340), Moto G 5G 2022/2024 (720p), Pixel 9a (2424) are above; Honor 90 is new
              {"Honor 90", 2664, 1200}};
          String[] fxs = {"s23_kb_turn0.png", "s23_pepper_field.png", "field_pinetree.png", "haste_x5.png", "hasteon1.png", "hasteoff1.png"};
          java.util.List<int[]> plPx = new java.util.ArrayList<>(); java.util.List<Vision.Result> fo = new java.util.ArrayList<>();
          for (String fx : fxs) { BufferedImage im = ImageIO.read(new File("test/fixtures/" + fx)); int[] q = im.getRGB(0, 0, 2340, 1080, null, 0, 2340); plPx.add(q); fo.add(Vision.analyze(q, 2340, 1080)); }
          int runs = 0, bad = 0; StringBuilder why = new StringBuilder(); java.util.Set<String> devBad = new java.util.TreeSet<>();
          for (Object[] d : phones) {
              int w = (int) d[1], h = (int) d[2];
              for (double km : new double[]{0.85, 1.0, 1.15}) for (double inset : new double[]{-100 * h / 1080.0, 0, 40 * h / 1080.0}) {
                double k = h / 1080.0 * km;
                if (inset + 555 * k > w / 2.0 - 6 * k - 556 * k) continue;   // Roblox's top-left buttons would sit on the Honey counter: no real phone
                // calibrate like the app: the layout is the median of readings from several frames (one bright frame can fool one reading)
                java.util.List<int[]> qs = new java.util.ArrayList<>(); java.util.List<Remap.Phone> reads = new java.util.ArrayList<>();
                for (int i = 0; i < fxs.length; i++) { int[] q = phoneScreen(plPx.get(i), 2340, 1080, w, h, k, inset); qs.add(q); Remap.Phone p1 = Remap.locatePhone(q, w, h); if (p1 != null) reads.add(p1); }
                Remap.Phone ph = null;
                if (reads.size() >= 3) {
                    java.util.function.ToDoubleFunction<Remap.Phone>[] fs = new java.util.function.ToDoubleFunction[]{(java.util.function.ToDoubleFunction<Remap.Phone>) p -> p.k, (java.util.function.ToDoubleFunction<Remap.Phone>) p -> p.cx, (java.util.function.ToDoubleFunction<Remap.Phone>) p -> p.top, (java.util.function.ToDoubleFunction<Remap.Phone>) p -> p.inset};
                    double[] med = new double[4];
                    for (int j = 0; j < 4; j++) { final int jj = j; double[] v = reads.stream().mapToDouble(fs[jj]).sorted().toArray(); med[j] = v[v.length / 2]; }
                    ph = new Remap.Phone(med[0], med[1], med[2], med[3]);
                }
                for (int i = 0; i < fxs.length; i++) {
                  int[] q = qs.get(i); runs++;
                  Vision.Result o0 = fo.get(i), r = null;
                  if (ph != null) { Remap.phoneCal = ph; r = Vision.analyze(Remap.apply(q, w, h)); }
                  boolean ok = r != null && r.screen == o0.screen && Math.abs(r.pollen - o0.pollen) <= 3 && r.prompt == o0.prompt && r.haste == o0.haste && r.hasteSlot == o0.hasteSlot && r.shiftLock == o0.shiftLock;
                  if (!ok) { bad++; if (devBad.add((String) d[0])) why.append(String.format(" | %s %dx%d k%.2f inset %.0f %s: %s", d[0], w, h, k, inset, fxs[i], ph == null ? "HUD not found" : String.format("%s bag %.0f/%.0f prompt %s/%s haste %d/%d lock %d/%d (%s)", r.screen, r.pollen, o0.pollen, r.prompt, o0.prompt, r.hasteSlot, o0.hasteSlot, r.shiftLock, o0.shiftLock, ph))); }
                }
              }
          }
          Remap.phoneCal = null;
          check(bad == 0, "phone list: " + phones.length + " screen sizes x 3 UI scales x 3 cutout insets x " + fxs.length + " frames = " + runs + " runs, " + (runs - bad) + " read like the S23" + why);
          // Roblox voice chat on: its top-left bar (with the mic) covers the Honey pill's left end. User screenshots
          // measured 89% instead of 94% and never found the HUD. Paint that dark bar over the pill on every phone size.
          int vruns = 0, vbad = 0; StringBuilder vwhy = new StringBuilder();
          for (Object[] d : phones) {
              int w = (int) d[1], h = (int) d[2];
              for (double km : new double[]{0.9, 1.0, 1.1}) {
                double k = h / 1080.0 * km;
                if (555 * k > w / 2.0 - 6 * k - 556 * k) continue;   // same rule as above: no real phone
                double pillL = w / 2.0 - 6 * k + (608 - 1164) * k, top = 66 * k;
                java.util.List<int[]> qs = new java.util.ArrayList<>(); java.util.List<Remap.Phone> reads = new java.util.ArrayList<>();
                for (int i = 0; i < fxs.length; i++) {
                    int[] q = phoneScreen(plPx.get(i), 2340, 1080, w, h, k, 0);
                    for (int y = (int) (top - 30 * k); y < (int) (top + 100 * k); y++) for (int x = (int) (pillL - 120 * k); x < (int) (pillL + 70 * k); x++)
                        if (x >= 0 && y >= 0 && x < w && y < h) q[y * w + x] = 0xFF1E1E1E;   // Roblox's bar: dark grey
                    qs.add(q); Remap.Phone p1 = Remap.locatePhone(q, w, h); if (p1 != null) reads.add(p1);
                }
                for (int i = 0; i < fxs.length; i++) {
                    vruns++;
                    Remap.Phone ph = i < reads.size() ? reads.get(i) : null;
                    Vision.Result o0 = fo.get(i), r = null;
                    if (ph != null) { Remap.phoneCal = ph; r = Vision.analyze(Remap.apply(qs.get(i), w, h)); }
                    boolean ok = ph != null && Math.abs(ph.k - k) < 0.015 * k && r.screen == o0.screen && Math.abs(r.pollen - o0.pollen) <= 3 && r.prompt == o0.prompt && r.haste == o0.haste && r.hasteSlot == o0.hasteSlot;
                    if (!ok) { vbad++; if (vwhy.length() < 400) vwhy.append(String.format(" | %s %dx%d k%.2f %s: %s", d[0], w, h, k, fxs[i], ph == null ? "HUD not found" : ph + (r == null ? "" : " " + r.screen + " bag " + Math.round(r.pollen)))); }
                }
              }
          }
          Remap.phoneCal = null;
          check(vbad == 0, "voice chat bar over the Honey pill: " + vruns + " runs on every phone size, " + (vruns - vbad) + " measured within 1.5% and read like the S23" + vwhy); }
        { // the user screenshots behind the fix (FireSnacks223, 2026-11-22, 2340x1080 phone, voice chat on, the HUD with
          // "/sec" rates and thinner pills): HUD found at ~94% in the field and in front of the hive, readings right
          String[][] vc = {{"vc_field_bag1.jpg", "GAME", "1", "NONE"}, {"vc_field_planter.jpg", "GAME", "0", "TAP_OTHER"},
                           {"vc_hive.jpg", "GAME", "0", "NONE"}, {"vc_hive_banner.jpg", "GAME", "0", "BANNER_BLUE"}};
          int n = 0, ok = 0; StringBuilder why = new StringBuilder();
          for (String[] c : vc) {
              File ff = new File("test/fixtures/" + c[0]); if (!ff.exists()) continue;
              BufferedImage im = ImageIO.read(ff); int w = im.getWidth(), h = im.getHeight(); int[] q = im.getRGB(0, 0, w, h, null, 0, w);
              Remap.Phone ph = Remap.locatePhone(q, w, h); n++;
              Vision.Result r = null; if (ph != null) { Remap.phoneCal = ph; r = Vision.analyze(Remap.apply(q, w, h)); }
              if (ph != null && Math.abs(ph.k - 0.937) < 0.01 && r.screen.name().equals(c[1]) && Math.round(r.pollen) == Integer.parseInt(c[2]) && r.prompt.name().equals(c[3])) ok++;
              else why.append(" | ").append(c[0]).append(": ").append(ph == null ? "HUD not found" : ph + " " + r.screen + " bag " + Math.round(r.pollen) + " " + r.prompt);
          }
          Remap.phoneCal = null;
          if (n > 0) check(ok == n, "voice-chat user screenshots: " + ok + "/" + n + " read right (scale 94%, GAME, bag, prompt incl. planter = TAP_OTHER)" + why); }
        { // 1.0.25-beta reset loop (Discord #bug-reports 2026-12-02, webhook frames, upscaled): "walked from the spawn but
          // the hives aren't in view (0.29)" with Tap Claim Hive on screen. The hive-view score stays under the pad
          // threshold on these gifted-bee hives, but the prompt reads, and the Engine now trusts the prompt (padPrompt).
          File ff = new File("test/fixtures/user_claim_weakview.png");
          if (ff.exists()) {
              BufferedImage im = ImageIO.read(ff); int w = im.getWidth(), h = im.getHeight(); int[] q = im.getRGB(0, 0, w, h, null, 0, w);
              Remap.Phone ph = Remap.locatePhone(q, w, h);
              Vision.Result r = null; double view = -1;
              if (ph != null) { Remap.phoneCal = ph; Remap.Out o = Remap.apply(q, w, h); r = Vision.analyze(o); view = NavGuard.hiveFacing(o.px, o.w, o.h, o.worldX0, Remap.W - o.worldX0); }
              Remap.phoneCal = null;
              check(r != null && r.screen == Vision.Screen.GAME && r.prompt == Vision.Prompt.TAP_CLAIM,
                    String.format("weak hive view on a claimable pad: Claim Hive read (hive view %.2f, pad threshold %.2f): the prompt, not the score, proves the pad", view, 0.35));
          }
        }
        { // idksterling FN, 2026-11-23 (1.0.13 said "still measuring this phone's HUD"): 2340x1080, crossed-out mic over
          // "Honey", bigger HUD (scale ~101%), standing at the hive
          File ff = new File("test/fixtures/vc_hive_mic.jpg");
          if (ff.exists()) {
              BufferedImage im = ImageIO.read(ff); int w = im.getWidth(), h = im.getHeight(); int[] q = im.getRGB(0, 0, w, h, null, 0, w);
              Remap.Phone ph = Remap.locatePhone(q, w, h); Vision.Result r = null;
              if (ph != null) { Remap.phoneCal = ph; r = Vision.analyze(Remap.apply(q, w, h)); }
              Remap.phoneCal = null;
              check(ph != null && Math.abs(ph.k - 1.01) < 0.02 && r.screen == Vision.Screen.GAME && Math.round(r.pollen) == 0,
                    "mic icon over Honey, HUD at 101%: " + (ph == null ? "HUD not found" : ph + " " + r.screen + " bag " + Math.round(r.pollen)));
          } }
        { // Galaxy A53 report 2026-11-24: Android's status bar over the game (dark band over the top 89 px) cut the pills
          // in half, the HUD was never found. 2400x1080 frames taken on the S23 with the screen size set to the A53's.
          File sb = new File("test/fixtures/statusbar_2400.png"), clean = new File("test/fixtures/phone_2400.png");
          if (sb.exists() && clean.exists()) {
              BufferedImage im = ImageIO.read(sb); int w = im.getWidth(), h = im.getHeight(); int[] q = im.getRGB(0, 0, w, h, null, 0, w);
              boolean before = Remap.locatePhone(q, w, h) == null; int[] qc = q.clone();
              int first = Remap.unscrim(q, w, h, 0); boolean untouched = java.util.Arrays.equals(q, qc);   // one frame alone: not lifted
              int band = Remap.unscrim(q, w, h, first); Remap.Phone ph = Remap.locatePhone(q, w, h);
              BufferedImage im2 = ImageIO.read(clean); int[] q2 = im2.getRGB(0, 0, w, h, null, 0, w), q2c = q2.clone();
              int band2 = Remap.unscrim(q2, w, h, 0);
              check(before && untouched && band > 80 && band < 100 && ph != null && Math.abs(ph.k - 1.0) < 0.02 && band2 == 0 && java.util.Arrays.equals(q2, q2c),
                    "status bar over the game: band " + band + " px lifted on the 2nd frame (1st untouched: " + untouched + "), HUD " + ph + "; no band on a clean frame (" + band2 + ")");
          } }
        { // taken hive: walk pad to pad (no respawn). Its net movement must equal spawn->`to` minus spawn->`from`, for
          // every pair of slots
          boolean ok = true; StringBuilder why = new StringBuilder();
          for (int sa = 1; sa <= 6; sa++) for (int sb = 1; sb <= 6; sb++) {
              double[] w = net(Moves.natroHiveToHive(sa, sb, 28)), ta = net(Moves.natroSpawnToHive(sa, 28)), tb = net(Moves.natroSpawnToHive(sb, 28));
              if (Math.abs(w[0] - (tb[0] - ta[0])) > 1 || Math.abs(w[1] - (tb[1] - ta[1])) > 1) { ok = false; why.append(" ").append(sa).append("->").append(sb); }
          }
          check(ok, "taken hive: walking pad to pad lands where the spawn walk to the new slot would, all 36 slot pairs" + why); }
        { // no-HUD mode: the counter reader never blocks Start; portrait, black screens and menus still do
          boolean ok = true; StringBuilder why = new StringBuilder();
          java.util.function.BiFunction<String, Boolean, Vision.Result> read = (f, phone) -> {
              try { BufferedImage im = ImageIO.read(new File("test/fixtures/" + f)); int w = im.getWidth(), h = im.getHeight(); int[] q = im.getRGB(0, 0, w, h, null, 0, w);
                    if (phone) Remap.phoneCal = Remap.locatePhone(q, w, h);
                    Vision.Result r = phone ? Vision.analyze(Remap.apply(q, w, h)) : Vision.analyze(q, w, h); Remap.phoneCal = null; return r; }
              catch (Exception e) { return null; } };
          Vision.Result game = read.apply("s23_newhud_beam.png", true), raw = read.apply("vc_169_phonehud.png", false), menu = read.apply("s23_newmenu_people.png", false);
          if (game != null) { ok &= Vision.startMode(false, game, 0.6, true) == Vision.Mode.HUD && Vision.startMode(true, game, 0.6, true) == Vision.Mode.NO_HUD; if (!ok) why.append(" game"); }
          if (raw != null) {   // the 16:9 frame read with no measurement: counters unread, the game is there
              boolean nh1 = raw.screen == Vision.Screen.UNKNOWN && Vision.startMode(false, raw, 0.6, true) == Vision.Mode.NO_HUD
                      && Vision.playable(raw, true) && !Vision.playable(raw, false) && Vision.startMode(false, raw, 0.6, false) == Vision.Mode.BLOCKED;
              ok &= nh1; if (!nh1) why.append(" unread=" + raw.screen);
          }
          if (menu != null) { boolean nh2 = menu.screen == Vision.Screen.MENU && Vision.startMode(true, menu, 0.6, true) == Vision.Mode.BLOCKED && !Vision.playable(menu, true); ok &= nh2; if (!nh2) why.append(" menu=" + menu.screen); }
          Vision.Result dark = new Vision.Result(); dark.screen = Vision.Screen.DARK; dark.w = 2340; dark.h = 1080;
          Vision.Result dim = new Vision.Result(); dim.w = 2340; dim.h = 1080; dim.meanLum = 5; dim.blackFrac = 0.97;   // UNKNOWN but black: not playable
          ok &= Vision.startMode(true, dark, 0.6, true) == Vision.Mode.BLOCKED && !Vision.playable(dim, true) && Vision.startMode(false, null, 0.6, true) == Vision.Mode.BLOCKED;
          check(ok, "no-HUD mode: HUD read = full mode, unread counters = no-HUD (or forced), portrait/menu/black screen still blocked" + why); }
        { // S23 2026-11-24: no-HUD mode, game recognised at 77% after a respawn was "not readable" 4x
          Vision.Result g = new Vision.Result(); g.screen = Vision.Screen.GAME; g.screenConf = 0.77; g.w = 2340; g.h = 1080; g.meanLum = 90;
          Vision.Result mn = new Vision.Result(); mn.screen = Vision.Screen.MENU; mn.screenConf = 0.9; mn.w = 2340; mn.h = 1080; mn.meanLum = 90;
          check(Vision.sure(g, true, 0.8) && !Vision.sure(g, false, 0.8) && !Vision.sure(mn, true, 0.8),
                "no-HUD mode accepts a weakly recognised game screen; HUD mode still needs 80%; a menu never counts"); }
        { // S23 2026-11-24: empty bag (0/100,347,000) with the floating panel's purple over the bar's right end read 93%
          Vision.Result pb = see("s23_panel_over_bag.png");
          check(pb.screen == Vision.Screen.GAME && pb.pollen >= 0 && pb.pollen < 3, "bag bar: colour after an empty stretch (the floating panel) isn't pollen: empty bag reads ~0%, not 93% (" + Math.round(pb.pollen) + "%)"); }
        { // Cight, #help 2026-11-23: a 1921x1085 (16:9) screen where Roblox draws the PHONE HUD; the tablet reader never
          // measured it ("waiting for the honey counter"). It must switch to the phone reader, and real tablets must not.
          File ff = new File("test/fixtures/vc_169_phonehud.png");
          if (ff.exists()) {
              BufferedImage im = ImageIO.read(ff); int w = im.getWidth(), h = im.getHeight(); int[] q = im.getRGB(0, 0, w, h, null, 0, w);
              boolean sw = Remap.phoneHud(q, w, h);
              Remap.phoneLikeW = w; Remap.phoneLikeH = h;
              Remap.Phone ph = Remap.locatePhone(q, w, h); Remap.phoneCal = ph;
              Vision.Result r = ph == null ? null : Vision.analyze(Remap.apply(q, w, h));
              Remap.phoneCal = null; Remap.phoneLikeW = Remap.phoneLikeH = 0;
              int falseSw = 0;
              for (String t : new String[]{"tab_field_middle.png", "tab_haste_x4.png", "tab_facing_hive.png", "tab_honey_12digits.png", "tab_menu.png"}) {
                  File tff = new File("test/fixtures/" + t); if (!tff.exists()) continue;
                  BufferedImage ti = ImageIO.read(tff); int tw = ti.getWidth(), tht = ti.getHeight();
                  if (Remap.phoneHud(ti.getRGB(0, 0, tw, tht, null, 0, tw), tw, tht)) falseSw++;
              }
              check(sw && r != null && r.screen == Vision.Screen.GAME && Math.round(r.pollen) == 0 && falseSw == 0,
                    "16:9 screen with the phone HUD switches to the phone reader and reads GAME, bag 0% (" + (r == null ? "not read" : r.screen + " " + Math.round(r.pollen) + "%") + "); Tab S9 FE frames never switch (" + falseSw + ")");
          } }
        { // foldables' inner screens and other tablets (Android 13+) use the tablet reader: the UI scale is measured from
          // the honey counter, then every reading must match the Tab S9 FE's
          Object[][] tabs = {{"Z Fold3-7 inner", 2176, 1812}, {"Pixel Fold inner", 2208, 1840}, {"Pixel 9/10 Pro Fold inner", 2152, 2076},
              {"OnePlus Open inner", 2440, 2268}, {"Tab S9 FE", 2304, 1440}, {"Tab S7/S8/S9/S10, Lenovo Idea Tab Plus", 2560, 1600}, {"Tab A8/A9+", 1920, 1200},
              {"Tab S9+/Ultra", 2800, 1752}, {"Pixel Tablet", 2560, 1600}, {"Lenovo/Xiaomi Pad 11 inch", 2000, 1200},
              {"Tab A9 / A7 Lite 8.7 inch", 1340, 800}, {"Tab S9/S10 Ultra", 2960, 1848}, {"Xiaomi Pad 6/7", 2880, 1800},
              {"OnePlus Pad (7:5)", 2800, 2000}, {"4:3 tablets", 2048, 1536}, {"16:9 phone 720p", 1280, 720}, {"16:9 phone 1080p", 1920, 1080}};
          String[] tfx = {"tab_field_middle.png", "tab_haste_x4.png", "tab_haste_x1.png", "tab_field_edge2.png", "tab_facing_hive.png"};
          int truns = 0, tbad = 0; StringBuilder twhy = new StringBuilder();
          for (Object[] d : tabs) {
              int w = (int) d[1], h = (int) d[2];
              for (String fx : tfx) {
                  File ff = new File("test/fixtures/" + fx); if (!ff.exists()) continue;
                  BufferedImage im = ImageIO.read(ff); int iw = im.getWidth(), ih = im.getHeight();
                  int[] px = im.getRGB(0, 0, iw, ih, null, 0, iw);
                  Remap.uiCal = 0; Vision.Result o0 = Vision.analyze(Remap.apply(px, iw, ih));
                  double k = h / (double) ih;
                  int[] q = tabletScreen(px, iw, ih, w, h, o0.prompt != Vision.Prompt.NONE);   // Roblox anchors: buff row at the left edge, counters centred
                  double u = Remap.calibrate(q, w, h); truns++;
                  Remap.uiCal = u > 0 ? u : 0;
                  Vision.Result r = Vision.analyze(Remap.apply(q, w, h));
                  // u == 0: the honey digits are too small to read there and the screen-height guess is used, which must read right too
                  boolean ok = r.screen == o0.screen && Math.abs(r.pollen - o0.pollen) <= 3 && r.prompt == o0.prompt && r.haste == o0.haste && r.hasteSlot == o0.hasteSlot;
                  if (!ok) { tbad++; twhy.append(String.format(" | %s %dx%d %s: UI %.2f (expected %.2f) %s/%s bag %.0f/%.0f prompt %s/%s haste %d/%d", d[0], w, h, fx, u, k, r.screen, o0.screen, r.pollen, o0.pollen, r.prompt, o0.prompt, r.hasteSlot, o0.hasteSlot)); }
              }
          }
          Remap.uiCal = 0;
          check(tbad == 0, "tablets & foldables: " + tabs.length + " screen sizes x " + tfx.length + " frames = " + truns + " runs, " + (truns - tbad) + " read like the Tab S9 FE" + twhy); }
        { // Bee Swarm's newer HUD (dark number boxes) with a light beam crossing the Pollen counter: live S23, 2026-11-22.
          // The pill search returned nothing, so phones never finished measuring ("can't calibrate" loop on Discord)
          File ff = new File("test/fixtures/s23_newhud_beam.png");
          if (ff.exists()) {
              BufferedImage im = ImageIO.read(ff); int iw = im.getWidth(), ih = im.getHeight(); int[] px = im.getRGB(0, 0, iw, ih, null, 0, iw);
              Remap.Phone ph = Remap.locatePhone(px, iw, ih);
              check(ph != null && ph.s23(iw, ih), "new HUD + beam over the Pollen counter: S23 layout found (" + ph + ")");
              int ok = 0, n = 0; StringBuilder why = new StringBuilder();
              for (double km : new double[]{0.85, 1.0, 1.15}) for (int[] d : new int[][]{{2400, 1080}, {1600, 720}, {3088, 1440}}) {
                  int w = d[0], h = d[1]; double k = h / 1080.0 * km;
                  if (590 * k > w / 2.0 - 6 * k - 556 * k) continue;   // the new top-left buttons (to x 590 on the S23) would sit on the Honey counter: no real phone
                  int[] q = phoneScreen(px, iw, ih, w, h, k, 0); n++;
                  Remap.Phone p2 = Remap.locatePhone(q, w, h);
                  if (p2 != null && Math.abs(p2.k - k) < 0.02 * k) ok++; else why.append(String.format(" %dx%d k%.2f:%s", w, h, k, p2));
              }
              check(ok == n, "new HUD on other phones: measured on " + ok + "/" + n + why);
          }
        }
        { // Roblox's newer menu (2026-11, live S23): every tab is a menu, so a respawn can find People from any of them
          String[][] menuWant = {{"s23_newmenu_people.png", "MENU"}, {"s23_newmenu_settings.png", "MENU"}, {"s23_newmenu_controls.png", "MENU"}, {"s23_newhud_hive.png", "GAME"}};
          StringBuilder menuGot = new StringBuilder(); boolean ok = true; int n = 0;
          for (String[] wv : menuWant) {
              File ff = new File("test/fixtures/" + wv[0]); if (!ff.exists()) continue; n++;
              BufferedImage im = ImageIO.read(ff); int iw = im.getWidth(), ih = im.getHeight();
              Remap.phoneCal = null; Vision.Result r = Vision.analyze(Remap.apply(im.getRGB(0, 0, iw, ih, null, 0, iw), iw, ih));
              ok &= r.screen.name().equals(wv[1]); menuGot.append(' ').append(wv[0].replace("s23_", "").replace(".png", "")).append('=').append(r.screen).append(r.menuPeople ? "(people)" : "");
          }
          if (n > 0) check(ok, "new Roblox menu recognized on every tab:" + menuGot); }
        { // Respawn by sight: the blue Resume in the menu (Respawn is just left of it) and the dialog's blue Respawn,
          // on phone and tablet frames; no blue button on game frames (fixed tap spots hit Leave on other screens)
          String[][] btnWant = {{"s23_newmenu_people.png", "menu"}, {"s23_kb_menu.png", "menu"}, {"s23_kb_respawn_dialog.png", "dialog"},
                  {"tab_respawn_dialog.png", "dialog"}, {"s23_newhud_hive.png", "none"}, {"s23_newhud_beam.png", "none"},
                  {"s23_kb_turn0.png", "none"}, {"tab_field_middle.png", "none"}, {"tab_facing_hive.png", "none"}, {"dark_scene_cannon.png", "none"}};
          boolean btnOk = true; StringBuilder btnR = new StringBuilder(); int n = 0;
          for (String[] t : btnWant) {
              File ff = new File("test/fixtures/" + t[0]); if (!ff.exists()) continue; n++;
              BufferedImage im = ImageIO.read(ff); int iw = im.getWidth(), ih = im.getHeight();
              int[] bb = Vision.blueButton(im.getRGB(0, 0, iw, ih, null, 0, iw), iw, ih);
              String kind = bb == null ? "none" : (bb[0] + bb[1]) / 2.0 > 0.55 * iw && (bb[2] + bb[3]) / 2.0 < 0.6 * ih ? "menu" : (bb[0] + bb[1]) / 2.0 < 0.5 * iw ? "dialog" : "other";
              btnOk &= kind.equals(t[1]); btnR.append(' ').append(t[0].replace(".png", "")).append('=').append(kind);
          }
          if (n > 0) check(btnOk, "respawn buttons found by sight:" + btnR); }
        { // phones: pollen coming in, read from the Pollen counter's digits (was tablet-only): 0 -> 14,432 is a change,
          // the same 14,432 with the bees and scenery moving behind the box is not (live S23 frames)
          File fa = new File("test/fixtures/s23_newhud_beam.png"), fb = new File("test/fixtures/s23_newhud_hive.png"), fc = new File("test/fixtures/s23_newhud_hive2.png");
          if (fa.exists() && fb.exists() && fc.exists()) {
              boolean[][] sg = new boolean[3][];
              File[] fs = {fa, fb, fc};
              for (int k = 0; k < 3; k++) { BufferedImage im = ImageIO.read(fs[k]); int iw = im.getWidth(), ih = im.getHeight(); sg[k] = Vision.pollenTextS23(im.getRGB(0, 0, iw, ih, null, 0, iw), iw, ih); }
              int lim = Math.max(10, sg[0].length / 400), dChange = Vision.textDiff(sg[0], sg[1]), dSame = Vision.textDiff(sg[1], sg[2]);
              check(dChange > lim && dSame <= lim, "phone pollen digits: 0 -> 14,432 differs by " + dChange + " px, same value with scenery moving " + dSame + " px (limit " + lim + ")");
          }
        }
        { // auto re-measure needs the counters found anywhere: they must be found on tablet and foldable screens too
          int found = 0, runs = 0; StringBuilder miss = new StringBuilder();
          for (Object[] d : new Object[][]{{2304, 1440}, {2176, 1812}, {2800, 1752}, {1920, 1200}})
              for (String fx : new String[]{"tab_field_middle.png", "tab_haste_x4.png", "tab_facing_hive.png"}) {
                  File ff = new File("test/fixtures/" + fx); if (!ff.exists()) continue;
                  BufferedImage im = ImageIO.read(ff); int iw = im.getWidth(), ih = im.getHeight(), w = (int) d[0], h = (int) d[1];
                  int[] q = tabletScreen(im.getRGB(0, 0, iw, ih, null, 0, iw), iw, ih, w, h);
                  runs++; if (Remap.hudVisible(q, w, h)) found++; else miss.append(' ').append(w).append('x').append(h).append(' ').append(fx);
              }
          check(found == runs, "auto re-measure: Honey/Pollen counters found anywhere on " + found + "/" + runs + " tablet screens" + miss); }
        { // the game's own message names the field: Pine Tree Forest vs another field, read from the newest message
          String[][] msgWant = {{"tab_field_middle.png", "PINE_TREE"}, {"tab_field_edge2.png", "PINE_TREE"}, {"tab_roses_messages.png", "OTHER_FIELD"},
                             {"tab_field_night.png", "NONE"}, {"tab_field_wrong.png", "NONE"}, {"tab_under_tree.png", "NONE"}, {"tab_spawn_view.png", "NONE"}};
          StringBuilder r = new StringBuilder(); boolean ok = true;
          for (String[] wv : msgWant) {
              BufferedImage im = ImageIO.read(new File("test/fixtures/" + wv[0])); int iw = im.getWidth(), ih = im.getHeight();
              FieldMessages.Said said = FieldMessages.read(im.getRGB(0, 0, iw, ih, null, 0, iw), iw, ih);
              ok &= said.name().equals(wv[1]); r.append(' ').append(wv[0].replace("tab_", "").replace(".png", "")).append('=').append(said);
          }
          int bad = 0, n = 0;   // no other fixture may claim a field it doesn't show
          for (File f : new File("test/fixtures").listFiles()) {
              if (!f.getName().startsWith("tab_")) continue;
              BufferedImage im = ImageIO.read(f); int iw = im.getWidth(), ih = im.getHeight(); n++;
              FieldMessages.Said said = FieldMessages.read(im.getRGB(0, 0, iw, ih, null, 0, iw), iw, ih);
              if (said == FieldMessages.Said.OTHER_FIELD && !f.getName().equals("tab_roses_messages.png")) bad++;
          }
          check(ok && bad == 0, "game messages name the field:" + r + " (" + n + " frames, " + bad + " wrong 'other field')"); }
        // ---- sprinkler: learned from a before/after pair, then found again elsewhere (synthetic sprinkler on a real field frame)
        { BufferedImage fm = ImageIO.read(new File("test/fixtures/tab_field_middle.png"));
          Remap.Out o = Remap.apply(fm.getRGB(0, 0, fm.getWidth(), fm.getHeight(), null, 0, fm.getWidth()), fm.getWidth(), fm.getHeight());
          int W = Remap.W, H = Remap.H;
          int[] before = o.px.clone(), after = o.px.clone(), moved = o.px.clone();
          drawSprinkler(after, W, 1170, 430); drawSprinkler(moved, W, 860, 560);
          com.iipxp.beemacro.SprinklerFinder sf = com.iipxp.beemacro.SprinklerFinder.learn(before, after, W, H, 585, 194, 1755, 760);
          double[] at = sf == null ? null : sf.locate(moved, W, H, 172, H - 60, 0.8), none = sf == null ? null : sf.locate(before, W, H, 172, H - 60, 0.8);
          System.out.println("      sprinkler learned " + (sf == null ? "-" : sf.learnedW + "x" + sf.learnedH + " at " + sf.learnedX + "," + sf.learnedY)
                  + ", found at " + (at == null ? "-" : String.format(java.util.Locale.US, "%.0f,%.0f score %.2f", at[0], at[1], at[2])) + ", on the empty field: " + (none == null ? "none" : String.format(java.util.Locale.US, "%.0f,%.0f %.2f", none[0], none[1], none[2])));
          StringBuilder fps = new StringBuilder();   // and no false sprinkler on any other real frame
          for (File fx : new File("test/fixtures").listFiles((dd, nm) -> nm.startsWith("tab_") && nm.endsWith(".png"))) {
              BufferedImage im2 = ImageIO.read(fx);
              Remap.Out o2 = Remap.apply(im2.getRGB(0, 0, im2.getWidth(), im2.getHeight(), null, 0, im2.getWidth()), im2.getWidth(), im2.getHeight());
              double[] sfp = o2.tablet && sf != null ? sf.locate(o2.px, W, H, 172, H - 60, 0.8) : null;
              if (sfp != null) fps.append(fx.getName()).append(String.format(java.util.Locale.US, "=%.2f ", sfp[2]));
          }
          check(fps.length() == 0, "sprinkler: no false sprinkler on any of the real tablet frames " + fps);
          check(sf != null && Math.abs(sf.learnedX + sf.learnedW / 2.0 - 1170) < 12 && at != null && Math.hypot(at[0] - 860, at[1] - 560) < 16 && none == null,
                "sprinkler: learned from before/after frames, found again after moving, nothing found on the empty field"); }
        // ---- S23 phone with the emulated keyboard (live frames 2026-11-21): same menu as touch mode, read as before
        { Vision.Result km = see("s23_kb_menu.png"), kd = see("s23_kb_respawn_dialog.png"), kh = see("s23_kb_hive.png");
          check(km.screen == Vision.Screen.MENU && kd.screen == Vision.Screen.RESPAWN_DIALOG && kh.screen == Vision.Screen.GAME && kh.prompt == Vision.Prompt.BANNER_BLUE,
                "phone keyboard mode: Esc menu, respawn dialog and hive banner recognised (" + km.screen + ", " + kd.screen + ", " + kh.screen + "/" + kh.prompt + ")"); }
        // ---- phone perspective: the world readers look through the tablet-shaped window, and skip our own panel
        { java.util.List<int[]> panel = java.util.Collections.singletonList(new int[]{1670, 170, 2340, 830});   // the overlay on the S23 frames
          double[] f = new double[2]; String[] nm = {"s23_kb_turn0.png", "s23_kb_turn1.png"};
          for (int i = 0; i < 2; i++) { BufferedImage im = ImageIO.read(new File("test/fixtures/" + nm[i])); Remap.Out o = Remap.apply(im.getRGB(0, 0, im.getWidth(), im.getHeight(), null, 0, im.getWidth()), im.getWidth(), im.getHeight());
              f[i] = NavGuard.hiveFacing(o.px, o.w, o.h, o.worldX0, o.w - o.worldX0, panel); }
          BufferedImage tw = ImageIO.read(new File("test/fixtures/s23_kb_turn0.png")); Remap.Out to = Remap.apply(tw.getRGB(0, 0, tw.getWidth(), tw.getHeight(), null, 0, tw.getWidth()), tw.getWidth(), tw.getHeight());
          check(!to.tablet && Math.abs(to.worldX0 - 306) < 1 && f[0] >= 0.18 && f[1] < 0.05,
                String.format(java.util.Locale.US, "phone: world window 306..2034 like the tablet; hives seen at the right angle %.2f, not past it %.2f", f[0], f[1])); }
        // ---- phone camera reset by eye: far out, the hive row is centred only in the right direction; zoomed in there = pad view
        { java.util.List<int[]> pnl = java.util.Collections.singletonList(new int[]{1680, 237, 2340, 850});
          double[] v = new double[3]; String[] nm = {"s23_far_turn0.png", "s23_far_turn1.png", "s23_zoomed_pad.png"};
          for (int i = 0; i < 3; i++) { BufferedImage im = ImageIO.read(new File("test/fixtures/" + nm[i])); Remap.Out o = Remap.apply(im.getRGB(0, 0, im.getWidth(), im.getHeight(), null, 0, im.getWidth()), im.getWidth(), im.getHeight());
              v[i] = i < 2 ? NavGuard.goldRow(o.px, o.w, o.h, o.worldX0, o.w - o.worldX0, pnl) : NavGuard.hiveFacing(o.px, o.w, o.h, o.worldX0, o.w - o.worldX0, pnl); }
          check(v[0] > 0.2 && v[1] < 0.12 && v[2] >= 0.35, String.format(java.util.Locale.US,
                "phone camera: hive row %.2f facing the hives vs %.2f side-on; zoomed in there the pad view reads %.2f (≥ 0.35)", v[0], v[1], v[2])); }
        // ---- sprinkler on a phone frame (S23 in Pepper, not remapped): same learn / find, box sized from the height
        { BufferedImage pf = ImageIO.read(new File("test/fixtures/s23_pepper_field.png"));
          int pw = pf.getWidth(), ph = pf.getHeight(); int[] pbase = pf.getRGB(0, 0, pw, ph, null, 0, pw);
          int[] bef = pbase.clone(), aft = pbase.clone(), mov = pbase.clone();
          drawSprinkler(aft, pw, 1100, 420); drawSprinkler(mov, pw, 800, 600);
          int half = (int) (0.54 * ph);
          com.iipxp.beemacro.SprinklerFinder ps = com.iipxp.beemacro.SprinklerFinder.learn(bef, aft, pw, ph, pw / 2 - half, (int) (0.18 * ph), pw / 2 + half, 760);
          double[] pa = ps == null ? null : ps.locate(mov, pw, ph, (int) (0.16 * ph), ph - 60, 0.8), pn = ps == null ? null : ps.locate(bef, pw, ph, (int) (0.16 * ph), ph - 60, 0.8);
          check(ps != null && pa != null && Math.hypot(pa[0] - 800, pa[1] - 600) < 16 && pn == null,
                "phone sprinkler: learned on the S23 Pepper frame, found again after moving" + (pa == null ? "" : String.format(java.util.Locale.US, " (%.0f,%.0f score %.2f)", pa[0], pa[1], pa[2])) + ", nothing on the empty field"); }
        // ---- walking routes for every field (Natro's gtf-/wf- files, walk branch)
        { StringBuilder bad = new StringBuilder(); int n = 0;
          for (String[] f : com.iipxp.beemacro.Routes.FIELDS) for (String kind : new String[]{"gtf-", "wf-"}) for (int slot = 1; slot <= 6; slot++) {
              try {
                  String rs = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/" + kind + f[0] + ".ahk")), "UTF-8");
                  if (com.iipxp.beemacro.Routes.steps(rs, slot, 33.35).isEmpty()) bad.append(kind).append(f[0]).append(" empty ");
                  n++;
              } catch (Exception e) { bad.append(kind).append(f[0]).append(" slot ").append(slot).append(": ").append(e.getMessage()).append(' '); }
          }
          check(bad.length() == 0, "routes: all " + n + " field routes (17 fields × to/from × 6 hive slots) read " + bad);
          String gp = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/paths/gtf-pinetree.ahk")), "UTF-8");
          java.util.List<Moves.Step> ours = new java.util.ArrayList<>(Moves.natroToRamp(2, 33.35)); ours.addAll(Moves.natroToPine(33.35));
          check(String.valueOf(com.iipxp.beemacro.Routes.steps(gp, 2, 33.35)).equals(String.valueOf(ours)), "routes: Natro's gtf-pinetree read by Routes = our live-tested Pine Tree route, step for step"); }
        // ---- other screens: UI scale measured from the honey counter, then every HUD piece placed by its anchor
        { BufferedImage hp = ImageIO.read(new File("test/fixtures/tab_hive_prompt.png"));
          double u1 = Remap.calibrate(hp.getRGB(0, 0, 2304, 1440, null, 0, 2304), 2304, 1440);
          check(Math.abs(u1 - 1) < 0.005, "screen: the Tab S9 FE measures as UI scale 1.0 (" + String.format("%.4f", u1) + ")"); }
        { int n = 0; StringBuilder bad = new StringBuilder();   // every S9 FE frame with a readable counter must measure 1.0
          for (File fx : new File("test/fixtures").listFiles((dd, nm) -> nm.startsWith("tab_") && nm.endsWith(".png"))) {
              BufferedImage im = ImageIO.read(fx); int[] cpx = im.getRGB(0, 0, im.getWidth(), im.getHeight(), null, 0, im.getWidth());
              double uu = Remap.calibrate(cpx, im.getWidth(), im.getHeight());
              if (uu == 0) continue; n++;
              if (Math.abs(uu - 1) > 0.01) bad.append(fx.getName()).append('=').append(String.format("%.3f", uu)).append(' ');
          }
          check(n >= 20 && bad.length() == 0, "screen: all " + n + " S9 FE frames calibrate to 1.0, 11 and 12 digit honey (live 91.6% failure) " + bad); }
        String sc1 = screenCheck("tab_hive_prompt.png", 0.8, 1152, 16.26);
        check(sc1.startsWith("ok") && sc1.contains("TAP_BLUE") && sc1.endsWith("69237825773"), "screen: 1843x1152 at UI scale 0.8 calibrated, pollen + prompt + honey read: " + sc1);
        String sc2 = screenCheck("tab_hive_prompt.png", 1.0, 1296, 16.26);
        check(sc2.startsWith("ok") && sc2.contains("TAP_BLUE"), "screen: 16:9 2304x1296 (height guess would be 0.9) calibrated to 1.0: " + sc2);
        String sc3 = screenCheck("tab_field_wrong.png", 1.15, 1656, -99);
        check(sc3.contains("scale 1.1") && sc3.endsWith("374721818022"), "screen: 2650x1656 at UI scale 1.15, honey read: " + sc3);
        check(honeyOf("tab_haste_x4.png") == 74270659791L && honeyOf("tab_field_wrong.png") == 374721818022L, "honey counter read exactly (74,270,659,791 and 374,721,818,022)");
        List<Moves.Step> toPine = Moves.natroToPine(33.35);
        check(toPine.size() == 11 && toPine.get(1).type == 'R' && toPine.get(1).count == 4, "route: walk to Pine Tree keeps Natro's steps and its 180° turn");

        Vision.Result h4 = tab("tab_haste_x4.png");
        check(h4.haste && (h4.hasteStacks == 4 || h4.hasteStacks == -1), "tablet: Haste x4 is never taken for a lower count (read " + h4.hasteStacks + "; -1 = wait it out)");
        Vision.Result h1 = tab("tab_haste_x1.png"), h3 = tab("tab_haste_x3.png");
        check(h1.haste && h1.hasteStacks == 1 && h3.haste && (h3.hasteStacks == 3 || h3.hasteStacks == -1) && !tab("tab_facing_hive.png").haste, "tablet: Haste found with its stack count (" + h1.hasteStacks + ", " + h3.hasteStacks + "), absent when not active");

        // ---- Profile round trip
        File dir = Files.createTempDirectory("bm").toFile();
        Profile p = Profile.load(dir);
        { // key sender status: an older sender (no "+pN") must read as older than this app, so Start restarts it
          int[] pr = {0};
          String e2 = com.iipxp.beemacro.SenderStatus.parse("ok hid tool (keyboard 12, mouse 12) +hk +p2", pr); int p2 = pr[0];
          String e1 = com.iipxp.beemacro.SenderStatus.parse("ok uhid (keyboard 22, mouse 0) +hk", pr); int p1 = pr[0];
          String e0 = com.iipxp.beemacro.SenderStatus.parse("ok hid tool (keyboard 12, mouse 12)", pr); int p0 = pr[0];
          String en = com.iipxp.beemacro.SenderStatus.parse("denied", pr); int pn = pr[0];
          check(p2 == 2 && "hid tool (keyboard 12, mouse 12)".equals(e2) && p1 == 1 && "uhid (keyboard 22, mouse 0)".equals(e1)
                  && p0 == 0 && "hid tool (keyboard 12, mouse 12)".equals(e0) && en == null && pn == 0 && com.iipxp.beemacro.SenderStatus.PROTO > 1,
                  "key sender status: protocol read (2 / old +hk = 1 / none = 0), emulator text kept, older senders get restarted"); }
        check(Profile.file(dir).exists() && p.backpackThreshold == 90 && p.hiveSlot == 3, "profile created with defaults");
        // Smallest width: phones 360 (S23 1080 px -> 480 dpi), tablets the Tab S9 FE's 823 (its own 280 dpi: Android
        // rounds 822.86 up, read live sw823dp); every phone and tablet short side lands on its target exactly or within 1
        boolean swOk = Profile.densityFor(1080, Profile.PHONE_SW) == 480 && Profile.densityFor(1440, Profile.TABLET_SW) == 280 && Profile.swOf(1440, 280) == 823;
        for (int sp : new int[]{720, 1080, 1116, 1200, 1220, 1240, 1264, 1344, 1440}) swOk &= Math.abs(Profile.swOf(sp, Profile.densityFor(sp, Profile.PHONE_SW)) - 360) <= 1;
        for (int sp : new int[]{800, 1200, 1440, 1600, 1752, 1812, 1848, 2000}) swOk &= Math.abs(Profile.swOf(sp, Profile.densityFor(sp, Profile.TABLET_SW)) - 823) <= 3;   // small tablets: one dpi step is ~5 dp
        check(swOk, "smallest width: S23 360 dp = 480 dpi, Tab S9 FE 823 dp = its own 280 dpi (Android rounds), phones within 1 dp, tablets within 3");
        { // every key as a USB keyboard report: W=0x1A A=0x04 S=0x16 D=0x07, Esc 0x29, Enter 0x28, Space 0x2C, E 0x08, R 0x15,
          // 1 0x1E, 0 0x27, , 0x36, . 0x37, PgUp 0x4B, PgDn 0x4E, I 0x0C, O 0x12; Shift is the modifier bit; max 6 keys
          boolean ok = HidKeys.usage(51) == 0x1A && HidKeys.usage(29) == 0x04 && HidKeys.usage(47) == 0x16 && HidKeys.usage(32) == 0x07
                  && HidKeys.usage(111) == 0x29 && HidKeys.usage(66) == 0x28 && HidKeys.usage(62) == 0x2C && HidKeys.usage(33) == 0x08 && HidKeys.usage(46) == 0x15
                  && HidKeys.usage(8) == 0x1E && HidKeys.usage(7) == 0x27 && HidKeys.usage(55) == 0x36 && HidKeys.usage(56) == 0x37
                  && HidKeys.usage(92) == 0x4B && HidKeys.usage(93) == 0x4E && HidKeys.usage(37) == 0x0C && HidKeys.usage(43) == 0x12 && HidKeys.usage(3) == 0;
          byte[] r = HidKeys.report(java.util.Arrays.asList(51, 32, HidKeys.SHIFT_LEFT));
          ok &= r.length == 9 && r[0] == 1 && r[1] == 0x02 && r[3] == 0x1A && r[4] == 0x07 && r[5] == 0;
          byte[] r8 = HidKeys.report(java.util.Arrays.asList(29, 30, 31, 32, 33, 34, 35, 36));
          ok &= r8[8] == 0x09 && HidKeys.report(new java.util.ArrayList<Integer>())[3] == 0;
          check(ok, "keys as USB keyboard reports: W/A/S/D, Esc, Enter, Space, E, R, numbers, camera, zoom mapped; Shift = modifier; 6 keys max"); }
        check(Profile.normLink("Join my server: http://roblox.com/share?code=ab12&type=Server thanks").equals("https://www.roblox.com/share?code=ab12&type=Server")
                && Profile.normLink("roblox://experiences/start?placeId=1537690962").equals("roblox://experiences/start?placeId=1537690962")
                && p.serverLinkDraft.isEmpty() && p.webhookDraft.isEmpty() && !p.setupDone && p.setupStep == 0 && !p.moveSpeedTyped,
              "server link: picked out of a pasted message, https + www; typing drafts start empty; new players start in the setup wizard");
        { // "Send report to the developer": only the Honey/Pollen band leaves the phone, the log is redacted and capped
          boolean ok = true; StringBuilder why = new StringBuilder();
          for (String[] c : new String[][]{{"s23_newhud_beam.png", "phone"}, {"vc_hive_mic.jpg", "phone"}, {"tab_field_middle.png", "tablet"}}) {
              File ff = new File("test/fixtures/" + c[0]); if (!ff.exists()) continue;
              BufferedImage im = ImageIO.read(ff); int w = im.getWidth(), h = im.getHeight(); int[] q = im.getRGB(0, 0, w, h, null, 0, w);
              if (c[1].equals("phone")) Remap.phoneCal = Remap.locatePhone(q, w, h); else Remap.uiCal = Remap.calibrate(q, w, h);
              int[] b = Report.hudBand(w, h);
              // the counters' white pill ends must be inside, and nothing below the buff row / above-HUD world beyond a thin strip
              double pl = c[1].equals("phone") ? Remap.phoneCal.cxX(615) : Remap.cx(560, w, Remap.u(h)), pr = c[1].equals("phone") ? Remap.phoneCal.cxX(1708) : Remap.cx(1720, w, Remap.u(h));
              boolean good = b != null && b[0] <= pl && b[2] >= pr && b[3] - b[1] <= 0.13 * h && b[2] - b[0] <= 0.6 * w && Report.crop(q, w, b).length == (b[2] - b[0]) * (b[3] - b[1]);
              if (!good) { ok = false; why.append(" | ").append(c[0]).append(b == null ? " null" : " " + java.util.Arrays.toString(b)); }
              Remap.phoneCal = null; Remap.uiCal = 0;
          }
          ok &= Report.hudBand(1080, 2340) == null;                        // portrait (Silly Macro's own screen): never cropped
          int[] fb = Report.hudBand(2400, 1080); ok &= fb != null && fb[3] <= 0.14 * 1080 + 1;   // not measured yet: top strip only
          StringBuilder big = new StringBuilder("player me@mail.com\n"); while (big.length() < 400_000) big.append("vision: 1.0 fps, last frame 32 ms\n");
          String lg = Report.log(big.toString());
          ok &= !Report.log("a me.x+y@gmail.com b").contains("@") && lg.length() <= Report.MAX_LOG_CHARS && Report.docBytes(lg, Report.MAX_IMAGE_BYTES) < 1_048_576;
          check(ok, "report: counter band only (S23, voice-chat phone, tablet), portrait never, log emails hidden + capped, document under 1 MiB" + why); }
        check(p.autoHiveSlot && java.util.Arrays.equals(Profile.slotOrder(3), new int[]{3, 2, 4, 1, 5, 6})
                && java.util.Arrays.equals(Profile.slotOrder(1), new int[]{1, 3, 2, 4, 5, 6})
                && java.util.Arrays.equals(Profile.slotOrder(6), new int[]{6, 3, 2, 4, 1, 5}),
              "taken hive: your slot first, then 3 and the slots nearest it (auto-pick on by default)");
        p.backpackThreshold = 85; p.hiveConfirmed = true; p.pxPer45 = 340; p.save(dir);
        Profile q = Profile.load(dir);
        check(q.backpackThreshold == 85 && q.hiveConfirmed && q.pxPer45 == 340, "profile persists across reload");
        check(Profile.DW_FDC == 0.2 && Profile.HW_FDC == 0.3 && Profile.CR_FDC == 0.3 && Profile.DW_ALIGN == 1.5 && Profile.HW_ALIGN == 1.5, "Skillet calibration originals intact");

        System.out.println(fails == 0 ? "\nALL TESTS PASSED" : "\n" + fails + " TEST(S) FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    static FieldMap.Read fieldOf(String f) throws Exception {
        BufferedImage im = ImageIO.read(new File("test/fixtures/" + f));
        Remap.Out o = Remap.apply(im.getRGB(0, 0, im.getWidth(), im.getHeight(), null, 0, im.getWidth()), im.getWidth(), im.getHeight());
        FieldMap.Read r = FieldMap.analyze(o.px, o.w, o.h, o.worldX0, Remap.W - o.worldX0);
        System.out.println("      " + f + ": " + r);
        return r;
    }

    /** A drawn field: flowers on grass inside the rectangle (cells), hedge outside, optional grey blob hiding the ground. */
    static FieldMap.Read drawnField(int l, int t, int r, int b, boolean blob) {
        int w = 2340, h = 1080; int[] px = new int[w * h];
        double cw = w / (double) FieldMap.CW, ch = h / (double) FieldMap.CH;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int cx = (int) (x / cw), cy = (int) (y / ch);
            boolean in = cx >= l && cx < r && cy >= t && cy < b;
            boolean petal = (x % 40) < 22 && (y % 40) < 22;
            px[y * w + x] = !in ? ((x + y) % 7 < 3 ? 0xFF103A18 : 0xFF1C5A28) : petal ? 0xFF2040E0 : 0xFF3C9A44;
            if (blob && Math.hypot(x - w * .35, y - h * .5) < 150) px[y * w + x] = 0xFFB08AD0 & 0xFF555577 | 0xFF000000;
        }
        return FieldMap.analyze(px, w, h, 0, w);
    }

    static void fieldMapTests() throws Exception {
        FieldMap.Read mid = fieldOf("tab_field_middle.png"), hedge = fieldOf("tab_field_outside.png"), edge = fieldOf("tab_field_edge2.png");
        { boolean okW = fieldOf("tab_field_wrong.png").wrongField && fieldOf("tab_other_field.png").wrongField;
          StringBuilder fp = new StringBuilder();
          for (String pf : new String[]{"tab_field_middle.png", "tab_field_edge2.png", "tab_field_night.png", "tab_pine_high.png", "tab_pinetree_zoomed.png", "tab_field_outside.png"})
              if (fieldOf(pf).wrongField) fp.append(pf).append(' ');
          check(okW && fp.length() == 0, "field map: another field is flagged WRONG (reset while farming), no Pine Tree frame is " + fp); }
        check(mid.state == FieldMap.State.INSIDE && mid.ring > .8 && mid.nearest() > 10, "field map: middle of Pine Tree, honey tiles and bees are not edges");
        check(hedge.state == FieldMap.State.OUTSIDE, "field map: standing on the hedge reads as outside");
        check(edge.state == FieldMap.State.INSIDE && edge.left <= 3, "field map: hedge close on the left is measured (" + edge + ")");
        check(fieldOf("tab_field_wrong.png").state != FieldMap.State.INSIDE, "field map: the red-flower field next door is not Pine Tree");
        check(fieldOf("tab_field_night.png").state == FieldMap.State.INSIDE, "field map: Pine Tree at night is still read as the field");
        boolean sizes = true;
        for (int[] f : new int[][]{{4, 3, 36, 21}, {14, 8, 34, 20}, {2, 6, 25, 22}, {10, 2, 30, 16}}) {
            FieldMap.Read r = drawnField(f[0], f[1], f[2], f[3], false);
            int pi = FieldMap.CW / 2, pj = FieldMap.CH / 2;
            // an edge in the last 3 columns of the view is not yet confirmed, so it may read as none
            sizes &= (f[0] < 3 ? r.left == FieldMap.NO_EDGE : Math.abs(r.left - (pi - f[0])) <= 2) && Math.abs(r.right - (f[2] - pi)) <= 2 && r.state == FieldMap.State.INSIDE;
            System.out.println("      drawn field " + java.util.Arrays.toString(f) + ": " + r);
        }
        check(sizes, "field map: edge distances are right for fields of different sizes and positions");
        FieldMap.Read clear = drawnField(0, 0, 40, 24, false), hidden = drawnField(0, 0, 40, 24, true);
        check(clear.nearest() == FieldMap.NO_EDGE && hidden.left == FieldMap.NO_EDGE, "field map: something hiding the ground is not taken for an edge");

        FieldMap.Tracker tr = new FieldMap.Tracker();
        FieldMap.Read good = drawnField(4, 3, 36, 21, false), bad = drawnField(19, 11, 22, 13, false);
        tr.add(good, 1000); tr.add(good, 1100); tr.add(bad, 1200); tr.add(good, 1300); tr.add(good, 1400);
        FieldMap.Read st = tr.steady(1450);
        check(st != null && st.state == FieldMap.State.INSIDE && tr.steady(3000) == null, "field map: one bad frame is ignored, stale readings are not used");

        // long simulated sessions: pattern steps with a sideways bias and random error, screen view limited to 18 cells
        boolean stayed = true; long total = 0; int flips = 0;
        for (int[] size : new int[][]{{26, 22}, {40, 30}, {64, 30}}) for (double speed : new double[]{1, 1.4, 2}) for (double bias : new double[]{.15, -.3}) {
            java.util.Random rnd = new java.util.Random(size[0] * 31L + (long) (speed * 10));
            FieldMap.Controller c = new FieldMap.Controller();
            double x = size[0] / 2.0, y = size[1] / 2.0; long now = 0, lastDxAt = -99999; int lastDx = 0;
            for (int k = 0; k < 40_000; k++, total++) {
                now += 400;
                FieldMap.Read r = new FieldMap.Read(); r.state = FieldMap.State.INSIDE;
                r.left = see(x); r.right = see(size[0] - x); r.down = see(y); r.up = see(size[1] - y);
                FieldMap.Controller.Move m = c.update(r, now, speed);
                if (m != null) { double d = m.ms * speed / 120.0; x += m.x * d; y += m.y * d; if (m.x != 0 && m.x == -lastDx && now - lastDxAt < 2500) flips++; if (m.x != 0) { lastDx = m.x; lastDxAt = now; } }
                int sx = rnd.nextInt(3) - 1, sy = rnd.nextInt(3) - 1; double len = new double[]{1.5, 3, 6}[rnd.nextInt(3)];
                if (!FieldMap.blocked(r, sx, sy, FieldMap.stepLimit(len))) { x += sx * len + bias; y += sy * len + rnd.nextGaussian() * .1; }
                if (x < 0 || y < 0 || x > size[0] || y > size[1]) stayed = false;
            }
        }
        check(stayed, "field control: never left the field in " + total + " simulated steps (3 field sizes, 3 speeds, drift both ways)");
        check(flips == 0, "field control: never reverses a correction within 2.5 s (" + flips + ")");
    }
    static int see(double d) { return d > 18 ? FieldMap.NO_EDGE : (int) d; }

    /** Other-device check: the S9 FE frame resized smoothly to scale k, then cut to newH rows from the top
     *  (keeps the top HUD where Roblox anchors it; models a screen with a different shape). */
    static int[][] otherScreen(String f, double k, int newH) throws Exception {
        BufferedImage im = ImageIO.read(new File("test/fixtures/" + f));
        int w = (int) Math.round(im.getWidth() * k), h = (int) Math.round(im.getHeight() * k);
        BufferedImage sc = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);   // smooth resize, like text drawn at that size
        sc.getGraphics().drawImage(im.getScaledInstance(w, h, java.awt.Image.SCALE_AREA_AVERAGING), 0, 0, null);
        int[] px = sc.getRGB(0, 0, w, newH, null, 0, w);
        return new int[][]{px, {w, newH}};
    }
    static String screenCheck(String f, double k, int newH, double wantPollen) throws Exception {
        int[][] o = otherScreen(f, k, newH); int w = o[1][0], h = o[1][1];
        Remap.uiCal = 0;
        double u = Remap.calibrate(o[0], w, h);
        Remap.uiCal = u;
        Vision.Result r = Vision.analyze(Remap.apply(o[0], w, h));
        long hv = com.iipxp.beemacro.HoneyOcr.read(o[0], w, h);
        Remap.uiCal = 0;
        String s = String.format(java.util.Locale.US, "%dx%d scale %.3f (true %.3f) pollen %.1f%% prompt %s honey %d", w, h, u, k, r.pollen, r.prompt, hv);
        System.out.println("      " + s);
        return Math.abs(u - k) < 0.01 * k && Math.abs(r.pollen - wantPollen) < 1.5 && r.pollenConf > 0.8 ? "ok " + s : "BAD " + s;
    }

    /** A made-up sprinkler (grey body, dark centre, four gold nozzles) drawn into a frame, for the finder test. */
    /** The S23 frame as another phone would show it: scaled by k and placed at offset ox (wider screens pad the sides). */
    static int[] otherPhone(int[] px, int w, int h, double k, int ow, int oh, int ox) {
        int[] out = new int[ow * oh];
        java.util.Arrays.fill(out, 0xFF3CA03C);
        for (int y = 0; y < oh; y++) for (int x = 0; x < ow; x++) {
            double sx = (x - ox) / k, sy = y / k;
            if (sx < 0 || sy < 0 || sx > w - 1 || sy > h - 1) continue;
            out[y * ow + x] = px[(int) sy * w + (int) sx];
        }
        return out;
    }

    /** An S23 game frame as phone (w x h) would draw it, the way Roblox anchors its HUD: the world scaled to the
     *  height and centred; Honey/Pollen pills, bar and hive prompt centred at UI scale k; the menu button, buff row
     *  and shift lock from the left edge at k plus a camera-cutout inset. */
    static int[] phoneScreen(int[] px, int w0, int h0, int w, int h, double k, double inset) {
        int[] out = new int[w * h];
        java.util.Arrays.fill(out, 0xFF3CA03C);
        double s = h / (double) h0, wx0 = (w - w0 * s) / 2;
        int[] world = px.clone();   // the world without the HUD (a real phone draws each HUD piece once, at its anchor)
        for (int y = 0; y < 300; y++) for (int x = 0; x < 1900; x++) world[y * w0 + x] = 0xFF3CA03C;
        for (int y = 590; y < 810; y++) for (int x = 40; x < 260; x++) world[y * w0 + x] = 0xFF3CA03C;
        paste(world, w0, h0, 0, 0, w0, h0, out, w, h, wx0, 0, s);                                     // world
        double cx = w / 2.0 - 6 * k, top = 66 * k;                                                   // S23: pills meet at 1164, top 66
        // drawn in Roblox's order: buff row, then the centred pills/prompt over it, then the top-left buttons; a HUD
        // piece never erases another (pasting the centre band last used to wipe the menu button at big insets)
        paste(px, w0, h0, 0, 160, 1900, 250, out, w, h, inset + 0 * k, top + (160 - 66) * k, k);     // buff row (left)
        paste(px, w0, h0, 560, 0, 1900, 160, out, w, h, cx + (560 - 1164) * k, top - 66 * k, k);    // pills, bar (centre)
        Vision.Result pr = Vision.analyze(px, w0, h0);
        if (pr.prompt != Vision.Prompt.NONE)   // the prompt is only there when the game shows one
            paste(px, w0, h0, 760, 160, 1560, 300, out, w, h, cx + (760 - 1164) * k, top + (160 - 66) * k, k);   // hive prompt (centre)
        paste(px, w0, h0, 0, 0, 560, 150, out, w, h, inset, top - 66 * k, k);                        // menu button (left)
        paste(px, w0, h0, 40, 590, 260, 810, out, w, h, inset + 40 * k, h / 2.0 + 50 * k, k);       // shift lock (left, middle)
        return out;
    }
    /** A Tab S9 FE frame (2304x1440) as another tablet/foldable (w x h) draws it, with Roblox's anchors at UI scale
     *  u = h/1440: world scaled to the height and centred; buff row from the left edge; pills/bar and hive prompt
     *  centred; shift lock left/middle. */
    static int[] tabletScreen(int[] px, int w0, int h0, int w, int h) { return tabletScreen(px, w0, h0, w, h, true); }
    /** Only the HUD pieces themselves are moved: wider rects would paint the centred strip over the left-anchored buff row
     *  on near-square foldables, which Roblox never does. The prompt (drawn over the buffs) only when the frame has one. */
    static int[] tabletScreen(int[] px, int w0, int h0, int w, int h, boolean prompt) {
        double u = h / (double) h0, cx0 = w0 / 2.0, cx = w / 2.0;
        int[] world = px.clone();
        for (int y = 0; y < 240; y++) for (int x = 0; x < w0; x++) world[y * w0 + x] = 0xFF3CA03C;      // HUD rows drawn separately
        for (int y = 830; y < 950; y++) for (int x = 0; x < 110; x++) world[y * w0 + x] = 0xFF3CA03C;
        int[] out = new int[w * h]; java.util.Arrays.fill(out, 0xFF3CA03C);
        paste(world, w0, h0, 0, 0, w0, h0, out, w, h, (w - w0 * u) / 2, 0, u);
        paste(px, w0, h0, 0, 95, 2000, 175, out, w, h, 0, 95 * u, u);                                     // buff row (left)
        paste(px, w0, h0, 560, 0, 1720, 95, out, w, h, cx + (560 - cx0) * u, 0, u);                        // pills, bar (centre)
        if (prompt) paste(px, w0, h0, 846, 106, 1458, 216, out, w, h, cx + (846 - cx0) * u, 106 * u, u);    // hive prompt boxes (centre)
        paste(px, w0, h0, 0, 830, 110, 950, out, w, h, 0, h / 2.0 + (830 - h0 / 2.0) * u, u);              // shift lock (left, middle)
        return out;
    }
    /** Copy S23 rect (x0,y0)-(x1,y1) to (dx,dy) on the target at scale k (nearest neighbour). */
    static void paste(int[] px, int w0, int h0, int x0, int y0, int x1, int y1, int[] out, int w, int h, double dx, double dy, double k) {
        for (int y = (int) Math.ceil(dy); y < dy + (y1 - y0) * k && y < h; y++) for (int x = (int) Math.ceil(dx); x < dx + (x1 - x0) * k && x < w; x++) {
            if (x < 0 || y < 0) continue;
            int sx = x0 + (int) ((x - dx) / k), sy = y0 + (int) ((y - dy) / k);
            if (sx >= 0 && sy >= 0 && sx < w0 && sy < h0) out[y * w + x] = px[sy * w0 + sx];
        }
    }

    /** The world slid by (dx, dy) while the HUD and the character stay put (what drift looks like on screen);
     *  `dim` scales brightness (day/night), `swarm` sprinkles moving bee-coloured dots everywhere. */
    static int[] slide(int[] px, int w, int h, int dx, int dy, double plx, double ply, double dim, boolean swarm) {
        int[] out = px.clone();
        java.util.Random rnd = new java.util.Random(7);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            double fx = (double) x / w, fy = (double) y / h;
            boolean world = fx > 0.03 && fx < 0.84 && fy > 0.16 && fy < 0.84 && !(Math.abs(fx - plx) < 0.06 && fy > ply - 0.2 && fy < ply + 0.05);
            int sx = Math.min(w - 1, Math.max(0, x - dx)), sy = Math.min(h - 1, Math.max(0, y - dy));
            int p = world ? px[sy * w + sx] : px[y * w + x];
            if (dim != 1.0) { int r = (int) (((p >> 16) & 255) * dim), g = (int) (((p >> 8) & 255) * dim), b = (int) ((p & 255) * dim); p = 0xFF000000 | r << 16 | g << 8 | b; }
            out[y * w + x] = p;
        }
        if (swarm) for (int i = 0; i < 400; i++) {   // bees: small yellow/black blobs
            int cx = rnd.nextInt(w), cy = (int) (h * (0.2 + 0.6 * rnd.nextDouble())), col = rnd.nextBoolean() ? 0xFFF2C230 : 0xFF202020;
            for (int y = cy - 6; y < cy + 6; y++) for (int x = cx - 8; x < cx + 8; x++) if (x >= 0 && y >= 0 && x < w && y < h) out[y * w + x] = col;
        }
        return out;
    }

    static void drawSprinkler(int[] px, int w, int cx, int cy) {
        for (int y = -34; y <= 34; y++) for (int x = -34; x <= 34; x++) {
            double r = Math.hypot(x, y); int c;
            if (r <= 12) c = 0xFF1F2A44; else if (r <= 30) c = 0xFF9AA3AD; else if (r <= 34 && (Math.abs(x) < 6 || Math.abs(y) < 6)) c = 0xFFE8B030; else continue;
            px[(cy + y) * w + cx + x] = c;
        }
    }

    static long honeyOf(String f) throws Exception {
        BufferedImage im = ImageIO.read(new File("test/fixtures/" + f));
        return com.iipxp.beemacro.HoneyOcr.read(im.getRGB(0, 0, im.getWidth(), im.getHeight(), null, 0, im.getWidth()), im.getWidth(), im.getHeight());
    }

    static double facing(String f) throws Exception {
        BufferedImage im = ImageIO.read(new File("test/fixtures/" + f));
        Remap.Out o = Remap.apply(im.getRGB(0, 0, im.getWidth(), im.getHeight(), null, 0, im.getWidth()), im.getWidth(), im.getHeight());
        double v = NavGuard.hiveFacing(o.px, o.w, o.h, o.worldX0, Remap.W - o.worldX0);
        System.out.println("      " + f + ": hive view " + v);
        return v;
    }

    static NavGuard.View guard(String f) throws Exception {
        BufferedImage im = ImageIO.read(new File("test/fixtures/" + f));
        Remap.Out o = Remap.apply(im.getRGB(0, 0, im.getWidth(), im.getHeight(), null, 0, im.getWidth()), im.getWidth(), im.getHeight());
        NavGuard.View v = NavGuard.view(o.px, o.w, o.h, o.worldX0, o.w - o.worldX0);
        System.out.println("      " + f + ": " + v);
        return v;
    }

    static Vision.Result tab(String f) throws Exception {
        BufferedImage im = ImageIO.read(new File("test/fixtures/" + f));
        Remap.Out o = Remap.apply(im.getRGB(0, 0, im.getWidth(), im.getHeight(), null, 0, im.getWidth()), im.getWidth(), im.getHeight());
        Vision.Result r = Vision.analyze(o);
        System.out.println("      " + f + " (remapped): " + r.summary());
        return r;
    }

    static String key(String k) { return k.equals("FwdKey") ? "W" : k.equals("BackKey") ? "S" : k.equals("LeftKey") ? "A" : "D"; }
}
