# Development Workflow — From ClickUp Ticket to Merged PR

> **Who is this for?** Anyone new to the team (or new to Git/GitHub) who wants to understand
> exactly how a piece of work travels from our project board to the `main` branch.
> Every step below was captured from a real run of this workflow — the screenshots are
> real, not mocked up.

**Contents**

1. [The big picture](#1-the-big-picture)
2. [Glossary — the keywords, explained](#2-glossary--the-keywords-explained)
3. [Step 1 — Pick up a ticket in ClickUp](#3-step-1--pick-up-a-ticket-in-clickup)
4. [Step 2 — Create a branch named after the ticket](#4-step-2--create-a-branch-named-after-the-ticket)
5. [Step 3 — Do the work and commit](#5-step-3--do-the-work-and-commit)
6. [Step 4 — Push and open a Pull Request](#6-step-4--push-and-open-a-pull-request)
7. [Step 5 — Review](#7-step-5--review)
8. [Step 6 — Merge, clean up, close the ticket](#8-step-6--merge-clean-up-close-the-ticket)
9. [Cheat sheet](#9-cheat-sheet)
10. [Common mistakes](#10-common-mistakes)

---

## 1. The big picture

Work in this project never goes straight into `main`. It follows a fixed path:

```
ClickUp ticket          Git branch                Pull Request              main
┌──────────────┐      ┌─────────────────────┐    ┌──────────────────┐     ┌────────┐
│ Pick a task  │ ───► │ docs/123m57fa7af-   │ ─► │ Open a PR,       │ ──► │ Merged │
│ Copy its ID  │      │ development-workflow│    │ 2 teammates      │     │ branch │
│ → in progress│      │ (your work lives here)   │ approve → merge  │     │ deleted│
└──────────────┘      └─────────────────────┘    └──────────────────┘     └────────┘
      ▲                                                                  │
      └────────────── move ticket to "complete" ◄────────────────────────┘
```

**Why so many steps?** Because `main` is what everyone else builds on. The branch lets you
work freely without breaking anyone, and the Pull Request (PR) lets your teammates see and
approve your changes before they become permanent.

Everything happens in this repository on GitHub:

![The repository home page on GitHub](images/02-repo-home.png)

---

## 2. Glossary — the keywords, explained

| Keyword | Plain meaning |
|---|---|
| **Ticket** (a.k.a. task) | One unit of work tracked in **ClickUp**. E.g. *"Implement thread-safe MatchmakingQueue"*. |
| **Task ID** | The unique code ClickUp gives every ticket, e.g. `123m57fa7af`. It appears in the ticket's URL. We paste it into branch names, commit messages and PR titles so everything is traceable. |
| **Branch** | A parallel copy of the repository where you do your work. Creating one never affects `main` until you merge. |
| **Commit** | A saved snapshot of your changes, with a message describing what you did. |
| **Push** | Sending your local commits to GitHub so others can see them. |
| **Pull Request (PR)** | A GitHub feature that says: *"please review branch X and merge it into `main`"*. It shows the exact changes (diff) and hosts the review discussion. |
| **Review** | Teammates read your diff, leave comments/questions, and either approve or request changes. |
| **Approval** | A reviewer's formal "this looks good" on a PR. Our rule: **2 approvals** before merging. |
| **Merge** | Applying the approved branch into `main`. The work is now part of the project. |
| **Diff** | The red/green comparison view showing exactly which lines were added or removed. |

---

## 3. Step 1 — Pick up a ticket in ClickUp

1. Open the sprint list in ClickUp (e.g. **JAVA → Sprint 1 - Foundation**) and pick a ticket
   you are allowed to start (check the *Blocked by* field in the README first).
2. Move its status to **in progress** — this tells the team you own it now.
3. **Copy the task ID.** The easiest way: look at the browser address bar. The ID is the
   last part of the URL:

   ```
   https://app.clickup.com/t/90152631998/123m57fa7af
                                              └──────────┘
                                              this is the ID
   ```

   You can also hover the small copy icon next to the **Task** pill at the top of the
   ticket — the tooltip reads **Copy ID 123m57fa7af** — then click it. Opening
   **Share → Copy task link** works too.

![ClickUp ticket with the Copy ID tooltip showing 123m57fa7af and status set to IN PROGRESS](images/01-clickup-ticket.png)

*The ticket above — `123m57fa7af` — is the one used as the live example throughout this
document. Notice the **IN PROGRESS** status: always flip the ticket before you start coding.*

> **Tip:** keep the ID in a sticky note / scratch file. You will need it three times
> (branch name, commit message, PR title).

---

## 4. Step 2 — Create a branch named after the ticket

First, make sure your local `main` is up to date, then branch off it:

```bash
git checkout main
git pull                                # get everyone's latest work
git checkout -b docs/123m57fa7af-development-workflow
```

**Branch naming convention:**

```
<type>/<task-id>-<short-kebab-case-description>
```

| Part | What to write | Examples |
|---|---|---|
| `<type>` | What kind of change this is | `feat` (new feature), `fix` (bug fix), `docs` (documentation), `test`, `refactor`, `chore` |
| `<task-id>` | The ClickUp ID from Step 1 — always included | `123m57fa7af` |
| `<short-description>` | 2–4 words describing the change | `project-structure-model`, `development-workflow` |

Real examples from this repository:

```
feat/123m57f9x1u-project-structure-model      ← feature work for ticket 123m57f9x1u
docs/123m57fa7af-development-workflow          ← this document's own branch
```

After you push the branch (Step 4), it shows up next to `main` on GitHub:

![GitHub branches page showing main and the feature branch](images/03-branch-created.png)

---

## 5. Step 3 — Do the work and commit

Write your code (or docs), then commit using the **Conventional Commits** style with the
task ID appended in parentheses:

```
<type>(<scope>): <what you did> (#<task-id>)
```

Real example from the commit history of `main`:

```
feat(model): create project structure and domain model (#123m57f9x1u)
```

| Piece | Meaning |
|---|---|
| `feat` | Type of change (same word as in the branch name). |
| `model` | Scope — the package/module you touched (`queue`, `engine`, `stats`, `docs`…). |
| `create project structure and domain model` | Short, imperative description ("do this", not "did this"). |
| `(#123m57f9x1u)` | The ClickUp ID, so `git log` and the PR link back to the ticket. |

Good messages answer **what** and **why** in one line. If you need more detail, add a
blank line and a longer body:

```bash
git add docs/DEVELOPMENT-WORKFLOW.md docs/images/
git commit -m "docs(workflow): add beginner-friendly development workflow guide (#123m57fa7af)"
```

> **Rule of thumb:** one ticket = one branch = one PR. If your PR starts touching five
> unrelated things, it is probably two tickets.

---

## 6. Step 4 — Push and open a Pull Request

Push your branch to GitHub:

```bash
git push -u origin docs/123m57fa7af-development-workflow
```

Then open the PR. Either:

- run `gh pr create` in the terminal, or
- click **Compare & pull request** on the GitHub repo page, or
- open `https://github.com/SHoussam/multithreaded-matchmaking-system/compare/main...your-branch`
  directly.

Fill in the form — the title follows the same convention as commit messages, and the body
should let a reviewer understand the change **without reading the diff first**:

![GitHub pull request creation form filled with title and description](images/04-pr-form.png)

A good PR body template:

```markdown
## What this PR does
Short description of the change and why it is needed.

## Ticket
ClickUp: https://app.clickup.com/t/90152631998/123m57fa7af

## How to test
Steps a reviewer can follow to verify the change.

## Checklist
- [ ] Code compiles with `javac --release 17 -Xlint:all`
- [ ] Self-reviewed the diff
- [ ] Ticket status moved to "in progress"
```

After clicking **Create pull request**, the PR conversation page appears — this is now the
home of your change: discussion, commits, checks and reviews all live here.

![Newly created pull request on GitHub](images/05-pr-created.png)

---

## 7. Step 5 — Review

Our team rule (see README §11.5): **a PR needs 2 teammate approvals before merging.**
The author cannot approve their own PR.

What happens during review:

1. **You request reviews** from your two teammates (the *Reviewers* box on the right).
2. **They leave comments** directly on the changed lines — questions, suggestions, bugs.
   ![Pull request with review comments in the conversation](images/06-pr-review.png)
3. **You answer and fix:**
   - reply to each comment (say *why* or push a fix);
   - push new commits to the **same branch** — the PR updates automatically, no need to
     recreate it;
   - mark the thread *Resolved* once addressed.
4. **They approve** — you will see a green *Approved* badge. Two of those = you may merge.

Review etiquette:

- Reviews are about the **code, not the person**. Be direct but kind.
- Small, focused PRs get fast reviews; 800-line PRs do not.
- If a review waits too long, ping the reviewer in the team chat — politely.

---

## 8. Step 6 — Merge, clean up, close the ticket

Once both approvals are in:

1. **Merge** the PR. This repository uses a regular **Merge commit**
   (`Merge pull request #N from ...`), which keeps the branch history intact:
   ![A merged pull request in the repository history](images/07-merged-pr.png)
2. **Delete the branch** — GitHub offers a *Delete branch* button right after merging
   (tick *Allow auto-merge* style cleanup or do it manually). Stale branches only create noise.
3. **Move the ClickUp ticket to `complete`** — the board is how the team knows what is done.
4. **Pull the fresh `main`** before starting your next ticket:

   ```bash
   git checkout main
   git pull
   git branch -d docs/123m57fa7af-development-workflow   # remove the local copy
   ```

---

## 9. Cheat sheet

```text
TICKET   ClickUp → status "in progress" → copy ID from URL
BRANCH   git checkout main && git pull
         git checkout -b <type>/<task-id>-<short-description>
COMMIT   <type>(<scope>): <what & why> (#<task-id>)
PUSH     git push -u origin <branch>
PR       title = commit convention, body = what / ticket / how to test / checklist
REVIEW   2 approvals required, author cannot self-approve
MERGE    merge commit → delete branch → ticket "complete" → git pull
```

| Do ✅ | Don't ❌ |
|---|---|
| Put the task ID everywhere (branch, commit, PR) | Push directly to `main` |
| Keep one ticket per PR | Mix 3 unrelated changes in one PR |
| Reply to every review comment | Silence-review: approve without reading |
| Re-run `javac --release 17 -Xlint:all` before requesting review | Merge with failing compilation |
| Move the ticket to `complete` after merge | Leave the board stale |

---

## 10. Common mistakes

1. **Branching from an outdated `main`** → confusing conflicts later. Always `git pull` first.
2. **Forgetting the task ID** → the PR cannot be traced back to ClickUp. Include `(#id)`.
3. **Force-pushing after review started** → reviewers lose their comment context. Prefer
   additive commits; only `--force-with-lease` if the reviewer agrees.
4. **"It works on my machine"** → verify with the exact `javac` command from the README
   before opening the PR.
5. **Merging without approvals** → breaks the 2-reviewer rule that keeps `main` stable.

---

*This document was produced by following its own workflow: ticket
[`123m57fa7af`](https://app.clickup.com/t/90152631998/123m57fa7af) → branch
`docs/123m57fa7af-development-workflow` → this Pull Request.*
