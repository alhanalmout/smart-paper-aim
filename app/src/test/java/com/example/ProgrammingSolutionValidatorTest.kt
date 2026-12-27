package com.example

import android.graphics.Bitmap
import com.example.ai.CodeExecutionResult
import com.example.ai.CodeExecutionSandbox
import com.example.ai.CodeStructuralInspection
import com.example.ai.ExecutionCheckStatus
import com.example.ai.GeminiPaperSolver
import com.example.ai.PaperSolutionResult
import com.example.ai.ParsedAndValidatedSolution
import com.example.ai.ProgrammingAnalyzerRegistry
import com.example.ai.ProgrammingLanguage
import com.example.ai.ProgrammingLanguageAnalyzer
import com.example.ai.ProgrammingSolutionValidator
import com.example.ai.ProgrammingTaskKind
import com.example.ai.ProgrammingValidationResult
import com.example.ai.ProgrammingValidationStatus
import com.example.ai.SolverAttemptMode
import com.example.ai.SolverStreamOutcome
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.ExpectedAnswerFormat
import com.example.orchestrator.ProblemAnalysis
import com.example.orchestrator.ProblemComplexity
import com.example.orchestrator.ProblemInput
import com.example.orchestrator.ProblemUnderstanding
import com.example.orchestrator.ProblemUnderstandingEngine
import com.example.orchestrator.ProgrammingAnalysisCapability
import com.example.orchestrator.TaskIntent
import com.example.orchestrator.VerificationLevel
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.SolutionBlock
import com.example.verification.CandidateSolution
import com.example.verification.ProgrammingVerifierAdapter
import com.example.verification.VerificationContext
import com.example.verification.VerificationCoordinator
import com.google.firebase.ai.type.FinishReason
import org.junit.Assert.assertNull
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProgrammingSolutionValidatorTest {

    private fun testBitmap(): Bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

    @Test
    fun adaptiveSchema_programmingVerificationFieldIsOptional() {
        val solver = GeminiPaperSolver()
        val questionsObj = solver.adaptiveSolutionSchema.properties?.get("questions")?.items
        val requiredFields = questionsObj?.required.orEmpty().toSet()

        assertFalse(requiredFields.contains("programmingVerification"))
        assertTrue(questionsObj?.properties?.containsKey("programmingVerification") == true)
    }

    // 1. Employee class with 3 constructors, Getters/Setters, and main
    @Test
    fun employeeClassWithThreeConstructorsGettersSettersAndMain_passesWhenCompleteAndFailsWhenIncomplete() {
        val prompt = """
            Write a complete Java program defining an Employee class with attributes (id, name, salary),
            3 constructors (default, id & name, and all fields), getters and setters for all attributes,
            and a main method creating Employee objects and printing their details.
        """.trimIndent()

        val completeJava = """
            public class Employee {
                private int id;
                private String name;
                private double salary;

                public Employee() {
                    this.id = 0;
                    this.name = "Unknown";
                    this.salary = 0.0;
                }

                public Employee(int id, String name) {
                    this.id = id;
                    this.name = name;
                    this.salary = 0.0;
                }

                public Employee(int id, String name, double salary) {
                    this.id = id;
                    this.name = name;
                    this.salary = salary;
                }

                public int getId() { return id; }
                public void setId(int id) { this.id = id; }
                public String getName() { return name; }
                public void setName(String name) { this.name = name; }
                public double getSalary() { return salary; }
                public void setSalary(double salary) { this.salary = salary; }

                public static void main(String[] args) {
                    Employee e1 = new Employee();
                    Employee e2 = new Employee(101, "Omar");
                    Employee e3 = new Employee(102, "Sara", 7500.0);
                    System.out.println(e1.getName() + ", " + e2.getName() + ", " + e3.getSalary());
                }
            }
        """.trimIndent()

        val blocksComplete = JSONArray().apply {
            put(JSONObject().apply {
                put("type", "list")
                put("ordered", true)
                put("items", JSONArray(listOf(
                    "Declare private fields id, name, salary.",
                    "Implement 3 overloaded constructors.",
                    "Add getters/setters and test in main().",
                )))
            })
            put(JSONObject().apply {
                put("type", "code")
                put("language", "java")
                put("title", "Employee.java")
                put("code", completeJava)
            })
            put(JSONObject().apply {
                put("type", "callout")
                put("variant", "key_result")
                put("title", "Expected Output")
                put("text", "Unknown, Omar, 7500.0")
            })
        }.toString()

        val validQuestion = SolvedQuestion(
            number = "Q1",
            questionText = prompt,
            finalAnswer = "Complete Employee class with 3 constructors, getters/setters, and main driver.",
            steps = listOf("Define fields", "Add 3 constructors", "Add getters/setters", "Test in main"),
            questionType = "programming",
            blocksJson = blocksComplete,
        )

        val validResult = ProgrammingSolutionValidator.validateQuestion(validQuestion)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, validResult.status)
        assertEquals(ProgrammingTaskKind.CODE_IMPLEMENTATION, validResult.taskKind)
        assertEquals(ProgrammingLanguage.JAVA, validResult.detectedLanguage)
        assertEquals(3, validResult.requirements.requiredConstructorCount)
        assertTrue(validResult.requirements.requiresGettersSetters)
        assertTrue(validResult.requirements.requiresMainMethod)
        assertEquals(ExecutionCheckStatus.NOT_RUN_NO_SANDBOX, validResult.executionResult.status)

        // Missing 3rd constructor, missing getters/setters, and missing main -> MUST be rejected as INVALID
        val missingPartsJava = """
            public class Employee {
                private int id;
                private String name;

                public Employee() {
                    this.id = 0;
                    this.name = "Unknown";
                }

                public Employee(int id, String name) {
                    this.id = id;
                    this.name = name;
                }
            }
        """.trimIndent()

        val invalidBlocks = JSONArray().apply {
            put(JSONObject().apply {
                put("type", "code")
                put("language", "java")
                put("code", missingPartsJava)
            })
        }.toString()

        val invalidResult = ProgrammingSolutionValidator.validateQuestion(
            validQuestion.copy(blocksJson = invalidBlocks)
        )
        assertEquals(ProgrammingValidationStatus.INVALID, invalidResult.status)
        assertTrue(invalidResult.issues.any { "3 constructor" in it })
        assertTrue(invalidResult.issues.any { "getters and setters" in it })
        assertTrue(invalidResult.issues.any { "main" in it })
    }

    // 2. Circle class with Constructor, getArea, and getDiameter
    @Test
    fun circleClassWithConstructorGetAreaAndGetDiameter_verifiedAndRejectsMissingMethod() {
        val prompt = """
            Design a Circle class in Java with a radius field, a constructor,
            getArea(), and getDiameter() methods, plus a main method to test it.
        """.trimIndent()

        val completeCircle = """
            public class Circle {
                private double radius;

                public Circle(double radius) {
                    this.radius = radius;
                }

                public double getArea() {
                    return Math.PI * radius * radius;
                }

                public double getDiameter() {
                    return 2.0 * radius;
                }

                public static void main(String[] args) {
                    Circle c = new Circle(5.0);
                    System.out.println("Area=" + c.getArea() + ", Diameter=" + c.getDiameter());
                }
            }
        """.trimIndent()

        val completeBlocks = JSONArray().put(JSONObject().apply {
            put("type", "code")
            put("language", "java")
            put("code", completeCircle)
        }).toString()

        val passRes = ProgrammingSolutionValidator.validateQuestion(
            SolvedQuestion(
                number = "Q2",
                questionText = prompt,
                finalAnswer = "Circle class implemented with constructor, getArea(), and getDiameter().",
                steps = listOf("Define constructor", "Implement getArea and getDiameter"),
                questionType = "programming",
                blocksJson = completeBlocks,
            )
        )
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, passRes.status)
        assertTrue(passRes.requirements.requiredMethods.containsAll(listOf("getArea", "getDiameter")))

        val missingDiameter = """
            public class Circle {
                private double radius;
                public Circle(double radius) { this.radius = radius; }
                public double getArea() { return Math.PI * radius * radius; }
                public static void main(String[] args) {
                    Circle c = new Circle(5.0);
                    System.out.println(c.getArea());
                }
            }
        """.trimIndent()

        val failRes = ProgrammingSolutionValidator.validateQuestion(
            SolvedQuestion(
                number = "Q2",
                questionText = prompt,
                finalAnswer = "Circle class",
                questionType = "programming",
                blocksJson = JSONArray().put(JSONObject().apply {
                    put("type", "code")
                    put("language", "java")
                    put("code", missingDiameter)
                }).toString(),
            )
        )
        assertEquals(ProgrammingValidationStatus.INVALID, failRes.status)
        assertTrue(failRes.issues.any { "getDiameter" in it })
    }

    // 3. Programming question containing a Data Table (Employee records preserved & bound)
    @Test
    fun programmingQuestionWithDataTable_preservesRowsAndRejectsOmittedRowData() {
        val promptWithTable = """
            Write a Java program with an Employee class and main() that stores and prints the following table:
            | ID | Name | Department | Salary |
            | --- | --- | --- | --- |
            | 101 | Ahmed | Engineering | 8500 |
            | 102 | Mona | Design | 7200 |
            | 103 | Karim | QA | 6400 |
        """.trimIndent()

        val completeTableCode = """
            public class Employee {
                int id;
                String name;
                String department;
                double salary;

                public Employee(int id, String name, String department, double salary) {
                    this.id = id;
                    this.name = name;
                    this.department = department;
                    this.salary = salary;
                }

                public static void main(String[] args) {
                    Employee[] list = {
                        new Employee(101, "Ahmed", "Engineering", 8500),
                        new Employee(102, "Mona", "Design", 7200),
                        new Employee(103, "Karim", "QA", 6400)
                    };
                    for (Employee e : list) {
                        System.out.println(e.id + " " + e.name + " " + e.department + " " + e.salary);
                    }
                }
            }
        """.trimIndent()

        val blocksWithTableAndCode = JSONArray().apply {
            put(JSONObject().apply {
                put("type", "table")
                put("title", "Employee Records")
                put("headers", JSONArray(listOf("ID", "Name", "Department", "Salary")))
                put("rows", JSONArray().apply {
                    put(JSONObject().put("cells", JSONArray(listOf("101", "Ahmed", "Engineering", "8500"))))
                    put(JSONObject().put("cells", JSONArray(listOf("102", "Mona", "Design", "7200"))))
                    put(JSONObject().put("cells", JSONArray(listOf("103", "Karim", "QA", "6400"))))
                })
            })
            put(JSONObject().apply {
                put("type", "code")
                put("language", "java")
                put("code", completeTableCode)
            })
        }.toString()

        val validTableResult = ProgrammingSolutionValidator.validateQuestion(
            SolvedQuestion(
                number = "Q3",
                questionText = promptWithTable,
                finalAnswer = "Employee records preserved in table and bound in main().",
                steps = listOf("Extract employee table", "Bind all 3 rows into Employee objects"),
                questionType = "programming",
                blocksJson = blocksWithTableAndCode,
            )
        )
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, validTableResult.status)
        assertEquals(1, validTableResult.tableBlocksFound)
        assertEquals(3, validTableResult.requirements.sourceDataTable?.rows?.size)

        // Omitting row 3 ("103", "Karim", "QA", "6400") from code must fail validation
        val incompleteTableCode = completeTableCode.replace(
            """new Employee(103, "Karim", "QA", 6400)""",
            ""
        ).replace(",\n                        \n", "\n")

        val omittedRowBlocks = JSONArray().put(JSONObject().apply {
            put("type", "code")
            put("language", "java")
            put("code", incompleteTableCode)
        }).toString()

        val invalidTableResult = ProgrammingSolutionValidator.validateQuestion(
            SolvedQuestion(
                number = "Q3",
                questionText = promptWithTable,
                finalAnswer = "Employee program",
                questionType = "programming",
                blocksJson = omittedRowBlocks,
            )
        )
        assertEquals(ProgrammingValidationStatus.INVALID, invalidTableResult.status)
        assertTrue(invalidTableResult.issues.any { "Table row 3" in it && "Karim" in it })
    }

    // 4. Bug detection & fix (DEBUG_FIX) AND Output trace (OUTPUT_TRACE)
    @Test
    fun debugFixAndOutputTrace_distinguishedAccurately() {
        val debugQuestion = SolvedQuestion(
            number = "Q4a",
            questionText = "Find and fix the bug in this Java loop so it prints 1 to 5.",
            finalAnswer = "Change `i <= 5;` assignment/condition bug (`i < 5` -> `i <= 5`).",
            steps = listOf("Loop stopped at 4 because condition was i < 5", "Change condition to i <= 5"),
            questionType = "programming",
            blocksJson = JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "paragraph")
                    put("text", "The original condition `i < 5` skips 5. Updating it to `i <= 5` fixes the off-by-one bug.")
                })
                put(JSONObject().apply {
                    put("type", "code")
                    put("language", "java")
                    put("code", "public class Main {\n    public static void main(String[] args) {\n        for (int i = 1; i <= 5; i++) {\n            System.out.println(i);\n        }\n    }\n}")
                })
            }.toString(),
        )
        val debugResult = ProgrammingSolutionValidator.validateQuestion(debugQuestion)
        assertEquals(ProgrammingTaskKind.DEBUG_FIX, debugResult.taskKind)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, debugResult.status)

        // Debug question with prose ONLY (no corrected code) must be INVALID
        val proseOnlyDebug = ProgrammingSolutionValidator.validateQuestion(
            debugQuestion.copy(blocksJson = "")
        )
        assertEquals(ProgrammingValidationStatus.INVALID, proseOnlyDebug.status)

        // Output trace does NOT require generating a new full class implementation
        val traceQuestion = SolvedQuestion(
            number = "Q4b",
            questionText = "What will be the output of:\nint x = 3;\nSystem.out.println(++x * 2);",
            finalAnswer = "8",
            steps = listOf("Pre-increment updates x from 3 to 4", "4 * 2 = 8"),
            questionType = "programming",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "callout")
                put("variant", "key_result")
                put("title", "Expected Output")
                put("text", "8")
            }).toString(),
        )
        val traceResult = ProgrammingSolutionValidator.validateQuestion(traceQuestion)
        assertEquals(ProgrammingTaskKind.OUTPUT_TRACE, traceResult.taskKind)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, traceResult.status)
    }

    // 5. Theoretical programming question never forces unwanted full code
    @Test
    fun theoreticalProgrammingQuestion_passesWithoutForcingCodeBlock() {
        val theoryQuestion = SolvedQuestion(
            number = "Q5",
            questionText = "Explain the difference between Encapsulation and Polymorphism in OOP.",
            finalAnswer = "Encapsulation bundles data with access control; polymorphism allows one interface to represent multiple forms.",
            steps = listOf(
                "Encapsulation hides internal state using private fields and public methods.",
                "Polymorphism enables method overloading and dynamic method overriding.",
            ),
            questionType = "programming",
            blocksJson = JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "list")
                    put("ordered", true)
                    put("items", JSONArray(listOf(
                        "Encapsulation: protects data integrity.",
                        "Polymorphism: supports dynamic dispatch across subclasses.",
                    )))
                })
            }.toString(),
        )

        val res = ProgrammingSolutionValidator.validateQuestion(theoryQuestion)
        assertEquals(ProgrammingTaskKind.THEORY_EXPLANATION, res.taskKind)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, res.status)
        assertEquals(0, res.codeBlocksFound)
    }

    // 6. Unclear / unreadable values: reject silent guessing / false claims; accept explicit reporting
    @Test
    fun unreadableValuesInTable_rejectsSilentGuessAndAcceptsHonestPlaceholder() {
        val promptWithUnreadable = """
            Write a Java Employee program with main() using this table:
            | ID | Name | Salary |
            | --- | --- | --- |
            | 201 | Layla | [UNREADABLE] |
        """.trimIndent()

        val guessedWithoutReporting = SolvedQuestion(
            number = "Q6",
            questionText = promptWithUnreadable,
            finalAnswer = "All values were read successfully and mapped to Employee.",
            confidenceNote = "",
            questionType = "programming",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "java")
                put("code", """
                    public class Employee {
                        public Employee(int id, String name, double salary) {}
                        public static void main(String[] args) {
                            Employee e = new Employee(201, "Layla", 5400.0);
                            System.out.println(e);
                        }
                    }
                """.trimIndent())
            }).toString(),
        )

        val silentGuessResult = ProgrammingSolutionValidator.validateQuestion(guessedWithoutReporting)
        assertEquals(ProgrammingValidationStatus.INVALID, silentGuessResult.status)

        val honestPlaceholderResult = ProgrammingSolutionValidator.validateQuestion(
            guessedWithoutReporting.copy(
                finalAnswer = "Employee created for row 201 (Layla); salary cell was [UNREADABLE], placeholder 0.0 used.",
                confidenceNote = "Row 201 salary cell was [UNREADABLE] in the source table; placeholder 0.0 used.",
            )
        )
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, honestPlaceholderResult.status)
    }

    // 7. Reject prose-only response & trigger bounded PRIMARY_PROGRAMMING_CORRECTION in GeminiPaperSolver
    @Test
    fun solver_rejectsProseOnlyCodeResponse_triggersBoundedProgrammingCorrectionRetry() = runTest {
        val attempts = mutableListOf<SolverAttemptMode>()
        val proseOnlyInitialJson = """
            {
              "summaryTitle": "Circle OOP",
              "subject": "Programming",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Write a Java Circle class with a constructor, getArea(), getDiameter(), and main().",
                  "finalAnswer": "You can create a Circle class that stores radius and returns area and diameter.",
                  "steps": ["Create a class named Circle", "Define radius field", "Compute area using pi*r^2"],
                  "confidenceNote": "",
                  "questionType": "programming",
                  "programmingVerification": {
                    "taskKind": "code_implementation",
                    "targetLanguage": "java",
                    "requiredClasses": ["Circle"],
                    "requiredMethods": ["getArea", "getDiameter"],
                    "requiredConstructorCount": 1,
                    "requiresMainMethod": true
                  },
                  "blocks": [
                    {
                      "type": "paragraph",
                      "text": "To solve this problem, define a Circle class and write formulas for area and diameter."
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val correctedFullCodeJson = """
            {
              "summaryTitle": "Circle OOP",
              "subject": "Programming",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Write a Java Circle class with a constructor, getArea(), getDiameter(), and main().",
                  "finalAnswer": "Complete Circle class implemented with constructor, getArea(), getDiameter(), and main().",
                  "steps": ["Define Circle with radius", "Add constructor", "Implement getArea() and getDiameter()"],
                  "confidenceNote": "",
                  "questionType": "programming",
                  "programmingVerification": {
                    "taskKind": "code_implementation",
                    "targetLanguage": "java",
                    "requiredClasses": ["Circle"],
                    "requiredMethods": ["getArea", "getDiameter"],
                    "requiredConstructorCount": 1,
                    "requiresMainMethod": true
                  },
                  "blocks": [
                    {
                      "type": "code",
                      "language": "java",
                      "title": "Circle.java",
                      "code": "public class Circle {\n    private double radius;\n    public Circle(double radius) { this.radius = radius; }\n    public double getArea() { return Math.PI * radius * radius; }\n    public double getDiameter() { return 2 * radius; }\n    public static void main(String[] args) {\n        Circle c = new Circle(3.0);\n        System.out.println(c.getArea() + \" \" + c.getDiameter());\n    }\n}"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(
                    text = proseOnlyInitialJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                SolverAttemptMode.PRIMARY_PROGRAMMING_CORRECTION -> SolverStreamOutcome(
                    text = correctedFullCodeJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                else -> error("Unexpected mode: $mode")
            }
        }

        val outcome = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(outcome.isSuccess)
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_PROGRAMMING_CORRECTION),
            attempts,
        )
        val solvedQ = outcome.getOrThrow().questions.single()
        assertFalse(solvedQ.finalAnswer.startsWith("[Incomplete Code]"))
        assertTrue(solvedQ.confidenceNote.contains("not compiled or executed on device", ignoreCase = true))

        // Persistent failure after bounded single retry surfaces [Incomplete Code] + Callout warning
        val failedAttempts = mutableListOf<SolverAttemptMode>()
        val persistentFailureSolver = GeminiPaperSolver { mode, _, _ ->
            failedAttempts.add(mode)
            SolverStreamOutcome(
                text = proseOnlyInitialJson,
                finishReason = FinishReason.STOP,
                modelUsed = mode.modelName,
            )
        }
        val failedOutcome = persistentFailureSolver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(failedOutcome.isSuccess)
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_PROGRAMMING_CORRECTION),
            failedAttempts,
        )
        val flaggedQ = failedOutcome.getOrThrow().questions.single()
        assertTrue(flaggedQ.finalAnswer.startsWith("[Incomplete Code]"))
        val parsedFlagged = AdaptiveSolutionParser.parse(flaggedQ.blocksJson, flaggedQ.steps, flaggedQ.finalAnswer)
        assertTrue(parsedFlagged.blocks.first() is SolutionBlock.Callout)
    }

    // 8. Safe sandbox execution verification & honest compiler/runtime error surfacing
    @Test
    fun sandboxedExecution_surfacesCompileAndRuntimeErrorsWithoutFalseClaims() = runTest {
        val codeJson = """
            {
              "summaryTitle": "Circle Test",
              "subject": "Programming",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Write a Java Circle class with getArea and getDiameter and main().",
                  "finalAnswer": "Circle class",
                  "steps": ["Implement Circle"],
                  "confidenceNote": "",
                  "questionType": "programming",
                  "blocks": [
                    {
                      "type": "code",
                      "language": "java",
                      "code": "public class Circle {\n    double r;\n    public Circle(double r) { this.r = r; }\n    public double getArea() { return 3.14 * r * r; }\n    public double getDiameter() { return 2 * r; }\n    public static void main(String[] args) { System.out.println(new Circle(2).getArea()); }\n}"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val failingSandbox = object : CodeExecutionSandbox {
            override fun execute(language: ProgrammingLanguage, code: String): CodeExecutionResult =
                CodeExecutionResult(
                    status = ExecutionCheckStatus.COMPILE_ERROR,
                    message = "error: incompatible types: possible lossy conversion on line 4",
                    exitCode = 1,
                )
        }

        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver(codeExecutionSandbox = failingSandbox) { mode, _, _ ->
            attempts.add(mode)
            SolverStreamOutcome(
                text = codeJson,
                finishReason = FinishReason.STOP,
                modelUsed = mode.modelName,
            )
        }

        val result = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_PROGRAMMING_CORRECTION),
            attempts,
        )
        val q = result.questions.single()
        assertTrue(q.finalAnswer.startsWith("[Incomplete Code]"))
        assertTrue(q.confidenceNote.contains("incompatible types"))

        // Also check direct RUNTIME_ERROR detection
        val runtimeSandbox = object : CodeExecutionSandbox {
            override fun execute(language: ProgrammingLanguage, code: String): CodeExecutionResult =
                CodeExecutionResult(
                    status = ExecutionCheckStatus.RUNTIME_ERROR,
                    message = "NullPointerException at Employee.main:14",
                    exitCode = 1,
                )
        }
        val parsed = GeminiPaperSolver.parseAndValidateSolutionJson(
            rawJson = codeJson,
            modelUsed = "gemini-4-hydrogen",
            codeExecutionSandbox = runtimeSandbox,
        )
        assertEquals(ProgrammingValidationStatus.INVALID, parsed.programmingValidations.single().status)
        assertTrue(parsed.programmingValidations.single().summaryMessage.contains("NullPointerException"))
    }

    // 9. Multi-language support (Python, C++, Kotlin, extensible Registry) + zero math/physics interference
    @Test
    fun multiLanguageSupportAndExtensibility_andNonInterferenceWithMathPhysics() {
        // C++ Employee with 3 constructors, getters/setters, main
        val cppQuestion = SolvedQuestion(
            number = "Q_CPP",
            questionText = "Write a C++ Employee class with 3 constructors, getters and setters, and int main().",
            finalAnswer = "C++ Employee class",
            questionType = "programming",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "cpp")
                put("code", """
                    #include <iostream>
                    #include <string>
                    class Employee {
                        int id;
                        std::string name;
                    public:
                        Employee() : id(0), name("None") {}
                        Employee(int i) : id(i), name("None") {}
                        Employee(int i, std::string n) : id(i), name(n) {}
                        int getId() const { return id; }
                        void setId(int i) { id = i; }
                    };
                    int main() {
                        Employee e(1, "Ali");
                        std::cout << e.getId();
                        return 0;
                    }
                """.trimIndent())
            }).toString(),
        )
        val cppRes = ProgrammingSolutionValidator.validateQuestion(cppQuestion)
        assertEquals(ProgrammingLanguage.CPP, cppRes.detectedLanguage)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, cppRes.status)

        // Python Circle with __init__, get_area / get_diameter, and __main__
        val pythonQuestion = SolvedQuestion(
            number = "Q_PY",
            questionText = "Write a Python Circle class with a constructor, getArea, getDiameter, and a main function.",
            finalAnswer = "Python Circle class",
            questionType = "programming",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "python")
                put("code", """
                    import math

                    class Circle:
                        def __init__(self, radius):
                            self.radius = radius

                        def get_area(self):
                            return math.pi * self.radius ** 2

                        def get_diameter(self):
                            return 2 * self.radius

                    if __name__ == "__main__":
                        c = Circle(4)
                        print(c.get_area(), c.get_diameter())
                """.trimIndent())
            }).toString(),
        )
        val pyRes = ProgrammingSolutionValidator.validateQuestion(pythonQuestion)
        assertEquals(ProgrammingLanguage.PYTHON, pyRes.detectedLanguage)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, pyRes.status)

        // Language mismatch caught cleanly (Python code when Java requested)
        val mismatchRes = ProgrammingSolutionValidator.validateQuestion(
            pythonQuestion.copy(
                questionText = "Write a Java Circle class with a constructor, getArea, and getDiameter."
            )
        )
        assertEquals(ProgrammingValidationStatus.INVALID, mismatchRes.status)
        assertTrue(mismatchRes.issues.any { "Java" in it && "Python" in it })

        // Extensible custom language analyzer registration (e.g. SQL)
        ProgrammingAnalyzerRegistry.register(object : ProgrammingLanguageAnalyzer {
            override val language: ProgrammingLanguage = ProgrammingLanguage.SQL
            override fun inspect(code: String): CodeStructuralInspection =
                CodeStructuralInspection(
                    declaredMethods = setOf("selectQuery"),
                    syntaxBalanceIssues = emptyList(),
                )
        })
        assertEquals(
            ProgrammingLanguage.SQL,
            ProgrammingAnalyzerRegistry.analyzerFor(ProgrammingLanguage.SQL).language,
        )

        // Linear Programming & Physics must stay NOT_APPLICABLE (zero interference)
        val lpQuestion = SolvedQuestion(
            number = "LP1",
            questionText = "Maximize Z = 2x1 + 3x2 subject to -3x1 + x2 <= 1, x1 >= 0, x2 >= 0 using Simplex.",
            finalAnswer = "(3, 4), Z = 18",
            questionType = "mathematics",
        )
        assertEquals(
            ProgrammingValidationStatus.NOT_APPLICABLE,
            ProgrammingSolutionValidator.validateQuestion(lpQuestion).status,
        )

        val physicsQuestion = SolvedQuestion(
            number = "PHY1",
            questionText = "Calculate kinetic energy for m = 2 kg and v = 3 m/s.",
            finalAnswer = "9 J",
            questionType = "physics",
        )
        assertEquals(
            ProgrammingValidationStatus.NOT_APPLICABLE,
            ProgrammingSolutionValidator.validateQuestion(physicsQuestion).status,
        )
    }

    // --- P0 Regression Scenarios 1-9 ---

    @Test
    fun p0_scenario1_trueFalseWithProgrammingKeywords_neverTreatedAsProgrammingTask() {
        val tfWithKeywords = SolvedQuestion(
            number = "Q1A",
            questionText = "True or False: In Java, a compiler checks class output before execution.",
            finalAnswer = "False",
            steps = listOf("The statement is False because runtime behavior and logic output are not fully verified by compilation alone."),
            questionType = "general",
        )
        assertFalse(ProgrammingSolutionValidator.isProgrammingQuestion(tfWithKeywords))
        val result = ProgrammingSolutionValidator.validateQuestion(tfWithKeywords)
        assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, result.status)
        assertEquals(ProgrammingTaskKind.OTHER, result.taskKind)
        assertTrue(result.issues.isEmpty())
    }

    @Test
    fun p0_scenario2_multipleChoiceQuestion_receivesNoProgrammingValidationAnnotations() {
        val mcqQuestion = SolvedQuestion(
            number = "Q1B",
            questionText = "Choose the correct answer: Which Java tool translates source code into bytecode output for a class?\nA) compiler\nB) linker\nC) loader\nD) debugger",
            finalAnswer = "A",
            steps = listOf("Option A is correct because javac is the Java compiler."),
            questionType = "multiple_choice",
        )
        assertFalse(ProgrammingSolutionValidator.isProgrammingQuestion(mcqQuestion))
        val valResult = ProgrammingSolutionValidator.validateQuestion(mcqQuestion)
        assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, valResult.status)

        val rawJson = """
            {
              "summaryTitle": "MCQ Quiz",
              "subject": "Computer Science",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1B",
                  "questionText": "Multiple Choice: What is the output of a Java compiler for a class file?\nA) Bytecode\nB) HTML\nC) SQL",
                  "finalAnswer": "A",
                  "steps": ["A compiler emits JVM bytecode."],
                  "confidenceNote": "",
                  "questionType": "multiple_choice",
                  "programmingVerification": {
                    "taskKind": "code_implementation",
                    "targetLanguage": "java"
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = GeminiPaperSolver.parseAndValidateSolutionJson(rawJson, "gemini-4-hydrogen")
        assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, parsed.programmingValidations.single().status)
        val annotated = GeminiPaperSolver.applyValidationAnnotations(parsed)
        val finalQ = annotated.questions.single()
        assertFalse(finalQ.finalAnswer.contains("[Incomplete Code]"))
        assertFalse(finalQ.confidenceNote.contains("Code verification warning", ignoreCase = true))
    }

    @Test
    fun p0_scenario3_theoryAndGeneralQuestions_neverRequireCodeBlocks() {
        val theoryQuestion = SolvedQuestion(
            number = "Q2",
            questionText = "Compare RAM and ROM in computer architecture and explain why Java programs execute in RAM.",
            finalAnswer = "RAM is volatile read/write memory used during execution; ROM is non-volatile firmware storage.",
            steps = listOf("RAM holds runtime data and instructions.", "ROM stores permanent boot instructions."),
            questionType = "theory",
        )
        val generalQuestion = SolvedQuestion(
            number = "Q3",
            questionText = "What is the role of a compiler and linker in transforming a class file into executable output?",
            finalAnswer = "A compiler translates source code into object/bytecode and a linker resolves external symbols.",
            steps = listOf("Compilation checks syntax and generates object code.", "Linking resolves external references."),
            questionType = "general",
        )

        val theoryRes = ProgrammingSolutionValidator.validateQuestion(theoryQuestion)
        val generalRes = ProgrammingSolutionValidator.validateQuestion(generalQuestion)

        assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, theoryRes.status)
        assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, generalRes.status)
        assertTrue(theoryRes.issues.isEmpty())
        assertTrue(generalRes.issues.isEmpty())
    }

    @Test
    fun p0_scenario4_emptyOrUnknownQuestionTypeWithBooleanFinalAnswer_notClassifiedAsCodeImplementation() {
        val emptyTypeBoolean = SolvedQuestion(
            number = "Q4",
            questionText = "In Java, a compiler automatically fixes logical class output errors.",
            finalAnswer = "False",
            steps = listOf("Compilers catch syntax/type errors, not logical bugs."),
            questionType = "",
        )
        val unknownTypeBoolean = emptyTypeBoolean.copy(questionType = "unrecognized_custom_type")

        assertFalse(ProgrammingSolutionValidator.isProgrammingQuestion(emptyTypeBoolean))
        assertFalse(ProgrammingSolutionValidator.isProgrammingQuestion(unknownTypeBoolean))
        assertEquals(ProgrammingTaskKind.OTHER, ProgrammingSolutionValidator.classifyTask(emptyTypeBoolean))
        assertEquals(ProgrammingTaskKind.OTHER, ProgrammingSolutionValidator.classifyTask(unknownTypeBoolean))
        assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, ProgrammingSolutionValidator.validateQuestion(emptyTypeBoolean).status)
        assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, ProgrammingSolutionValidator.validateQuestion(unknownTypeBoolean).status)
    }

    @Test
    fun p0_scenario5_legacyProgrammingVerificationJson_cannotOverrideExplicitNonProgrammingType() {
        val legacyCodeMeta = JSONObject().apply {
            put("taskKind", "code_implementation")
            put("targetLanguage", "java")
            put("requiredClasses", JSONArray(listOf("Solution")))
            put("requiresMainMethod", true)
        }
        val explicitNonProgrammingQuestions = listOf(
            SolvedQuestion("Q5a", "A) First choice\nB) Second choice", "A", questionType = "multiple_choice"),
            SolvedQuestion("Q5b", "Explain compiler stages.", "Lexing, parsing, codegen.", questionType = "theory"),
            SolvedQuestion("Q5c", "Statement about Java class output.", "False", questionType = "true_false"),
            SolvedQuestion("Q5d", "Solve x + 2 = 5.", "x = 3", questionType = "mathematics"),
            SolvedQuestion("Q5e", "Explain TCP vs UDP.", "TCP is reliable.", questionType = "networking"),
        )

        explicitNonProgrammingQuestions.forEach { q ->
            assertFalse("Must ignore legacy programmingVerificationJson for ${q.questionType}", ProgrammingSolutionValidator.isProgrammingQuestion(q, legacyCodeMeta))
            assertEquals(ProgrammingTaskKind.OTHER, ProgrammingSolutionValidator.classifyTask(q, legacyCodeMeta))
            assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, ProgrammingSolutionValidator.validateQuestion(q, legacyCodeMeta).status)
        }
    }

    @Test
    fun p0_scenario6_genuineCppJavaPythonImplementations_stillDetectedAndValidated() {
        val cppImpl = SolvedQuestion(
            number = "Q6_CPP",
            questionText = "Write a C++ class Counter with increment() and int main().",
            finalAnswer = "Counter implemented.",
            questionType = "general",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "cpp")
                put("code", "class Counter { int c = 0; public: void increment() { c++; } }; int main() { Counter x; x.increment(); return 0; }")
            }).toString(),
        )
        val javaImpl = SolvedQuestion(
            number = "Q6_JAVA",
            questionText = "Write a Java class Greeter with a main method.",
            finalAnswer = "Greeter implemented.",
            questionType = "",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "java")
                put("code", """public class Greeter { public static void main(String[] args) { System.out.println("Hi"); } }""")
            }).toString(),
        )
        val pyImpl = SolvedQuestion(
            number = "Q6_PY",
            questionText = "Write a Python function square(n) that prints n*n.",
            finalAnswer = "square implemented.",
            questionType = "",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "python")
                put("code", "def square(n):\n    print(n * n)\nsquare(3)")
            }).toString(),
        )

        val cppRes = ProgrammingSolutionValidator.validateQuestion(cppImpl)
        val javaRes = ProgrammingSolutionValidator.validateQuestion(javaImpl)
        val pyRes = ProgrammingSolutionValidator.validateQuestion(pyImpl)

        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, cppRes.status)
        assertEquals(ProgrammingLanguage.CPP, cppRes.detectedLanguage)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, javaRes.status)
        assertEquals(ProgrammingLanguage.JAVA, javaRes.detectedLanguage)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, pyRes.status)
        assertEquals(ProgrammingLanguage.PYTHON, pyRes.detectedLanguage)
    }

    @Test
    fun p0_scenario7_genuineImplementationAndDebuggingTasks_stillReceiveProgrammingValidation() {
        val proseOnlyImpl = SolvedQuestion(
            number = "Q7a",
            questionText = "Write a complete Java class Student with a constructor and main method.",
            finalAnswer = "Create a class Student with fields and main.",
            steps = listOf("You can write a Student class in Java."),
            questionType = "",
        )
        val implRes = ProgrammingSolutionValidator.validateQuestion(proseOnlyImpl)
        assertEquals(ProgrammingTaskKind.CODE_IMPLEMENTATION, implRes.taskKind)
        assertEquals(ProgrammingValidationStatus.INVALID, implRes.status)

        val proseOnlyDebug = SolvedQuestion(
            number = "Q7b",
            questionText = "Find and fix the bug in this C++ loop so it prints 1 to 10.",
            finalAnswer = "Change i < 10 to i <= 10.",
            steps = listOf("The loop terminates early."),
            questionType = "",
        )
        val debugRes = ProgrammingSolutionValidator.validateQuestion(proseOnlyDebug)
        assertEquals(ProgrammingTaskKind.DEBUG_FIX, debugRes.taskKind)
        assertEquals(ProgrammingValidationStatus.INVALID, debugRes.status)
    }

    @Test
    fun p0_scenario8_programmingVerifierAdapter_neverActivatesForNonProgrammingEvenWhenUnderstandingSuggestsProgramming() {
        val adapter = ProgrammingVerifierAdapter()
        val legacyProgJson = JSONObject("""{"taskKind":"code_implementation","targetLanguage":"java"}""")

        val nonProgCases = listOf(
            SolvedQuestion(
                number = "Q1A",
                questionText = "True or False: In Java, a compiler checks class output.",
                finalAnswer = "False",
                questionType = "general",
            ),
            SolvedQuestion(
                number = "Q1B",
                questionText = "Choose the correct answer: What produces class output?\nA) Java compiler\nB) OS scheduler",
                finalAnswer = "A",
                questionType = "multiple_choice",
            ),
            SolvedQuestion(
                number = "Q2",
                questionText = "Compare RAM and ROM.",
                finalAnswer = "RAM is volatile; ROM is non-volatile.",
                questionType = "theory",
            ),
            SolvedQuestion(
                number = "Q3",
                questionText = "A compiler translates class definitions before output.",
                finalAnswer = "False",
                questionType = "",
            ),
        )

        nonProgCases.forEach { sq ->
            val input = ProblemInput(
                questionNumber = sq.number,
                problemText = sq.questionText,
                questionTypeHint = sq.questionType,
                sourceQuestion = sq,
            )
            val forcedProgUnderstanding = ProblemUnderstanding(
                originalStatement = sq.questionText,
                questionNumber = sq.number,
                primaryDomain = AcademicDomain.JAVA,
                secondaryDomains = listOf(AcademicDomain.CPP, AcademicDomain.PYTHON),
                taskIntent = TaskIntent.PROGRAMMING_IMPLEMENTATION,
                expectedAnswerFormat = ExpectedAnswerFormat.SOURCE_CODE,
                requiredVerificationLevel = VerificationLevel.PROGRAMMING_STRUCTURAL_AND_TRACE_CHECK,
                sourceQuestion = sq,
                programmingVerificationRawJson = legacyProgJson.toString(),
            )
            val ctx = VerificationContext(
                problemInput = input,
                understanding = forcedProgUnderstanding,
                solution = CandidateSolution(
                    questionText = sq.questionText,
                    steps = sq.steps,
                    finalAnswer = sq.finalAnswer,
                    sourceQuestion = sq,
                ),
                programmingVerificationJson = legacyProgJson,
            )

            assertFalse("Adapter must NOT activate for ${sq.number}", adapter.isApplicable(ctx))
            assertEquals(ConsolidatedVerificationStatus.NOT_APPLICABLE, adapter.verify(ctx).status)

            // Also verify through real ProblemUnderstandingEngine + VerificationCoordinator
            val realCtx = VerificationCoordinator().buildContext(
                problemInput = input,
                solution = CandidateSolution(
                    questionText = sq.questionText,
                    steps = sq.steps,
                    finalAnswer = sq.finalAnswer,
                    sourceQuestion = sq,
                ),
                programmingVerificationJson = legacyProgJson,
            )
            assertFalse("Adapter must NOT activate via coordinator context for ${sq.number}", adapter.isApplicable(realCtx))
        }
    }

    @Test
    fun p0_scenario9_applyValidationAnnotations_neverAddsIncompleteCodeToNonProgrammingAnswers() {
        val nonProgrammingQuestions = listOf(
            SolvedQuestion("Q1A", "True or False: Java compiler verifies class output.", "1. True, 2. False", questionType = "general"),
            SolvedQuestion("Q1B", "Which option outputs class files?\nA) javac\nB) grep", "A", questionType = "multiple_choice"),
            SolvedQuestion("Q2", "Compare RAM and ROM.", "RAM is volatile while ROM is non-volatile.", questionType = "theory"),
            SolvedQuestion("Q4", "Compiler checks output at runtime.", "False", questionType = ""),
        )
        val craftedOutcome = ParsedAndValidatedSolution(
            result = PaperSolutionResult(
                title = "Mixed Exam",
                subject = "Computer Science",
                detectedLanguage = PreferredLanguage.ENGLISH,
                questions = nonProgrammingQuestions,
                modelUsed = "gemini-4-hydrogen",
            ),
            validations = nonProgrammingQuestions.map {
                com.example.ai.MathValidationResult(
                    status = com.example.ai.MathValidationStatus.NOT_APPLICABLE,
                    kind = com.example.ai.LpProblemKind.OTHER,
                )
            },
            programmingValidations = nonProgrammingQuestions.map {
                ProgrammingValidationResult(
                    status = ProgrammingValidationStatus.INVALID,
                    taskKind = ProgrammingTaskKind.CODE_IMPLEMENTATION,
                    issues = listOf("Question asks for complete runnable code, but the response gave prose description without a source code block."),
                    summaryMessage = "Question asks for complete runnable code, but the response gave prose description without a source code block.",
                )
            },
            visualValidations = nonProgrammingQuestions.map {
                com.example.ai.VisualUnderstandingResult(
                    status = com.example.ai.VisualValidationStatus.VERIFIED,
                    overallUncertainty = com.example.ai.VisualUncertaintyLevel.CLEAR,
                )
            },
        )

        val annotated = GeminiPaperSolver.applyValidationAnnotations(craftedOutcome)
        annotated.questions.forEach { q ->
            assertFalse("Non-programming ${q.number} must not contain [Incomplete Code]", q.finalAnswer.contains("[Incomplete Code]"))
            assertFalse("Non-programming ${q.number} must not contain Code verification warning", q.confidenceNote.contains("Code verification warning", ignoreCase = true))
        }
    }

    // --- P0 Hardening Regression Tests (1-10) ---

    private fun dummyAnalysisFor(u: ProblemUnderstanding): ProblemAnalysis = ProblemAnalysis(
        whatToSolve = u.originalStatement,
        availableInformationSummary = "Unit test analysis",
        missingInformation = emptyList(),
        applicableRelationships = emptyList(),
        canSolveDirectly = true,
        needsDecomposition = false,
        complexity = ProblemComplexity.DIRECT,
        applicableMethods = emptyList(),
        failureRisks = emptyList(),
        verificationStrategySummary = "Unit test strategy",
    )

    @Test
    fun p0Hardening_01_theoryQuestionWithExampleCodeBlock_neverRequiresCompleteImplementation() {
        val exampleSnippet = "class Animal { void speak() {} }\nclass Dog extends Animal { void speak() { System.out.println(\"Woof\"); } }"
        val blocksJson = JSONArray().put(JSONObject().apply {
            put("type", "code")
            put("language", "java")
            put("title", "Illustrative Example")
            put("code", exampleSnippet)
        }).toString()

        val theoryEn = SolvedQuestion(
            number = "H1_EN",
            questionText = "Explain inheritance in OOP and illustrate how method overriding works.",
            finalAnswer = "Inheritance allows a subclass to reuse and override behavior from a superclass.",
            steps = listOf("Define base class Animal.", "Subclass Dog overrides speak() as an illustrative example."),
            questionType = "theory",
            blocksJson = blocksJson,
        )
        val theoryAr = SolvedQuestion(
            number = "H1_AR",
            questionText = "اشرح مفهوم الوراثة (Inheritance) في جافا مع مثال توضيحي.",
            finalAnswer = "الوراثة تسمح للفئة الفرعية بإعادة استخدام وتعديل دوال الفئة الأب.",
            steps = listOf("الفئة Dog ترث من الفئة Animal في المثال التوضيحي."),
            questionType = "general",
            blocksJson = blocksJson,
        )

        listOf(theoryEn, theoryAr).forEach { q ->
            assertFalse(ProgrammingSolutionValidator.isProgrammingQuestion(q))
            assertFalse(ProgrammingSolutionValidator.shouldAnnotateAsProgramming(q))
            val valRes = ProgrammingSolutionValidator.validateQuestion(q)
            assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, valRes.status)
            assertTrue(valRes.issues.isEmpty())

            val input = ProblemInput(
                questionNumber = q.number,
                problemText = q.questionText,
                questionTypeHint = q.questionType,
                codeSnippets = listOf(exampleSnippet),
                sourceQuestion = q,
            )
            val understanding = ProblemUnderstandingEngine().understand(input)
            assertEquals(TaskIntent.CONCEPTUAL_EXPLANATION, understanding.taskIntent)
            assertNull(ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding)))

            val adapterCtx = VerificationCoordinator().buildContext(
                problemInput = input,
                solution = CandidateSolution(q.questionText, q.steps, q.finalAnswer, codeSnippets = listOf(exampleSnippet), sourceQuestion = q),
            )
            assertFalse(ProgrammingVerifierAdapter().isApplicable(adapterCtx))
        }
    }

    @Test
    fun p0Hardening_02_generalQuestionWithExplanatoryCodeBlock_neverReceivesIncompleteCode() {
        val rawJson = """
            {
              "summaryTitle": "Memory Management Overview",
              "subject": "Computer Systems",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q_GEN",
                  "questionText": "Overview of pointer allocation in heap memory using the supporting snippet below.",
                  "finalAnswer": "Heap allocations persist beyond the current stack frame until explicitly freed.",
                  "steps": ["Heap allocation returns a pointer to dynamic memory.", "See the illustrative C++ snippet."],
                  "confidenceNote": "",
                  "questionType": "general",
                  "programmingVerification": {
                    "taskKind": "code_implementation",
                    "targetLanguage": "cpp",
                    "requiresMainMethod": true
                  },
                  "blocks": [
                    {
                      "type": "paragraph",
                      "text": "Dynamic memory stays allocated on the heap until deleted."
                    },
                    {
                      "type": "code",
                      "language": "cpp",
                      "title": "Supporting Snippet",
                      "code": "int* p = new int(42);\n// ... illustrative snippet without main()"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = GeminiPaperSolver.parseAndValidateSolutionJson(rawJson, "gemini-4-hydrogen")
        assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, parsed.programmingValidations.single().status)
        val annotated = GeminiPaperSolver.applyValidationAnnotations(parsed)
        val q = annotated.questions.single()
        assertFalse(q.finalAnswer.contains("[Incomplete Code]"))
        assertFalse(q.confidenceNote.contains("Code verification warning", ignoreCase = true))

        val input = ProblemInput(
            questionNumber = q.number,
            problemText = q.questionText,
            questionTypeHint = q.questionType,
            sourceQuestion = parsed.result.questions.single(),
        )
        val understanding = ProblemUnderstandingEngine().understand(input)
        assertEquals(TaskIntent.CONCEPTUAL_EXPLANATION, understanding.taskIntent)
        assertNull(ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding)))
        val ctx = VerificationCoordinator().buildContext(
            problemInput = input,
            solution = CandidateSolution(q.questionText, q.steps, q.finalAnswer, sourceQuestion = parsed.result.questions.single()),
            programmingVerificationJson = JSONObject("""{"taskKind":"code_implementation","targetLanguage":"cpp"}"""),
        )
        assertFalse(ProgrammingVerifierAdapter().isApplicable(ctx))
    }

    @Test
    fun p0Hardening_03_genuineCppImplementationRequest_triggersProgrammingValidation() {
        val completeCpp = """
            #include <iostream>
            class Box {
                int side;
            public:
                Box(int s) : side(s) {}
                int getArea() const { return side * side; }
            };
            int main() {
                Box b(4);
                std::cout << b.getArea();
                return 0;
            }
        """.trimIndent()
        val cppQuestion = SolvedQuestion(
            number = "H3",
            questionText = "Write a complete C++ class Box with a constructor, getArea(), and main().",
            finalAnswer = "Complete C++ Box class.",
            questionType = "general",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "cpp")
                put("code", completeCpp)
            }).toString(),
        )
        val validRes = ProgrammingSolutionValidator.validateQuestion(cppQuestion)
        assertEquals(ProgrammingTaskKind.CODE_IMPLEMENTATION, validRes.taskKind)
        assertEquals(ProgrammingLanguage.CPP, validRes.detectedLanguage)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, validRes.status)

        val incompleteRes = ProgrammingSolutionValidator.validateQuestion(cppQuestion.copy(blocksJson = ""))
        assertEquals(ProgrammingValidationStatus.INVALID, incompleteRes.status)

        val input = ProblemInput(
            questionNumber = cppQuestion.number,
            problemText = cppQuestion.questionText,
            questionTypeHint = cppQuestion.questionType,
            codeSnippets = listOf(completeCpp),
            sourceQuestion = cppQuestion,
        )
        val understanding = ProblemUnderstandingEngine().understand(input)
        assertEquals(TaskIntent.PROGRAMMING_IMPLEMENTATION, understanding.taskIntent)
        val capEval = ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding))
        assertEquals(CapabilityIds.PROGRAMMING_ANALYSIS, capEval?.capabilityId)
        val ctx = VerificationCoordinator().buildContext(
            problemInput = input,
            solution = CandidateSolution(cppQuestion.questionText, emptyList(), cppQuestion.finalAnswer, codeSnippets = listOf(completeCpp), sourceQuestion = cppQuestion),
        )
        assertTrue(ProgrammingVerifierAdapter().isApplicable(ctx))

        // Complete missing code cue (English + Arabic) also triggers programming validation
        val completeMissingEn = cppQuestion.copy(
            questionText = "Complete the missing C++ code for Box with getArea() and main().",
        )
        val completeMissingAr = cppQuestion.copy(
            questionText = "أكمل الكود التالي بلغة C++ لإكمال دالة main().",
        )
        assertEquals(ProgrammingTaskKind.CODE_IMPLEMENTATION, ProgrammingSolutionValidator.validateQuestion(completeMissingEn).taskKind)
        assertEquals(ProgrammingTaskKind.CODE_IMPLEMENTATION, ProgrammingSolutionValidator.validateQuestion(completeMissingAr).taskKind)
    }

    @Test
    fun p0Hardening_04_genuineJavaImplementationRequest_triggersProgrammingValidation() {
        val javaCode = """
            public class Calculator {
                public int add(int a, int b) { return a + b; }
                public static void main(String[] args) {
                    System.out.println(new Calculator().add(2, 3));
                }
            }
        """.trimIndent()
        val javaQuestion = SolvedQuestion(
            number = "H4",
            questionText = "Implement a Java class Calculator with a main method.",
            finalAnswer = "Calculator implemented in Java.",
            questionType = "",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "java")
                put("code", javaCode)
            }).toString(),
        )
        val res = ProgrammingSolutionValidator.validateQuestion(javaQuestion)
        assertEquals(ProgrammingTaskKind.CODE_IMPLEMENTATION, res.taskKind)
        assertEquals(ProgrammingLanguage.JAVA, res.detectedLanguage)
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, res.status)

        val input = ProblemInput(questionNumber = "H4", problemText = javaQuestion.questionText, codeSnippets = listOf(javaCode), sourceQuestion = javaQuestion)
        val understanding = ProblemUnderstandingEngine().understand(input)
        assertEquals(TaskIntent.PROGRAMMING_IMPLEMENTATION, understanding.taskIntent)
        assertTrue(ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding)) != null)
        val ctx = VerificationCoordinator().buildContext(
            problemInput = input,
            solution = CandidateSolution(javaQuestion.questionText, emptyList(), javaQuestion.finalAnswer, codeSnippets = listOf(javaCode), sourceQuestion = javaQuestion),
        )
        assertTrue(ProgrammingVerifierAdapter().isApplicable(ctx))
    }

    @Test
    fun p0Hardening_05_genuinePythonImplementationRequest_triggersProgrammingValidation() {
        val pyCode = """
            def factorial(n):
                return 1 if n <= 1 else n * factorial(n - 1)
            print(factorial(5))
        """.trimIndent()
        val pyEn = SolvedQuestion(
            number = "H5_EN",
            questionText = "Write a Python function factorial(n) that computes n factorial.",
            finalAnswer = "Python factorial function implemented.",
            questionType = "",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "python")
                put("code", pyCode)
            }).toString(),
        )
        val pyAr = pyEn.copy(
            number = "H5_AR",
            questionText = "اكتب دالة بايثون factorial لحساب مضروب العدد.",
        )

        listOf(pyEn, pyAr).forEach { q ->
            val res = ProgrammingSolutionValidator.validateQuestion(q)
            assertEquals(ProgrammingTaskKind.CODE_IMPLEMENTATION, res.taskKind)
            assertEquals(ProgrammingLanguage.PYTHON, res.detectedLanguage)
            assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, res.status)

            val input = ProblemInput(questionNumber = q.number, problemText = q.questionText, codeSnippets = listOf(pyCode), sourceQuestion = q)
            val understanding = ProblemUnderstandingEngine().understand(input)
            assertEquals(TaskIntent.PROGRAMMING_IMPLEMENTATION, understanding.taskIntent)
            assertTrue(ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding)) != null)
            val ctx = VerificationCoordinator().buildContext(
                problemInput = input,
                solution = CandidateSolution(q.questionText, emptyList(), q.finalAnswer, codeSnippets = listOf(pyCode), sourceQuestion = q),
            )
            assertTrue(ProgrammingVerifierAdapter().isApplicable(ctx))
        }
    }

    @Test
    fun p0Hardening_06_debuggingRequestWithBrokenCode_triggersDebuggingValidation() {
        val fixedCpp = """
            #include <iostream>
            int main() {
                int x = 10;
                std::cout << x;
                return 0;
            }
        """.trimIndent()
        val debugEn = SolvedQuestion(
            number = "H6_EN",
            questionText = "Fix the broken C++ code below so it compiles without missing semicolon:\nint main() { int x = 10 std::cout << x; }",
            finalAnswer = "Add missing semicolon after `int x = 10;`.",
            questionType = "",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "cpp")
                put("code", fixedCpp)
            }).toString(),
        )
        val debugAr = debugEn.copy(
            number = "H6_AR",
            questionText = "اكتشف الخطأ وصحح الكود التالي بلغة C++:\nint main() { int x = 10 std::cout << x; }",
        )

        listOf(debugEn, debugAr).forEach { q ->
            val res = ProgrammingSolutionValidator.validateQuestion(q)
            assertEquals(ProgrammingTaskKind.DEBUG_FIX, res.taskKind)
            assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, res.status)

            val proseOnlyInvalid = ProgrammingSolutionValidator.validateQuestion(q.copy(blocksJson = ""))
            assertEquals(ProgrammingValidationStatus.INVALID, proseOnlyInvalid.status)

            val input = ProblemInput(questionNumber = q.number, problemText = q.questionText, codeSnippets = listOf(fixedCpp), sourceQuestion = q)
            val understanding = ProblemUnderstandingEngine().understand(input)
            assertEquals(TaskIntent.PROGRAMMING_DEBUGGING, understanding.taskIntent)
            assertTrue(ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding)) != null)
            val ctx = VerificationCoordinator().buildContext(
                problemInput = input,
                solution = CandidateSolution(q.questionText, emptyList(), q.finalAnswer, codeSnippets = listOf(fixedCpp), sourceQuestion = q),
            )
            assertTrue(ProgrammingVerifierAdapter().isApplicable(ctx))
        }
    }

    @Test
    fun p0Hardening_07_codeOutputTracingRequest_triggersOutputTracingValidation() {
        val traceSnippet = "int a = 2;\nfor (int i = 0; i < 3; i++) { a += i; }\nstd::cout << a;"
        val traceEn = SolvedQuestion(
            number = "H7_EN",
            questionText = "Trace the execution and predict the output of this C++ snippet:\n$traceSnippet",
            finalAnswer = "5",
            steps = listOf("i=0 -> a=2", "i=1 -> a=3", "i=2 -> a=5"),
            questionType = "",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "cpp")
                put("code", traceSnippet)
            }).toString(),
        )
        val traceAr = traceEn.copy(
            number = "H7_AR",
            questionText = "ما هو ناتج تنفيذ هذا الكود بلغة C++؟\n$traceSnippet",
        )

        listOf(traceEn, traceAr).forEach { q ->
            val res = ProgrammingSolutionValidator.validateQuestion(q)
            assertEquals(ProgrammingTaskKind.OUTPUT_TRACE, res.taskKind)
            assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, res.status)

            val input = ProblemInput(questionNumber = q.number, problemText = q.questionText, codeSnippets = listOf(traceSnippet), sourceQuestion = q)
            val understanding = ProblemUnderstandingEngine().understand(input)
            assertEquals(TaskIntent.OUTPUT_TRACING, understanding.taskIntent)
            assertTrue(ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding)) != null)
            val ctx = VerificationCoordinator().buildContext(
                problemInput = input,
                solution = CandidateSolution(q.questionText, q.steps, q.finalAnswer, codeSnippets = listOf(traceSnippet), sourceQuestion = q),
            )
            assertTrue(ProgrammingVerifierAdapter().isApplicable(ctx))
        }
    }

    @Test
    fun p0Hardening_08_trueFalseAndMcqWithProgrammingWords_remainNonProgramming() {
        val snippet = "public static void main(String[] args) {}"
        val tfWithProgWords = SolvedQuestion(
            number = "H8_TF",
            questionText = "True or False: In Java, you must write a class and main() function to execute a standalone program.",
            finalAnswer = "True",
            steps = listOf("Java standalone entry points reside inside a class."),
            questionType = "",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "java")
                put("code", snippet)
            }).toString(),
        )
        val mcqWithProgWords = SolvedQuestion(
            number = "H8_MCQ",
            questionText = "Choose the correct answer: Which keyword is used to implement an interface or write a class in Java?\nA) implements\nB) debug\nC) trace\nD) malloc",
            finalAnswer = "A",
            steps = listOf("Classes use `implements` to implement an interface."),
            questionType = "general",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "java")
                put("code", "class Demo implements Runnable { public void run() {} }")
            }).toString(),
        )

        listOf(tfWithProgWords, mcqWithProgWords).forEach { q ->
            assertFalse(ProgrammingSolutionValidator.isProgrammingQuestion(q))
            assertFalse(ProgrammingSolutionValidator.shouldAnnotateAsProgramming(q))
            assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, ProgrammingSolutionValidator.validateQuestion(q).status)

            val input = ProblemInput(questionNumber = q.number, problemText = q.questionText, questionTypeHint = q.questionType, sourceQuestion = q)
            val understanding = ProblemUnderstandingEngine().understand(input)
            assertEquals(TaskIntent.CONCEPTUAL_EXPLANATION, understanding.taskIntent)
            assertNull(ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding)))
            val ctx = VerificationCoordinator().buildContext(
                problemInput = input,
                solution = CandidateSolution(q.questionText, q.steps, q.finalAnswer, sourceQuestion = q),
            )
            assertFalse(ProgrammingVerifierAdapter().isApplicable(ctx))
        }
    }

    @Test
    fun p0Hardening_09_explicitNonProgrammingTypes_overrideContradictoryLegacyMetadata() {
        val rawJson = """
            {
              "summaryTitle": "Mixed Non-Programming Types",
              "subject": "Computer Science",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q_TF",
                  "questionText": "Mark True or False: RAM loses contents when power is off.",
                  "finalAnswer": "True",
                  "steps": ["RAM is volatile memory."],
                  "questionType": "true_false",
                  "programmingVerification": { "taskKind": "code_implementation", "targetLanguage": "cpp" },
                  "blocks": [{ "type": "code", "language": "cpp", "code": "// example note" }]
                },
                {
                  "questionNumber": "Q_MCQ",
                  "questionText": "Which Python keyword defines a function?\nA) def\nB) class\nC) void",
                  "finalAnswer": "A",
                  "steps": ["`def` defines functions in Python."],
                  "questionType": "multiple_choice",
                  "programmingVerification": { "taskKind": "debug_fix", "targetLanguage": "python" },
                  "blocks": [{ "type": "code", "language": "python", "code": "def f(): pass" }]
                },
                {
                  "questionNumber": "Q_THEORY",
                  "questionText": "Define stack vs queue with conceptual examples.",
                  "finalAnswer": "Stack is LIFO; queue is FIFO.",
                  "steps": ["Stack pushes and pops at the top."],
                  "questionType": "theory",
                  "programmingVerification": { "taskKind": "code_implementation", "targetLanguage": "java" },
                  "blocks": [{ "type": "code", "language": "java", "code": "Stack<Integer> s = new Stack<>();" }]
                }
              ]
            }
        """.trimIndent()

        val parsed = GeminiPaperSolver.parseAndValidateSolutionJson(rawJson, "gemini-4-hydrogen")
        parsed.programmingValidations.forEach { v ->
            assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, v.status)
            assertEquals(ProgrammingTaskKind.OTHER, v.taskKind)
        }
        val annotated = GeminiPaperSolver.applyValidationAnnotations(parsed)
        annotated.questions.forEach { q ->
            assertFalse(q.finalAnswer.contains("[Incomplete Code]"))
            assertFalse(q.confidenceNote.contains("Code verification warning", ignoreCase = true))
        }
    }

    @Test
    fun p0Hardening_10_unknownOrMissingQuestionTypesWithCodeBlock_handledConservativelyWithoutRequiringCode() {
        val supportingSnippet = "for (int i = 0; i < n; i++) {\n    sum += arr[i];\n}"
        val missingType = SolvedQuestion(
            number = "H10_EMPTY",
            questionText = "Time complexity background for a single traversal loop over an array.",
            finalAnswer = "O(n) linear time complexity.",
            steps = listOf("The supporting snippet visits each of the n elements once."),
            questionType = "",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "code")
                put("language", "cpp")
                put("code", supportingSnippet)
            }).toString(),
        )
        val unknownType = missingType.copy(number = "H10_UNKNOWN", questionType = "unrecognized_custom_type")
        val staleMeta = JSONObject("""{"taskKind":"code_implementation","targetLanguage":"cpp","requiresMainMethod":true}""")

        listOf(missingType, unknownType).forEach { q ->
            assertFalse(ProgrammingSolutionValidator.isProgrammingQuestion(q, staleMeta))
            assertFalse(ProgrammingSolutionValidator.shouldAnnotateAsProgramming(q))
            assertEquals(ProgrammingTaskKind.OTHER, ProgrammingSolutionValidator.classifyTask(q, staleMeta))
            val res = ProgrammingSolutionValidator.validateQuestion(q, staleMeta)
            assertEquals(ProgrammingValidationStatus.NOT_APPLICABLE, res.status)
            assertTrue(res.issues.isEmpty())

            val input = ProblemInput(
                questionNumber = q.number,
                problemText = q.questionText,
                questionTypeHint = q.questionType,
                codeSnippets = listOf(supportingSnippet),
                sourceQuestion = q,
            )
            val understanding = ProblemUnderstandingEngine().understand(input)
            assertEquals(TaskIntent.CONCEPTUAL_EXPLANATION, understanding.taskIntent)
            assertNull(ProgrammingAnalysisCapability().evaluateApplicability(understanding, dummyAnalysisFor(understanding)))
            val ctx = VerificationCoordinator().buildContext(
                problemInput = input,
                solution = CandidateSolution(q.questionText, q.steps, q.finalAnswer, codeSnippets = listOf(supportingSnippet), sourceQuestion = q),
                programmingVerificationJson = staleMeta,
            )
            assertFalse(ProgrammingVerifierAdapter().isApplicable(ctx))
        }
    }
}
