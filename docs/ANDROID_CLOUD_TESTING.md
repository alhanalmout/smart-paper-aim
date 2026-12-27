# Smart Paper AI — Android cloud testing

## Current pipeline scope

The `android-emulator-tests.yml` workflow is additive and does not replace the existing
`build-debug-apk.yml` workflow. It runs on pushes to `main`, `master`, and the dedicated
`feature/cloud-android-testing` branch, on pull requests targeting `main` or `master`,
and via manual `workflow_dispatch`.

The workflow currently:

1. Restores and validates `GOOGLE_SERVICES_JSON_BASE64` when that secret is configured.
   Without it, the run is explicitly an offline-capable smoke test.
2. Runs JVM unit tests and builds the Debug APK.
3. Starts a headless Android 35 Google APIs emulator.
4. Runs the existing `:app:connectedDebugAndroidTest` suite.
5. Launches `com.aistudio.smartpaperai.krmxpt`, verifies that its process starts, and captures
   a screenshot.
6. Uploads screenshots, instrumentation reports, test results, app process information,
   and Logcat as a workflow artifact.

## What is not yet proven

The current instrumentation suite only checks that the target app context uses the expected
application ID. The emulator workflow therefore verifies build/install/launch and this
existing smoke test. It does **not** yet prove that a photographed question is parsed
correctly or that Gemini returns a correct answer.

## Input/output validation stage

To test actual question inputs and solution outputs, add a small, copyright-safe golden
fixture set containing representative question images and expected structured answers.
Then add a deterministic test seam or a supported UI/document-picker path that injects each
image into the real solve pipeline, waits for completion, and exports the structured answer.
Compare normalized answers against the golden expectations. Keep exact checks deterministic;
use a vision/LLM evaluator only as a secondary qualitative check.

Live Gemini tests should be a separate, explicitly enabled and cost-controlled workflow.
They should use GitHub Actions secrets and report model/network failures separately from
image parsing and answer correctness. Do not put API keys in source files or test fixtures.

## Artifacts

Each emulator run retains the test report, screenshot, and diagnostic logs for 14 days.
The Debug APK is uploaded only when the workflow succeeds.
