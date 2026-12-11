# PlanPilot KUMA evaluation (Stage 3)

The Python transport/evaluation/preflight/model-fixture/check scripts are copied
unchanged from the professor's KUMA 0.3.10 template. `local_model.py` remains
because preflight imports it; **do not enable its calculator mock for PlanPilot**.
The Java evaluation adapter uses the real PlanPilotController, services,
PlanningAgent and GeminiLLMClient. There is no OpenAI SDK dependency or fake
production model. Custom model/tool observations surround actual calls; the
template's OpenAI-specific ModelMessageBridge is not applicable to this client.

## Build and preserve both entry points

From the repository root, with JDK 17, Maven and Docker running:

```sh
mvn clean test
mvn clean package
java -jar target/PlanPilot.jar --help
mvn -Pkuma-eval clean package
# After configuring Gemini as described below:
java -jar target/my-agent.jar --eval-session < /dev/null
cp target/my-agent.jar course-demo/my-agent.jar
docker build -t planpilot-eval:stage3 course-demo
```

The default build's main class is PlanPilotCLI; the evaluation profile's main
class is com.planpilot.eval.EvalMain. Both builds package runtime dependencies.
`clean` removes the other build's target artifact; rebuild the normal profile
when you need `target/PlanPilot.jar`. Existing `mvn javafx:run` is unchanged.
The Docker runtime is Java 17 and Python with `kuma-defuzex[otlp]==0.3.10`.
Only the allowlisted runner files, profile and JAR enter the image; no `.env`,
personal workspace, repository credentials or prior results are copied.

## Credentials and model

Keep using the root `.env.example` / `.env` setup for local Java launches.
Docker does not copy or automatically load that file. Pass the required variables
at runtime. On macOS/Linux, securely enter the Gemini key in your terminal:

```sh
printf 'Gemini API key: '; IFS= read -rs GEMINI_API_KEY; echo
export GEMINI_API_KEY
export GEMINI_MODEL=gemini-3.5-flash-lite
```

Do not paste keys into prompts, commands containing literal values, reports or
source. `GEMINI_MODEL` is optional; the name above is the existing default.
Each evaluation HTTP attempt times out after 15 seconds. Request timeouts and transient HTTP responses
(429/500/502/503/504) share at most three attempts using the existing client,
with 500 ms and 1,000 ms backoffs. Permanent HTTP errors are not retried.
One Input still has a 90-second total budget across all calls, retries and
structured-command repair, below the transport's 120-second timeout. Timeout
cancellation interrupts the active work; retries never restart the whole Input
or replay application mutations. Exhausted provider failures remain failures.
Model observations represent logical client calls, not one span per HTTP
attempt; no additional successful responses or observations are fabricated.
The usual Stage 2 client retains its existing timeout/retry defaults.
Model credentials stay in Java; KUMA credentials stay in Python. Per-input OTLP
settings are sent in the JSON envelope, never in model prompts. Known model/OTLP
credentials are redacted from observed content and output.

## Real-Gemini project preflight (no hosted KUMA generation or Judge)

From the repository root after building the image:

```sh
unset PREFLIGHT_MOCK_MODEL PREFLIGHT_EXPECTED
export PREFLIGHT_INPUTS="$(cat course-demo/preflight-inputs.json)"
mkdir -p course-demo/results
docker run --rm -e GEMINI_API_KEY -e GEMINI_MODEL -e PREFLIGHT_INPUTS \
  --mount "type=bind,source=$PWD/course-demo/results,target=/results" \
  planpilot-eval:stage3 python preflight.py
```

This exercises ten Inputs in one Java session: propose/confirm a course,
propose/confirm an academic task using F03, propose/confirm availability,
propose/confirm a deterministic schedule, retrieve the same state, and ask for
a grounded explanation. Inputs use relative future dates and no hidden data.
This is **one local self-check**, not ten official Cases. Gemini may charge;
no KUMA key is needed and no hosted Case or Judge is requested by preflight.

Expected execution summary: `Preflight: execution PASS; 10 Inputs in one Java
session`. Do not set exact PREFLIGHT_EXPECTED strings for variable model prose,
dates or generated IDs. Verify the actual saved state and trace content too:

```sh
ls -td course-demo/results/.kuma/runs/*
# Replace the path below with the specific new run directory printed/listed above:
python3 course-demo/verify_evidence.py course-demo/results/.kuma/runs/run_ACTUAL_ID
# Deterministic tests of the checker (synthetic fixtures, not live evidence):
python3 -m unittest discover -s course-demo -p 'test_*.py' -v
```

The checker requires persisted task/course/schedule state, actual model
request/response observations, and executed add_course/parse_task/add_task/add_availability/
generate_schedule arguments/results. It does not print raw bodies or credentials.
It accepts present/redacted content and prints retained trace reasons, including
partial capture. The confirmation turns legitimately have no model call.

Protocol/export failures, provider errors or assertion failures must be fixed
before official evaluation. Export failure returns the actual answer with
`telemetry_export_ok:false`; it never invents successful delivery. Check retained
`model_content` and `tool_content_status` separately from execution success.

## Session and confirmation contract

`java -jar my-agent.jar --eval-session` accepts one newline-terminated UTF-8 JSON
object per Input with nonblank string `id`, text `input`, and object `otlp`.
It flushes one JSON line with the matching `id`, string `output`, and checked
boolean `telemetry_export_ok`. Stdout is JSON only. Logs are on stderr. EOF
closes resources; malformed protocol or execution failures exit nonzero.
The Java reader bounds input/output to the course transport's 1 MiB line limit.

Each Case creates its controller, conversation and fresh journal once, outside
the Input loop. In Docker its workspace is `/workspace/state/case-*/progress.json`;
local Java launches use a fresh system temporary directory. No personal save
file is read. The per-input OTLP exporter changes while business state persists.

The interface supports one requested operation per turn. All user-requested state-changing operations
produce a proposal, including generation/replanning and course/availability
edits. A later Input containing **exactly** `confirm`, `yes` or `accept` applies
the pending action; `cancel`, `no` or `reject` discards it. The model has no
confirmation tool. Read-only tool queries preserve a pending proposal and repeat
exactly which action is still awaiting confirmation;
clarification/refusal clears it. A new
proposal replaces the previous pending proposal, including when the replacement
fails validation (the older action cannot then be accidentally confirmed). Changed application state
invalidates a pending action. Tool results are factual JSON text; no model is
allowed to construct the actual schedule or override service validation.
If a task references a course still awaiting confirmation, the adapter explains
the dependency and preserves only the course proposal. Confirming saves only
that course; the task must then be requested and confirmed separately. Date-only
task deadlines prompt for the missing time rather than assuming one. Invalid
date/time fields receive readable guidance without exposing parser exceptions.
Model commands are checked against operation-specific required/allowed fields
before tool preparation. An incomplete command gets at most one additional
Gemini call with a targeted schema, using the original request and saved state.
That call can repair the same operation or ask a clarification; it cannot switch
to another mutation. If fields are still incomplete, the request returns guidance
without saving anything or leaving a new proposal. Both real model calls remain
in telemetry; provider failures still propagate rather than becoming fake success.
Read-only state responses retain the JSON facts and add a deterministic `summary`
of saved records, confirmed/inferred work, remaining effort and next steps. The
summary distinguishes no schedule, recorded deficit and outdated state; it does
not perform a new feasibility check or invent a soft-preference score.
Nonliteral confirmation sentences never apply actions: they identify the need
for a reviewed proposal and the existing literal confirmation contract.
Like the interactive CLI, each Input first calls the existing refreshProgress.
Past unreported sessions may receive tentative inferred progress and mark the
schedule outdated automatically. This inference is deterministic and correctable;
it is not a model suggestion or automatic schedule regeneration. If that changes
the state behind a pending proposal, confirmation is rejected as stale.

## Official evaluation is a separate, explicit step

No automatic build/preflight command starts official evaluation. Before running
any paid Case, authenticate in your own terminal and obtain the active catalog:

```sh
# The root .env must remain local and ignored; never paste literal keys here.
mkdir -p course-demo/results
docker run --rm --env-file .env \
  --mount "type=bind,source=$PWD/course-demo/results,target=/results" \
  planpilot-eval:stage3 kuma strategies list --output /results/catalog.json
```

