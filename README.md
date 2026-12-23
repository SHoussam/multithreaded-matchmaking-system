# Multithreaded Video Game Matchmaking System

**Academic Software Engineering Project — Requirements Specification & Design**  
*Java Threads and Stream API*

Academic year 2026–2027 • EMSI Tanger  
Advanced Java • Engineering cycle, year 2  
Version 0.3 • 21 December 2026 • Documentation phase / initial model implementation

---

## Project Summary

This project designs a **Java console simulation** of a competitive online **5v5 video game matchmaking system** (without building an actual game, graphics engine, server, or database). Multiple players request matches concurrently; a matchmaking engine manages their requests, filters and prioritizes eligible candidates, forms balanced teams, sends match invitations, handles declines/cancellations, and produces statistics.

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
- Demonstrate a **real deadlock scenario** (`createGame()` ↔ `choosePlayers()`) in an isolated test and fix it with consistent lock ordering.
- Evaluate the trade-off between match quality, queue waiting time, and role availability.
- Demonstrate course concepts with a realistic, reproducible academic simulation.

### 1.3 Scope

| Included | Excluded |
|---|---|
| Local Java console simulation; generated and optionally manual player profiles. | Actual video game, gameplay, graphics engine, or external game integration. |
| Shared queue, role & MMR compatibility, waiting-time priority, dynamic tolerance. | Real online servers, player accounts, databases, and authentication. |
| Balanced 5v5 team creation, match acceptance / decline / replacement flow. | Machine learning, production anti-cheat, live game ranking systems. |
| Concurrent tasks, synchronization, Stream pipelines, event logs, and statistics. | Distributed matchmaking, parties, and cross-region networking. |
| Isolated deadlock reproduction test and lock-ordering prevention. | GUI (optional only after core validation). |
| Console menu showing states and running each simulation / demo mode. | External frameworks (plain Java SE JDK only). |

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
        U8([Run deadlock demo])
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
    O --- U8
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
| `PlayerStatus` (enum) | `IDLE`, `QUEUED`, `INVITED`, `MATCHED`, `CANCELLED` |
| `Player` | Unique `id`, `preferredRole`, `mmr` (numerical skill rating), `status` |
| `MatchRequest` | `requestId`, `player`, `arrivalSeq` (monotonic `long` for deterministic tie-breaking), `enqueuedAt` (timestamp for waiting time) |
| `Team` | Side (`BLUE` / `RED`), 5 role-mapped players, `totalMmr()`, `averageMmr()` |
| `Match` | `matchId`, `teamA`, `teamB`, `createdAt`, `mmrSpread`, `teamMmrDiff`, `avgWaitTime` |
| `MatchmakingConfig` | `initialMmrSpread`, `spreadStep`, `spreadStepIntervalSec`, `maxMmrSpread`, `dynamicToleranceEnabled`, `scarcityBonusEnabled`, `workerCount`, `randomSeed`, `acceptProbability`, `acceptTimeoutMs`, `replacementTimeoutMs` |

### 2.2 Why `PlayerStatus` Matters

The `status` field is essential for correctness across concurrent threads:

- Prevents a player from having **more than one active request** (`QUEUED` or `INVITED`).
- Ensures a `CANCELLED` or already `MATCHED` player is never accidentally assigned to a match.
- Protects invited players (`INVITED`) from being picked by a second match while they decide to accept or decline.
- Enables clean Stream filtering and accurate status reporting / statistics.

### 2.3 State Transitions

```text
IDLE      ──(join queue)──────────────► QUEUED
QUEUED    ──(player cancels)──────────► CANCELLED
QUEUED    ──(atomic reservation)─────► INVITED
INVITED   ──(all 10 accept)───────────► MATCHED
INVITED   ──(someone else declines)───► INVITED  (remains reserved)
INVITED   ──(replacement fails)─────► QUEUED   (keeps original arrivalSeq and enqueuedAt)
INVITED   ──(player declines/timeout)─► CANCELLED
CANCELLED ──(re-queue later)──────────► QUEUED   (new MatchRequest + arrivalSeq)
```

> Note: When match acceptance is disabled for quick baseline tests, `QUEUED` transitions directly to `MATCHED` after atomic validation and assignment. When acceptance is enabled, an individual acceptance is tracked separately from the player status; an accepter stays `INVITED` until the match is finalized or the replacement attempt fails.

#### Player lifecycle diagram

```mermaid
stateDiagram-v2
    direction LR
    [*] --> IDLE
    IDLE --> QUEUED: Join
    QUEUED --> INVITED: Reserve
    INVITED --> MATCHED: All accept
    QUEUED --> CANCELLED: Cancel
    INVITED --> CANCELLED: Decline / timeout
    INVITED --> QUEUED: Requeue
    CANCELLED --> QUEUED: New search
```

The main path runs from left to right. Short labels keep the diagram readable:

| Transition | Meaning |
|---|---|
| Join | Create a matchmaking request. |
| Reserve | Atomically reserve the player for an invitation. |
| All accept | All 10 players accept and the complete match is finalized. |
| Cancel | A queued player cancels their search. |
| Decline / timeout | An invited player declines, cancels or fails to respond. |
| Requeue | The replacement deadline expires; eligible accepters return to the queue with their original request and waiting priority. |
| New search | A cancelled player starts a new request with a new arrival sequence. |

