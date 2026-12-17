ACADEMIC SOFTWARE ENGINEERING PROJECT

Multithreaded Video Game  
Matchmaking System

Requirements Specification / Cahier des charges

Java Threads and Stream API

Academic year 2026–2027 • EMSI Tanger  
Advanced Java • Engineering cycle, year 2  
Version 0.1 • 16 December 2026 • Draft for group validation

## Project summary

The project consists of designing a Java simulation of a competitive online video game matchmaking system. Multiple players enter a shared queue at overlapping times and wait for a suitable match. The engine forms compatible, balanced teams while accounting for role availability, skill rating and waiting time. Java concurrency manages simultaneous requests safely; Java Streams process candidate data and generate statistics.

## Document contents

1\. Context, objectives and project scope

2\. Matchmaking rules and operational scenario

3\. Functional requirements

4\. Non-functional requirements and constraints

5\. Technical design and course alignment

6\. Validation, testing and expected deliverables

Status: this document proposes a specification, not completed software. Team size, numerical thresholds and technical choices are illustrative and require group approval.

# 1. Context and scope

## 1.1 Problem statement

In a multiplayer game, players may request a match at the same time. A simple first-come, first-served queue cannot always create a valid match: players may have incompatible skill levels or choose roles that are already occupied. A later arrival may complete a team before an earlier arrival can be matched. The challenge is to coordinate concurrent requests without sacrificing correctness, fairness or responsiveness.

## 1.2 Objectives

- Simulate concurrent arrivals, waiting, cancellations and match assignments using Java Threads.

- Build a rule-based matchmaking algorithm that selects suitable players using the Stream API.

- Prevent shared-state race conditions, duplicate assignments and inconsistent queue statistics.

- Evaluate the trade-off between match quality, queue waiting time and role availability.

- Demonstrate course concepts with a realistic and reproducible academic scenario.

## 1.3 Scope

| **Included**                                                                      | **Excluded**                                                                  |
|-----------------------------------------------------------------------------------|-------------------------------------------------------------------------------|
| Local Java simulation; generated and optionally manually entered player profiles. | Actual video game, gameplay, graphics engine or external game integration.    |
| Shared queue, role and MMR compatibility, waiting-time priority, match formation. | Real online servers, player accounts, databases and authentication.           |
| Concurrent tasks, synchronization, stream pipelines, event logs and statistics.   | Machine learning, production anti-cheat, live game ranking systems.           |
| Console interface as baseline; optional GUI only after core validation.           | Distributed matchmaking, parties and cross-region networking in the baseline. |

## 1.4 Stakeholders and actors

Players submit or cancel simulated requests and receive match results. The matchmaking engine selects compatible candidates and reserves them. The simulation operator starts and stops tests, adjusts parameters and reviews results. The project team and teacher evaluate the implementation and its use of the course concepts.

# 2. Matchmaking rules

## 2.1 Proposed match format

Use a MOBA-inspired 5-versus-5 format: each team contains one Top, Jungle, Mid, ADC and Support player. Each player has a unique ID, preferred role, MMR (numerical skill rating), arrival timestamp and status. A player may have at most one active request. These are proposed simulation rules, not claims about a particular commercial game.

| **Rule**          | **Expected behavior**                                                                                                       |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------|
| BR-01 Eligibility | Only queued, non-cancelled, unassigned players are eligible.                                                                |
| BR-02 Roles       | A complete match contains two players per role, one on each team.                                                           |
| BR-03 MMR         | The highest and lowest MMR in a match must stay within the permitted spread.                                                |
| BR-04 Waiting     | Within feasible choices, prioritize older requests; use arrival sequence or ID to break ties.                               |
| BR-05 Scarcity    | A scarce role can complete a match sooner. Scarcity is measured relative to required slots, not CPU thread priority.        |
| BR-06 Flexibility | If enabled, increase the allowed MMR spread as the oldest candidate waits, up to a configured maximum.                      |
| BR-07 Balance     | Allocate the selected pairs to teams to minimize the difference in total or average MMR.                                    |
| BR-08 Reservation | Validate and reserve all ten players atomically. A cancelled or already assigned player invalidates the proposed selection. |

## 2.2 Example configuration (proposed)

Initial MMR spread: 200 points; widen by 50 points every 15 simulated seconds, capped at 400. Select the oldest feasible match first. If no complete group can be formed, keep requests queued. These values are starting points for experiments and are not mandatory course requirements.

## 2.3 Priority and fairness

Waiting time should increase selection priority, but cannot override role requirements or the maximum MMR spread. Scarce roles naturally have more opportunities to complete a match; a configurable scarcity bonus may be tested separately. No algorithm can guarantee a match if compatible players never arrive.

# 3. Functional requirements

All requirements below are proposed baseline requirements unless identified as optional. Each requirement is written as observable system behavior.

