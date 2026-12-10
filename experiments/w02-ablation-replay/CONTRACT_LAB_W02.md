# Lab-W02 Contract: 5-Condition Context Ablation Offline Replay & 3-Layer Grader

## Strict Baseline Preservation
- Frozen original artifacts live under `original/outcome-eval/` and `original/w02-single-full/` (DO NOT MODIFY).
- Never alter or overwrite any historical live Python run verdicts; this harness replays deterministic offline synthetic trajectories to complete the 5x4 ablation matrix with 0 paid API calls.

## 5 Conditions x 4 Scenarios = 20-Cell Deterministic Matrix
- **5 Book Conditions**: `full`, `no_history`, `no_reasoning`, `no_tool_calls`, `no_tool_results`.
- **4 Synthetic Scenarios**:
  1. `S1_exact_quarterly_total`: Exact BigDecimal quarterly sum/mean to the cent (2025 USD S7 ledger).
  2. `S2_multi_turn_coreference`: Turn 2 refers to Turn 1's filtered order/quarter ("same period in EUR/USD") — tests `no_history` failure mode.
  3. `S3_multi_tool_dependency`: Tool B requires output ID from Tool A — tests `no_tool_calls` and `no_reasoning` failure modes.
  4. `S4_tool_error_recovery`: First tool call returns transient error, second succeeds — tests recovery & prevents hallucinated fallback.
- **3-Layer Verdict Per Cell**:
  1. `protocol_status`: `PASS | FAIL` (tool schema/call loop completed)
  2. `business_status`: `PASS | VALUE_MISMATCH | CURRENCY_MISMATCH | ERROR` (exact `BigDecimal` HALF_UP to cent)
  3. `provenance_status`: `BOUND | UNVERIFIED | MISSING_TOOL_RESULT`
- **Critical Anti-Cheat Invariant**: Under `no_tool_results`, even if a synthetic model happens to guess the exact right number, `business_status` may be `PASS` while `provenance_status` MUST be `UNVERIFIED` and overall verdict MUST NOT be `GROUNDED_PASS`!
- **Mutation Self-Checks**: Include >= 4 mutant graders (e.g., float rounding losing 1 cent, granting `GROUNDED_PASS` under `no_tool_results`, ignoring cross-run `call_id` mismatch, accepting `no_history` stale reference) and prove the verification suite catches every mutant.
