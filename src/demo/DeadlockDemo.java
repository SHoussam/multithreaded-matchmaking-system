package demo;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;

/**
 * T-14 - Isolated deadlock demonstration: createGame() <-> choosePlayers().
 *
 * BROKEN : A = createGame()    holds L_CREATE, then calls choosePlayers() -> wants L_CHOOSE
 *          B = choosePlayers() holds L_CHOOSE, then calls createGame()    -> wants L_CREATE
 *          => circular wait, detected via ThreadMXBean.findDeadlockedThreads().
 *
 * FIXED  : both paths acquire locks in the same global order (L_CREATE, then L_CHOOSE).
 *          => no cycle possible, clean completion.
 *
 * Standalone (no other project class). Run:
 *   javac --release 17 -d out src/demo/DeadlockDemo.java
 *   java -cp out demo.DeadlockDemo            (runs both modes)
 *   java -cp out demo.DeadlockDemo broken     (only broken)
 *   java -cp out demo.DeadlockDemo fixed      (only fixed)
 * Exit code: 0 if broken deadlock was detected AND fixed mode was clean, 1 otherwise.
 */
public class DeadlockDemo {

    // Fresh locks per run (see run()), so threads stuck from the broken run cannot affect the fixed run.
    static volatile Object L_CREATE = new Object();
    static volatile Object L_CHOOSE = new Object();

    static final long STEP_DELAY_MS = 300;   // forces the interleaving
    static final long DETECT_TIMEOUT_MS = 3000;

    static volatile boolean fixedMode;

    // ---------- Public entry points ----------

    static void createGame(String who) {
        if (fixedMode) {
            // Fixed: global lock order L_CREATE -> L_CHOOSE
            synchronized (L_CREATE) {
                log(who, "holds L_CREATE (createGame)");
                pause();
                synchronized (L_CHOOSE) {
                    log(who, "holds L_CHOOSE too, game created");
                }
            }
        } else {
            synchronized (L_CREATE) {
                log(who, "holds L_CREATE (createGame)");
                pause();
                log(who, "calls choosePlayers() -> waits for L_CHOOSE...");
                choosePlayersLocked(who); // nested call takes L_CHOOSE
            }
        }
    }

    static void choosePlayers(String who) {
        if (fixedMode) {
            // Fixed: same global order, even though the caller "starts" with choosePlayers
            synchronized (L_CREATE) {
                synchronized (L_CHOOSE) {
                    log(who, "holds L_CREATE + L_CHOOSE (choosePlayers)");
                    pause();
                    log(who, "players chosen");
                }
            }
        } else {
            synchronized (L_CHOOSE) {
                log(who, "holds L_CHOOSE (choosePlayers)");
                pause();
                log(who, "calls createGame() -> waits for L_CREATE...");
                createGameLocked(who); // nested call takes L_CREATE
            }
        }
    }

    // ---------- Nested helpers used by the broken mode ----------

    static void choosePlayersLocked(String who) {
        synchronized (L_CHOOSE) {
            log(who, "players chosen");
        }
    }

    static void createGameLocked(String who) {
        synchronized (L_CREATE) {
            log(who, "game created");
        }
    }

    // ---------- Harness ----------

    static boolean run(boolean fixed) throws InterruptedException {
        fixedMode = fixed;
        L_CREATE = new Object();
        L_CHOOSE = new Object();
        Thread a =new Thread(() -> createGame("Thread-A"), "Thread-A");
        Thread b = new Thread(() -> choosePlayers("Thread-B"), "Thread-B");
        a.setDaemon(true);
        b.setDaemon(true);
        a.start();
        b.start();

        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        long deadline = System.currentTimeMillis() + DETECT_TIMEOUT_MS;
        long[] dead = null;

        while (System.currentTimeMillis() < deadline) {
            dead = ownDeadlock(mx, a, b);
            if (dead != null) break;
            if (!a.isAlive() && !b.isAlive()) break;
            Thread.sleep(50);
        }

        if (dead != null) {
            System.out.println("\n>>> DEADLOCK DETECTED by ThreadMXBean.findDeadlockedThreads():");
            for (ThreadInfo info : mx.getThreadInfo(dead)) {
                System.out.println("    " + info.getThreadName() + " [" + info.getThreadState() + "]"
                        + " waiting on " + info.getLockName()
                        + " held by " + info.getLockOwnerName());
            }
            return true;
        }

        a.join(1000);
        b.join(1000);
        boolean clean = !a.isAlive() && !b.isAlive() && ownDeadlock(mx, a, b) == null;
        System.out.println(clean
                ? "\n>>> CLEAN: both threads finished, zero deadlock."
                : "\n>>> Threads still alive but no deadlock reported (unexpected).");
        return false;
    }

    /** Deadlocked thread ids restricted to this run's two threads (null if none). */
    static long[] ownDeadlock(ThreadMXBean mx, Thread a, Thread b) {
        long[] all = mx.findDeadlockedThreads();
        if (all == null) return null;
        java.util.List<Long> mine = new java.util.ArrayList<>();
        for (long id : all) {
            if (id == a.getId() || id == b.getId()) mine.add(id);
        }
        if (mine.isEmpty()) return null;
        long[] out = new long[mine.size()];
        for (int i = 0; i < out.length; i++) out[i] = mine.get(i);
        return out;
    }

    static void pause() {
        try {
            Thread.sleep(STEP_DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static void log(String who, String msg) {
        System.out.println("[" + who + "] " + msg);
    }

    public static void main(String[] args) throws InterruptedException {
        String mode = args.length > 0 ? args[0].toLowerCase() : "both";
        boolean ok = true;

        if (mode.equals("broken") || mode.equals("both")) {
            System.out.println("=== BROKEN MODE: circular wait L_CREATE <-> L_CHOOSE ===");
            ok &= run(false);          // expected: deadlock detected
        }
        if (mode.equals("fixed") || mode.equals("both")) {
            System.out.println("\n=== FIXED MODE: consistent lock ordering ===");
            ok &= !run(true);          // expected: no deadlock
        }

        System.out.println("\nT-14 result: " + (ok ? "PASS" : "FAIL"));
        System.exit(ok ? 0 : 1);       // exit even if broken-mode threads are stuck
    }
}