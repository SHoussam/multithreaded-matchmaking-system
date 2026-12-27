# Multithreaded Video Game Matchmaking System

**Academic Software Engineering Project — Requirements Specification & Design**  
*Java Threads and Stream API*

Academic year 2026–2027 • EMSI Tanger  
Advanced Java • Engineering cycle, year 2  
Version 2.0 • 26 December 2026 • Documentation phase / initial model implementation

---

## Project Summary

This project designs a **Java console simulation** of a competitive online **5v5 video game matchmaking system** (without building an actual game, graphics engine, server, or database). Multiple players request matches concurrently; a matchmaking engine manages five independently locked role queues, filters and prioritizes eligible candidates, forms balanced teams, sends match invitations, handles declines/cancellations, and produces statistics.

- **Java Threads & Concurrency** handle simultaneous player requests, cancellations, waiting without busy-spinning, match acceptance, atomic reservations, and deadlock prevention.
- **Java Stream API** processes candidate snapshots (filtering, scoring, sorting, grouping, balancing) and computes simulation statistics.

---

## Document Contents

1. [Context, Objectives and Scope](#1-context-objectives-and-scope)
2. [Domain Model and Player Lifecycle](#2-domain-model-and-player-lifecycle)
3. [Matchmaking Rules and Match Acceptance](#3-matchmaking-rules-and-match-acceptance)
4. [End-to-End Workflow and Deadlock Scenario](#4-end-to-end-workflow-and-deadlock-scenario)
5. [Functional Requirements](#5-functional-requirements)
6. [Non-Functional Requirements and Constraints](#6-non-functional-requirements-and-constraints)
7. [Technical Design and Course Alignment](#7-technical-design-and-course-alignment)
8. [Console Menu Modes](#8-console-menu-modes)
9. [Validation, Testing and Expected Deliverables](#9-validation-testing-and-expected-deliverables)
10. [Build Tool Decision (Plain `javac` vs. Maven / Gradle)](#10-build-tool-decision-plain-javac-vs-maven--gradle)
11. [Sprint Plan, Ticket Descriptions and Dependencies](#11-sprint-plan-ticket-descriptions-and-dependencies)

---

## 1. Context, Objectives and Scope

### 1.1 Problem Statement

In a multiplayer game, players request matches at the same time. A simple first-come, first-served queue cannot always create a valid match: players may have incompatible skill levels (MMR) or choose roles that are already occupied. A later arrival may complete a team before an earlier arrival can be matched. The challenge is to coordinate concurrent requests without sacrificing correctness, fairness, or responsiveness.

### 1.2 Objectives

- Simulate concurrent arrivals, waiting, cancellations, match invitations, and assignments using **Java Threads**.
- Build a rule-based matchmaking algorithm that selects and balances players using the **Stream API**.
- Prevent shared-state race conditions, duplicate assignments, and inconsistent queue statistics.
- **Mandatory deadlock demonstration:** present a realistic deadlock arising from concurrent role-queue access and group reservation, explain its causes and prevention through diagrams and a step-by-step walkthrough, and demonstrate the corrected synchronization strategy with the running engine.
- Evaluate the trade-off between match quality, queue waiting time, and role availability.
- Demonstrate course concepts with a realistic, reproducible academic simulation.

### 1.3 Scope

| Included | Excluded |
|---|---|
| Local Java console simulation; generated and optionally manual player profiles. | Actual video game, gameplay, graphics engine, or external game integration. |
| Five independently locked role queues, primary/secondary preferences, role & MMR compatibility, waiting-time priority, dynamic tolerance. | Real online servers, player accounts, databases, and authentication. |
| Balanced 5v5 team creation, match acceptance / decline / replacement flow. | Machine learning, production anti-cheat, live game ranking systems. |
| Concurrent tasks, synchronization, Stream pipelines, event logs, and statistics. | Distributed matchmaking, parties, and cross-region networking. |
| Mandatory academic deadlock demonstration (theoretical broken scenario, diagrams, explanation of prevention, and corrected-engine validation); safe reservation/lock management in the actual engine. | Executable broken matchmaking architecture, intentional deadlock reproduction in code, and GUI (optional only after core validation). |
| Console menu showing states and running each supported simulation/test mode. | External frameworks (plain Java SE JDK only). |

### 1.4 Stakeholders and Actors

- **Players:** submit or cancel simulated requests and accept/decline match invitations.
- **Matchmaking Engine:** selects compatible candidates, builds balanced teams, reserves them atomically, and manages replacements.
- **Simulation Operator / User:** navigates the console menu, starts/stops simulations, adjusts parameters, and inspects results.
- **Project Team & Teacher:** evaluate the implementation and its use of Advanced Java course concepts.

#### Use-case diagram

```mermaid
flowchart LR
    P[Simulated Player]
    O[Simulation Operator]

    subgraph S[Matchmaking System]
        U1([Find match])
        U2([Cancel search])
        U3([Accept invitation])
        U4([Decline invitation])
        U5([Receive match assignment])
        U6([Run live simulation])
        U7([Run stress test])
        U9([Compare MMR policies])
        U10([Run acceptance tests])
        U11([View statistics])
        U12([Exit application])
    end

    P --- U1
    P --- U2
    P --- U3
    P --- U4
    P --- U5
    O --- U6
    O --- U7
    O --- U9
    O --- U10
    O --- U11
    O --- U12
```

The player actor represents simulated players, rather than real network clients. The operator controls the console menu and reviews the results.

---

## 2. Domain Model and Player Lifecycle

### 2.1 Core Entities

| Entity | Key Fields / Responsibility |
|---|---|
| `Role` (enum) | `TOP`, `JUNGLE`, `MID`, `ADC`, `SUPPORT` |
| `PlayerStatus` (enum) | `IDLE`, `QUEUED`, `RESERVED`, `INVITED`, `MATCHED`, `CANCELLED` |
| `Player` | Unique `id`, `primaryRole`, optional distinct `secondaryRole`, `mmr` (actual numerical skill rating, unchanged during matchmaking), `status`, active request ID, reservation owner (unique attempt/match ID) |
| `MatchRequest` | `requestId`, canonical `player` reference, `arrivalSeq` (monotonic `long` for deterministic tie-breaking), `enqueuedAt` (timestamp for waiting time); role preferences remain fixed for the active request |
| `Team` | Side (`BLUE` / `RED`), 5 players mapped to their assigned roles, `totalMmr()`, `averageMmr()` |
| `Match` | `matchId`, `teamA`, `teamB`, `createdAt`, `mmrSpread`, `teamMmrDiff`, `avgWaitTime` |
| `MatchmakingConfig` | `initialMmrSpread`, `initialToleranceWaitSec`, `spreadStep`, `spreadStepIntervalSec`, `maxMmrSpread`, `matchmakingTimeScale`, `dynamicToleranceEnabled`, `scarcityBonusEnabled`, `workerCount`, `randomSeed`, `acceptProbability`, `acceptTimeoutMs`, `replacementTimeoutMs` |

### 2.2 Why `PlayerStatus` Matters

The `status` field is essential for correctness across concurrent threads:

- Prevents a player from having more than one active request (`QUEUED`, `RESERVED` or `INVITED`).
- A player may appear in two role queues, but both entries reference the **same MatchRequest and canonical Player**. There are never separate player objects or separate requests for the two preferences.
- `RESERVED` means a worker owns a temporary reservation; `INVITED` means an invitation has been issued for a pending match. Neither is eligible for another match.
- All reads and changes to reservation ownership and status use the same per-player synchronization policy. The owner token and request ID prevent stale operations from releasing or modifying another attempt's reservation.
- Enables clean Stream filtering and accurate status reporting / statistics.

### 2.3 State Transitions

```text
IDLE      ──(join queue)──────────────► QUEUED
QUEUED    ──(player cancels)──────────► CANCELLED
QUEUED    ──(atomic reservation)─────► RESERVED
RESERVED  ──(reservation rolled back)► QUEUED   (original priority)
RESERVED  ──(cancel before invite)───► CANCELLED
RESERVED  ──(invitation issued)──────► INVITED
INVITED   ──(all 10 accept)──────────► MATCHED
INVITED   ──(someone else declines)──► INVITED  (remains reserved)
INVITED   ──(replacement fails)──────► QUEUED   (original priority)
INVITED   ──(player declines/timeout)► CANCELLED
CANCELLED ──(re-queue later)─────────► QUEUED   (new MatchRequest + arrivalSeq)
```

> Note: When match acceptance is disabled for quick baseline tests, the engine finalizes the reserved group directly (`RESERVED` to `MATCHED`). When acceptance is enabled, an individual acceptance is tracked separately from player status; an accepter stays `INVITED` until the match is finalized or the replacement attempt fails.

#### Player lifecycle diagram

```mermaid
stateDiagram-v2
    direction LR
    [*] --> IDLE
    IDLE --> QUEUED: Join
    QUEUED --> RESERVED: Reserve
    RESERVED --> INVITED: Invite
    INVITED --> MATCHED: All accept
    RESERVED --> QUEUED: Rollback
    QUEUED --> CANCELLED: Cancel
    RESERVED --> CANCELLED: Cancel
    INVITED --> CANCELLED: Decline / timeout
    INVITED --> QUEUED: Requeue
    CANCELLED --> QUEUED: New search
```

| Transition | Meaning |
|---|---|
| Join | Create one request and register it in the selected role queue(s). |
| Reserve | Validate and claim the player for one reservation token. |
| Invite | Issue invitations only after the required group is successfully reserved. |
| All accept | Finalize the complete accepted match. |
| Rollback | Release only the owning attempt's reservation; preserve arrival time and sequence. |
| Cancel / Decline / timeout | Resolve cancellation safely, making all role references ineligible. |
| Requeue | After replacement failure, eligible accepters return with their original waiting priority. |
| New search | A cancelled player starts a new request with a new request ID and arrival sequence. |

An individual acceptance or an ongoing replacement search does not change the accepter's `INVITED` status. The optional quick-test transition from `RESERVED` to `MATCHED` is omitted from the diagram for readability.

---

## 3. Matchmaking Rules and Match Acceptance

### 3.1 Proposed Match Format (5v5 MOBA-inspired)

Each match consists of **10 distinct players** arranged into two teams of 5. Each team contains one `Top`, `Jungle`, `Mid`, `ADC`, and `Support` player. A player chooses a primary role and may choose a different secondary role; each player can occupy only one assigned role in a match and have only one active request.

| Rule | Expected Behavior |
|---|---|
| **BR-01 Eligibility** | Only `QUEUED`, non-cancelled, unassigned players are eligible. |
| **BR-02 Roles** | A complete match contains two distinct players per assigned role, one on each team. Each assignment must match a primary or secondary preference; a player cannot fill two slots. Prefer primary roles where compatible with feasibility and waiting priority. |
| **BR-03 MMR** | Check candidate eligibility against the anchor's current search range, then require the highest minus lowest **actual** MMR of the complete group to be within the current permitted spread and the configured maximum. Candidate eligibility alone does not guarantee a valid match. |
| **BR-04 Waiting** | Within feasible choices, prioritize older requests; use `arrivalSeq` or player ID to break ties deterministically. |
| **BR-05 Scarcity** | Scarce roles can complete a match sooner. Count distinct eligible candidates within each role, not CPU thread priority. A dual-role player contributes to both role counts but only once to total queue size and once to a match. |
| **BR-06 Dynamic Tolerance** | When enabled, expand the search range downward for each waiting anchor after an initial 15-minute grace period, then every 5 minutes, up to a configured cap. The actual player MMR never changes; use it for team balancing and match quality. |
| **BR-07 Team Balance** | Use actual (unmodified) MMR to allocate the 5 selected role pairs to Team A and Team B to minimize `|totalMmr(A) - totalMmr(B)|`. |
| **BR-08 Atomic Reservation** | Validate and reserve all 10 players as one group using canonical player locks acquired in ascending player-ID order. Reject a cancelled, stale or already reserved candidate without committing a partial group. Reserve replacements likewise and revalidate the remaining group; only a complete accepted group may be finalized. |

### 3.2 Example Default Configuration

- **Initial MMR spread:** `200` points.
- **Initial grace period:** `initialToleranceWaitSec = 900` (15 simulated minutes); no expansion before this time.
- **Dynamic widening:** `spreadStep = 50` points initially at minute 15, then every `spreadStepIntervalSec = 300` (5 simulated minutes). Widen the lower search boundary only; the upward tolerance remains at the initial 200 points.
- **Maximum MMR spread (cap):** `400` points, configurable; also the absolute maximum actual MMR difference for a complete match.
- **Accelerated demonstration:** `matchmakingTimeScale` controls the simulated matchmaking/waiting clock (e.g., 60 simulated seconds per real second, so a 15-minute grace period takes 15 real seconds). Use the same clock for enqueue timestamps, waiting priority, tolerance and wait statistics; acceptance and replacement deadlines keep their existing timing behavior.
- **Selection policy:** oldest feasible match first; if no complete group can be formed, keep requests queued.
- **Replacement deadline:** `replacementTimeoutMs = 10000` (10 simulated seconds, configurable). This is the total replacement window beginning with the first decline, cancellation or timeout; it is separate from `acceptTimeoutMs`, which limits an individual invitation response. Further declines do not reset the replacement deadline.

> These values are starting points for experiments and can be changed in `MatchmakingConfig`.

#### Dynamic MMR tolerance — long-waiting players

Players at very high MMR may wait longer because compatible players are rare. The engine helps these players by widening their search range rather than reducing their real skill rating. The oldest feasible request is used as the anchor; for each candidate anchor, calculate the tolerance from its own original `enqueuedAt`. The policy does not require an arbitrary high-MMR threshold.

Let `w` be the anchor's elapsed waiting time in simulated seconds, `B = initialMmrSpread`, `G = initialToleranceWaitSec`, `I = spreadStepIntervalSec`, `S = spreadStep` and `C = maxMmrSpread`. Require `0 <= B <= C`, `G >= 0`, `I > 0` and `S > 0`; the matchmaking clock scale must also be positive.

```text
if dynamicToleranceEnabled is false or w < G:
    expansions = 0
else:
    expansions = 1 + floor((w - G) / I)

allowedSpread = min(C, B + expansions * S)
candidateMinimum = anchor.actualMmr - allowedSpread
candidateMaximum = anchor.actualMmr + B
```

Example for a player with actual MMR = 3,000:

| Waiting time | Actual MMR | Downward tolerance / permitted group spread | Candidate MMR range |
|---|---:|---:|---|
| 0–14:59 min | 3,000 | 200 | 2,800–3,200 |
| 15–19:59 min | 3,000 | 250 | 2,750–3,200 |
| 20–24:59 min | 3,000 | 300 | 2,700–3,200 |
| 25–29:59 min | 3,000 | 350 | 2,650–3,200 |
| 30+ min | 3,000 | 400 (cap) | 2,600–3,200 |

These ranges identify individually eligible candidates, not automatically compatible groups. For example, at minute 30, a group containing both a 2,600 and a 3,200 MMR player would have a spread of 600 and must be rejected even though both pass the individual filter. The actual maximum-minus-minimum MMR of the ten players must not exceed the allowed spread (400 at the cap). Full role and uniqueness requirements remain mandatory.

The engine reevaluates the queue when an expansion becomes due, even if no new player arrives. Compute tolerance from elapsed time rather than repeatedly modifying player data. With dynamic tolerance disabled, the initial range and group spread remain constant. If a player cancels and starts a new request, the clock resets; if eligible accepters return to their existing request after replacement failure, preserve the original waiting time as already specified.

Once a complete group is reserved, retain its permitted group spread for the pending match and replacements (in the pending match coordinator context). When all players accept and the match starts (`MATCHED`), stop using the search tolerance for that request. Actual MMR was never reduced, so nothing needs to be restored.

#### Dynamic tolerance flowchart

```mermaid
flowchart TD
    A[Player joins role queues] --> B[Calculate search range from waiting time]
    B --> C[Filter and find 10 distinct compatible players]
    C --> D{Valid complete group?}
    D -->|No| E[Wait for queue change or next tolerance threshold]
    E --> F{Shutdown or request cancelled?}
    F -->|Yes| X[Stop this search]
    F -->|No| B
    D -->|Yes| G[Reserve group and keep its permitted spread]
    G --> H{Reservation successful?}
    H -->|No| B
    H -->|Yes| I[Send invitations]
    I --> J{All 10 accept?}
    J -->|Yes| K[Start match using actual MMR]
    J -->|No| L[Existing replacement process]
    L -->|Complete and accepted| K
    L -->|Replacement fails| M[Requeue eligible accepters with original wait]
    M --> B
```

#### Dynamic tolerance timing diagram

```mermaid
flowchart LR
    A["0 min: lower 2800"] --> B["15 min: lower 2750"]
    B --> C["20 min: lower 2700"]
    C --> D["25 min: lower 2650"]
    D --> E["30 min: lower 2600"]
    E --> F[Cap reached]
```

In this example the actual MMR is 3,000 and the upper search limit stays at 3,200 throughout. The first expansion occurs at 15 minutes, not before. Further expansions stop at the cap.

### 3.3 Priority and Fairness

Waiting time increases selection priority, but cannot override role requirements or the maximum MMR spread. Scarce roles naturally have more opportunities to complete a match; an optional scarcity bonus may be tested separately.

### 3.4 Team Balancing Strategy

With 5 role pairs `(Top1, Top2), (Jgl1, Jgl2), (Mid1, Mid2), (Adc1, Adc2), (Sup1, Sup2)`, each pair can be placed as `(Team A, Team B)` or `(Team B, Team A)`. There are only 2⁵ = 32 possible splits (16 unique by symmetry). Checking all splits exhaustively guarantees the **exact minimum** team MMR difference in microseconds, with deterministic tie-breaking by `arrivalSeq`.

### 3.5 Match Acceptance, Decline and Replacement System

Once 10 compatible players are atomically reserved as `RESERVED`, the engine transitions the complete group to `INVITED` and begins the acceptance process:

1. **Invitation:** Send a simulated match invitation to all 10 players (handled asynchronously without holding any role queue or player lock).
2. **All 10 accept:** Transition all 10 to `MATCHED`, finalize the match using actual MMR and end the search tolerance for these requests, print `Match Started!`, and log statistics.
3. **One or more decline / cancel / time out:**
   - Declining, cancelling or timed-out players transition to `CANCELLED` and are removed from the proposed match.
   - Accepters remain reserved with status `INVITED`; they are not immediately returned to the queue.
   - The engine uses the dedicated `chooseReplacements()` vacancy-selection function to select candidates for the missing role(s), respecting the permitted MMR spread recorded at group reservation, the actual MMR of the entire proposed group, and existing waiting-time priority.
   - Atomically validate and reserve replacements as `RESERVED`, transition them to `INVITED`, invite them asynchronously, and repeat only within the configured replacement window. Individual replacement invitations must not extend the overall deadline. Wait for queue changes or a relevant timer instead of busy-spinning when no replacement is available.
   - When all 10 players have accepted, re-evaluate team balance and revalidate the complete group before atomically finalizing the match as `MATCHED`.
   - **Fallback rule:** If replacements cannot be found and accepted before the deadline, cancel the proposed match and return remaining eligible accepters to `QUEUED` **with their original `arrivalSeq` and `enqueuedAt`** so they retain their waiting priority. Unresolved invitations must be resolved or expired according to their deadlines; no reservation may be left behind.
4. **Queue cancellation:** Any player still `QUEUED` can cancel at any time and is safely removed from both role indices. If cancellation wins before invitation for a `RESERVED` player, the owning attempt must revalidate and roll back or retry; it cannot invite a cancelled player.

---

## 4. End-to-End Workflow and Deadlock Scenario

### 4.1 Complete Matchmaking Workflow

```text
Player Request (Runnable submitted to bounded ExecutorService)
        │
        ▼
  MatchmakingQueue — five independent role queues
        │   • One canonical MatchRequest referenced by its primary/secondary roles
        │   • One lock per role, plus shared per-player reservation state
        │   • Workers wait for changes without holding role/player locks
        ▼
  Matcher Worker Thread(s)
        │
        ▼
  choosePlayers()   [Streams on role snapshots; choose 10 distinct players]
        │             Compute anchor tolerance from waiting time (15 min, then every 5 min)
        │             filter() → map() → sorted() → feasible role assignment
        ▼
  createTeams()     [Splits 5 assigned role pairs for minimum team MMR diff]
        │
        ▼
  createGame()      [Atomically reserve group → RESERVED → INVITED]
        ├── All 10 accepted ──► MATCHED → end tolerance search, use actual MMR
        │                      Print "Match Started!" & log stats
        └── Someone declined / cancelled
                │
                └──► Keep accepters INVITED; search via chooseReplacements()
                     ├── All 10 accept before deadline → revalidate, rebalance, MATCHED
                     └── Deadline expires → requeue eligible accepters with original priority
```

#### Sequence diagram — Player join, team creation and match acceptance

```mermaid
sequenceDiagram
    actor P as Players
    participant S as SimulationRunner
    participant Q as MatchmakingQueue
    participant E as MatchmakingEngine
    participant L as EventLog

    P->>S: Find match with role preferences
    S->>Q: enqueue(request)
    Note right of Q: Register one request in preferred role queues
    S->>L: Log JOIN
    Q-->>S: QUEUED

    E->>Q: snapshot()
    Q-->>E: Immutable role candidates
    E->>E: Calculate anchor search range from elapsed wait
    E->>E: choosePlayers(snapshot)

    alt Compatible group of 10 distinct players available
        E->>E: createTeams(players)
        Note right of E: Evaluate 32 splits using actual MMR
        E->>E: createGame(teams)
        E->>Q: reserveAtomically(selected10, attemptId)

        alt Reservation successful
            Q-->>E: RESERVED
            Note right of E: Retain permitted group spread
            E->>Q: Validate ownership and mark INVITED
            E-->>P: Send invitations asynchronously
            E->>L: Log INVITE_SENT
            Note over P,Q: No role or player locks held while waiting
            P-->>E: Accept / decline / timeout outcome

            alt All 10 accept
                E->>Q: Revalidate and finalize atomically
                E->>L: Log MATCH_CREATED
                E-->>P: Match Started!
                Note right of E: Search tolerance ends - actual MMR unchanged
            else One or more decline or time out
                E->>Q: Cancel failed requests and keep accepters INVITED
                E->>L: Log DECLINE

                loop Vacancies remain and before replacement deadline
                    E->>Q: snapshot()
                    Q-->>E: Available role candidates
                    E->>E: chooseReplacements(snapshot, missingRoles, reservedGroup)
                    alt Compatible replacements available
                        E->>Q: Atomically reserve replacements
                        alt Reservation successful
                            E->>Q: Validate ownership and mark INVITED
                            E-->>P: Invite replacements
                            E->>L: Log REPLACE and INVITE_SENT
                            P-->>E: Acceptance outcome
                            E->>Q: Cancel any failed replacement requests
                        else Reservation failed
                            E->>L: Log RESERVATION_FAILED
                            Note right of E: Retry from a fresh snapshot
                        end
                    else No eligible replacements
                        E->>Q: Wait for queue change or deadline
                    end
                end

                alt All 10 accepted and group valid before deadline
                    E->>E: Re-evaluate team balance
                    E->>Q: Revalidate and finalize atomically
                    E->>L: Log MATCH_CREATED
                    E-->>P: Match Started!
                    Note right of E: Search tolerance ends - actual MMR unchanged
                else Deadline expired or group invalid
                    E->>Q: Release eligible accepters back to QUEUED
                    Note right of Q: Preserve arrivalSeq and enqueuedAt
                    E-->>P: Proposed match cancelled
                end
            end

        else Reservation failed
            Q-->>E: No partial reservation
            E->>L: Log RESERVATION_FAILED
            Note right of E: Retry from a fresh snapshot
        end
    else No compatible group
        E->>Q: Wait for queue change, next expansion or shutdown
        Note over S,Q: Timer signals at tolerance thresholds, no new arrival required
        S->>Q: Notify on tolerance timer tick
        Q-->>E: Wake and reevaluate with fresh snapshot
    end
```

Stream selection operates outside role and player locks. Snapshots are advisory: the engine must revalidate live requests, ownership and compatibility before reserving, inviting and finalizing. If cancellation wins between reservation and invitation, roll back or retry before sending invitations. A failed reservation cannot create a partial match. The replacement path retains accepter priority; queues remain available to other workers while waiting for player responses.

### 4.2 Important Java Clarifications

1. **Streams process data, not threads:** You do **not** pass a `Thread` object through a Java Stream. Each arrival task registers one `MatchRequest` in one or two role queues. The Stream pipeline operates on immutable copies of candidate data (not mutable live player objects), with the request ID and eligible roles retained for later validation.
2. **Bounded worker pool (`ExecutorService`):** For small demos (e.g., 10–20 players), individual threads are easy to visualize. For larger simulations (100–1,000 requests), tasks (`Runnable`) are submitted to a **bounded `ExecutorService`** thread pool to avoid creating unlimited OS threads.

### 4.3 Deadlock Demonstration (Mandatory Academic Deliverable & Prevention)

**Mandatory demonstration:** The deadlock is a central part of the academic project, report and final presentation. The team must demonstrate how the broken architecture would reach a circular wait, explain how the corrected architecture avoids it, and show the actual corrected implementation in action. The broken scenario is presented using the diagrams and walkthrough below rather than executed as a deliberately broken program. The application is to implement only the corrected strategy.

#### Context — independently locked role queues

Five role queues allow operations on different roles to proceed concurrently. A dual-role player is indexed in both preferred queues, so two workers can independently discover the same candidate. The risk occurs when a worker retains its current role's lock while trying to inspect the other role queue to verify the candidate's availability before claiming or removing the references. This is a realistic consequence of a naive fine-grained locking design, not a dependency between `choosePlayers()` and `createGame()`. No decline or match expiration is needed.

**Example:** Player A (ID 104) prefers Mid and Support.

| Step | Worker 1 | Worker 2 |
|---|---|---|
| 1 | Acquires `L_MID`, finds Player A | Acquires `L_SUPPORT`, finds Player A |
| 2 | Retains Mid Lock and requests Support Lock to verify A | Retains Support Lock and requests Mid Lock to verify A |
| 3 | Waits for Worker 2 | Waits for Worker 1 |
| 4 | Cannot finish or release first lock | Cannot finish or release first lock |

The two workers hold exclusive resources, wait for another resource without releasing their own, cannot forcibly take the other lock, and form a circular wait. This is a **deadlock**.

#### Deadlock diagram — Broken architecture (theoretical only)

```mermaid
flowchart LR
    A[Worker 1] -->|Requests| S[Support Lock]
    S -->|Held by| B[Worker 2]
    B -->|Requests| M[Mid Lock]
    M -->|Held by| A
```

```mermaid
sequenceDiagram
    participant A as Worker 1
    participant M as Mid Queue
    participant S as Support Queue
    participant B as Worker 2
    A->>M: Acquire lock and select Player A
    B->>S: Acquire lock and select Player A
    A->>S: Request lock to verify Player A
    B->>M: Request lock to verify Player A
    Note over A,B: DEADLOCK - each holds a lock the other needs
```

**Deadlock versus race condition:** If the two workers instead remove A from their respective queues and then check the other queue, both may find A missing and assume the other worker took the player. Mere absence does not create a deadlock; it is a race condition that can cause duplicate invitations or a lost request. It becomes a deadlock only if the workers are indefinitely waiting on each other's resources or actions. Existence in a role queue is not proof of ownership.

#### Deadlock prevention diagram — Corrected architecture (implementation target)

```mermaid
sequenceDiagram
    participant A as Worker 1
    participant M as Mid Queue
    participant S as Support Queue
    participant P as Shared Player A
    participant B as Worker 2
    A->>M: Copy candidates under Mid Lock
    B->>S: Copy candidates under Support Lock
    A->>M: Release Mid Lock
    B->>S: Release Support Lock
    A->>P: tryReserve(A, attempt1)
    P-->>A: Success - RESERVED by attempt1
    B->>P: tryReserve(A, attempt2)
    P-->>B: Rejected - already reserved
    Note over A,B: Only one attempt owns Player A
    B->>B: Select another eligible candidate
```

This diagram illustrates the individual atomic claim. In the full engine, the group reservation uses the same shared-player synchronization policy for all selected players and validates the complete group before committing (see Section 7.1). Either worker can win; the second worker must never wait for the first to surrender ownership. The worker may briefly wait for the player monitor to be released, but if the player is already reserved, the attempt fails and the worker retries with fresh candidates.

**Prevention used in the main engine:**
1. Copy role candidates while holding only one role lock at a time. Release it before checking player status or acquiring any other lock.
2. Use a synchronized canonical player state and reservation token as the source of truth. Validate the active request, state and owner atomically; never infer ownership from the other queue.
3. For multi-player reservation/finalization, acquire involved player monitors in ascending unique player-ID order, validate all, and commit or abort as a group. Never hold a role queue lock or wait for an acceptance response while acquiring player locks.
4. Keep reserved/invited requests logically ineligible in both queues. Remove or restore references safely one role at a time; validate request identity for cleanup. If a future operation truly requires multiple role locks, use one consistent role order (`TOP → JUNGLE → MID → ADC → SUPPORT`) everywhere instead of opposing orders.

#### Additional risk — overlapping group reservations

An atomic group reservation must coordinate the locks of its selected players. Without a fixed ordering, two workers assembling overlapping matches could naturally acquire the player locks in opposite orders: Worker 1 holds Player A (ID 104) and requests Player B (ID 205), while Worker 2 holds B and requests A.

```mermaid
flowchart LR
    A[Worker 1] -->|Requests| PB[Player 205 Lock]
    PB -->|Held by| B[Worker 2]
    B -->|Requests| PA[Player 104 Lock]
    PA -->|Held by| A
```

This is a second theoretical circular-wait example within the same architecture, not an additional feature or implementation.

#### Corrected architecture — ordered group reservation

Both workers may select players in different orders, but must acquire the involved player monitors in the same ascending player-ID order. The following diagram illustrates only the two overlapping players; a complete reservation follows the same rule for all ten.

```mermaid
sequenceDiagram
    participant W1 as Worker 1
    participant A as Player 104 Lock
    participant B as Player 205 Lock
    participant W2 as Worker 2
    Note over W1,W2: Different selected groups overlap at players 104 and 205
    W1->>A: Acquire player 104
    W2->>A: Request player 104
    Note right of W2: Wait without holding player 205
    W1->>B: Acquire player 205
    W1->>W1: Validate all selected players and commit reservation
    W1->>B: Release lock
    W1->>A: Release lock
    A-->>W2: Acquire player 104
    W2->>B: Acquire player 205
    W2->>W2: Revalidate group and reject already reserved players
    W2->>B: Release lock
    W2->>A: Release lock
    Note over W1,W2: No circular wait - retry with fresh candidates if needed
```

#### Mandatory deadlock demonstration — presentation procedure

The demonstration is required even though the broken version is not implemented in Java.

| Step | What the team demonstrates | Evidence |
|---|---|---|
| 1. Initial state | Show Player A referenced in the Mid and Support queues. Explain why two workers may select the same player. | Role-queue architecture and initial-state explanation. |
| 2. Broken behavior | Walk through each worker acquiring its own queue lock and requesting the other's lock. Show the circular wait; distinguish it from a race condition. | Broken architecture sequence and resource-allocation diagrams. |
| 3. Deadlock conditions | Explain mutual exclusion, hold-and-wait, no preemption and circular wait in the example. Repeat the same reasoning for overlapping group reservations with inconsistent player-lock order. | Theoretical diagrams and oral explanation. |
| 4. Solution | Explain why copying candidates and releasing the role lock before player reservation eliminates the nested role-queue cycle. Explain how shared atomic reservation prevents duplicate ownership and why ordered player locks eliminate the group-lock cycle. | Corrected architecture and ordered-reservation sequence diagrams. |
| 5. Live validation | Run the corrected engine and the concurrent reservation/prevention acceptance tests (T-06 and T-14), then show normal matchmaking progress and test outcomes. | Actual console output and recorded test results (once implemented). |

**Demonstration acceptance criteria:** The team can reproduce the reasoning on the diagrams, identify all four deadlock conditions, explain the difference from a race condition, justify the synchronization solution and show that the corrected implementation passes the relevant contention tests. The broken portion is a required theoretical demonstration, not a runtime mode. No separate executable deadlock module, deliberately blocked threads or runtime deadlock detector is required. Passing the corrected-engine tests confirms the exercised scenarios, not a universal proof of deadlock freedom.

---

## 5. Functional Requirements

| ID | Requirement |
|---|---|
| **FR-01** | Create simulated players with unique IDs, primary and optional distinct secondary roles, valid numerical MMR, and initial status `IDLE`. |
| **FR-02** | Allow concurrent requests to enter five independently locked role queues; reference one canonical request in each preferred role queue. |
| **FR-03** | Record arrival sequence/time and compute current waiting duration. |
| **FR-04** | Reject duplicate active requests (`QUEUED`, `RESERVED` or `INVITED`) for the same player, including across roles. |
| **FR-05** | Allow a queued or reserved player to cancel before invitation and safely invalidate/remove the request from both role queues. |
| **FR-06** | Maintain player status transitions: `IDLE`, `QUEUED`, `RESERVED`, `INVITED`, `MATCHED`, `CANCELLED`. |
| **FR-07** | Evaluate eligible candidates when new requests arrive, cancellations occur, or a tolerance expansion becomes due (15 simulated minutes, then every 5 minutes by default); timer wakeups work even without new arrivals. |
| **FR-08** | Count available players per role and identify scarce roles that constrain match formation. |
| **FR-09** | Filter incompatible candidates by status, role, and dynamic MMR search range; validate the complete group against its permitted actual MMR spread. |
| **FR-10** | Order eligible candidates using waiting-time priority and deterministic tie-breaking. |
| **FR-11** | Select 10 distinct compatible players assigned to 2 slots per role, honoring primary/secondary preferences without double-counting. |
| **FR-12** | Create 2 teams, each containing all 5 roles, minimizing team MMR difference. |
| **FR-13** | Atomically reserve all 10 selected players using the canonical state and owner token; make each player ineligible across all role queues before inviting. |
| **FR-14** | Create a match ID, run the acceptance/invitation check, keep accepters reserved while seeking replacements within a configurable deadline, and return eligible accepters to the queue if replacement fails. |
| **FR-15** | Keep unmatched requests in the queue for future evaluation. |
| **FR-16** | Support configurable MMR thresholds, initial tolerance wait, widening interval and amount, maximum spread, matchmaking clock acceleration, dynamic tolerance, arrival rate, accept probability, acceptance and replacement timeouts, and worker count. |
| **FR-17** | Report unique queued players, eligible candidates per role (role counts can overlap), matches created, declines/replacements, and average/max wait times. |
| **FR-18** | Record `JOIN`, `CANCEL`, `INVITE_SENT`, `ACCEPT`, `DECLINE`, `REPLACE`, `MATCH_CREATED`, `RESERVATION_FAILED`, and `SHUTDOWN` events with timestamps. |
| **FR-19** | Start and stop a simulation cleanly, reporting any remaining queued players. |
| **FR-20** | Optional: compare fixed MMR tolerance vs. dynamic tolerance under identical seeded arrivals. |
| **FR-21** | Provide the mandatory deadlock demonstration through diagrams and a step-by-step theoretical walkthrough, with live validation of the corrected engine; implement only safe atomic reservation, short role-lock sections and ordered player locks. |

---

## 6. Non-Functional Requirements and Constraints

| ID | Requirement / Acceptance Criterion |
|---|---|
| **NFR-01 Correctness** | Every created match satisfies BR-01 to BR-08. No player appears twice in the same match or in concurrent assignments. |
| **NFR-02 Thread Safety** | Each role queue has its own lock; one canonical player synchronization policy protects request ownership, status and reservations across queues. Candidate reads use immutable snapshots. |
| **NFR-03 Atomicity** | Group reservation validates all candidates under ordered player locks before committing; if any is unavailable, no partial reservation or match is committed. No duplicate invitation or orphan reservation. |
| **NFR-04 Responsiveness** | Concurrent arrivals and cancellations stay processable while selection runs; avoid holding locks during heavy Stream work or sleep/I/O. |
| **NFR-05 Resource Use** | Use a bounded `ExecutorService` pool for the main simulation; never spawn unbounded permanent threads. |
| **NFR-06 Liveness** | Avoid busy-waiting and deadlocks in the main engine; waiting workers wake cleanly on shutdown. |
| **NFR-07 Fairness** | Prefer older feasible requests; keep original `arrivalSeq` and `enqueuedAt` when accepters are returned to queue. Never alter actual MMR to obtain eligibility; never exceed the configured maximum actual group spread. |
| **NFR-08 Reproducibility** | Use a configurable random seed and deterministic tie-breaks (`arrivalSeq`, `playerId`). |
| **NFR-09 Maintainability** | Separate model, queue, engine, acceptance, simulation, stats, and tests into clean packages; no duplicate or deliberately broken engine. |
| **NFR-10 Observability** | Log timestamped events and Stream-aggregated metrics sufficient to explain decisions and concurrency behavior. |
| **NFR-11 Portability** | Java SE standard library only (JDK 17 or later) — no external frameworks or dependencies. |
| **NFR-12 Usability** | Clear console menu showing live states and each mode; reject invalid inputs safely. |

### Performance Validation Target

Simulate **100** and **1,000** requests with bounded workers and measure processing duration, completed matches, remaining requests, and waiting-time distribution. Measure role-queue contention if useful; independent locks permit parallel work on different roles, but actual speed-up must be measured because full match assembly still requires coordinated reservation. No production throughput or latency guarantee is assumed.

---

## 7. Technical Design and Course Alignment

### 7.1 Conceptual Components

| Component | Responsibility |
|---|---|
| `model` (`Player`, `MatchRequest`, `Role`, `PlayerStatus`, `Team`, `Match`, `MatchmakingConfig`) | Immutable/encapsulated domain data and configuration. |
| `queue` (`MatchmakingQueue`) | Owns the concurrent active-request index and five independently locked role queues; provides snapshots, cancellation, owner-checked group reservation, and change notification. |
| `engine` (`MatchmakingEngine`) | Runs Stream-based `choosePlayers()`, dedicated vacancy selection `chooseReplacements()`, exhaustive `createTeams()`, and `createGame()` + acceptance/replacement coordination. |
| `simulation` (`SimulationRunner`) | Manages bounded `ExecutorService`, seeded player/cancel generator, and clean shutdown. |
| `stats` (`StatisticsService`, `EventLog`) | Timestamped event log and Stream-computed summary statistics. |
| `Main` (Console Menu) | Interactive CLI menu to launch simulations, stress tests, policy comparison, and acceptance tests. |

#### Role-queue and reservation architecture

```mermaid
flowchart TD
    W1[Worker 1] --> M["Mid queue (own lock)"]
    W2[Worker 2] --> S["Support queue (own lock)"]
    Q[MatchmakingQueue] --> T["Top queue (own lock)"]
    Q --> J["Jungle queue (own lock)"]
    Q --> M
    Q --> D["ADC queue (own lock)"]
    Q --> S
    M --> R[MatchRequest A]
    S --> R
    R --> P[Canonical Player A]
    P --> O[Status and reservation owner]
```

**Structure:** `MatchmakingQueue` contains an active-request index (`ConcurrentHashMap<playerId, MatchRequest>` conceptually) and five role-specific collections, each with its own lock. A dual-role request appears in both relevant collections as the same reference, not as two independent players. A stable canonical player object per ID is required across all operations. Requests are arrival-ordered; search results can be sorted with Streams outside locks.

| Resource | Protection / rule |
|---|---|
| Role queue | One lock per role; copy or mutate only that role's index in a short critical section. |
| Canonical player and active request | Player monitor protects status, active request identity and reservation owner; require the current request ID and, for reserved transitions, the owner token before changing it. Enqueue/cancel update the active index consistently under this monitor. |
| Group reservation | Acquire distinct player monitors in ascending ID order; check current request identity, status, assigned role and compatibility, then commit all or none. A single-player `tryReserve()` uses the same monitor. |
| Waiting workers | A separate change-notification monitor and version counter (or equivalent condition) provides `wait()`/`notifyAll()` without holding resource locks. Publish changes after releasing resource locks. Capture the version before scanning, then reacquire the notification monitor and wait only if the version is unchanged and shutdown/deadline conditions permit. This avoids missed signals. |
| Pending match | The owning match coordinator serializes invitation, replacement and finalization decisions. Do not hold a match lock while waiting for role/player locks or acceptance responses. |

**Reservation procedure:**
1. Snapshot each role queue individually, release its lock, and copy synchronized player/request data for Stream selection. Snapshots can become stale; never claim a player based only on a snapshot.
2. Choose 10 distinct player IDs and assign two to each role. A dual-role player must be considered for either role but never both in the same match. If a greedy choice blocks another role, try alternative feasible assignments.
3. Reserve the whole group under ordered player monitors with a unique attempt token. All must still be `QUEUED` and belong to the expected active request. Validate all first, then set `RESERVED` and owner for every player; otherwise change none.
4. Keep active role references indexed while `RESERVED` / `INVITED`, but exclude them logically using the shared status. Before sending invitations, revalidate the entire group and transition it to `INVITED`. Rollback is owner-checked and restores `QUEUED` with original arrival priority.
5. On cancellation or finalization, mark the request ineligible and remove its exact references from the indices. Enqueue/cleanup may use the player monitor followed by one role lock at a time, releasing each role lock before the next. No code may acquire a player monitor while holding a role lock. Check request identity so stale cleanup cannot remove a newer request.
6. Use the same reservation rules for replacements. Never hold a resource lock during waiting, Stream computation, simulated invitation responses or logging/I/O.

The gain is fine-grained concurrency for arrivals, cancellations and candidate snapshots, rather than a guarantee that full-group reservations always run in parallel. Group atomicity and distinct role assignment take precedence over throughput.

#### MatchmakingEngine responsibilities

| Method | Responsibility |
|---|---|
| `choosePlayers()` | Calculate search tolerance per anchor from elapsed wait, filter by actual MMR and search range, then select 10 distinct compatible players and assign two per role from immutable role snapshots, trying alternatives if choices overlap. |
| `chooseReplacements()` | Dedicated vacancy-selection function: select distinct candidates for missing assigned roles while preserving the permitted actual MMR spread recorded at group reservation. |
| `createTeams()` | Evaluate role-pair assignments to minimize the team MMR difference for the selected ten. |
| `createGame()` | Coordinate atomic reservations, invitations, responses, replacements, fallback and finalization. |

#### Class diagram

```mermaid
classDiagram
    namespace model {
        class Player {
            -String id
            -Role primaryRole
            -Role secondaryRole
            -int mmr
            -PlayerStatus status
            -String activeRequestId
            -String reservationOwner
            +tryReserve(requestId, attemptId) boolean
            +releaseReservation(requestId, attemptId) boolean
        }

        class Role {
            <<enumeration>>
            TOP
            JUNGLE
            MID
            ADC
            SUPPORT
        }

        class PlayerStatus {
            <<enumeration>>
            IDLE
            QUEUED
            RESERVED
            INVITED
            MATCHED
            CANCELLED
        }

        class MatchRequest {
            -String requestId
            -Player player
            -long arrivalSeq
            -long enqueuedAt
        }

        class Team {
            -String side
            -Map playersByRole
            +totalMmr() int
            +averageMmr() double
        }

        class Match {
            -String matchId
            -Team teamA
            -Team teamB
            -long createdAt
            -int mmrSpread
            -int teamMmrDiff
            -double avgWaitTime
        }

        class MatchmakingConfig {
            -int initialMmrSpread
            -int initialToleranceWaitSec
            -int spreadStep
            -int spreadStepIntervalSec
            -int maxMmrSpread
            -double matchmakingTimeScale
            -boolean dynamicToleranceEnabled
            -boolean scarcityBonusEnabled
            -int workerCount
            -long randomSeed
            -double acceptProbability
            -long acceptTimeoutMs
            -long replacementTimeoutMs
        }
    }

    namespace queue {
        class MatchmakingQueue {
            -Map activeByPlayerId
            -Map roleQueues
            -Map roleLocks
            -long changeVersion
            +enqueue(request)
            +cancel(playerId)
            +snapshot() List
            +reserveAtomically(candidates, attemptId) boolean
            +releaseReservations(candidates, attemptId)
        }
    }

    namespace engine {
        class MatchmakingEngine {
            +choosePlayers(snapshot) List
            +chooseReplacements(snapshot, missingRoles, reservedGroup) List
            +createTeams(players)
            +createGame(teams)
        }
    }

    namespace simulation {
        class SimulationRunner {
            -ExecutorService executor
            -ScheduledExecutorService toleranceScheduler
            +start()
            +generatePlayers()
            +shutdown()
        }
    }

    namespace stats {
        class EventLog {
            +log(event)
        }
        class StatisticsService {
            +calculateAverageWait()
            +calculateRoleCounts()
            +generateReport()
        }
    }

    namespace tests {
        class TestRunner {
            +register(name, runnable)
            +assertTrue(condition)
            +assertEquals(expected, actual)
            +assertFalse(condition)
            +runAll()
        }
    }

    class Main {
        +main(args)
        +displayMenu()
    }

    Player --> Role
    Player --> PlayerStatus
    MatchRequest --> "1" Player
    Team "1" o-- "5" Player
    Match "1" *-- "2" Team
    MatchmakingQueue "1" o-- "0..*" MatchRequest : indexes by role
    MatchmakingEngine --> MatchmakingQueue
    MatchmakingEngine --> MatchmakingConfig
    MatchmakingEngine --> Match
    MatchmakingEngine --> EventLog
    SimulationRunner --> MatchmakingEngine
    SimulationRunner --> MatchmakingQueue
    SimulationRunner --> MatchmakingConfig
    SimulationRunner --> EventLog
    StatisticsService --> EventLog
    Main --> SimulationRunner
    Main --> StatisticsService
    Main --> TestRunner
```

The diagram reflects the existing package structure and proposed responsibilities. Team and match cardinalities describe complete matches; a proposed match may temporarily have vacancies during replacement. The five role queues are represented by the role-indexed maps inside MatchmakingQueue, and the same request can appear in two role indices. Method signatures, concrete collection types and timestamps are conceptual until verified against the actual Java source.

### 7.2 Java Threads & Concurrency Concepts

| Course Concept | Project Application |
|---|---|
| `Thread`, `Runnable`, `start`, `sleep`, `join` | Concurrent player requests, simulated arrival/decision delays, orderly completion. |
| `synchronized` / `ReentrantLock` | Independently protect the five role indices and synchronize each canonical player's ownership state; acquire group player monitors in a consistent order. |
| `wait()` / `notifyAll()` (or `Condition`) | Wait on a separate change-notification monitor when no feasible group exists; recheck the change version/predicate in a loop without holding role/player locks. |
| `ExecutorService` / thread pool | Bound concurrent producer, matcher, and invitation tasks; shut down cleanly. |
| `ScheduledExecutorService` | A shared bounded scheduler signals the queue when tolerance should be reevaluated (or via suitably frequent timer ticks); no thread per player, no busy-spinning and no locks held while waiting. Stop it on shutdown. |
| Locks & race conditions | Demonstrate duplicate-assignment risk and safe atomic reservation. |
| Deadlocks | Mandatory academic demonstration of the theoretical dual-role Mid/Support circular wait and overlapping player-lock risk, followed by the corrected strategy and live safe-reservation test results. |

### 7.3 Java Stream API Concepts

| Operation | Application |
|---|---|
| `filter()` | Retain eligible `QUEUED` players within the anchor's current MMR search range; use actual MMR to validate the complete group. |
| `map()` | Transform candidates into scored entries and derive waiting durations. |
| `sorted()` | Order candidates by waiting priority with deterministic tie-breaking. |
| `limit()`, `skip()` | Inspect preferred candidates per role and alternatives; a simple top-two selection is insufficient if role candidates overlap. |
| `distinct()` | Deduplicate by player ID (using identity-aware data/equality or an explicit keyed collection); preserve their eligible roles for distinct slot assignment. |
| `collect()`, `groupingBy()`, `count()` | Count available players per role, identify scarce roles, and materialize results. |
| `findFirst()`, `anyMatch()`, `allMatch()` | Select the oldest feasible anchor and validate a full distinct role assignment; having at least two candidates per role is necessary but not sufficient. |
| `min()`, `max()`, `reduce()` | Compute MMR spread, combined team MMR, and optimal balanced team split. |
| `forEach()`, `summaryStatistics()` | Display logs/results and compute average/min/max wait times without mutating shared state. |

### 7.4 Academic References

EMSI Tanger — Advanced Java course PDFs: *JAVA– Threads*; *JAVA– Threads – Part 2*; *JAVA– Threads – Part 3*; *JAVA– Streams_part1*; *JAVA– Streams_part2*.

---

## 8. Console Menu Modes

A simple interactive console menu lets the operator observe thread/player states and run each scenario cleanly:

1. **Run Live Matchmaking Simulation** — configurable small/medium run showing live `JOIN`, `QUEUED`, `RESERVED`, `INVITED`, `ACCEPT`/`DECLINE`, `REPLACE`, `CANCEL`, and `MATCHED` events.
2. **Stress Test (100 / 1,000 Requests)** — bounded `ExecutorService` benchmark reporting duration, matches formed, remaining queue, and wait times.
3. **Policy Comparison (Fixed vs. Dynamic MMR Tolerance)** — run both policies on the exact same random seed (`T-12`) and compare match count, quality, and wait times.
4. **Run Acceptance Test Suite (`T-01` to `T-14`)** — execute automated rule and concurrency checks with pass/fail output.
5. **Exit** — cleanly shut down any active executors.

The mandatory deadlock demonstration (Section 4.3) is presented separately using the broken/corrected diagrams and a live run of the corrected engine and its T-06/T-14 acceptance tests. The broken scenario is not a runnable console option.

---

## 9. Validation, Testing and Expected Deliverables

### 9.1 Acceptance Test Scenarios

| Test | Scenario and Expected Result |
|---|---|
| **T-01** | 10 compatible players (2 per role): exactly 1 complete match. |
| **T-02** | 10 players but no eligible Support (primary or secondary): no match. Also test overlapping role candidates where every queue has 2 candidates but no 10-distinct-player assignment exists; no invalid match. |
| **T-03** | Scarce role arrives late: immediately completes an older compatible group. |
| **T-04** | Several equally eligible players for a role: prefers the oldest feasible request. |
| **T-05** | Incompatible MMR and delayed widening: with the simulated clock, verify 200 tolerance before minute 15, then 250/300/350/400 at minutes 15/20/25/30; cap remains 400 afterward. Verify timer-only wakeup, fixed mode stays at 200, group actual MMR spread never exceeds its limit, actual MMR remains unchanged at reservation and match start, and requeue preserves original waiting priority. |
| **T-06** | Two workers concurrently select the same dual-role player from Mid and Support: exactly one wins the individual reservation, and competing group attempts cannot double-assign or partially reserve. |
| **T-07** | Cancellation during selection: if cancellation commits first, the player cannot be reserved/invited; a stale snapshot from either role is rejected. Verify rollback and preserved priority for the other players. |
| **T-08** | Duplicate requests: one active request per player, one reference per distinct eligible role, and unique overall queue count even when role counts overlap. |
| **T-09** | Uneven MMR: team balancing selects the exact minimum actual MMR difference among role-pair splits, even when search tolerance has expanded. |
| **T-10** | 100 and 1,000 simulated arrivals: report metrics, zero invariant violations, clean shutdown. |
| **T-11** | No compatible arrivals: workers do not spin continuously; shutdown completes cleanly. |
| **T-12** | Same seeded input comparing fixed vs. dynamic tolerance: report match count, quality, wait times, and unmatched players, with actual MMR used for quality and identical simulated clocks. |
| **T-13** | **(a) Successful replacement:** a player declines or times out, remaining accepters stay reserved, a compatible replacement accepts, and the valid match starts. **(b) Replacement deadline:** no compatible replacement accepts before the deadline; eligible accepters return to the queue with their original `arrivalSeq` and `enqueuedAt`, with no orphan reservations. |
| **T-14** | Deadlock-prevention regression: start concurrent workers on overlapping 10-player candidate groups, including dual-role candidates and reversed selection orders. Verify ordered locks allow both attempts to finish within a bounded test timeout, at most one owner per player, no partial group reservation or lost request, and clean shutdown. No deliberate deadlock reproduction. |

### 9.2 Milestones

1. ✅ Finalize unified specification & workflow (`../../Downloads/README.md`).
2. Model `Player`, `MatchRequest`, `Team`, `Match`, `MatchmakingConfig`.
3. Implement `MatchmakingQueue` (five role locks, canonical player reservation, `wait()`/`notifyAll()`, cancel, atomic group reserve).
4. Implement `MatchmakingEngine` (Stream selection, team balancing, dynamic tolerance).
5. Add match acceptance/replacement flow and `SimulationRunner` (`ExecutorService`).
6. Add `StatisticsService`, `EventLog`, and console menu; prepare the mandatory deadlock demonstration (broken scenario walkthrough and corrected-engine validation).
7. Execute `T-01` to `T-14`, finalize report and diagrams for presentation.

### 9.3 Expected Deliverables

- Clean Java source code (plain JDK, no external frameworks).
- This unified `../../Downloads/README.md` with specification, architecture, and run instructions.
- Concise class diagram and sequence diagram.
- Test scenarios and recorded benchmark/test results.
- Live console demonstration showing concurrent requests, role scarcity, waiting priority, match acceptance, and safe reservation.
- **Mandatory deadlock demonstration:** present the broken scenario, four deadlock conditions, sequence/resource diagrams, prevention explanation and live validation of the corrected engine. No executable broken version is required.

---

## 10. Build Tool Decision (Plain `javac` vs. Maven / Gradle)

**Chosen approach: Plain JDK (`javac` / `java`) — no build framework.**

Since this project uses **only the Java SE standard library** (Threads + Streams, zero external dependencies), plain `javac` is the simplest and easiest option to run on any machine with JDK 17+.

| Tool | What It Is | When You Use It | Verdict for This Project |
|---|---|---|---|
| **Plain `javac` / `java` (JDK)** | Java's built-in compiler and runner. You compile `.java` files directly with one command (e.g., `javac -d out ...` and `java -cp out Main`). | Small/medium academic projects using only the standard library (no external JARs). | **Selected** — zero setup, instant compile, no extra config files. |
| **Maven (`pom.xml`)** | Build tool that automatically downloads external libraries (like JUnit, Spring, PostgreSQL drivers) and runs standard lifecycle commands (`mvn test`, `mvn package`). | Larger projects that depend on third-party libraries or team CI pipelines. | Optional later only if you want automated JUnit reports. |
| **Gradle (`build.gradle`)** | Like Maven, but uses a Groovy/Kotlin script; faster incremental builds and very flexible. | Android apps, large multi-module enterprise apps. | Overkill for this academic simulation. |

### Compile and Run (JDK 17+)

From the repository root, check that the JDK is available:

```bash
java -version
javac -version
```

**Windows PowerShell:**

```powershell
$sources = @(Get-ChildItem -Path src -Recurse -Filter '*.java' -File | ForEach-Object { $_.FullName })
javac --release 17 -Xlint:all -d out $sources
java -cp out Main
```

**Linux / Git Bash:**

```bash
javac --release 17 -Xlint:all -d out $(find src -name "*.java")
java -cp out Main
```

Run these from the project root after the relevant source files exist. The commands assume the documented `src/` layout and `Main` in the default package; if the team places it in a named package, use its fully qualified name instead of `Main`. The executable console menu is delivered by ticket #11, so the runtime command cannot be verified until that implementation is available.


#### Compilation and Execution Verification (Ticket #5)

| Verification | Status |
|---|---|
| Development environment | Windows / IntelliJ IDEA (PowerShell). |
| Java compatibility target | JDK 17+; exact installed Java and compiler versions not yet recorded. |
| Compilation commands | Documented for Windows PowerShell and Linux / Git Bash. |
| Compilation result | Pending verification against the team's available Java source files. |
| Application execution | Pending implementation of `Main.java` and the console menu in ticket #11. |

To verify compilation, run the documented command from the repository root and record the compiler outcome. Once ticket #11 is implemented, run `java -cp out Main` and record whether the console menu starts successfully. Do not report compilation or execution as successful until verified.

### Decisions Locked In

- **Build setup:** Plain JDK (`javac` / `java`), JDK 17+ (no Maven/Gradle framework).
- **Match format:** 5v5 MOBA roles (`Top`, `Jungle`, `Mid`, `ADC`, `Support`).
- **Scope:** Includes Match Acceptance (accept/decline/replacement) and a mandatory academic deadlock demonstration. Only the corrected architecture is to be implemented; the broken scenario is demonstrated theoretically through diagrams rather than executed.
- **Queue architecture:** Five independently locked role queues, primary/secondary role preferences, one canonical active request per player, and synchronized reservation ownership. Group reservation uses ascending player-ID lock order.
- **MMR tolerance:** Initial 15-minute grace period, 5-minute widening steps, configurable amount and cap, downward search expansion only. Actual MMR remains unchanged and search tolerance ends when the match starts.
- **Interface:** Simple interactive console menu showing states and running each mode.
- **Current status:** The previous model specification was implemented on branch `feat/123m57f9x1u-project-structure-model`, pending 2 peer reviews as last recorded. The updated role preferences, `RESERVED` state and reservation ownership require a model review/update; implementation against v2.0 (including delayed tolerance settings and the corrected-only architecture) has not been verified.

---

## 11. Sprint Plan, Ticket Descriptions and Dependencies

Anyone in the 3-person team can claim any **unblocked** ticket in the current sprint. Tasks inside the same sprint are independent (parallel); every **`blocked by`** dependency points to a task in an earlier sprint.

> **ClickUp Sync:** All 3 sprint lists, 13 tickets (with descriptions and due dates), and all 20 native `Blocked by` / `Blocking` dependency links were recorded in ClickUp under the **`JAVA`** space. The v0.4 architecture changes below must be synchronized with ClickUp, especially tickets #1, #3, #6, #7, #8, #9, #10 and #12 (and #2 for distinct queue statistics). The v0.5 delayed MMR tolerance changes additionally affect ticket #1 (configuration), #7 (selection), #9 (timer/simulation), #10 (finalization), #12 (tests) and #13 (policy comparison). The v2.0 decision retains ticket #3 as the mandatory deadlock demonstration and prevention deliverable, with the broken scenario presented theoretically rather than through a runtime demo class/menu option. T-14 remains a corrected-engine regression test in ticket #12. The existing #3 → #11 dependency is retained as a design-review prerequisite, not a code dependency. Existing IDs, dates, branches and dependency links are unchanged; live ClickUp tickets have not been edited by this documentation update.

### 11.1 Visual Dependency Graph

```mermaid
flowchart LR
    subgraph S1["Sprint 1 — Foundation (Due 2026-12-24)"]
        T1["#1 model/"]
        T2["#2 stats/"]
        T3["#3 Deadlock demonstration and prevention"]
        T4["#4 tests/ Runner"]
        T5["#5 README Diagrams"]
    end

    subgraph S2["Sprint 2 — Engine & Sim (Due 2026-12-29)"]
        T6["#6 queue/ MatchmakingQueue"]
        T7["#7 engine/ choosePlayers()"]
        T8["#8 engine/ createTeams()"]
        T9["#9 simulation/ SimulationRunner"]
    end

    subgraph S3["Sprint 3 — Testing & Demo (Due 2027-01-02)"]
        T10["#10 engine/ createGame()"]
        T11["#11 Main Console Menu"]
        T12["#12 Tests T-01 to T-11 and T-14"]
        T13["#13 Policy Comparison T-12"]
    end

    T1 --> T6
    T1 --> T7
    T1 --> T8
    T1 --> T9
    T2 --> T9

    T6 --> T10
    T7 --> T10
    T8 --> T10

    T2 --> T11
    T3 --> T11
    T9 --> T11
    T10 --> T11

    T4 --> T12
    T6 --> T12
    T7 --> T12
    T8 --> T12
    T9 --> T12

    T2 --> T13
    T9 --> T13
    T10 --> T13
```

---

### 11.2 Sprint 1 — Foundation (`Due: 2026-12-24`)
[Open Sprint 1 in ClickUp](https://app.clickup.com/90152631998/v/l/li/1200260000017145)

#### #1 — Create project structure and domain model (`model/`)
- **ClickUp:** [123m57f9x1u](https://app.clickup.com/t/123m57f9x1u)
- **Blocked by:** None (start immediately)
- **What you need:** JDK 17+ and this `../../Downloads/README.md` (Section 2).
- **What to do:**
  1. Create the `src/` folder layout (`model/`, `queue/`, `engine/`, `simulation/`, `stats/`, `tests/`). The mandatory deadlock demonstration is part of the documentation/presentation (ticket #3); a previously created `demo/` folder may hold supporting material, but no broken executable is required.
  2. Implement enums `Role` (`TOP`, `JUNGLE`, `MID`, `ADC`, `SUPPORT`) and `PlayerStatus` (`IDLE`, `QUEUED`, `RESERVED`, `INVITED`, `MATCHED`, `CANCELLED`).
  3. Implement `Player` (`id`, `primaryRole`, optional distinct `secondaryRole`, `mmr`, `status`, reservation owner and synchronized state operations), `MatchRequest` (`requestId`, `player`, `arrivalSeq`, `enqueuedAt`), `Team` (`side`, role map, `totalMmr()`, `averageMmr()`), `Match`, and `MatchmakingConfig` (including the initial tolerance wait, widening interval/amount, cap and matchmaking time scale).
- **Done when:** All classes compile cleanly with plain `javac` and match Section 2.

#### #2 — Build `EventLog` and `StatisticsService` (`stats/`)
- **ClickUp:** [123m57f9x1v](https://app.clickup.com/t/123m57f9x1v)
- **Blocked by:** None (start immediately)
- **What you need:** JDK 17+ and the event list in FR-18.
- **What to do:**
  1. Create a thread-safe `EventLog` recording timestamped entries for `JOIN`, `CANCEL`, `INVITE_SENT`, `ACCEPT`, `DECLINE`, `REPLACE`, `MATCH_CREATED`, `RESERVATION_FAILED`, and `SHUTDOWN`.
  2. Create `StatisticsService` using Java Streams (`average()`, `max()`, `min()`, `groupingBy()`, `counting()`, `summaryStatistics()`) to aggregate wait times, eligible candidates per role, unique queued-player count, match counts, MMR spread, and team balance difference. Count a dual-role request once overall and at most once per role.
- **Done when:** Logging works concurrently without losing events, and Stream stats methods compile and print a clean summary.

#### #3 — Prepare mandatory deadlock demonstration and prevention
- **ClickUp:** [123m57f9x1w](https://app.clickup.com/t/123m57f9x1w)
- **Blocked by:** None (start immediately)
- **What you need:** Section 4.3 of this `../../Downloads/README.md` and the agreed queue/reservation architecture.
- **What to do:**
  1. Prepare the step-by-step demonstration of how two workers holding Mid and Support locks can wait for each other when selecting the same dual-role player; explain the four deadlock conditions and distinguish deadlock from race conditions.
  2. Explain the potential circular wait when overlapping player groups acquire their player locks in inconsistent orders.
  3. Prepare the corrected-strategy diagrams and explanation: separate role snapshots from reservations, synchronize player ownership and acquire group player locks in ascending player-ID order. Implementation belongs to ticket #6; the corrected-engine regression test T-14 belongs to ticket #12.
  4. Prepare the required final-presentation walkthrough (Section 4.3) and include the live corrected-engine test outcomes once available. No deliberately broken Java code is needed.
- **Done when:** The theoretical demonstration, corrected-design diagrams, four-condition explanation and presentation walkthrough are prepared and reviewed. The final project presentation must also show the actual corrected-engine validation when implemented. No broken executable, deadlock detector or intentionally triggered deadlock is required.

#### #4 — Write plain-Java test runner utility (`tests/`)
- **ClickUp:** [123m57f9x1x](https://app.clickup.com/t/123m57f9x1x)
- **Blocked by:** None (start immediately)
- **What you need:** JDK 17+ (no JUnit or Maven).
- **What to do:**
  1. Build a small test runner class with `register(name, runnable)` and assertion helpers (`assertTrue`, `assertEquals`, `assertFalse`).
  2. Catch exceptions per test so one failure doesn't stop the rest.
  3. Print a clear `[PASS]` / `[FAIL]` line per test plus a final summary count.
- **Done when:** Sample dummy checks run and report accurate pass/fail counts with `javac` / `java`.

#### #5 — Prepare README diagrams and run commands
- **ClickUp:** [123m57f9x1y](https://app.clickup.com/t/123m57f9x1y)
- **Blocked by:** None (start immediately)
- **What you need:** Sections 2, 4, and 7 of this `../../Downloads/README.md`.
- **What to do:**
  1. Add a clean Mermaid **class diagram** showing `model/`, `queue/`, `engine/`, `simulation/`, `stats/`, and `tests/`.
  2. Add Mermaid **sequence and architecture diagrams** showing role-queue indexing, shared reservation, Player Join → Queue → `choosePlayers()` → `createTeams()` → `createGame()` → Accept/Decline, plus the mandatory deadlock demonstration diagrams and corrected architecture (the broken strategy is presented theoretically).
  3. Add exact copy-paste `javac` / `java` compile-and-run commands.
- **Done when:** All updated Mermaid diagrams render properly on GitHub/Markdown and run commands are documented clearly.

---

### 11.3 Sprint 2 — Core Queue, Engine & Simulation (`Due: 2026-12-29`)
[Open Sprint 2 in ClickUp](https://app.clickup.com/90152631998/v/l/li/1200260000017146)

#### #6 — Implement thread-safe `MatchmakingQueue` (`queue/`)
- **ClickUp:** [123m57f9x1z](https://app.clickup.com/t/123m57f9x1z)
- **Blocked by:** `#1` (`model/`)
- **What you need:** Completed `model/` classes.
- **What to do:**
  1. Hold a concurrent `activeByPlayerId` index and five arrival-ordered role collections, each with its own lock. Primary/secondary references point to one canonical request.
  2. Reject duplicate active requests (`QUEUED`, `RESERVED` or `INVITED`) in `enqueue()` under the canonical player monitor.
  3. Implement `cancel(playerId)` to atomically invalidate a queued/pre-invite reserved request and clean up exact references in both role indices.
  4. Implement `snapshot()` by copying role references under one role lock at a time, then copying synchronized eligible player/request data outside role locks. Stream selection runs on these immutable snapshots.
  5. Use a separate change-notification monitor/version with `wait()`/`notifyAll()` (or `Condition`), waking cleanly on join, cancel, rollback, timer tick, or shutdown.
  6. Implement `reserveAtomically(selected10, attemptId)` under ascending player-ID monitors; validate all then commit all as `RESERVED`, or change none. Add owner-checked rollback/transition operations, and keep reserved references logically ineligible across both roles.
- **Done when:** Concurrent enqueue/cancel/reserve obey `BR-01`, `BR-08`, `NFR-02`, `NFR-03`, and `NFR-06`.

#### #7 — Implement `choosePlayers()` Stream selection (`engine/`)
- **ClickUp:** [123m57f9x20](https://app.clickup.com/t/123m57f9x20)
- **Blocked by:** `#1` (`model/`)
- **What you need:** Completed `model/` classes (works on immutable role-candidate snapshots supplied by the queue, or test fixtures).
- **What to do:**
  1. Count distinct eligible players per role and identify scarce roles; return empty if any role has `< 2` or fewer than 10 unique players are available. These checks alone do not guarantee a feasible assignment.
  2. For each anchor, compute its current allowed spread from elapsed wait: retain the initial range until minute 15, then widen the lower bound by 50 points every 5 minutes (configurable and capped at `maxMmrSpread`). Leave actual MMR unchanged, and use the current range/spread for selection and group validation (Section 3.2).
  3. Using Streams (`filter`, `map`, `sorted`, `limit`, `allMatch`, `findFirst`), try anchors starting from the oldest request. Search feasible assignments of 10 unique player IDs to 2 slots per role, trying alternatives when dual-role candidates overlap. Prefer primary roles where feasible without overriding waiting priority; enforce allowed MMR spread and deterministic tie-breaking by `arrivalSeq`.
- **Done when:** Never mutates shared queue state inside a Stream and respects `BR-02`–`BR-06`.

#### #8 — Implement `createTeams()` balancing (`engine/`)
- **ClickUp:** [123m57f9x21](https://app.clickup.com/t/123m57f9x21)
- **Blocked by:** `#1` (`model/`)
- **What you need:** Completed `model/` classes (`Team`, `MatchRequest`, `Role`).
- **What to do:**
  1. Accept 5 assigned role pairs (10 distinct players: 2 per role); use the assigned role rather than assuming it equals the primary role.
  2. Evaluate all 2⁵ = 32 possible assignments of each pair across Team `BLUE` and Team `RED`.
  3. Pick the split with the exact minimum `|totalMmr(BLUE) - totalMmr(RED)|` (deterministic tie-break by `arrivalSeq`).
- **Done when:** Every returned pair of teams has all 5 roles and mathematically optimal MMR balance (`BR-07`, `T-09`).

#### #9 — Build `SimulationRunner` task generator (`simulation/`)
- **ClickUp:** [123m57f9x22](https://app.clickup.com/t/123m57f9x22)
- **Blocked by:** `#1` (`model/`), `#2` (`stats/`)
- **What you need:** Completed `model/` and `EventLog`/`StatisticsService`.
- **What to do:**
  1. Use a bounded `ExecutorService` thread pool to submit concurrent player join tasks and delayed cancel tasks.
  2. Drive generation with a configurable `randomSeed` so runs are reproducible (`100` and `1,000` request workloads); generate primary and optional distinct secondary roles, including overlapping role preferences.
  3. Log `JOIN`, `CANCEL`, and `SHUTDOWN` events via `EventLog`.
  4. Use a shared `ScheduledExecutorService` to notify waiting workers when tolerance should be reevaluated, even when no requests arrive. Support an accelerated simulated matchmaking clock, and shut down both executors cleanly (`shutdown()` + `awaitTermination()`); report any remaining queued players.
- **Done when:** Runs cleanly with bounded threads, reproducible seeds, and zero hung executors (`NFR-05`, `NFR-08`).

---

### 11.4 Sprint 3 — Integration, Acceptance Flow & Verification (`Due: 2027-01-02`)
[Open Sprint 3 in ClickUp](https://app.clickup.com/90152631998/v/l/li/1200260000017147)

#### #10 — Implement `createGame()` match acceptance and replacement flow (`engine/`)
- **ClickUp:** [123m57f9x23](https://app.clickup.com/t/123m57f9x23)
- **Blocked by:** `#6` (`queue/`), `#7` (`choosePlayers()`), `#8` (`createTeams()`)
- **What you need:** Working `MatchmakingQueue`, `choosePlayers()`, and `createTeams()`.
- **What to do:**
  1. Call `queue.reserveAtomically(selected10, attemptId)` to reserve 10 players as `RESERVED` (if `false`, retry on a fresh snapshot). Revalidate ownership and transition the complete group to `INVITED` before sending invitations; roll back if a cancellation invalidates the group.
  2. Simulate player accept/decline/timeout decisions asynchronously **without holding any role or player locks**.
  3. If all 10 accept → mark `MATCHED`, finalize `Match` using actual MMR, stop search tolerance for the matched requests, print `Match Started!`, and log `MATCH_CREATED`.
  4. If 1+ decline/timeout → mark failed requests `CANCELLED`, keep accepters `INVITED`, and use the dedicated `chooseReplacements()` vacancy-selection function to search for the missing roles within the permitted group MMR spread recorded at reservation. Atomically reserve replacements as `RESERVED`, revalidate and transition to `INVITED`, then invite them asynchronously; do not hold role or player locks during responses.
  5. If all 10 accept within the configured replacement window, re-evaluate team balance and atomically finalize. If the deadline expires, return eligible accepters to `QUEUED` **with their original `arrivalSeq` and `enqueuedAt`**, and release all remaining reservations.
- **Done when:** Full accept/decline/replacement cycle works safely with zero partial matches (`T-13`).

#### #11 — Build interactive `Main` console menu
- **ClickUp:** [123m57f9x24](https://app.clickup.com/t/123m57f9x24)
- **Blocked by:** `#2` (`stats/`), `#3` (deadlock prevention design review), `#9` (`simulation/`), `#10` (`createGame()`)
- **What you need:** Working simulation, engine, stats, and the reviewed mandatory deadlock demonstration materials; corrected-engine test output will support the presentation.
- **What to do:**
  1. Build a simple CLI loop exposing all 5 modes: (1) Live Matchmaking Simulation, (2) Stress Test 100/1,000, (3) Policy Comparison, (4) Acceptance Test Suite `T-01`–`T-14`, (5) Exit.
  2. Validate numeric menu input so bad input never crashes the app.
  3. Cleanly shut down all active executors on Exit.
- **Done when:** Every menu option runs end-to-end and exits cleanly (`NFR-12`).

#### #12 — Implement and run acceptance tests `T-01` to `T-11` and `T-14`
- **ClickUp:** [123m57f9x25](https://app.clickup.com/t/123m57f9x25)
- **Blocked by:** `#4` (`tests/` runner), `#6` (`queue/`), `#7` (`choosePlayers()`), `#8` (`createTeams()`), `#9` (`simulation/`)
- **What you need:** Working test runner, queue, engine, and simulation generator.
- **What to do:**
  1. Implement each scenario from Section 9.1 (`T-01` through `T-11` and `T-14`) using the plain-Java test runner.
  2. Include delayed tolerance thresholds, cap, timer-only wakeup and unchanged actual MMR (`T-05`), dual-role reservation contention and all-or-none group reservation (`T-06`), cancel mid-selection/stale role snapshots (`T-07`), duplicate rejection and unique counting (`T-08`), 100 & 1,000 stress arrivals (`T-10`), idle no-spin shutdown (`T-11`), and bounded overlapping group-reservation tests with reversed selection orders (`T-14`).
- **Done when:** All 12 assigned tests pass with zero invariant violations; T-14 completes within the test timeout without intentionally creating a deadlock.

#### #13 — Run Fixed vs. Dynamic MMR tolerance comparison (`T-12`)
- **ClickUp:** [123m57f9x26](https://app.clickup.com/t/123m57f9x26)
- **Blocked by:** `#2` (`stats/`), `#9` (`simulation/`), `#10` (`createGame()`)
- **What you need:** Working stats service, seeded simulator, and matchmaking engine.
- **What to do:**
  1. Execute the exact same seeded player arrival stream twice: once with `dynamicToleranceEnabled = false`, once with `true` (15-minute grace period and 5-minute expansion steps); use identical clock and arrival settings.
  2. Print a side-by-side comparison table: matches created, average/max MMR spread, average/max team MMR diff, average/max wait time, and unmatched players count.
- **Done when:** Reproducible comparison output is verified and ready for the final report/demo.

---

### 11.5 Git & Peer Review Workflow

Every ticket follows the same **2-approval Pull Request** rule (3-person team: author opens PR, both teammates review and approve before merging):

1. Move the ticket in ClickUp to **`in progress`**.
2. Create a branch from up-to-date `main`:
   ```bash
   git checkout main && git pull
   git checkout -b feat/<clickup-id>-<short-name>
   ```
3. Implement the ticket and verify compilation with plain JDK 17+:
   ```bash
   javac --release 17 -Xlint:all -d out $(find src -name "*.java")
   ```
4. Commit, push your branch, and open a **Pull Request** targeting `main` referencing the ClickUp task ID.
5. **Review rule:** Do **not** merge to `main` until **2 teammates approve** the PR.
6. After merge, move the ClickUp ticket to **`complete`**.

> **Recommended GitHub setting:** In *Settings → Branches → Branch protection rules* for `main`, enable **Require a pull request before merging** and set **Required approving reviews** to **2**.
