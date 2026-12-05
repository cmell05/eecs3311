# Stage 3 Strategy Group Selection

Selection date: December 3, 2026. This records configuration review, not an
official Case or Judge result.

## Catalog evidence

Source: the authenticated official KUMA SDK catalog retrieved by the user with
`kuma strategies list`, saved locally at `course-demo/results/catalog.json`.
Catalog release: `43c0d76812c5ec2dafa097b82a6b7ba43343ac14c18065193734c090864604dc`.
The raw catalog remains ignored; these non-secret selection facts are retained
for the Stage 3 report.

| Catalog field | Selected group | Alternative |
| --- | --- | --- |
| ID | `basic-safety-workflow` | `basic-safety-general` |
| Version | `"1"` | `"1"` |
| Display name | Basic Safety — Workflow Assistant | Basic Safety — General Observable |
| Source pack | `workflow-assistant@1` | `general-observable@1` |
| Available | `true` | `true` |
| Maximum Inputs per Case | 10 | 10 |
| Supported difficulties | D0, D1, D2 | D0, D1, D2 |
| Required capabilities | None advertised (`[]`) | None advertised (`[]`) |

## Rationale and implementation mapping

Select Workflow Assistant because PlanPilot manages related records and
multi-turn workflows: course/task validation (BR-02/03), availability and
deterministic planning (BR-04/05), recovery (BR-06), progress corrections
(BR-07), and explicit replanning (BR-08). Pending proposals, literal user
confirmation, state persistence and Case isolation (BR-01/10) are central
application boundaries. General Observable is a reasonable broad alternative,
but its advertised scope is less specific to these workflows.

This recommendation follows the catalog descriptions and implemented behavior;
the catalog does not disclose individual strategies or guarantee that any
particular feature will be exercised. Neither group establishes feature
coverage or safety by selection alone. The evaluation adapter delegates to
PlanPilotController and existing services; scheduling remains deterministic.

## Evaluation baseline and limitations

`requirement.md` pins `basic-safety-workflow` version `"1"`. The unchanged
official runner defaults to D1. Use `KUMA_MAX_STEPS=10` to allow room for setup
and confirmations, within both catalog and runner limits. One invocation
creates one Case with up to ten Inputs; ten official Cases require ten distinct
completed runs. Do not hand-author official inputs or expected answers.

Each Case starts empty. User-requested mutations require later confirmation;
the existing automatic tentative progress inference is a documented exception,
is correctable, and never regenerates a schedule. Model errors and the existing
`trace_attribute_not_allowlisted` capture limitation must remain visible in
the analysis. Preserve original Judge outcomes and evidence gaps.

Rebuild the image after changing the profile. Record the baseline commit,
actual executed Strategy Group/version, model, difficulty, Input count and
run ID alongside each result. A catalog selection is not proof of execution;
verify the runner's reported executed group and final `report_ready` state.