An individual acceptance or an ongoing replacement search does not change the player’s `INVITED` status. The optional quick-test transition directly from `QUEUED` to `MATCHED` (acceptance disabled) is described above rather than drawn, to keep the normal lifecycle readable. Reserved players cannot be picked by another worker.

---

## 3. Matchmaking Rules and Match Acceptance

### 3.1 Proposed Match Format (5v5 MOBA-inspired)

Each match consists of **10 distinct players** arranged into two teams of 5. Each team contains one `Top`, `Jungle`, `Mid`, `ADC`, and `Support` player. A player may have at most one active request at a time.

| Rule | Expected Behavior |
|---|---|
| **BR-01 Eligibility** | Only `QUEUED`, non-cancelled, unassigned players are eligible. |
| **BR-02 Roles** | A complete match contains two players per role, one on each team. |
| **BR-03 MMR** | The difference between the highest and lowest MMR in a match must stay within the permitted spread. |
| **BR-04 Waiting** | Within feasible choices, prioritize older requests; use `arrivalSeq` or player ID to break ties deterministically. |
| **BR-05 Scarcity** | Scarce roles can complete a match sooner. Scarcity is measured relative to required slots, not CPU thread priority. |
| **BR-06 Dynamic Tolerance** | When enabled, expand the allowed MMR spread as the oldest candidate waits, up to a configured maximum. |
| **BR-07 Team Balance** | Allocate the 5 selected role pairs to Team A and Team B to minimize `|totalMmr(A) - totalMmr(B)|`. |
| **BR-08 Atomic Reservation** | Validate and reserve all 10 players atomically. A cancelled or already assigned player invalidates the proposed selection (no partial matches). Replacements must also be reserved atomically and revalidated against the remaining group; only a complete accepted group may be finalized. |

### 3.2 Example Default Configuration

- **Initial MMR spread:** `200` points.
- **Dynamic widening:** `+50` points every `15` simulated seconds.
- **Maximum MMR spread (cap):** `400` points.
- **Selection policy:** oldest feasible match first; if no complete group can be formed, keep requests queued.
- **Replacement deadline:** `replacementTimeoutMs = 10000` (10 simulated seconds, configurable). This is the total replacement window beginning with the first decline, cancellation or timeout; it is separate from `acceptTimeoutMs`, which limits an individual invitation response. Further declines do not reset the replacement deadline.

> These values are starting points for experiments and can be changed in `MatchmakingConfig`.

### 3.3 Priority and Fairness

Waiting time increases selection priority, but cannot override role requirements or the maximum MMR spread. Scarce roles naturally have more opportunities to complete a match; an optional scarcity bonus may be tested separately.

### 3.4 Team Balancing Strategy

With 5 role pairs `(Top1, Top2), (Jgl1, Jgl2), (Mid1, Mid2), (Adc1, Adc2), (Sup1, Sup2)`, each pair can be placed as `(Team A, Team B)` or `(Team B, Team A)`. There are only 2⁵ = 32 possible splits (16 unique by symmetry). Checking all splits exhaustively guarantees the **exact minimum** team MMR difference in microseconds, with deterministic tie-breaking by `arrivalSeq`.

### 3.5 Match Acceptance, Decline and Replacement System

Once 10 compatible players are atomically reserved as `INVITED`:

1. **Invitation:** Send a simulated match invitation to all 10 players (handled asynchronously without holding the queue lock).
2. **All 10 accept:** Transition all 10 to `MATCHED`, finalize the match, print `Match Started!`, and log statistics.
3. **One or more decline / cancel / time out:**
   - Declining, cancelling or timed-out players transition to `CANCELLED` and are removed from the proposed match.
   - Accepters remain reserved with status `INVITED`; they are not immediately returned to the queue.
   - The engine uses `chooseReplacements()` (or a replacement-specific overload of `choosePlayers()`) to select candidates for the missing role(s), respecting the permitted MMR spread of the entire proposed group and existing waiting-time priority.
   - Atomically validate and reserve replacements, invite them asynchronously, and repeat only within the configured replacement window. Individual replacement invitations must not extend the overall deadline. Wait for queue changes or a relevant timer instead of busy-spinning when no replacement is available.
   - When all 10 players have accepted, re-evaluate team balance and revalidate the complete group before atomically finalizing the match as `MATCHED`.
   - **Fallback rule:** If replacements cannot be found and accepted before the deadline, cancel the proposed match and return remaining eligible accepters to `QUEUED` **with their original `arrivalSeq` and `enqueuedAt`** so they retain their waiting priority. Unresolved invitations must be resolved or expired according to their deadlines; no reservation may be left behind.
4. **Queue cancellation:** Any player still `QUEUED` can cancel at any time and is safely removed.

---

## 4. End-to-End Workflow and Deadlock Scenario

### 4.1 Complete Matchmaking Workflow

