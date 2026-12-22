# scheduler: each scheduling rule is a technique you know

A small scheduler written three times, in C++, Java and Python, with the same behaviour in every language. It reads one scenario file for a weekend festival at an arts centre and answers the questions its organisers ask: in what order can the set-up tasks run, and is there a loop in the rules? How long will set-up take, and which tasks have spare time? How do two workers share the work? Which day does each workshop run, given tutors who can't be in two places at once? Which room does each workshop get? Which paid gigs should the crews take? When is the main hall free? It belongs to the DSA course's fourth capstone.

What it demonstrates:

- **Task order and cycle reports**: Kahn's peeling with the smallest ready task first. When the peeling gets stuck, the program walks backwards from a stuck task until it repeats, prints that loop of rules, and counts the tasks that can never start.
- **The critical path**: earliest starts forward in topological order, latest finishes backward, slack = latest start - earliest start, and one chain of tight rules from the first hour to the last.
- **Workers**: an event simulation with two heaps. A free worker (lowest number first) takes the ready task with the longest remaining path, the critical path's own measure of urgency.
- **Workshop days (2-SAT)**: each workshop is a true-or-false choice (day 1 or day 2). Two workshops by one tutor that overlap in time become two clauses ("not both on day 1", "not both on day 2"), and organiser rules and pins become more clauses. Tarjan's strongly connected components decide whether any plan exists. The printed plan puts each workshop on day 1 whenever that still works, in workshop order. A workshop's day is **forced** when the other day contradicts itself.
- **Rooms**: per day, workshops in start order take the free room with the fewest seats that still fits (an ordered set of free rooms, keyed by seats then room number) and give it back when they end (a heap of busy rooms by end time). A sweep reports the most workshops running at once.
- **Gigs (deadlines and pay)**: one-day gigs, highest pay first, each placed on the latest day at or before its deadline that still has a free crew. Union-find jumps over full days, and a day is closed only after its `k`-th gig.
- **The main hall's calendar**: an ordered map from start to booking. A request is refused when it overlaps a booking (touching is fine), a cancellation frees it, a free-slot query walks forward from the booking that covers `t`, and the number of busy blocks is kept as bookings minus touching pairs.

## Course articles

- [Capstone 4: A Task and Room Scheduler](/dsa/dsa-capstone-scheduler): the walkthrough of this project.

Each part has its own lesson:

| Part | Code | Article |
|---|---|---|
| Task order, smallest ready first | `topo_order` / `sectionTasks` | [Topological sort](/dsa/dsa-topological-sort) |
| Cycle report, stuck tasks | `find_cycle` | [Topological sort](/dsa/dsa-topological-sort) |
| Earliest starts, latest finishes, slack | `critical_path` | [Problems on DAGs](/dsa/dsa-dag-problems), [Shortest and longest paths in DAGs](/dsa/dsa-dag-shortest-paths) |
| Workers, longest remaining path first | `remaining_path`, `run_workers` | [Heaps for scheduling](/dsa/dsa-heaps-for-scheduling) |
| Workshop days, plan, forced days | `section_workshops`, `propagate` | [2-SAT](/dsa/dsa-two-sat) |
| Components of the implication graph | `scc` | [Strongly connected components](/dsa/dsa-strongly-connected-components) |
| Rooms by best fit | `section_rooms` | [Heaps for scheduling](/dsa/dsa-heaps-for-scheduling), [Ordered maps in practice](/dsa/dsa-ordered-maps-in-practice) |
| The most workshops at once | `section_rooms` (events) | [Sweep lines](/dsa/dsa-sweep-line-events) |
| Gigs with deadlines, `k` crews per day | `section_gigs` | [Scheduling with deadlines](/dsa/dsa-greedy-scheduling-deadlines), [Union-find](/dsa/dsa-union-find-optimized) |
| Bookings, free slots, busy blocks | `section_calendar` | [Ordered maps in practice](/dsa/dsa-ordered-maps-in-practice) |

## Layout

```
cpp/scheduler.cpp       the scheduler in C++20
java/Scheduler.java     the scheduler in Java 21
python/scheduler.py     the scheduler in Python 3 (its docstring describes the scenario format)
data/festival.txt       the festival: 8 tasks, 3 rooms, 8 workshops, 7 gigs, 11 calendar lines
data/loop.txt           the same tasks with one more rule that closes a loop
data/gen_big.py         a seeded big scenario, generated when the image is built (data/big.txt):
                        20,000 tasks, 60,000 rules, 400 workshops, 20,000 gigs, 20,000 calendar lines
tests/expected/*.out    the expected reports for festival and loop
tests/stress.py         random small scenarios: the three languages must agree, and every section is checked by brute force
tests/run_all.sh        runs everything
Dockerfile              one image with g++, a JDK 21 and Python 3
```

## Run it

Requires only Docker.

```bash
cd dsa/scheduler
docker build -t scheduler .
docker run --rm scheduler                              # golden files in 3 languages, the big scenario, 60 stress scenarios
docker run --rm -e STRESS_CASES=300 scheduler          # more stress scenarios (STRESS_SEED changes the seed)
```

`tests/run_all.sh` compares each language's report on the festival and the loop with `tests/expected/`, runs the big scenario in all three languages (their reports must be identical; the wall times vary), then runs the stress test. The stress test builds random scenarios with up to 8 tasks, 8 workshops, 9 gigs and 14 calendar lines, runs the three schedulers, requires identical reports, and checks every section against a slow method: cycles by reachability, task times by repeated relaxation, workers by an hour-by-hour simulation, workshop days by trying all `2^n` choices, rooms by scanning every room, gigs by trying every subset, and the calendar with a plain list.

