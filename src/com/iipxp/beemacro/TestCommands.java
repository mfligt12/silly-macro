package com.iipxp.beemacro;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Developer test commands over adb, for live route tests without tapping the floating panel (which moves):
 *   adb shell am broadcast -a com.iipxp.beemacro.TEST -n com.iipxp.beemacro/.TestCommands --es cmd field --es field rose
 *   ... --es cmd start   /   resume   /   stop   /   status
 * The manifest requires android.permission.DUMP to send it: the adb shell and the system have it, apps can't get it.
 */
public final class TestCommands extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String cmd = i.getStringExtra("cmd"); if (cmd == null) cmd = "status";
        Profile p = App.profile(c);
        Engine e = Engine.inst;
        switch (cmd) {
            case "field": {
                String f = i.getStringExtra("field");
                if (f == null || Routes.index(f) < 0 || !Routes.FIELDS[Routes.index(f)][0].equals(f)) { Log.add("test: unknown field " + f); break; }
                p.field = f; App.save(c); Log.add("test: field " + f);
                if (MacroService.inst != null) MacroService.inst.restyle();
                break;
            }
            case "start":
                if (MacroService.inst == null) { Log.add("test: start refused, accessibility service off"); break; }
                new Thread(() -> { String why = Engine.start(MacroService.inst); Log.add("test: start " + (why == null ? "ok" : why)); }, "test-start").start();
                break;
            case "resume":
                if (e != null && e.paused) e.resume();
                break;
            case "stop":
                if (e != null && !e.finished()) e.stop("stopped by test command");
                if (MacroService.inst != null) MacroService.inst.emergencyRelease();
                break;
            default:
                Log.add("test: status " + (e == null ? "no run" : e.finished() ? "ended" : e.paused ? "paused" : "running: " + e.phase) + ", field " + p.field);
        }
    }
}
