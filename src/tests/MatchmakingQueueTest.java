package tests;

import model.MatchRequest;
import model.Player;
import model.PlayerStatus;
import model.Role;
import queue.MatchmakingQueue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Plain-Java verification suite for {@link MatchmakingQueue} covering
 * BR-01, FR-04, FR-05, BR-08, NFR-01, NFR-02, NFR-03, NFR-06, and NFR-07.
 */
public final class MatchmakingQueueTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        run("enqueueAndImmutableFifoSnapshot", MatchmakingQueueTest::testEnqueueAndImmutableFifoSnapshot);
        run("duplicateActiveRequestsRejected", MatchmakingQueueTest::testDuplicateActiveRequestsRejected);
        run("cancelQueuedAndIgnoreNonQueued", MatchmakingQueueTest::testCancelQueuedAndIgnoreNonQueued);
        run("reserveAtomicallyRejectsPartialOrStaleSelections", MatchmakingQueueTest::testReserveAtomicallyFailures);
        run("invitationLifecycleAndRequeuePreservesPriority", MatchmakingQueueTest::testInvitationLifecycleAndRequeue);
        run("directMatchReservationAndRoleCounts", MatchmakingQueueTest::testDirectMatchAndRoleCounts);
        run("concurrentContentionZeroDuplicates", MatchmakingQueueTest::testConcurrentContention);
        run("noBusyWaitAndCleanShutdown", MatchmakingQueueTest::testNoBusyWaitAndCleanShutdown);

        System.out.printf("%nMatchmakingQueueTest Summary: %d passed, %d failed%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testEnqueueAndImmutableFifoSnapshot() {
        Instant fixedTime = Instant.parse("2026-12-20T12:00:00Z");
        MatchmakingQueue queue = new MatchmakingQueue(Clock.fixed(fixedTime, ZoneOffset.UTC));

        List<Player> players = createBalancedPlayers("P", 10, 1500);
        List<MatchRequest> created = new ArrayList<>();
        for (Player p : players) {
            Optional<MatchRequest> req = queue.enqueue(p);
            assertTrue(req.isPresent(), "Expected enqueue to succeed for " + p.getId());
            assertEquals(PlayerStatus.QUEUED, p.getStatus(), "Player should be QUEUED");
            assertEquals(fixedTime, req.get().getEnqueuedAt(), "Clock timestamp should be used");
            created.add(req.get());
        }

        assertEquals(10, queue.size(), "Queue size should be 10");
        assertEquals(10, queue.activeCount(), "Active count should be 10");

        List<MatchRequest> snap = queue.snapshot();
        assertEquals(10, snap.size(), "Snapshot size should be 10");
        for (int i = 0; i < 10; i++) {
            assertEquals(created.get(i), snap.get(i), "Snapshot must preserve arrival order at index " + i);
            if (i > 0) {
                assertTrue(
                        snap.get(i).getArrivalSeq() > snap.get(i - 1).getArrivalSeq(),
                        "arrivalSeq must strictly increase");
            }
        }

        boolean threwUnsupported = false;
        try {
            snap.clear();
        } catch (UnsupportedOperationException expected) {
            threwUnsupported = true;
        }
        assertTrue(threwUnsupported, "snapshot() must return an unmodifiable list");
    }

    private static void testDuplicateActiveRequestsRejected() {
        MatchmakingQueue queue = new MatchmakingQueue();
        Player p1 = new Player("P1", Role.TOP, 1500);

        Optional<MatchRequest> first = queue.enqueue(p1);
        assertTrue(first.isPresent(), "First enqueue should succeed");

        // Same instance while QUEUED -> rejected
        assertFalse(queue.enqueue(p1).isPresent(), "Duplicate enqueue of same Player instance must fail");

        // Different instance with identical ID while QUEUED -> rejected
        Player p1Clone = new Player("P1", Role.TOP, 1500);
        assertFalse(queue.enqueue(p1Clone).isPresent(), "Duplicate enqueue of same playerId must fail");
        assertEquals(PlayerStatus.IDLE, p1Clone.getStatus(), "Rejected clone status must remain IDLE");

        // Reserve as INVITED -> duplicate still rejected
        List<MatchRequest> group = new ArrayList<>();
        group.add(first.get());
        for (int i = 2; i <= 10; i++) {
            group.add(queue.enqueue(new Player("P" + i, Role.values()[i % Role.COUNT], 1500)).orElseThrow());
        }
        assertTrue(queue.reserveAtomically(group), "Reservation of 10 queued players must succeed");
        assertEquals(PlayerStatus.INVITED, p1.getStatus(), "Reserved player must be INVITED");
        assertFalse(queue.enqueue(p1).isPresent(), "INVITED player must not enqueue duplicate");
        assertFalse(queue.enqueue(new Player("P1", Role.TOP, 1500)).isPresent(), "Duplicate ID while INVITED must fail");

        // Confirm MATCHED -> MATCHED player cannot enqueue directly
        assertTrue(queue.confirmMatch(group), "confirmMatch should succeed for 10 INVITED players");
        assertEquals(PlayerStatus.MATCHED, p1.getStatus(), "Player should be MATCHED");
        assertFalse(queue.enqueue(p1).isPresent(), "MATCHED player must not enqueue");

        // Cancel -> CANCELLED player CAN re-queue with a new arrivalSeq
        Player pCancel = new Player("P_CANCEL", Role.MID, 1400);
        MatchRequest req1 = queue.enqueue(pCancel).orElseThrow();
        assertTrue(queue.cancel("P_CANCEL"), "Cancel of QUEUED player should succeed");
        assertEquals(PlayerStatus.CANCELLED, pCancel.getStatus(), "Status should be CANCELLED");

        MatchRequest req2 = queue.enqueue(pCancel).orElseThrow();
        assertEquals(PlayerStatus.QUEUED, pCancel.getStatus(), "Re-queued player should be QUEUED");
        assertTrue(req2.getArrivalSeq() > req1.getArrivalSeq(), "Re-queue must get a newer arrivalSeq");
        assertFalse(req2.equals(req1), "Re-queue must get a new MatchRequest ID");
    }

    private static void testCancelQueuedAndIgnoreNonQueued() {
        MatchmakingQueue queue = new MatchmakingQueue();
        assertFalse(queue.cancel(null), "Null playerId should return false");
        assertFalse(queue.cancel("   "), "Blank playerId should return false");
        assertFalse(queue.cancel("MISSING"), "Unknown playerId should return false");

        List<Player> players = createBalancedPlayers("C", 10, 1500);
        List<MatchRequest> reqs = new ArrayList<>();
        for (Player p : players) {
            reqs.add(queue.enqueue(p).orElseThrow());
        }

        // Cancel a QUEUED player
        assertTrue(queue.cancel("C0"), "Cancelling QUEUED player should succeed");
        assertEquals(PlayerStatus.CANCELLED, players.get(0).getStatus(), "Status must be CANCELLED");
        assertFalse(queue.hasActiveRequest("C0"), "Cancelled player must not be active");
        assertFalse(queue.cancel("C0"), "Double cancel must return false");
        assertEquals(9, queue.size(), "Queue size should drop to 9");

        // Add replacement so we can invite 10, then attempt cancel on an INVITED player
        Player extra = new Player("C10", Role.TOP, 1500);
        MatchRequest extraReq = queue.enqueue(extra).orElseThrow();
        List<MatchRequest> toReserve = new ArrayList<>(reqs.subList(1, 10));
        toReserve.add(extraReq);
        assertTrue(queue.reserveAtomically(toReserve), "Reservation should succeed");

        assertFalse(queue.cancel("C1"), "cancel() must NOT remove an INVITED player");
        assertEquals(PlayerStatus.INVITED, players.get(1).getStatus(), "INVITED player status must stay INVITED");
        assertTrue(queue.hasActiveRequest("C1"), "INVITED player must remain active");
    }

    private static void testReserveAtomicallyFailures() {
        MatchmakingQueue queue = new MatchmakingQueue();
        List<Player> players = createBalancedPlayers("R", 11, 1600);
        List<MatchRequest> reqs = new ArrayList<>();
        for (Player p : players) {
            reqs.add(queue.enqueue(p).orElseThrow());
        }

        // Wrong sizes (9 and 11)
        assertFalse(queue.reserveAtomically(reqs.subList(0, 9)), "9 players must not reserve");
        assertFalse(queue.reserveAtomically(reqs), "11 players must not reserve");
        assertEquals(11, queue.size(), "Queue size must be unchanged after invalid size");

        // Duplicate player inside list of size 10
        List<MatchRequest> withDup = new ArrayList<>(reqs.subList(0, 9));
        withDup.add(reqs.get(0));
        assertFalse(queue.reserveAtomically(withDup), "Duplicate player in selection must fail");
        assertEquals(11, queue.size(), "Queue size must remain 11");

        // Cancel 1 player before commit (T-07) -> all other 9 must remain QUEUED
        List<MatchRequest> candidate10 = new ArrayList<>(reqs.subList(0, 10));
        assertTrue(queue.cancel("R5"), "Cancel R5 before commit");
        assertFalse(queue.reserveAtomically(candidate10), "Reservation must abort when 1 of 10 cancelled");
        assertEquals(10, queue.size(), "Remaining 10 players must still be queued");
        for (int i = 0; i < 10; i++) {
            PlayerStatus expected = (i == 5) ? PlayerStatus.CANCELLED : PlayerStatus.QUEUED;
            assertEquals(expected, players.get(i).getStatus(), "Zero partial mutation expected for R" + i);
        }

        // ABA test: R5 re-queues with a new MatchRequest -> stale candidate10 must still be rejected
        MatchRequest r5NewReq = queue.enqueue(players.get(5)).orElseThrow();
        assertFalse(queue.reserveAtomically(candidate10), "Stale MatchRequest after cancel+requeue must fail");
        assertEquals(11, queue.size(), "No partial mutation after ABA rejection");

        // Using the fresh MatchRequest succeeds
        candidate10.set(5, r5NewReq);
        assertTrue(queue.reserveAtomically(candidate10), "Fresh 10-player selection should succeed");
        assertEquals(1, queue.size(), "Only 1 player (R10) should remain queued");
        assertEquals(11, queue.activeCount(), "10 INVITED + 1 QUEUED = 11 active");
    }

    private static void testInvitationLifecycleAndRequeue() {
        MatchmakingQueue queue = new MatchmakingQueue();
        List<Player> initial10 = createBalancedPlayers("A", 10, 1500);
        List<MatchRequest> initialReqs = new ArrayList<>();
        for (Player p : initial10) {
            initialReqs.add(queue.enqueue(p).orElseThrow());
        }

        // Enqueue 2 newer players after the first 10
        Player newer1 = new Player("NEW1", Role.TOP, 1500);
        Player newer2 = new Player("NEW2", Role.SUPPORT, 1500);
        MatchRequest newerReq1 = queue.enqueue(newer1).orElseThrow();
        MatchRequest newerReq2 = queue.enqueue(newer2).orElseThrow();

        // Reserve initial 10 as INVITED
        assertTrue(queue.reserveAtomically(initialReqs), "Reserve initial 10");
        assertEquals(2, queue.size(), "Only 2 newer players should be QUEUED");

        // Player A0 declines -> markDeclined
        assertEquals(1, queue.markDeclined(List.of(initialReqs.get(0))), "1 decliner transitioned");
        assertEquals(PlayerStatus.CANCELLED, initial10.get(0).getStatus(), "Decliner should be CANCELLED");
        assertFalse(queue.hasActiveRequest("A0"), "Decliner removed from active map");

        // Reserve 1 replacement (NEW1) atomically
        assertTrue(queue.reserveReplacementsAtomically(List.of(newerReq1)), "Replacement reservation should succeed");
        assertEquals(PlayerStatus.INVITED, newer1.getStatus(), "Replacement must be INVITED");
        assertEquals(1, queue.size(), "Only NEW2 should remain QUEUED");

        // Suppose replacement also declines, and we fall back to requeuing the 9 original accepters
        assertEquals(1, queue.markDeclined(List.of(newerReq1)), "Replacement declined");
        List<MatchRequest> accepters = initialReqs.subList(1, 10);
        assertEquals(9, queue.requeueInvited(accepters), "All 9 accepters should be requeued");

        // Verify original arrivalSeq order: A1..A9 MUST appear BEFORE NEW2 in snapshot()!
        List<MatchRequest> snap = queue.snapshot();
        assertEquals(10, snap.size(), "9 requeued accepters + NEW2 = 10 queued");
        for (int i = 0; i < 9; i++) {
            assertEquals(initialReqs.get(i + 1), snap.get(i),
                    "Requeued accepter must keep original arrival position at index " + i);
            assertEquals(PlayerStatus.QUEUED, snap.get(i).getPlayer().getStatus(), "Status must be QUEUED");
        }
        assertEquals(newerReq2, snap.get(9), "Newer arrival NEW2 must remain behind older requeued accepters");
    }

    private static void testDirectMatchAndRoleCounts() {
        MatchmakingQueue queue = new MatchmakingQueue();
        List<Player> players = createBalancedPlayers("D", 10, 1400);
        List<MatchRequest> reqs = new ArrayList<>();
        for (Player p : players) {
            reqs.add(queue.enqueue(p).orElseThrow());
        }

        Map<Role, Long> counts = queue.roleCounts();
        for (Role role : Role.values()) {
            assertEquals(2L, counts.get(role), "Expected 2 players for role " + role);
        }

        assertTrue(queue.reserveAndMatchAtomically(reqs), "Direct match reservation must succeed");
        assertEquals(0, queue.size(), "Queue must be empty");
        assertEquals(0, queue.activeCount(), "No active requests should remain after MATCHED");
        for (Player p : players) {
            assertEquals(PlayerStatus.MATCHED, p.getStatus(), "Every player must be MATCHED");
        }
    }

    private static void testConcurrentContention() throws Exception {
        // Test 1: 8 worker threads race to reserve the exact same 10 players (T-06)
        for (int round = 0; round < 30; round++) {
            MatchmakingQueue queue = new MatchmakingQueue();
            List<Player> players = createBalancedPlayers("W" + round + "_", 10, 1500);
            for (Player p : players) {
                queue.enqueue(p);
            }
            List<MatchRequest> sharedSnapshot = queue.snapshot();

            int workers = 8;
            CountDownLatch startGate = new CountDownLatch(1);
            AtomicInteger wins = new AtomicInteger(0);
            ExecutorService pool = Executors.newFixedThreadPool(workers);
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(() -> {
                    try {
                        startGate.await();
                        if (queue.reserveAtomically(sharedSnapshot)) {
                            wins.incrementAndGet();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            startGate.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            pool.shutdownNow();

            assertEquals(1, wins.get(), "Exactly 1 worker must win contention in round " + round);
            assertEquals(0, queue.size(), "Queue must be empty after winning reservation");
            assertEquals(10, queue.activeCount(), "All 10 players must be INVITED");
        }

        // Test 2: High-concurrency mixed enqueue (with duplicates), cancel, and reserve
        MatchmakingQueue queue = new MatchmakingQueue();
        int totalPlayers = 200;
        List<Player> players = createBalancedPlayers("S", totalPlayers, 1500);
        Set<String> matchedPlayerIds = Collections.synchronizedSet(new HashSet<>());
        AtomicInteger duplicateAssignments = new AtomicInteger(0);

        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch producersDone = new CountDownLatch(4);

        // 4 producer/canceller threads (intentionally attempt duplicate enqueues and random cancels)
        for (int t = 0; t < 4; t++) {
            final int threadIndex = t;
            pool.submit(() -> {
                Random rng = new Random(1000L + threadIndex);
                try {
                    for (int i = 0; i < totalPlayers; i++) {
                        Player p = players.get((i + threadIndex * 37) % totalPlayers);
                        queue.enqueue(p);
                        if (rng.nextInt(10) == 0) {
                            queue.cancel(p.getId());
                        }
                    }
                } finally {
                    producersDone.countDown();
                }
            });
        }

        // 4 competing matcher threads
        List<Future<?>> matchers = new ArrayList<>();
        for (int m = 0; m < 4; m++) {
            matchers.add(pool.submit(() -> {
                while (!queue.isShutdown()) {
                    MatchmakingQueue.QueueSnapshot snap = queue.snapshotWithVersion();
                    if (snap.requests().size() >= MatchmakingQueue.MATCH_SIZE) {
                        List<MatchRequest> batch = snap.requests().subList(0, MatchmakingQueue.MATCH_SIZE);
                        if (queue.reserveAtomically(batch)) {
                            if (queue.confirmMatch(batch)) {
                                for (MatchRequest req : batch) {
                                    if (!matchedPlayerIds.add(req.getPlayerId())) {
                                        duplicateAssignments.incrementAndGet();
                                    }
                                }
                            }
                        }
                    } else if (producersDone.getCount() == 0) {
                        break;
                    } else {
                        try {
                            queue.awaitStateChange(snap.version(), 50L);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }));
        }

        assertTrue(producersDone.await(10, TimeUnit.SECONDS), "Producers must finish promptly");
        queue.shutdown();
        for (Future<?> f : matchers) {
            f.get(5, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(0, duplicateAssignments.get(), "Zero duplicate player assignments allowed");
        assertTrue(matchedPlayerIds.size() % MatchmakingQueue.MATCH_SIZE == 0,
                "Matched player count must be a multiple of 10 (no partial matches)");

        // Verify internal consistency between queue snapshot and Player.status
        List<MatchRequest> remaining = queue.snapshot();
        long queuedStatusCount = players.stream().filter(p -> p.getStatus() == PlayerStatus.QUEUED).count();
        long invitedStatusCount = players.stream().filter(p -> p.getStatus() == PlayerStatus.INVITED).count();
        long matchedStatusCount = players.stream().filter(p -> p.getStatus() == PlayerStatus.MATCHED).count();

        assertEquals(remaining.size(), (int) queuedStatusCount, "Snapshot size must match QUEUED player count");
        assertEquals(0L, invitedStatusCount, "No players should be stranded in INVITED");
        assertEquals((long) matchedPlayerIds.size(), matchedStatusCount, "Matched count must match MATCHED players");
    }

    private static void testNoBusyWaitAndCleanShutdown() throws Exception {
        MatchmakingQueue queue = new MatchmakingQueue();

        // Enqueue 10 incompatible players (all MID -> size >= 10, no 5v5 match possible)
        for (int i = 0; i < 10; i++) {
            queue.enqueue(new Player("MID_" + i, Role.MID, 1500));
        }

        MatchmakingQueue.QueueSnapshot snap = queue.snapshotWithVersion();
        AtomicInteger wakeups = new AtomicInteger(0);
        CountDownLatch enteredWait = new CountDownLatch(1);

        Thread worker = new Thread(() -> {
            try {
                enteredWait.countDown();
                boolean stillActive = queue.awaitStateChange(snap.version());
                if (!stillActive) {
                    wakeups.incrementAndGet();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "test-idle-matcher");
        worker.start();

        assertTrue(enteredWait.await(2, TimeUnit.SECONDS), "Worker should start");

        // Wait up to 1s for worker to park in WAITING state (proving zero busy-spin)
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (worker.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(Thread.State.WAITING, worker.getState(),
                "Worker waiting on incompatible queue must park in WAITING state without busy-spinning");

        // Shutdown must wake the worker cleanly
        queue.shutdown();
        worker.join(1000);
        assertFalse(worker.isAlive(), "Worker must terminate cleanly after shutdown()");
        assertEquals(1, wakeups.get(), "awaitStateChange must return false on shutdown");
        assertTrue(queue.isShutdown(), "Queue must report isShutdown() == true");
        assertFalse(queue.enqueue(new Player("LATE", Role.TOP, 1500)).isPresent(),
                "Enqueue after shutdown must be rejected");

        // Timed wait test: wakes early when a new player joins
        MatchmakingQueue timedQueue = new MatchmakingQueue();
        long initialVersion = timedQueue.getStateVersion();
        long startNanos = System.nanoTime();
        Thread notifier = new Thread(() -> {
            try {
                Thread.sleep(40);
                timedQueue.enqueue(new Player("WAKE", Role.SUPPORT, 1500));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        notifier.start();
        boolean active = timedQueue.awaitStateChange(initialVersion, 5000L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        notifier.join(1000);

        assertTrue(active, "Timed awaitStateChange should return true when woken by enqueue");
        assertTrue(elapsedMs < 1000L, "Timed wait should wake promptly on enqueue (took " + elapsedMs + "ms)");
    }

    private static List<Player> createBalancedPlayers(String prefix, int count, int baseMmr) {
        Role[] roles = Role.values();
        List<Player> players = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            players.add(new Player(prefix + i, roles[i % roles.length], baseMmr + (i % 5) * 10));
        }
        return players;
    }

    @FunctionalInterface
    private interface TestCase {
        void run() throws Exception;
    }

    private static void run(String name, TestCase test) {
        try {
            test.run();
            passed++;
            System.out.println("[PASS] " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] " + name + " -> " + t.getMessage());
            t.printStackTrace(System.out);
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void assertFalse(boolean condition, String message) {
        if (condition) {
            throw new AssertionError(message);
        }
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }
}