| **ID** | **Requirement**                                                                                            |
|--------|------------------------------------------------------------------------------------------------------------|
| FR-01  | Create simulated players with unique IDs, role and valid numerical MMR.                                    |
| FR-02  | Allow concurrent player requests to enter a shared matchmaking queue.                                      |
| FR-03  | Record arrival time and compute current waiting duration.                                                  |
| FR-04  | Reject duplicate active requests for the same player.                                                      |
| FR-05  | Allow a queued player to cancel and remove the request safely.                                             |
| FR-06  | Maintain player status: idle, queued, matched or cancelled.                                                |
| FR-07  | Evaluate eligible candidates when new requests arrive, cancellations occur or tolerance changes.           |
| FR-08  | Count available players per role and identify roles that constrain match formation.                        |
| FR-09  | Filter incompatible candidates by status, role and MMR.                                                    |
| FR-10  | Order eligible candidates using waiting-time priority and deterministic tie-breaking.                      |
| FR-11  | Select ten distinct compatible players with two candidates per role.                                       |
| FR-12  | Create two teams, each containing all five roles, and minimize team MMR difference for the selected group. |
| FR-13  | Atomically reserve the selected players and remove them from the waiting queue.                            |
| FR-14  | Create a match ID and notify or report assignments to each selected player.                                |
| FR-15  | Keep unmatched requests in the queue for future evaluation.                                                |
| FR-16  | Support configurable MMR thresholds, arrival rate and worker count.                                        |
| FR-17  | Report queue size, role counts, matches created, and average/maximum completed wait time.                  |
| FR-18  | Record join, cancel, match and shutdown events with timestamps.                                            |
| FR-19  | Start and stop a simulation cleanly, reporting any outstanding requests.                                   |
| FR-20  | Optional: compare fixed MMR tolerance with progressive tolerance under identical simulated arrivals.       |

# 4. Non-functional requirements

| **ID**                 | **Requirement / acceptance criterion**                                                                                                    |
|------------------------|-------------------------------------------------------------------------------------------------------------------------------------------|
| NFR-01 Correctness     | Every created match must meet BR-01 to BR-08. No player may appear twice in the same match or in concurrent assignments.                  |
| NFR-02 Thread safety   | Queue mutations and reservation must use a shared synchronization policy. Candidate reads must be protected or use a consistent snapshot. |
| NFR-03 Atomicity       | If a candidate cancels or becomes unavailable before commitment, the match must not be partially assigned.                                |
| NFR-04 Responsiveness  | Concurrent arrivals and cancellations remain processable while matchmaking is running; avoid unnecessary blocking.                        |
| NFR-05 Resource use    | Use a bounded worker pool for the main simulation; do not allocate an unlimited number of permanent platform threads.                     |
| NFR-06 Liveness        | Avoid busy-waiting and deadlocks; waiting workers must be able to stop. Do not hold a lock while sleeping or waiting for unrelated work.  |
| NFR-07 Fairness        | Prefer older feasible requests; document cases where older players remain unmatched because of compatibility constraints.                 |
| NFR-08 Reproducibility | Use a configurable random seed and deterministic tie-breaks. Exact thread scheduling need not be deterministic.                           |
| NFR-09 Maintainability | Separate player data, queue management, matchmaking rules, simulation and statistics into understandable components.                      |
| NFR-10 Observability   | Log events and report metrics sufficient to explain selections and diagnose concurrency problems.                                         |
| NFR-11 Portability     | Use the Java SE standard library and a JDK compatible with the course environment; proposed JDK 17 or later.                              |
| NFR-12 Usability       | Provide clear console messages and configurable simulation inputs; reject invalid values without corrupting state.                        |

## Performance validation

Proposed workload: simulate 100 and 1,000 requests with bounded workers and measure processing duration, completed matches, remaining requests and waiting-time distribution. No production throughput or latency guarantee is assumed; numerical targets will be agreed after baseline testing.

# 5. Technical design and course alignment

## 5.1 Conceptual components

| **Component**         | **Responsibility**                                                          |
|-----------------------|-----------------------------------------------------------------------------|
| Player / Request      | Identity, role, MMR, arrival time and status.                               |
| Simulation / Runnable | Generate concurrent join and cancellation tasks.                            |
| Queue manager         | Own the shared state; validate additions, removals and atomic reservations. |
| Matchmaking engine    | Create candidate snapshots, evaluate feasible groups and balance teams.     |
| Match / Team          | Represent committed assignments and team composition.                       |
| Statistics service    | Aggregate wait times, role populations, match counts and event logs.        |

## 5.2 Threads and concurrency

| **Course concept**                   | **Project application**                                                                                                               |
|--------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------|
| Thread, Runnable, start, sleep, join | Demonstrate concurrent requests, simulated arrival delays and orderly completion.                                                     |
| synchronized / ReentrantLock         | Protect queue state; use one consistent locking policy for each shared resource.                                                      |
| wait / notifyAll or Condition        | Wait for changes without spinning; recheck the condition after waking. Alternative coordination approaches, not mandatory duplicates. |
| ExecutorService / thread pool        | Bound concurrent task execution and shut down workers cleanly.                                                                        |
| BlockingQueue / Future               | Optional incoming task buffer and retrieval of asynchronous task results.                                                             |
| Race conditions and thread states    | Show duplicate-assignment risk and demonstrate safe synchronization.                                                                  |

