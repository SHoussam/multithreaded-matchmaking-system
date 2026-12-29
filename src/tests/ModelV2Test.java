package tests;

import model.MatchRequest;
import model.MatchmakingConfig;
import model.Player;
import model.PlayerStatus;
import model.Role;

import java.time.Instant;
import java.util.List;

/**
 * Plain-Java verification suite for README v2.0 domain model updates (Section 2 & Section 3.2).
 */
public final class ModelV2Test {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        run("playerStatusIncludesReservedAsActive", ModelV2Test::testPlayerStatusReserved);
        run("playerPrimaryAndDistinctSecondaryRole", ModelV2Test::testPlayerDualRoles);
        run("playerOwnerCheckedReservationLifecycle", ModelV2Test::testPlayerReservationLifecycle);
        run("matchRequestCapturesDualRoles", ModelV2Test::testMatchRequestDualRoles);
        run("configDelayedToleranceFormulaMatchesReadmeTable", ModelV2Test::testDelayedToleranceFormula);

        System.out.printf("%nModelV2Test Summary: %d passed, %d failed%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testPlayerStatusReserved() {
        assertFalse(PlayerStatus.IDLE.isActive(), "IDLE must not be active");
        assertTrue(PlayerStatus.QUEUED.isActive(), "QUEUED must be active");
        assertTrue(PlayerStatus.RESERVED.isActive(), "RESERVED must be active");
        assertTrue(PlayerStatus.INVITED.isActive(), "INVITED must be active");
        assertFalse(PlayerStatus.MATCHED.isActive(), "MATCHED must not be active");
        assertFalse(PlayerStatus.CANCELLED.isActive(), "CANCELLED must not be active");
    }

    private static void testPlayerDualRoles() {
        Player single = new Player("P1", Role.TOP, 1500);
        assertEquals(Role.TOP, single.getPrimaryRole(), "Primary role must be TOP");
        assertTrue(single.getSecondaryRole().isEmpty(), "Secondary role must be empty");
        assertEquals(List.of(Role.TOP), single.getEligibleRoles(), "Eligible roles should have 1 entry");
        assertTrue(single.supportsRole(Role.TOP), "Supports TOP");
        assertFalse(single.supportsRole(Role.MID), "Does not support MID");

        Player dual = new Player("P2", Role.MID, Role.SUPPORT, 2100);
        assertEquals(Role.MID, dual.getPrimaryRole(), "Primary role must be MID");
        assertEquals(Role.SUPPORT, dual.getSecondaryRole().orElseThrow(), "Secondary role must be SUPPORT");
        assertEquals(List.of(Role.MID, Role.SUPPORT), dual.getEligibleRoles(), "Eligible roles should have 2 entries");
        assertTrue(dual.supportsRole(Role.MID), "Supports MID");
        assertTrue(dual.supportsRole(Role.SUPPORT), "Supports SUPPORT");
        assertFalse(dual.supportsRole(Role.ADC), "Does not support ADC");

        boolean rejectedSameRole = false;
        try {
            new Player("P3", Role.MID, Role.MID, 1500);
        } catch (IllegalArgumentException expected) {
            rejectedSameRole = true;
        }
        assertTrue(rejectedSameRole, "Secondary role equal to primary role must be rejected");
    }

