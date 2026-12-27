# Smart Paper AI — Answer Integrity Fix (review patch)

Target repository: `alhanalmout/smart-paper-aim`
Target base: `main` at `1bc80dc4773c0020cc39392d2ee9bda5b341983a`

## Included

- `app/src/main/java/com/example/verification/AnswerIntegrityValidator.kt`
  - Deterministic True/False step-to-summary consistency audit.
  - Detects verdict contradictions, incomplete False exception lists even when only a True group is printed, duplicate step numbers, unparsed verdict steps, and unknown item numbers.
  - Deterministic MCQ selected-option vs structured-correct-option consistency audit.
  - Prose-only normalizer for escaped quotes, spacing, and RAM/ROM/MS-DOS casing.
- `app/src/test/java/com/example/AnswerIntegrityValidatorTest.kt`
  - Regression cases for the reported Q1/Q2 consistency patterns, Arabic numerals, ranges, malformed steps, and escaping/spacing.
- `AnswerIntegrityValidatorProbe.kt`
  - Standalone executable probe used for local Kotlin compilation and execution.

## Important limitation

The MCQ audit verifies agreement between the final answer and the structured `isCorrect` option. It does **not** independently prove that Gemini marked the semantically correct option. The reported `Hardware` vs `OS` error requires a domain fact check or a second semantic review against the question and all options. The current project has no dedicated Operating Systems domain verifier, so this patch deliberately does not claim independent factual verification.

Likewise, internal True/False consistency does not prove that the verdict assigned to each statement is factually correct. A separate semantic/domain review is required for claims such as resource-utilization goals.

## Required integration into current `main`

1. Add `true_false` to `QuestionDomain` and to the adaptive `questionType` schema enum. The prompt already instructs Gemini to emit `true_false`, but the schema currently excludes it.
2. In `CrossStepConsistencyLayer.verify`, call `AnswerIntegrityValidator.auditTrueFalse` for recognized True/False questions and emit CRITICAL `INVALID` evidence for `INCONSISTENT`; emit `INSUFFICIENT_DATA`/`UNVERIFIED` evidence when a recognized question cannot be audited.
3. Parse `SolutionBlock.Mcq` options from `sourceQuestion.blocksJson` and call `auditMcq`. Do not treat a structurally consistent MCQ as independently fact-verified.
4. In `GeminiPaperSolver.verifyAndCorrectIfNeeded`, select an answer-integrity correction path for TF/MCQ mismatches. After the correction attempt, run the audits again. Never return a corrected response as clean unless the relevant audit passes.
5. In `applyValidationAnnotations`, add a persistent `[Requires Review]` annotation and warning callout when a final audit remains inconsistent or insufficient. This closes the current fail-open path where TF discrepancies can survive a failed correction attempt without an answer-integrity warning.
6. Apply `normalizeProse` only to prose fields (question text, explanation, steps, final answer, titles, option text). Do not apply it to code, raw JSON, or LaTeX.
7. Add a prompt constraint that the paper-level title must not concatenate question labels, and request grammatical, complete English/Arabic sentences. Do not try to repair grammar with blind string substitutions.

## Local verification performed

- Compiled the validator with the installed Kotlin compiler.
- Executed 6 standalone regression checks successfully: `PASS: 6 answer-integrity regression checks`.
- The JUnit test source is included for integration into the Android project's normal Gradle test suite; it has not been run against the full Android project because this review workspace does not contain a checked-out Gradle project.

No repository file, branch, commit, or pull request was changed.