## 5.3 Match creation workflow

Concurrent requests → shared queue → consistent snapshot → Stream filtering and ordering → role-complete candidate group → team balancing → atomic validation and reservation → notification and statistics.

Expensive selection may run outside the lock using immutable candidate snapshots, but commitment must revalidate current state inside the lock. If validation fails, retry with fresh data. For a small prototype, one dedicated matcher is simpler and still demonstrates concurrent producers and shared-state synchronization.

# 5. Technical design (continued)

## 5.4 Java Stream API

| **Operation**                       | **Application**                                                                                              |
|-------------------------------------|--------------------------------------------------------------------------------------------------------------|
| filter()                            | Retain eligible queued players and compatible MMR/roles.                                                     |
| map()                               | Transform candidates into scored records; derive waiting times.                                              |
| sorted()                            | Order candidates by priority, age and deterministic tie-break.                                               |
| limit(), skip()                     | Take a candidate subset or inspect alternative candidates; never use limit alone to guarantee role coverage. |
| distinct()                          | Remove duplicate candidates when equality reflects player identity; queue manager still enforces uniqueness. |
| count(), collect(), toList()        | Count role availability and materialize candidate results.                                                   |
| findFirst(), findAny()              | Find a candidate; use findFirst for deterministic ordered priority.                                          |
| anyMatch(), allMatch(), noneMatch() | Check role availability and group eligibility.                                                               |
| min(), max(), reduce()              | Compute MMR spread and combined team rating.                                                                 |
| forEach(), peek()                   | Display results or debug pipelines; do not mutate shared queue from a stream.                                |
| average() / grouping                | Compute waiting-time and role statistics; grouping can use collectors or explicit per-role filters.          |

## 5.5 Selection strategy

First inspect the oldest queued requests. Search for a feasible rating window containing the required roles, then select two candidates per role by waiting priority. If the oldest request cannot form a valid group, consider the next oldest. Evaluate the possible assignments of role pairs to minimize team MMR difference. Revalidate the group against shared state before committing. The precise search strategy may be refined by the group.

## 5.6 Academic references

EMSI Tanger, Advanced Java course PDFs supplied for this project: JAVA– Threads; JAVA– Threads – Part2; JAVA– Threads – Part3; JAVA– Streams_part1; JAVA– Streams_part2.

The course examples provide the concurrency and Stream API mechanisms; the matchmaking rules, proposed thresholds and selection strategy are original project design proposals, not material taken from the course.

# 6. Validation and deliverables

## 6.1 Acceptance test scenarios

| **Test** | **Scenario and expected result**                                                                                                            |
|----------|---------------------------------------------------------------------------------------------------------------------------------------------|
| T-01     | Ten compatible players, two per role: exactly one complete match.                                                                           |
| T-02     | Ten players but missing Support: no invalid match; requests remain queued.                                                                  |
| T-03     | Scarce role arrives late: it can complete an older compatible group immediately.                                                            |
| T-04     | Several equally eligible players for a role: prefer the oldest feasible request.                                                            |
| T-05     | Incompatible MMR: no match outside the permitted spread; widening, if enabled, respects the cap.                                            |
| T-06     | Two concurrent assignments compete for a player: at most one can commit.                                                                    |
| T-07     | Cancellation during selection: no cancelled player is assigned if cancellation commits first.                                               |
| T-08     | Duplicate requests: only one active queue entry per player.                                                                                 |
| T-09     | Uneven MMR: team balancing chooses the lowest rating difference among role-pair assignments.                                                |
| T-10     | 100 and 1,000 simulated arrivals: report metrics, no invariant violations, clean shutdown.                                                  |
| T-11     | No compatible arrivals: waiting requests do not spin continuously; shutdown still completes.                                                |
| T-12     | Same generated input for policy comparison: report match count, quality and completed waiting times; identify unmatched players separately. |

## 6.2 Project milestones

1\. Validate specification and rules. 2. Model players, requests and queue. 3. Implement concurrent arrivals and synchronization. 4. Implement Stream-based selection and balancing. 5. Add metrics and test concurrency. 6. Prepare demonstration and documentation.

## 6.3 Expected deliverables

Java source code; README with run instructions and configuration; concise class and sequence diagrams; test scenarios and results; final project report; live demonstration showing concurrent requests, role scarcity, waiting priority and safe match creation.

## 6.4 Open decisions

The group must approve match format, priority policy, MMR range, simulation workload, JDK version, team-balancing strategy and whether an interface or dynamic tolerance comparison is included. No implementation has been performed.