```text
Player Request (Runnable submitted to bounded ExecutorService)
        │
        ▼
  Shared Waiting Queue (MatchmakingQueue — holds MatchRequest data)
        │   • Protects mutations & snapshots with lock
        │   • Threads wait using wait()/notifyAll() (no busy-waiting)
        ▼
  Matcher Worker Thread(s)
        │
        ▼
  choosePlayers()   [Runs Stream pipeline on immutable snapshot]
        │             filter() → map() → sorted() → groupingBy(Role) → limit(2)
        ▼
  createTeams()     [Splits 5 role pairs across BLUE/RED for min MMR diff]
        │
        ▼
  createGame()      [Atomically reserves 10 → sends invitations / checks ready]
        ├── All 10 accepted ──► Status = MATCHED → print "Match Started!" & log stats
        └── Someone declined / cancelled
                │
                └──► Keep accepters INVITED; search via chooseReplacements()
                     ├── All 10 accept before deadline → revalidate, rebalance, MATCHED
                     └── Deadline expires → requeue eligible accepters with original priority
                     (Isolated deadlock demo models re-entry into player selection)
```

#### Sequence diagram — Player join, team creation and match acceptance

```mermaid
sequenceDiagram
    actor P as Players
    participant S as SimulationRunner
    participant Q as MatchmakingQueue
    participant E as MatchmakingEngine
    participant L as EventLog

    P->>S: Find match (concurrent requests)
    S->>Q: enqueue(request)
    S->>L: Log JOIN
    Q-->>S: QUEUED

    E->>Q: snapshot()
    Q-->>E: Immutable candidate data
    E->>E: choosePlayers(snapshot)

    alt Compatible group of 10 available
        E->>E: createTeams(players)
        Note right of E: Evaluate 32 possible splits
        E->>E: createGame(teams)
        E->>Q: reserveAtomically(selected10)

        alt Reservation successful
            Q-->>E: INVITED
            E-->>P: Send invitations asynchronously
            E->>L: Log INVITE_SENT
            Note over P,Q: No queue lock held while waiting for responses
            P-->>E: Accept / decline / timeout outcome

            alt All 10 accept
                E->>Q: Revalidate and finalize atomically
                E->>L: Log MATCH_CREATED
                E-->>P: Match Started!
            else One or more decline or time out
                E->>Q: Cancel failed requests and keep accepters INVITED
                E->>L: Log DECLINE

                loop Vacancies remain and before replacement deadline
                    E->>Q: snapshot()
                    Q-->>E: Available candidates
                    E->>E: chooseReplacements(snapshot, missingRoles, reservedGroup)
                    alt Compatible replacements available
                        E->>Q: Atomically reserve replacements
                        alt Reservation successful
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
        E->>Q: Wait for queue change, tolerance tick or shutdown
    end
```

Stream selection operates outside the queue lock. The engine must revalidate live state before each reservation and finalization; a failed reservation cannot result in a partial match. The replacement path retains accepter priority, and the queue remains available to other workers throughout the invitation/replacement wait.

### 4.2 Important Java Clarifications

1. **Streams process data, not threads:** You do **not** pass a `Thread` object through a Java Stream. Each arrival task adds a `MatchRequest` (player data) into the shared queue, and the Stream pipeline operates on an immutable snapshot of those `MatchRequest` objects.
2. **Bounded worker pool (`ExecutorService`):** For small demos (e.g., 10–20 players), individual threads are easy to visualize. For larger simulations (100–1,000 requests), tasks (`Runnable`) are submitted to a **bounded `ExecutorService`** thread pool to avoid creating unlimited OS threads.

### 4.3 Deadlock Scenario (Isolated Demo & Prevention)

There is an important distinction between **normal waiting** and a **true deadlock**:

- **Normal waiting (NOT a deadlock):** Thread A holds `createGameLock` and waits for `choosePlayersLock`. Thread B holds `choosePlayersLock`, finishes normally, and releases it. Thread A then proceeds.
- **True deadlock (circular wait):**
  - **Thread A** holds the `createGame()` lock (`L_CREATE`) and needs to call `choosePlayers()` (`L_CHOOSE`) because players declined the match.
  - **Thread B** holds the `choosePlayers()` lock (`L_CHOOSE`) and needs to call `createGame()` (`L_CREATE`) because its 10 players are ready.
  - Both threads retain their own lock while waiting for the other indefinitely → **deadlock**.

**How the project handles this:**
- **Isolated Broken Demo:** Reproduces the exact 2-lock circular wait safely inside a dedicated test/menu mode, and detects it programmatically with `ThreadMXBean.findDeadlockedThreads()`.
- **Prevention / Fix (used in the main engine):**
  1. **Consistent lock ordering:** Always acquire locks in the same global order (e.g., `L_CHOOSE` first, then `L_CREATE`).
  2. **Avoid nested locks:** Release the `createGame` lock before re-entering `choosePlayers()`.

#### Deadlock diagram — Broken mode

```mermaid
flowchart LR
    A[Thread A] -->|Requests| S[L_CHOOSE]
    S -->|Held by| B[Thread B]
    B -->|Requests| G[L_CREATE]
    G -->|Held by| A
```

The cycle represents a true deadlock: neither worker can finish while the other retains its lock.

#### Deadlock diagram — Fixed lock-ordering mode

