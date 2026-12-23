package com.example

import android.graphics.Bitmap
import com.example.ai.CodeExecutionResult
import com.example.ai.CodeExecutionSandbox
import com.example.ai.CodeStructuralInspection
import com.example.ai.ExecutionCheckStatus
import com.example.ai.GeminiPaperSolver
import com.example.ai.ProgrammingAnalyzerRegistry
import com.example.ai.ProgrammingLanguage
import com.example.ai.ProgrammingLanguageAnalyzer
import com.example.ai.ProgrammingSolutionValidator
import com.example.ai.ProgrammingTaskKind
import com.example.ai.ProgrammingValidationStatus
import com.example.ai.SolverAttemptMode
import com.example.ai.SolverStreamOutcome
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.SolutionBlock
import com.google.firebase.ai.type.FinishReason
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
}