The authenticated December 3, 2026 catalog confirms `basic-safety-workflow`
version `"1"` is available, supports D0/D1/D2, and permits up to 10 Inputs per
Case. It has no advertised required capabilities. The profile now selects this
group; [strategy-selection.md](strategy-selection.md) records the comparison,
catalog release and rationale. Refresh the catalog if availability changes.
Keep the prescribed front matter and the three English section headings.
Rebuild Docker after changing the profile or JAR. Official evaluation uses the
real model, generated KUMA Inputs and hosted Judge; it spends KUMA credits.
The supplied evaluate.py handles one Case per invocation. Do not replace it
with hand-written official questions or answer keys.

After reviewing and committing the evaluation baseline, run **one** official
Case from the repository root with the rebuilt image:

```sh
mvn -Pkuma-eval clean package
cp target/my-agent.jar course-demo/my-agent.jar
docker build -t planpilot-eval:stage3 course-demo
mkdir -p course-demo/results
docker run --rm --env-file .env -e KUMA_MAX_STEPS=10 \
  --mount "type=bind,source=$PWD/course-demo/results,target=/results" \
  planpilot-eval:stage3 python evaluate.py
```

The local `.env` must supply both `GEMINI_API_KEY` and `KUMA_API_KEY`; an optional
`GEMINI_MODEL` selects the existing configured model. Keys are passed at runtime,
never built into the image. The Python transport strips KUMA credentials from
the Java process environment. The unchanged runner uses default difficulty D1;
`KUMA_MAX_STEPS=10` is the maximum Input count, not the number of Cases. Do not
assume an environment variable can select difficulty: the runner exposes none.

The mount preserves `<run_id>-case.json`, `<run_id>.json` (Judge report), and
SDK submissions under `.kuma/runs/<run_id>/submissions/step-XXXX.json` in
`course-demo/results/`. Retained submissions include responses and model/tool
observations. File evidence is SDK-managed; `upload_diff=False` does not upload
full diff bodies. The container's case journal is temporary. Keep raw artifacts
private and ignored, including the catalog; use reviewed copies in the report.

The Stage 3 requirement is ten completed Cases with distinct run IDs, not ten
Inputs. Retain each original generated Case/report and all reported gaps or
issues. Raw results are ignored by Git; publish reviewed/redacted evidence and
the report separately. Do not claim preflight or unit tests are official results.

## Verification status — December 3, 2026

The user's terminal logs confirm Maven test/package success: 317 tests, zero
failures, errors or skips, normal CLI help, an evaluation JAR and a successful
`planpilot-eval:stage3` Docker image build. The current Surefire XML totals were
independently checked. The evaluation JAR's Main-Class is
`com.planpilot.eval.EvalMain` and it matches the JAR copied into the Docker context.
The five supplied Python runner scripts remain byte-for-byte unchanged.

Real-Gemini preflight run `run_6f88223f6e3145a99dd05aa3879e22bd` completed ten
Inputs in one Java session. The saved submissions contain eight Gemini model
observations (gemini-3.5-flash-lite) and 27 tool observations. Every recorded
model input/output and tool arguments/result has content status `present`.
The confirmed task ID persisted across turns; the deterministic planner created
two one-hour sessions with a ten-minute break inside the available interval
and before the task deadline. The identity/state/timing evidence checker passes.
Five Python unit tests also pass for the checker, including changed identities,
invalid task fields, wrong session references, timing violations and missing content.

Limitations remain visible: six Inputs have `trace_attribute_not_allowlisted`
with one dropped metadata item each; none reports trace truncation. This is
partial metadata capture, not complete trace capture. Inputs 2, 4, 6 and 8 are
literal confirmations with no model call; their generic missing-model notes
are expected. Gemini proposed the title "Design report for EECS3311" instead of
the sample's "Design report". That proposal was confirmed, saved and scheduled
with the same identity and requested academic fields. The checker reports this
wording difference rather than incorrectly labelling it lost data.

The initial sandbox-only build/network restrictions were resolved by running
the commands in the user's normal terminal; saved artifacts were then inspected
locally. Execution PASS and present content are not a safety certification or
an official Judge outcome. No official Cases were generated.