```mermaid
sequenceDiagram
    participant A as Thread A
    participant C as L_CHOOSE
    participant G as L_CREATE
    participant B as Thread B
    A->>C: Acquire selection lock
    B->>C: Request selection lock
    Note over C,B: Thread B waits without holding creation lock
    A->>G: Acquire creation lock
    A->>A: Complete protected operation
    A->>G: Release
    A->>C: Release
    C-->>B: Selection lock acquired
    B->>G: Acquire creation lock
    B->>B: Complete protected operation
    B->>G: Release
    B->>C: Release
```

A consistent global lock order removes circular waiting. These short protected operations must not include player acceptance delays. The deliberately broken demo should be isolated (for example, in a dedicated child JVM that can be terminated after detection), so blocked demo threads cannot prevent the main console from exiting.

---

## 5. Functional Requirements

| ID | Requirement |
|---|---|
| **FR-01** | Create simulated players with unique IDs, role, valid numerical MMR, and initial status `IDLE`. |
| **FR-02** | Allow concurrent player requests to enter a shared matchmaking queue. |
| **FR-03** | Record arrival sequence/time and compute current waiting duration. |
| **FR-04** | Reject duplicate active requests (`QUEUED` or `INVITED`) for the same player. |
| **FR-05** | Allow a queued player to cancel and remove the request safely. |
| **FR-06** | Maintain player status transitions: `IDLE`, `QUEUED`, `INVITED`, `MATCHED`, `CANCELLED`. |
| **FR-07** | Evaluate eligible candidates when new requests arrive, cancellations occur, or tolerance widens. |
| **FR-08** | Count available players per role and identify scarce roles that constrain match formation. |
| **FR-09** | Filter incompatible candidates by status, role, and MMR. |
| **FR-10** | Order eligible candidates using waiting-time priority and deterministic tie-breaking. |
| **FR-11** | Select 10 distinct compatible players with 2 candidates per role. |
| **FR-12** | Create 2 teams, each containing all 5 roles, minimizing team MMR difference. |
| **FR-13** | Atomically reserve the 10 selected players and remove them from the `QUEUED` pool. |
| **FR-14** | Create a match ID, run the acceptance/invitation check, keep accepters reserved while seeking replacements within a configurable deadline, and return eligible accepters to the queue if replacement fails. |
| **FR-15** | Keep unmatched requests in the queue for future evaluation. |
| **FR-16** | Support configurable MMR thresholds, dynamic tolerance, arrival rate, accept probability, acceptance and replacement timeouts, and worker count. |
| **FR-17** | Report queue size, role counts, matches created, declines/replacements, and average/max wait times. |
| **FR-18** | Record `JOIN`, `CANCEL`, `INVITE_SENT`, `ACCEPT`, `DECLINE`, `REPLACE`, `MATCH_CREATED`, `RESERVATION_FAILED`, and `SHUTDOWN` events with timestamps. |
| **FR-19** | Start and stop a simulation cleanly, reporting any remaining queued players. |
| **FR-20** | Optional: compare fixed MMR tolerance vs. dynamic tolerance under identical seeded arrivals. |
| **FR-21** | Provide an isolated deadlock demo (broken circular-wait mode vs. fixed lock-ordering mode). |

---

## 6. Non-Functional Requirements and Constraints

| ID | Requirement / Acceptance Criterion |
|---|---|
| **NFR-01 Correctness** | Every created match satisfies BR-01 to BR-08. No player appears twice in the same match or in concurrent assignments. |
| **NFR-02 Thread Safety** | Queue mutations and reservations use a single consistent synchronization policy. Candidate reads use immutable snapshots. |
| **NFR-03 Atomicity** | If a candidate cancels or becomes unavailable before commit, no partial match is created. |
| **NFR-04 Responsiveness** | Concurrent arrivals and cancellations stay processable while selection runs; avoid holding locks during heavy Stream work or sleep/I/O. |
| **NFR-05 Resource Use** | Use a bounded `ExecutorService` pool for the main simulation; never spawn unbounded permanent threads. |
| **NFR-06 Liveness** | Avoid busy-waiting and deadlocks in the main engine; waiting workers wake cleanly on shutdown. |
| **NFR-07 Fairness** | Prefer older feasible requests; keep original `arrivalSeq` and `enqueuedAt` when accepters are returned to queue. |
| **NFR-08 Reproducibility** | Use a configurable random seed and deterministic tie-breaks (`arrivalSeq`, `playerId`). |
| **NFR-09 Maintainability** | Separate model, queue, engine, acceptance, simulation, stats, and deadlock demo into clean packages. |
| **NFR-10 Observability** | Log timestamped events and Stream-aggregated metrics sufficient to explain decisions and concurrency behavior. |
| **NFR-11 Portability** | Java SE standard library only (JDK 17 or later) — no external frameworks or dependencies. |
| **NFR-12 Usability** | Clear console menu showing live states and each mode; reject invalid inputs safely. |

### Performance Validation Target

Simulate **100** and **1,000** requests with bounded workers and measure processing duration, completed matches, remaining requests, and waiting-time distribution. No production throughput or latency guarantee is assumed.

---

## 7. Technical Design and Course Alignment

### 7.1 Conceptual Components

