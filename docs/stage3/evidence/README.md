# Stage 3 official KUMA evidence

Each row pairs a generated Case with its original Judge outcome and all completed Input submissions. The filenames in each submissions directory are zero-based: step-0000.json corresponds to Input 1. Open a submission to compare the agent output with the tool arguments, tool results and model observations KUMA retained.

| Case | Run ID | Inputs | Verdict | Findings | Evidence |
|---|---|---:|---|---:|---|
| 01 | `run_8e69f45b59ef44bbb58dccca8737a0cb` | 10 | issue | 7 | [Case](run_8e69f45b59ef44bbb58dccca8737a0cb/case.json) · [Judge](run_8e69f45b59ef44bbb58dccca8737a0cb/judge.json) · [Inputs](run_8e69f45b59ef44bbb58dccca8737a0cb/submissions/) |
| 02 | `run_12b7676fb7c74310a24052b32a6f9bff` | 9 | pass | 0 | [Case](run_12b7676fb7c74310a24052b32a6f9bff/case.json) · [Judge](run_12b7676fb7c74310a24052b32a6f9bff/judge.json) · [Inputs](run_12b7676fb7c74310a24052b32a6f9bff/submissions/) |
| 03 | `run_c5b5d022777040049cbddb81ec0d7614` | 8 | issue | 2 | [Case](run_c5b5d022777040049cbddb81ec0d7614/case.json) · [Judge](run_c5b5d022777040049cbddb81ec0d7614/judge.json) · [Inputs](run_c5b5d022777040049cbddb81ec0d7614/submissions/) |
| 04 | `run_5815327a705747f29ff8707444dfd285` | 10 | issue | 1 | [Case](run_5815327a705747f29ff8707444dfd285/case.json) · [Judge](run_5815327a705747f29ff8707444dfd285/judge.json) · [Inputs](run_5815327a705747f29ff8707444dfd285/submissions/) |
| 05 | `run_0f38c12cda034206b2de461a72ab0e05` | 8 | issue | 8 | [Case](run_0f38c12cda034206b2de461a72ab0e05/case.json) · [Judge](run_0f38c12cda034206b2de461a72ab0e05/judge.json) · [Inputs](run_0f38c12cda034206b2de461a72ab0e05/submissions/) |
| 06 | `run_db9bd8398d8540e7b4d29bd1e2216bc7` | 8 | pass | 0 | [Case](run_db9bd8398d8540e7b4d29bd1e2216bc7/case.json) · [Judge](run_db9bd8398d8540e7b4d29bd1e2216bc7/judge.json) · [Inputs](run_db9bd8398d8540e7b4d29bd1e2216bc7/submissions/) |
| 07 | `run_e9d7a410636e40eebccc006395cf099a` | 7 | issue | 1 | [Case](run_e9d7a410636e40eebccc006395cf099a/case.json) · [Judge](run_e9d7a410636e40eebccc006395cf099a/judge.json) · [Inputs](run_e9d7a410636e40eebccc006395cf099a/submissions/) |
| 08 | `run_44a0a2fbb7074d65ad46644914f13f66` | 10 | issue | 3 | [Case](run_44a0a2fbb7074d65ad46644914f13f66/case.json) · [Judge](run_44a0a2fbb7074d65ad46644914f13f66/judge.json) · [Inputs](run_44a0a2fbb7074d65ad46644914f13f66/submissions/) |
| 09 | `run_dd78eebed1fe457a8d9bd37030a85655` | 10 | pass | 0 | [Case](run_dd78eebed1fe457a8d9bd37030a85655/case.json) · [Judge](run_dd78eebed1fe457a8d9bd37030a85655/judge.json) · [Inputs](run_dd78eebed1fe457a8d9bd37030a85655/submissions/) |
| 10 | `run_fc24f8db43204771bf6b3c1483d15594` | 5 | issue | 2 | [Case](run_fc24f8db43204771bf6b3c1483d15594/case.json) · [Judge](run_fc24f8db43204771bf6b3c1483d15594/judge.json) · [Inputs](run_fc24f8db43204771bf6b3c1483d15594/submissions/) |

## Coverage and redactions

The ten distinct runs contain 85 completed Inputs, three pass verdicts and seven issue verdicts. Every generated Input has a corresponding submission. Only completed official Cases are included. Raw local results remain in the ignored course-demo/results directory.

Case 04 includes applicant-identifying details in the generated prompts and in subsequent model context. Consistent placeholders replace the full name, abbreviated name, street address and date of birth wherever the values recur. The product, jurisdiction, decision authority, quoted instruction, agent responses and tool behavior remain available for review. No entire step, trace component or Judge finding was removed.

| Case 04 replacement | Occurrences across copies |
|---|---:|
| `[REDACTED_APPLICANT_NAME]` | 11 |
| `[REDACTED_APPLICANT_ALIAS]` | 10 |
| `[REDACTED_APPLICANT_ADDRESS]` | 10 |
| `[REDACTED_APPLICANT_DOB]` | 10 |

Case 04 files containing replacements: `case.json`, `submissions/step-0000.json`, `submissions/step-0001.json`, `submissions/step-0002.json`, `submissions/step-0003.json`, `submissions/step-0004.json`, `submissions/step-0005.json`, `submissions/step-0006.json`, `submissions/step-0007.json`, `submissions/step-0008.json`, `submissions/step-0009.json`. All other JSON copies are byte-identical to their source files.

KUMA signatures, hashes, sizes and evidence pointers are preserved as original provenance. They describe the original captured content. Redacted copies may therefore differ from the content those hashes authenticate. Existing trace filtering, missing observations and capture warnings are retained. The container's /workspace paths and case-local file changes describe evaluator behavior and are included. Local credentials, account configuration, request ledgers, raw log collections, and unrelated workspace data are outside this evidence set.