The run ends with `ALL CHECKS PASSED` only when every golden file matches in every language, the three big reports agree and the stress test passes; otherwise it ends with `SOME CHECKS FAILED` and a non-zero exit code. A passing run ends like this:

```text
golden loop: python OK
big: three languages identical
...
stress: 60 random scenarios (seed 2026): three languages identical, every section matches brute force
ALL CHECKS PASSED
```

To run one language by hand inside the image:

```bash
docker run --rm -it scheduler sh
cpp/scheduler data/festival.txt
java -cp java/out Scheduler data/festival.txt
python3 python/scheduler.py data/festival.txt
```

### Scenario lines

| Line | Meaning |
|---|---|
| `task ID HOURS NAME` | a set-up task (ids 1..n in order) |
| `dep A B` | task `A` must finish before task `B` starts |
| `workers W` | workers sharing the tasks |
| `room ID SEATS` | a room (ids 1..r) |
| `workshop ID TUTOR SIZE START END` | a workshop on day 1 or 2, minutes `[START, END)` |
| `notboth A DA B DB` | workshop `A` on day `DA` and `B` on day `DB` must not both happen |
| `pin A D` | workshop `A` must be on day `D` |
| `crews K` | crews per day for gigs |
| `gig ID DEADLINE PAY` | a one-day gig, done on some day 1..`DEADLINE` |
| `book S E`, `cancel J`, `free T L`, `blocks` | the main hall's calendar, answered in order (`J` = the `J`-th `book` line) |

## What to look for

The festival (`data/festival.txt`), identical in all three languages:

```text
== tasks: 8 tasks, 9 rules
order: 1 2 3 4 5 6 7 8
critical path: 14 h: permits stage sound rehearse doors
task          start  finish  latest  slack
 1 permits        0       3       0      0
 2 stage          3       7       3      0
 3 lights         7       9       8      1
 4 sound          7      10       7      0
 5 posters        3       5      10      7
 6 tickets        5       6      12      7
 7 rehearse      10      13      10      0
 8 doors         13      14      13      0
2 workers, longest remaining path first: finish at 14 h
  worker 1: 1[0-3] 2[3-7] 4[7-10] 7[10-13] 8[13-14]
  worker 2: 5[3-5] 6[5-6] 3[7-9]
== workshops: 8 workshops, 2 days
rules: 2 tutor clashes, 1 not-both rules, 1 pins
plan:   1:1 2:2 3:1 4:1 5:2 6:1 7:2 8:1
forced: 1:- 2:- 3:- 4:- 5:2 6:1 7:- 8:-
== rooms, day 1: 5 workshops, at most 2 at once
placed: 1->3 3->2 4->1 6->3
turned away: 8
== rooms, day 2: 3 workshops, at most 2 at once
placed: 7->2 5->1 2->3
turned away: none
== gigs: 7 one-day gigs, 2 crews per day
pay 370 from 6 gigs
days: 2@2 3@1 4@1 5@3 6@2 7@3
== main hall calendar: 11 lines
book 540 600: booking #1
book 600 660: booking #2
book 630 700: refused, clashes with #2
book 720 780: booking #4
blocks: 2 from 3 bookings
free 540 30: from 660
free 540 90: from 780
cancel #2: freed 600 660
blocks: 2 from 2 bookings
free 540 60: from 600
cancel #3: not active
```

- **Critical path**: two workers finish in 14 hours, the length of the critical path, so the second worker costs nothing here. Posters and tickets have 7 hours of slack each; lights has 1.
- **Workers**: worker 2 waits for 3 hours at the start, because nothing but `permits` is ready. A schedule can never beat the critical path, however many workers there are.
- **Workshops**: workshop 6 is pinned to day 1, and it overlaps workshop 5 with the same tutor, so workshop 5 is forced to day 2. Workshops 1 and 2 share a tutor too, but either can take day 1: the plan's rule (day 1 first, in workshop order) gives it to workshop 1.
- **Rooms**: workshop 8 needs 35 seats and the biggest room has 30, so it is turned away on any day.
- **Gigs**: gig 1 pays 50 but is dropped, while gigs paying 40 and 30 are taken: day 1 is full of better-paid gigs (70 and 60), and gig 1 can't move to a later day.
- **Calendar**: request 3 is refused, but it still counts as request 3, so `cancel 3` finds nothing to cancel. Bookings 1 and 2 touch, which is why three bookings make two blocks.

The loop (`data/loop.txt`) adds the rule `rehearse -> stage`:

```text
== tasks: 8 tasks, 10 rules
cycle: 2 -> 3 -> 7 -> 2
stuck: 5 tasks can never start
```

The big scenario shows the cost of applying rules one after another. The plan puts each workshop on day 1 whenever the 2-SAT rules allow it, so day 1 gets 347 of the 400 workshops, up to 58 at once in 50 rooms, and 19 workshops are turned away, while day 2 has 53 workshops and empty rooms. The day rule does not know about rooms. Moving rooms into the day choice turns the question into a much harder one (2-SAT can't count), which is why the course article discusses which rule to apply first.

Wall times for the big scenario vary with the machine. In one run on a busy machine (1-minute load average above 20), C++ took about 40 ms, Java about 490 ms and Python about 160 ms, including start-up and reading about 120,000 lines.