| Component | Responsibility |
|---|---|
| `model` (`Player`, `MatchRequest`, `Role`, `PlayerStatus`, `Team`, `Match`, `MatchmakingConfig`) | Immutable/encapsulated domain data and configuration. |
| `queue` (`MatchmakingQueue`) | Owns shared state (`activeByPlayerId` map + ordered queue); enforces synchronization, `wait()`/`notifyAll()`, snapshot, cancel, atomic reserve. |
| `engine` (`MatchmakingEngine`) | Runs Stream-based `choosePlayers()`, `chooseReplacements()` (or an overload of `choosePlayers()`), exhaustive `createTeams()`, and `createGame()` + acceptance/replacement coordination. |
| `simulation` (`SimulationRunner`) | Manages bounded `ExecutorService`, seeded player/cancel generator, and clean shutdown. |
| `stats` (`StatisticsService`, `EventLog`) | Timestamped event log and Stream-computed summary statistics. |
| `demo` (`DeadlockDemo`) | Isolated broken circular-wait reproduction (`ThreadMXBean` detection) vs. lock-ordering fix. |
| `Main` (Console Menu) | Interactive CLI menu to launch simulations, stress tests, demos, and acceptance tests. |

#### MatchmakingEngine responsibilities

| Method | Responsibility |
|---|---|
| `choosePlayers()` | Select 10 compatible players, two per role, from an immutable candidate snapshot. |
| `chooseReplacements()` | Select candidates for missing roles while preserving the permitted MMR spread of the reserved group; may be implemented as a replacement-specific overload of `choosePlayers()`. |
| `createTeams()` | Evaluate role-pair assignments to minimize the team MMR difference for the selected ten. |
| `createGame()` | Coordinate atomic reservations, invitations, responses, replacements, fallback and finalization. |

#### Class diagram

```mermaid
classDiagram
    namespace model {
        class Player {
            -String id
            -Role preferredRole
            -int mmr
            -PlayerStatus status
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
            -int spreadStep
            -int spreadStepIntervalSec
            -int maxMmrSpread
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
            -List waitingQueue
            +enqueue(request)
            +cancel(playerId)
            +snapshot() List
            +reserveAtomically(candidates) boolean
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

    namespace demo {
        class DeadlockDemo {
            +runBrokenDemo()
            +detectDeadlock()
            +runFixedDemo()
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
    MatchmakingQueue "1" o-- "0..*" MatchRequest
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
    Main --> DeadlockDemo
    Main --> TestRunner
```

The diagram reflects the existing package structure and proposed responsibilities. Team and match cardinalities describe complete matches; a proposed match may temporarily have vacancies during replacement. Method signatures, concrete collection types and timestamps are conceptual until verified against the actual Java source.

### 7.2 Java Threads & Concurrency Concepts

| Course Concept | Project Application |
|---|---|
| `Thread`, `Runnable`, `start`, `sleep`, `join` | Concurrent player requests, simulated arrival/decision delays, orderly completion. |
| `synchronized` / `ReentrantLock` | Protect shared queue state; one consistent locking policy per resource. |
| `wait()` / `notifyAll()` (or `Condition`) | Block matcher threads when queue is insufficient without busy-waiting; recheck condition in a `while` loop. |
| `ExecutorService` / thread pool | Bound concurrent producer, matcher, and invitation tasks; shut down cleanly. |
| Locks & race conditions | Demonstrate duplicate-assignment risk and safe atomic reservation. |
| Deadlocks | Isolated `createGame()` ↔ `choosePlayers()` circular-wait demo, `ThreadMXBean` detection, and lock-ordering fix. |

### 7.3 Java Stream API Concepts

| Operation | Application |
|---|---|
| `filter()` | Retain eligible `QUEUED` players and candidates within the allowed MMR spread. |
| `map()` | Transform candidates into scored entries and derive waiting durations. |
| `sorted()` | Order candidates by waiting priority with deterministic tie-breaking. |
| `limit()`, `skip()` | Pick the top 2 candidates per role (after grouping by role) or inspect alternate candidates. |
| `distinct()` | Guarantee unique candidates by player identity (backed by queue uniqueness checks). |
| `collect()`, `groupingBy()`, `count()` | Count available players per role, identify scarce roles, and materialize results. |
| `findFirst()`, `anyMatch()`, `allMatch()` | Select the oldest feasible anchor and verify all 5 roles have ≥ 2 players. |
| `min()`, `max()`, `reduce()` | Compute MMR spread, combined team MMR, and optimal balanced team split. |
| `forEach()`, `summaryStatistics()` | Display logs/results and compute average/min/max wait times without mutating shared state. |

### 7.4 Academic References

EMSI Tanger — Advanced Java course PDFs: *JAVA– Threads*; *JAVA– Threads – Part 2*; *JAVA– Threads – Part 3*; *JAVA– Streams_part1*; *JAVA– Streams_part2*.

---

## 8. Console Menu Modes

A simple interactive console menu lets the operator observe thread/player states and run each scenario cleanly:

1. **Run Live Matchmaking Simulation** — configurable small/medium run showing live `JOIN`, `QUEUED`, `INVITED`, `ACCEPT`/`DECLINE`, `REPLACE`, `CANCEL`, and `MATCHED` events.
2. **Stress Test (100 / 1,000 Requests)** — bounded `ExecutorService` benchmark reporting duration, matches formed, remaining queue, and wait times.
3. **Deadlock Demo (Broken vs. Fixed)** — run the isolated `createGame()` ↔ `choosePlayers()` circular wait with detection, then run the lock-ordering fix.
4. **Policy Comparison (Fixed vs. Dynamic MMR Tolerance)** — run both policies on the exact same random seed (`T-12`) and compare match count, quality, and wait times.
5. **Run Acceptance Test Suite (`T-01` to `T-14`)** — execute automated rule and concurrency checks with pass/fail output.
6. **Exit** — cleanly shut down any active executors.

---

## 9. Validation, Testing and Expected Deliverables

### 9.1 Acceptance Test Scenarios

| Test | Scenario and Expected Result |
|---|---|
| **T-01** | 10 compatible players (2 per role): exactly 1 complete match. |
| **T-02** | 10 players but missing Support: no invalid match; requests remain queued. |
| **T-03** | Scarce role arrives late: immediately completes an older compatible group. |
| **T-04** | Several equally eligible players for a role: prefers the oldest feasible request. |
| **T-05** | Incompatible MMR: no match outside permitted spread; dynamic widening respects the cap. |
| **T-06** | Two concurrent workers compete for the same player: at most one commits. |
| **T-07** | Cancellation during selection: cancelled player is not assigned if cancellation commits first. |
| **T-08** | Duplicate requests: only one active queue entry per player. |
| **T-09** | Uneven MMR: team balancing selects the exact minimum MMR difference among role-pair splits. |
| **T-10** | 100 and 1,000 simulated arrivals: report metrics, zero invariant violations, clean shutdown. |
| **T-11** | No compatible arrivals: workers do not spin continuously; shutdown completes cleanly. |
| **T-12** | Same seeded input comparing fixed vs. dynamic tolerance: report match count, quality, wait times, and unmatched players. |
| **T-13** | **(a) Successful replacement:** a player declines or times out, remaining accepters stay reserved, a compatible replacement accepts, and the valid match starts. **(b) Replacement deadline:** no compatible replacement accepts before the deadline; eligible accepters return to the queue with their original `arrivalSeq` and `enqueuedAt`, with no orphan reservations. |
| **T-14** | Deadlock demo: broken mode triggers detectable circular wait; fixed lock-ordering mode completes with zero deadlock. |

### 9.2 Milestones

1. ✅ Finalize unified specification & workflow (`../../Downloads/README.md`).
2. Model `Player`, `MatchRequest`, `Team`, `Match`, `MatchmakingConfig`.
3. Implement `MatchmakingQueue` (synchronization, `wait()`/`notifyAll()`, cancel, atomic reserve).
4. Implement `MatchmakingEngine` (Stream selection, team balancing, dynamic tolerance).
5. Add match acceptance/replacement flow and `SimulationRunner` (`ExecutorService`).
6. Add `StatisticsService`, `EventLog`, isolated `DeadlockDemo`, and console menu.
7. Execute `T-01` to `T-14`, finalize report and diagrams for presentation.

### 9.3 Expected Deliverables

- Clean Java source code (plain JDK, no external frameworks).
- This unified `../../Downloads/README.md` with specification, architecture, and run instructions.
- Concise class diagram and sequence diagram.
- Test scenarios and recorded benchmark/test results.
- Live console demonstration showing concurrent requests, role scarcity, waiting priority, match acceptance, safe reservation, and deadlock prevention.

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
- **Scope:** Includes Match Acceptance (accept/decline/replacement) and isolated Deadlock Demo (broken vs. fixed lock ordering).
- **Interface:** Simple interactive console menu showing states and running each mode.
- **Current status:** Ticket `#1` (`model/` & project structure) implemented on branch `feat/123m57f9x1u-project-structure-model`, pending 2 peer reviews.

---

## 11. Sprint Plan, Ticket Descriptions and Dependencies

Anyone in the 3-person team can claim any **unblocked** ticket in the current sprint. Tasks inside the same sprint are independent (parallel); every **`blocked by`** dependency points to a task in an earlier sprint.

> **ClickUp Sync:** All 3 sprint lists, 13 tickets (with descriptions and due dates), and all 20 native `Blocked by` / `Blocking` dependency links are live in ClickUp under the **`JAVA`** space.

### 11.1 Visual Dependency Graph