    private static void testPlayerReservationLifecycle() {
        Player p = new Player("P104", Role.MID, Role.SUPPORT, 2000);
        assertEquals(PlayerStatus.IDLE, p.getStatus(), "Initial status IDLE");

        assertTrue(p.markQueued("REQ-1"), "IDLE -> QUEUED");
        assertFalse(p.markQueued("REQ-2"), "Duplicate queue while active must fail");
        assertEquals("REQ-1", p.getActiveRequestId(), "Active request ID tracked");

        // Wrong request ID cannot reserve
        assertFalse(p.tryReserve("REQ-WRONG", "ATT-1"), "Wrong requestId must not reserve");

        // Valid reserve succeeds; competing attempt fails
        assertTrue(p.tryReserve("REQ-1", "ATT-1"), "QUEUED -> RESERVED");
        assertEquals(PlayerStatus.RESERVED, p.getStatus(), "Status should be RESERVED");
        assertEquals("ATT-1", p.getReservationOwner(), "Owner should be ATT-1");
        assertFalse(p.tryReserve("REQ-1", "ATT-2"), "Competing attempt must be rejected");

        // Wrong owner cannot release or invite
        assertFalse(p.releaseReservation("REQ-1", "ATT-2"), "Wrong owner must not release");
        assertFalse(p.markInvited("REQ-1", "ATT-2"), "Wrong owner must not invite");

        // Owner rollback restores QUEUED with activeRequestId preserved
        assertTrue(p.releaseReservation("REQ-1", "ATT-1"), "Owner rollback RESERVED -> QUEUED");
        assertEquals(PlayerStatus.QUEUED, p.getStatus(), "Status restored to QUEUED");
        assertEquals("REQ-1", p.getActiveRequestId(), "activeRequestId preserved on rollback");
        assertEquals(null, p.getReservationOwner(), "reservationOwner cleared on rollback");

        // Reserve -> Invite -> Requeue -> Reserve -> Cancel before invite
        assertTrue(p.tryReserve("REQ-1", "ATT-2"), "Re-reserve with ATT-2");
        assertTrue(p.markInvited("REQ-1", "ATT-2"), "RESERVED -> INVITED");
        assertFalse(p.cancelBeforeInvite("REQ-1"), "Cannot queue-cancel an INVITED player");
        assertTrue(p.requeueFromInvited("REQ-1", "ATT-2"), "INVITED -> QUEUED preserves request");
        assertEquals("REQ-1", p.getActiveRequestId(), "activeRequestId preserved after requeue");

        assertTrue(p.tryReserve("REQ-1", "ATT-3"), "Reserve again");
        assertTrue(p.cancelBeforeInvite("REQ-1"), "Cancel while RESERVED before invite must succeed");
        assertEquals(PlayerStatus.CANCELLED, p.getStatus(), "Status is CANCELLED");
        assertEquals(null, p.getActiveRequestId(), "activeRequestId cleared on cancel");
        assertEquals(null, p.getReservationOwner(), "reservationOwner cleared on cancel");
        assertFalse(p.markInvited("REQ-1", "ATT-3"), "Cancelled player cannot be invited");
    }

    private static void testMatchRequestDualRoles() {
        Player p = new Player("P5", Role.JUNGLE, Role.TOP, 1800);
        MatchRequest req = new MatchRequest("REQ-5", p, 5L, Instant.parse("2026-12-26T12:00:00Z"));
        assertEquals(Role.JUNGLE, req.getPrimaryRole(), "Primary role matches");
        assertEquals(Role.TOP, req.getSecondaryRole().orElseThrow(), "Secondary role matches");
        assertEquals(List.of(Role.JUNGLE, Role.TOP), req.getEligibleRoles(), "Eligible roles match");
        assertTrue(req.supportsRole(Role.JUNGLE), "Supports primary");
        assertTrue(req.supportsRole(Role.TOP), "Supports secondary");
        assertFalse(req.supportsRole(Role.SUPPORT), "Rejects unrelated role");
    }

    private static void testDelayedToleranceFormula() {
        MatchmakingConfig cfg = MatchmakingConfig.defaults();
        assertEquals(200, cfg.getInitialMmrSpread(), "Default initial spread 200");
        assertEquals(900, cfg.getInitialToleranceWaitSec(), "Default grace period 900s (15m)");
        assertEquals(50, cfg.getSpreadStep(), "Default spread step 50");
        assertEquals(300, cfg.getSpreadStepIntervalSec(), "Default step interval 300s (5m)");
        assertEquals(400, cfg.getMaxMmrSpread(), "Default max spread 400");
        assertEquals(10000L, cfg.getReplacementTimeoutMs(), "Default replacement timeout 10000ms");

        // Verify exact table from README v2.0 Section 3.2 for anchor MMR = 3000
        assertEquals(200, cfg.allowedSpreadForWaitSeconds(0), "0:00 -> 200");
        assertEquals(200, cfg.allowedSpreadForWaitSeconds(899), "14:59 -> 200");
        assertEquals(250, cfg.allowedSpreadForWaitSeconds(900), "15:00 -> 250");
        assertEquals(250, cfg.allowedSpreadForWaitSeconds(1199), "19:59 -> 250");
        assertEquals(300, cfg.allowedSpreadForWaitSeconds(1200), "20:00 -> 300");
        assertEquals(350, cfg.allowedSpreadForWaitSeconds(1500), "25:00 -> 350");
        assertEquals(400, cfg.allowedSpreadForWaitSeconds(1800), "30:00 -> 400 (cap)");
        assertEquals(400, cfg.allowedSpreadForWaitSeconds(3600), "60:00 -> 400 (capped)");

        assertEquals(2800, cfg.candidateMinMmr(3000, 0), "0 min lower bound 2800");
        assertEquals(2750, cfg.candidateMinMmr(3000, 900), "15 min lower bound 2750");
        assertEquals(2600, cfg.candidateMinMmr(3000, 1800), "30 min lower bound 2600");
        assertEquals(3200, cfg.candidateMaxMmr(3000), "Upper bound stays 3200");

        // Fixed policy stays at 200 regardless of wait
        MatchmakingConfig fixed = cfg.withDynamicTolerance(false);
        assertEquals(200, fixed.allowedSpreadForWaitSeconds(3600), "Fixed mode stays 200");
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
