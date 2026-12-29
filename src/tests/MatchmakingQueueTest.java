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
 * Plain-Java verification suite for README v2.0 {@link MatchmakingQueue} covering
 * BR-01, BR-05, BR-08, FR-02, FR-04, FR-05, NFR-01, NFR-02, NFR-03, NFR-06, NFR-07,
 * T-06, T-07, T-08, T-11, T-13, and T-14.
 */
public final class MatchmakingQueueTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        run("enqueueAndDualRoleSnapshot", MatchmakingQueueTest::testEnqueueAndDualRoleSnapshot);
        run("duplicateActiveRequestsRejected", MatchmakingQueueTest::testDuplicateActiveRequestsRejected);
        run("cancelQueuedAndReservedBeforeInvite", MatchmakingQueueTest::testCancelQueuedAndReservedBeforeInvite);
        run("reserveAtomicallyAndOwnerCheckedRollback", MatchmakingQueueTest::testReserveAtomicallyAndRollback);
        run("invitationLifecycleAndRequeuePreservesPriority", MatchmakingQueueTest::testInvitationLifecycleAndRequeue);
        run("directMatchReservationAndRoleCounts", MatchmakingQueueTest::testDirectMatchAndRoleCounts);
        run("concurrentDualRoleContentionZeroDuplicates", MatchmakingQueueTest::testConcurrentContention);
        run("overlappingGroupReservationsReversedOrderNoDeadlock", MatchmakingQueueTest::testOverlappingGroupsNoDeadlock);
        run("noBusyWaitAndCleanShutdown", MatchmakingQueueTest::testNoBusyWaitAndCleanShutdown);

        System.out.printf("%nMatchmakingQueueTest Summary: %d passed, %d failed%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testEnqueueAndDualRoleSnapshot() {
        Instant fixedTime = Instant.parse("2026-12-26T12:00:00Z");
        MatchmakingQueue queue = new MatchmakingQueue(Clock.fixed(fixedTime, ZoneOffset.UTC));

        Player dual = new Player("P_DUAL", Role.MID, Role.SUPPORT, 1800);
        MatchRequest dualReq = queue.enqueue(dual).orElseThrow();
        assertEquals(PlayerStatus.QUEUED, dual.getStatus(), "Dual-role player should be QUEUED");
        assertEquals(fixedTime, dualReq.getEnqueuedAt(), "Clock timestamp should be used");

        // Dual-role player counts once in size(), once in MID, once in SUPPORT (T-08 / BR-05)
        assertEquals(1, queue.size(), "Unique queued size must be 1");
        assertEquals(1, queue.activeCount(), "Active count must be 1");
        Map<Role, Long> counts = queue.roleCounts();
        assertEquals(1L, counts.get(Role.MID), "MID count must be 1");
        assertEquals(1L, counts.get(Role.SUPPORT), "SUPPORT count must be 1");
        assertEquals(0L, counts.get(Role.TOP), "TOP count must be 0");

        // Both role snapshots reference the exact same canonical MatchRequest
        Map<Role, List<MatchRequest>> byRole = queue.snapshotByRole();
        assertTrue(byRole.get(Role.MID).get(0) == byRole.get(Role.SUPPORT).get(0),
                "Both role queues must reference the same canonical MatchRequest");

        // Unique snapshot() lists the dual-role player only once
        List<MatchRequest> uniqueSnap = queue.snapshot();
        assertEquals(1, uniqueSnap.size(), "Unique snapshot must not duplicate dual-role player");

        boolean threwUnsupported = false;
        try {
            uniqueSnap.clear();
        } catch (UnsupportedOperationException expected) {
            threwUnsupported = true;
        }
        assertTrue(threwUnsupported, "snapshot() must return an unmodifiable list");
    }

    private static void testDuplicateActiveRequestsRejected() {
        MatchmakingQueue queue = new MatchmakingQueue();
        Player p1 = new Player("P1", Role.TOP, Role.MID, 1500);

        Optional<MatchRequest> first = queue.enqueue(p1);
        assertTrue(first.isPresent(), "First enqueue should succeed");
        assertFalse(queue.enqueue(p1).isPresent(), "Duplicate enqueue while QUEUED must fail");

        Player p1Clone = new Player("P1", Role.SUPPORT, 1500);
        assertFalse(queue.enqueue(p1Clone).isPresent(), "Duplicate playerId across roles must fail");
        assertEquals(PlayerStatus.IDLE, p1Clone.getStatus(), "Rejected clone status must remain IDLE");

        List<MatchRequest> group = new ArrayList<>();
        group.add(first.get());
        for (int i = 2; i <= 10; i++) {
            group.add(queue.enqueue(new Player("P" + i, Role.values()[i % Role.COUNT], 1500)).orElseThrow());
        }

        // QUEUED -> RESERVED -> duplicate still rejected
        assertTrue(queue.reserveAtomically(group, "ATT-1"), "Reservation of 10 queued players must succeed");
        assertEquals(PlayerStatus.RESERVED, p1.getStatus(), "Reserved player must be RESERVED");
        assertFalse(queue.enqueue(p1).isPresent(), "RESERVED player must not enqueue duplicate");
        assertEquals(0, queue.size(), "RESERVED players are logically excluded from queued size");
        assertEquals(10, queue.activeCount(), "RESERVED players remain active");

        // RESERVED -> INVITED -> duplicate still rejected
        assertTrue(queue.markInvited(group, "ATT-1"), "markInvited must succeed for owned RESERVED group");
        assertEquals(PlayerStatus.INVITED, p1.getStatus(), "Invited player must be INVITED");
        assertFalse(queue.enqueue(p1).isPresent(), "INVITED player must not enqueue duplicate");

        // INVITED -> MATCHED -> cannot enqueue directly
        assertTrue(queue.confirmMatch(group, "ATT-1"), "confirmMatch must succeed for 10 INVITED players");
        assertEquals(PlayerStatus.MATCHED, p1.getStatus(), "Player should be MATCHED");
        assertFalse(queue.enqueue(p1).isPresent(), "MATCHED player must not enqueue");

        // Cancel -> CANCELLED player CAN re-queue with a new requestId and arrivalSeq
        Player pCancel = new Player("P_CANCEL", Role.MID, Role.SUPPORT, 1400);
        MatchRequest req1 = queue.enqueue(pCancel).orElseThrow();
        assertTrue(queue.cancel("P_CANCEL"), "Cancel of QUEUED player should succeed");
        assertEquals(PlayerStatus.CANCELLED, pCancel.getStatus(), "Status should be CANCELLED");

        MatchRequest req2 = queue.enqueue(pCancel).orElseThrow();
        assertEquals(PlayerStatus.QUEUED, pCancel.getStatus(), "Re-queued player should be QUEUED");
        assertTrue(req2.getArrivalSeq() > req1.getArrivalSeq(), "Re-queue must get a newer arrivalSeq");
        assertFalse(req2.equals(req1), "Re-queue must get a new MatchRequest ID");
    }

    private static void testCancelQueuedAndReservedBeforeInvite() {
        MatchmakingQueue queue = new MatchmakingQueue();
        assertFalse(queue.cancel(null), "Null playerId should return false");
        assertFalse(queue.cancel("   "), "Blank playerId should return false");
        assertFalse(queue.cancel("MISSING"), "Unknown playerId should return false");

        List<Player> players = createBalancedPlayers("C", 11, 1500);
        List<MatchRequest> reqs = new ArrayList<>();
        for (Player p : players) {
            reqs.add(queue.enqueue(p).orElseThrow());
        }

        // Cancel a QUEUED dual-role player -> removed from both role queues
        assertTrue(queue.cancel("C0"), "Cancelling QUEUED player should succeed");
        assertEquals(PlayerStatus.CANCELLED, players.get(0).getStatus(), "Status must be CANCELLED");
        assertFalse(queue.hasActiveRequest("C0"), "Cancelled player must not be active");
        assertFalse(queue.cancel("C0"), "Double cancel must return false");

        // Reserve C1..C10 as RESERVED
        List<MatchRequest> group = new ArrayList<>(reqs.subList(1, 11));
        assertTrue(queue.reserveAtomically(group, "ATT-CANCEL"), "Reserve 10 players");

        // Cancel C1 while RESERVED (before invitation) -> must succeed and block markInvited!
        assertTrue(queue.cancel("C1"), "Cancelling RESERVED player before invite must succeed");
        assertEquals(PlayerStatus.CANCELLED, players.get(1).getStatus(), "C1 must be CANCELLED");
        assertFalse(queue.markInvited(group, "ATT-CANCEL"), "markInvited must fail when a reserved member cancelled");

        // Rollback remaining 9 RESERVED players -> restored to QUEUED
        assertEquals(9, queue.releaseReservations(group, "ATT-CANCEL"), "Remaining 9 should roll back to QUEUED");
        assertEquals(9, queue.size(), "9 players should be back in QUEUED state");

        // Re-add one more player, reserve, and mark INVITED -> cancel() must NOT remove an INVITED player
        MatchRequest extra = queue.enqueue(new Player("C11", Role.TOP, 1500)).orElseThrow();
        List<MatchRequest> group2 = new ArrayList<>(reqs.subList(2, 11));
        group2.add(extra);
        assertTrue(queue.reserveAtomically(group2, "ATT-INV"), "Reserve second group");
        assertTrue(queue.markInvited(group2, "ATT-INV"), "Invite second group");
        assertFalse(queue.cancel("C2"), "cancel() must NOT remove an INVITED player");
        assertEquals(PlayerStatus.INVITED, players.get(2).getStatus(), "INVITED player must remain INVITED");
    }

    private static void testReserveAtomicallyAndRollback() {
        MatchmakingQueue queue = new MatchmakingQueue();
        List<Player> players = createBalancedPlayers("R", 11, 1600);
        List<MatchRequest> reqs = new ArrayList<>();
        for (Player p : players) {
            reqs.add(queue.enqueue(p).orElseThrow());
        }

        // Invalid sizes & duplicates
        assertFalse(queue.reserveAtomically(reqs.subList(0, 9), "ATT-BAD"), "9 players must not reserve");
        assertFalse(queue.reserveAtomically(reqs, "ATT-BAD"), "11 players must not reserve");
        List<MatchRequest> withDup = new ArrayList<>(reqs.subList(0, 9));
        withDup.add(reqs.get(0));
        assertFalse(queue.reserveAtomically(withDup, "ATT-BAD"), "Duplicate player in selection must fail");
        assertEquals(11, queue.size(), "Queue size unchanged after invalid reservations");

        // Cancel 1 player before commit (T-07) -> zero partial mutation
        List<MatchRequest> candidate10 = new ArrayList<>(reqs.subList(0, 10));
        assertTrue(queue.cancel("R5"), "Cancel R5 before commit");
        assertFalse(queue.reserveAtomically(candidate10, "ATT-1"), "Abort when 1 of 10 cancelled");
        for (int i = 0; i < 10; i++) {
            PlayerStatus expected = (i == 5) ? PlayerStatus.CANCELLED : PlayerStatus.QUEUED;
            assertEquals(expected, players.get(i).getStatus(), "Zero partial mutation expected for R" + i);
        }

        // ABA test: R5 re-queues with a new MatchRequest -> stale candidate10 must still be rejected
        MatchRequest r5NewReq = queue.enqueue(players.get(5)).orElseThrow();
        assertFalse(queue.reserveAtomically(candidate10, "ATT-2"), "Stale MatchRequest after requeue must fail");

        // Fresh selection succeeds as RESERVED; wrong owner cannot release or invite
        candidate10.set(5, r5NewReq);
        assertTrue(queue.reserveAtomically(candidate10, "ATT-3"), "Fresh 10-player selection should reserve");
        assertEquals(0, queue.releaseReservations(candidate10, "WRONG-OWNER"), "Wrong owner cannot release");
        assertFalse(queue.markInvited(candidate10, "WRONG-OWNER"), "Wrong owner cannot mark invited");

        // Correct owner can roll back to QUEUED, preserving priority
        assertEquals(10, queue.releaseReservations(candidate10, "ATT-3"), "Owner rollback restores all 10");
        assertEquals(11, queue.size(), "All 11 players are QUEUED again");
    }

    private static void testInvitationLifecycleAndRequeue() {
        MatchmakingQueue queue = new MatchmakingQueue();
        List<Player> initial10 = createBalancedPlayers("A", 10, 1500);
        List<MatchRequest> initialReqs = new ArrayList<>();
        for (Player p : initial10) {
            initialReqs.add(queue.enqueue(p).orElseThrow());
        }

        Player newer1 = new Player("NEW1", Role.TOP, Role.MID, 1500);
        Player newer2 = new Player("NEW2", Role.SUPPORT, 1500);
        MatchRequest newerReq1 = queue.enqueue(newer1).orElseThrow();
        MatchRequest newerReq2 = queue.enqueue(newer2).orElseThrow();

        // Reserve -> Invite initial 10
        assertTrue(queue.reserveAtomically(initialReqs, "MATCH-1"), "Reserve initial 10");
        assertTrue(queue.markInvited(initialReqs, "MATCH-1"), "Invite initial 10");
        assertEquals(2, queue.size(), "Only 2 newer players should be QUEUED");

        // Player A0 declines
        assertEquals(1, queue.markDeclined(List.of(initialReqs.get(0)), "MATCH-1"), "1 decliner transitioned");
        assertEquals(PlayerStatus.CANCELLED, initial10.get(0).getStatus(), "Decliner should be CANCELLED");
        assertFalse(queue.hasActiveRequest("A0"), "Decliner removed from active index");

        // Reserve and invite 1 replacement (NEW1)
        assertTrue(queue.reserveReplacementsAtomically(List.of(newerReq1), "MATCH-1"), "Reserve replacement");
        assertTrue(queue.markInvited(List.of(newerReq1), "MATCH-1"), "Invite replacement");
        assertEquals(PlayerStatus.INVITED, newer1.getStatus(), "Replacement must be INVITED");
        assertEquals(1, queue.size(), "Only NEW2 should remain QUEUED");

        // Replacement also declines -> fallback requeues the 9 original accepters
        assertEquals(1, queue.markDeclined(List.of(newerReq1), "MATCH-1"), "Replacement declined");
        List<MatchRequest> accepters = initialReqs.subList(1, 10);
        assertEquals(9, queue.requeueInvited(accepters, "MATCH-1"), "All 9 accepters should be requeued");

        // Original arrivalSeq order must be preserved before NEW2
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

        assertEquals(10, queue.size(), "10 unique players queued");
        assertTrue(queue.reserveAndMatchAtomically(reqs, "DIRECT-1"), "Direct match reservation must succeed");
        assertEquals(0, queue.size(), "Queue should be empty after direct match");
        assertEquals(0, queue.activeCount(), "Active map should be empty after direct match");
        for (Role role : Role.values()) {
            assertEquals(0L, queue.roleCounts().get(role), "Role queue must be empty for " + role);
        }
        for (Player p : players) {
            assertEquals(PlayerStatus.MATCHED, p.getStatus(), "Player must be MATCHED");
        }
    }

    private static void testConcurrentContention() {
        MatchmakingQueue queue = new MatchmakingQueue();
        int totalPlayers = 100;
        List<Player> players = createBalancedPlayers("W", totalPlayers, 1500);
        for (Player p : players) {
            assertTrue(queue.enqueue(p).isPresent(), "Enqueue " + p.getId());
        }

        int workerCount = 6;
        ExecutorService pool = Executors.newFixedThreadPool(workerCount);
        CountDownLatch startGate = new CountDownLatch(1);
        Set<String> matchedPlayerIds = Collections.synchronizedSet(new HashSet<>());
        AtomicInteger matchesFormed = new AtomicInteger();
        AtomicInteger duplicateViolations = new AtomicInteger();
        AtomicInteger attemptCounter = new AtomicInteger();

        List<Future<?>> futures = new ArrayList<>();
        for (int w = 0; w < workerCount; w++) {
            final long seed = 1000L + w;
            futures.add(pool.submit(() -> {
                Random rng = new Random(seed);
                try {
                    startGate.await();
                    while (true) {
                        List<MatchRequest> snap = new ArrayList<>(queue.snapshot());
                        if (snap.size() < MatchmakingQueue.MATCH_SIZE) {
                            break;
                        }
                        Collections.shuffle(snap, rng);
                        List<MatchRequest> candidate = snap.subList(0, MatchmakingQueue.MATCH_SIZE);
                        String attemptId = "CONC-" + attemptCounter.incrementAndGet();
                        if (queue.reserveAndMatchAtomically(candidate, attemptId)) {
                            matchesFormed.incrementAndGet();
                            for (MatchRequest req : candidate) {
                                if (!matchedPlayerIds.add(req.getPlayerId())) {
                                    duplicateViolations.incrementAndGet();
                                }
                            }
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }

        startGate.countDown();
        for (Future<?> f : futures) {
            try {
                f.get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new AssertionError("Worker failed: " + e.getMessage(), e);
            }
        }
        pool.shutdownNow();

        assertEquals(0, duplicateViolations.get(), "Zero duplicate player assignments allowed");
        assertEquals(10, matchesFormed.get(), "All 100 players should form 10 matches");
        assertEquals(totalPlayers, matchedPlayerIds.size(), "All 100 distinct players matched once");
        assertEquals(0, queue.size(), "Queue must be empty");
        assertEquals(0, queue.activeCount(), "Active map must be empty");
    }

    /**
     * T-14 regression test: two workers concurrently attempt overlapping 10-player
     * group reservations in opposite selection orders. Ascending player-ID monitor
     * acquisition must complete cleanly within a bounded timeout with zero deadlocks.
     */
    private static void testOverlappingGroupsNoDeadlock() {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 30; round++) {
                MatchmakingQueue queue = new MatchmakingQueue();
                List<Player> players = createBalancedPlayers("T14_R" + round + "_P", 12, 1500);
                List<MatchRequest> reqs = new ArrayList<>();
                for (Player p : players) {
                    reqs.add(queue.enqueue(p).orElseThrow());
                }

                // Group A: players 0..9 in ascending order
                List<MatchRequest> groupA = new ArrayList<>(reqs.subList(0, 10));
                // Group B: players 2..11 in REVERSED order (8 overlapping players, opposite order!)
                List<MatchRequest> groupB = new ArrayList<>(reqs.subList(2, 12));
                Collections.reverse(groupB);

                final int r = round;
                CountDownLatch gate = new CountDownLatch(1);
                Future<Boolean> f1 = pool.submit(() -> {
                    gate.await();
                    return queue.reserveAtomically(groupA, "ATT-A-" + r);
                });
                Future<Boolean> f2 = pool.submit(() -> {
                    gate.await();
                    return queue.reserveAtomically(groupB, "ATT-B-" + r);
                });

                gate.countDown();
                boolean r1 = f1.get(5, TimeUnit.SECONDS);
                boolean r2 = f2.get(5, TimeUnit.SECONDS);

                // Exactly one overlapping group may win; never both, never partial
                assertTrue(r1 ^ r2, "Exactly one overlapping reservation must win in round " + round);
                assertEquals(2, queue.size(), "Exactly 2 unreserved players must remain QUEUED");
                assertEquals(12, queue.activeCount(), "Zero lost requests");
            }
        } catch (Exception e) {
            throw new AssertionError("Overlapping group reservation failed or timed out: " + e.getMessage(), e);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void testNoBusyWaitAndCleanShutdown() {
        MatchmakingQueue queue = new MatchmakingQueue();
        MatchmakingQueue.QueueSnapshot snap = queue.snapshotWithVersion();
        CountDownLatch woke = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);

        Thread worker = new Thread(() -> {
            try {
                long version = snap.version();
                assertTrue(queue.awaitStateChange(version), "Worker should wake on signalWakeup");
                woke.countDown();
                long nextVersion = queue.getStateVersion();
                assertFalse(queue.awaitStateChange(nextVersion), "Worker should return false on shutdown");
                exited.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        worker.start();

        try {
            Thread.sleep(50);
            queue.signalWakeup();
            assertTrue(woke.await(3, TimeUnit.SECONDS), "Worker must wake on signalWakeup()");
            Thread.sleep(50);
            queue.shutdown();
            assertTrue(exited.await(3, TimeUnit.SECONDS), "Worker must exit cleanly on shutdown()");
            worker.join(2000);
            assertFalse(worker.isAlive(), "Worker thread must terminate");
            assertTrue(queue.isShutdown(), "Queue must report shutdown");
            assertFalse(queue.enqueue(new Player("AFTER_SHUTDOWN", Role.TOP, 1500)).isPresent(),
                    "Enqueue after shutdown must be rejected");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during shutdown test", e);
        }
    }

    private static List<Player> createBalancedPlayers(String prefix, int count, int baseMmr) {
        List<Player> players = new ArrayList<>(count);
        Role[] roles = Role.values();
        for (int i = 0; i < count; i++) {
            Role primary = roles[i % roles.length];
            // Give every second player a distinct secondary role to exercise dual-role indexing
            Role secondary = (i % 2 == 0) ? roles[(i + 1) % roles.length] : null;
            players.add(new Player(prefix + i, primary, secondary, baseMmr + (i % 5) * 10));
        }
        return players;
    }

    private static void run(String name, Runnable test) {
        try {
            test.run();
            passed++;
            System.out.println("[PASS] " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] " + name + " -> " + t.getMessage());
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void assertFalse(boolean condition, String message) {
        if (condition) throw new AssertionError(message);
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }
}