```mermaid
flowchart LR
    subgraph S1["Sprint 1 — Foundation (Due 2026-12-24)"]
        T1["#1 model/"]
        T2["#2 stats/"]
        T3["#3 demo/ DeadlockDemo"]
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
        T12["#12 Tests T-01 to T-11"]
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
  1. Create the `src/` folder layout (`model/`, `queue/`, `engine/`, `simulation/`, `stats/`, `demo/`, `tests/`).
  2. Implement enums `Role` (`TOP`, `JUNGLE`, `MID`, `ADC`, `SUPPORT`) and `PlayerStatus` (`IDLE`, `QUEUED`, `INVITED`, `MATCHED`, `CANCELLED`).
  3. Implement `Player` (`id`, `preferredRole`, `mmr`, `status`), `MatchRequest` (`requestId`, `player`, `arrivalSeq`, `enqueuedAt`), `Team` (`side`, role map, `totalMmr()`, `averageMmr()`), `Match`, and `MatchmakingConfig`.
- **Done when:** All classes compile cleanly with plain `javac` and match Section 2.

#### #2 — Build `EventLog` and `StatisticsService` (`stats/`)
- **ClickUp:** [123m57f9x1v](https://app.clickup.com/t/123m57f9x1v)
- **Blocked by:** None (start immediately)
- **What you need:** JDK 17+ and the event list in FR-18.
- **What to do:**
  1. Create a thread-safe `EventLog` recording timestamped entries for `JOIN`, `CANCEL`, `INVITE_SENT`, `ACCEPT`, `DECLINE`, `REPLACE`, `MATCH_CREATED`, `RESERVATION_FAILED`, and `SHUTDOWN`.
  2. Create `StatisticsService` using Java Streams (`average()`, `max()`, `min()`, `groupingBy()`, `counting()`, `summaryStatistics()`) to aggregate wait times, role counts, match counts, MMR spread, and team balance difference.
- **Done when:** Logging works concurrently without losing events, and Stream stats methods compile and print a clean summary.

#### #3 — Build isolated `DeadlockDemo` (`demo/`)
- **ClickUp:** [123m57f9x1w](https://app.clickup.com/t/123m57f9x1w)
- **Blocked by:** None (start immediately)
- **What you need:** JDK 17+ and Section 4.3 of this `../../Downloads/README.md`.
- **What to do:**
  1. Implement the **broken** version: Thread A holds `L_CREATE` inside `createGame()` and tries to acquire `L_CHOOSE`; Thread B holds `L_CHOOSE` inside `choosePlayers()` and tries to acquire `L_CREATE`.
  2. Detect and print the deadlock automatically using `ManagementFactory.getThreadMXBean().findDeadlockedThreads()`.
  3. Implement the **fixed** version using consistent lock ordering (always acquire `L_CHOOSE` before `L_CREATE`, or release the first lock before calling the second).
- **Done when:** Broken mode reliably triggers a detected deadlock, and fixed mode finishes cleanly with zero deadlock (`T-14`).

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
  1. Add a clean Mermaid **class diagram** showing `model/`, `queue/`, `engine/`, `simulation/`, `stats/`, and `demo/`.
  2. Add a Mermaid **sequence diagram** showing Player Join → Queue → `choosePlayers()` → `createTeams()` → `createGame()` → Accept/Decline.
  3. Add exact copy-paste `javac` / `java` compile-and-run commands.
- **Done when:** Both diagrams render properly on GitHub/Markdown and run commands are documented clearly.

---

### 11.3 Sprint 2 — Core Queue, Engine & Simulation (`Due: 2026-12-29`)
[Open Sprint 2 in ClickUp](https://app.clickup.com/90152631998/v/l/li/1200260000017146)

#### #6 — Implement thread-safe `MatchmakingQueue` (`queue/`)
- **ClickUp:** [123m57f9x1z](https://app.clickup.com/t/123m57f9x1z)
- **Blocked by:** `#1` (`model/`)
- **What you need:** Completed `model/` classes.
- **What to do:**
  1. Hold `activeByPlayerId` (`Map<String, MatchRequest>`) and an arrival-ordered queue guarded by a single lock (`synchronized` or `ReentrantLock`).
  2. Reject duplicate active requests (`QUEUED` or `INVITED`) in `enqueue()`.
  3. Implement `cancel(playerId)` to safely remove `QUEUED` players and mark `CANCELLED`.
  4. Implement `snapshot()` returning an immutable copy of `QUEUED` requests so Stream work runs outside the lock.
  5. Use `wait()`/`notifyAll()` (or `Condition`) with no busy-waiting, waking cleanly on join, cancel, timer tick, or shutdown.
  6. Implement `reserveAtomically(selected10)` — revalidate all 10 inside the lock; abort with no partial changes if even 1 fails.
- **Done when:** Concurrent enqueue/cancel/reserve obey `BR-01`, `BR-08`, `NFR-02`, `NFR-03`, and `NFR-06`.

#### #7 — Implement `choosePlayers()` Stream selection (`engine/`)
- **ClickUp:** [123m57f9x20](https://app.clickup.com/t/123m57f9x20)
- **Blocked by:** `#1` (`model/`)
- **What you need:** Completed `model/` classes (works on any `List<MatchRequest>` snapshot).
- **What to do:**
  1. Count available players per role with `groupingBy(Role)` and identify scarce roles; return empty if any role has `< 2`.
  2. Compute dynamic MMR spread from oldest wait time (capped at `maxMmrSpread` when enabled).
  3. Using Streams (`filter`, `map`, `sorted`, `limit`, `allMatch`, `findFirst`), try anchors starting from the oldest request to select 10 distinct players (2 per role) within allowed MMR spread, tie-breaking deterministically by `arrivalSeq`.
- **Done when:** Never mutates shared queue state inside a Stream and respects `BR-02`–`BR-06`.

#### #8 — Implement `createTeams()` balancing (`engine/`)
- **ClickUp:** [123m57f9x21](https://app.clickup.com/t/123m57f9x21)
- **Blocked by:** `#1` (`model/`)
- **What you need:** Completed `model/` classes (`Team`, `MatchRequest`, `Role`).
- **What to do:**
  1. Accept 5 role pairs (10 players: 2 per role).
  2. Evaluate all 2⁵ = 32 possible assignments of each pair across Team `BLUE` and Team `RED`.
  3. Pick the split with the exact minimum `|totalMmr(BLUE) - totalMmr(RED)|` (deterministic tie-break by `arrivalSeq`).
- **Done when:** Every returned pair of teams has all 5 roles and mathematically optimal MMR balance (`BR-07`, `T-09`).

#### #9 — Build `SimulationRunner` task generator (`simulation/`)
- **ClickUp:** [123m57f9x22](https://app.clickup.com/t/123m57f9x22)
- **Blocked by:** `#1` (`model/`), `#2` (`stats/`)
- **What you need:** Completed `model/` and `EventLog`/`StatisticsService`.
- **What to do:**
  1. Use a bounded `ExecutorService` thread pool to submit concurrent player join tasks and delayed cancel tasks.
  2. Drive generation with a configurable `randomSeed` so runs are reproducible (`100` and `1,000` request workloads).
  3. Log `JOIN`, `CANCEL`, and `SHUTDOWN` events via `EventLog`.
  4. Implement clean shutdown (`shutdown()` + `awaitTermination()`) and report any remaining queued players.
- **Done when:** Runs cleanly with bounded threads, reproducible seeds, and zero hung executors (`NFR-05`, `NFR-08`).

---

### 11.4 Sprint 3 — Integration, Acceptance Flow & Verification (`Due: 2027-01-02`)
[Open Sprint 3 in ClickUp](https://app.clickup.com/90152631998/v/l/li/1200260000017147)

#### #10 — Implement `createGame()` match acceptance and replacement flow (`engine/`)
- **ClickUp:** [123m57f9x23](https://app.clickup.com/t/123m57f9x23)
- **Blocked by:** `#6` (`queue/`), `#7` (`choosePlayers()`), `#8` (`createTeams()`)
- **What you need:** Working `MatchmakingQueue`, `choosePlayers()`, and `createTeams()`.
- **What to do:**
  1. Call `queue.reserveAtomically()` to reserve 10 players as `INVITED` (if `false`, retry on a fresh snapshot).
  2. Simulate player accept/decline/timeout decisions asynchronously **without holding the queue lock**.
  3. If all 10 accept → mark `MATCHED`, finalize `Match`, print `Match Started!`, and log `MATCH_CREATED`.
  4. If 1+ decline/timeout → mark failed requests `CANCELLED`, keep accepters `INVITED`, and use `chooseReplacements()` (or a replacement-specific overload of `choosePlayers()`) to search for the missing roles within the permitted MMR spread. Atomically reserve replacements, then invite them asynchronously; do not hold queue locks during responses.
  5. If all 10 accept within the configured replacement window, re-evaluate team balance and atomically finalize. If the deadline expires, return eligible accepters to `QUEUED` **with their original `arrivalSeq` and `enqueuedAt`**, and release all remaining reservations.
- **Done when:** Full accept/decline/replacement cycle works safely with zero partial matches (`T-13`).

#### #11 — Build interactive `Main` console menu
- **ClickUp:** [123m57f9x24](https://app.clickup.com/t/123m57f9x24)
- **Blocked by:** `#2` (`stats/`), `#3` (`demo/`), `#9` (`simulation/`), `#10` (`createGame()`)
- **What you need:** Working simulation, engine, stats, and deadlock demo.
- **What to do:**
  1. Build a simple CLI loop exposing all 6 modes: (1) Live Matchmaking Simulation, (2) Stress Test 100/1,000, (3) Deadlock Demo (broken vs. fixed), (4) Policy Comparison, (5) Acceptance Test Suite `T-01`–`T-14`, (6) Exit.
  2. Validate numeric menu input so bad input never crashes the app.
  3. Cleanly shut down all active executors on Exit.
- **Done when:** Every menu option runs end-to-end and exits cleanly (`NFR-12`).

#### #12 — Implement and run acceptance tests `T-01` to `T-11`
- **ClickUp:** [123m57f9x25](https://app.clickup.com/t/123m57f9x25)
- **Blocked by:** `#4` (`tests/` runner), `#6` (`queue/`), `#7` (`choosePlayers()`), `#8` (`createTeams()`), `#9` (`simulation/`)
- **What you need:** Working test runner, queue, engine, and simulation generator.
- **What to do:**
  1. Implement each scenario from Section 9.1 (`T-01` through `T-11`) using the plain-Java test runner.
  2. Include concurrency contention (`T-06`), cancel mid-selection (`T-07`), duplicate rejection (`T-08`), 100 & 1,000 stress arrivals (`T-10`), and idle no-spin shutdown (`T-11`).
- **Done when:** All 11 tests pass with zero invariant violations.

#### #13 — Run Fixed vs. Dynamic MMR tolerance comparison (`T-12`)
- **ClickUp:** [123m57f9x26](https://app.clickup.com/t/123m57f9x26)
- **Blocked by:** `#2` (`stats/`), `#9` (`simulation/`), `#10` (`createGame()`)
- **What you need:** Working stats service, seeded simulator, and matchmaking engine.
- **What to do:**
  1. Execute the exact same seeded player arrival stream twice: once with `dynamicToleranceEnabled = false`, once with `true`.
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
