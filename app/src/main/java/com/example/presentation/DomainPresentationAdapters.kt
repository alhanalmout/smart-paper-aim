package com.example.presentation

import com.example.orchestrator.AcademicDomain
import com.example.ui.solution.CalloutVariant
import com.example.ui.solution.SolutionBlock
import java.util.Locale

/**
 * Shared keyword classification helpers reused by domain adapters so classification stays
 * transparent, deterministic, and completely free of hardcoded exercise answers.
 */
internal object BlockClassificationHints {

    fun blockHeaderText(block: SolutionBlock): String = when (block) {
        is SolutionBlock.Heading -> block.text
        is SolutionBlock.Paragraph -> block.text.take(120)
        is SolutionBlock.ListBlock -> "${block.title} ${block.items.take(2).joinToString(" ")}"
        is SolutionBlock.Formula -> block.label
        is SolutionBlock.Substitution -> "${block.title} ${block.law}"
        is SolutionBlock.Code -> "${block.title} ${block.language}"
        is SolutionBlock.Table -> "${block.title} ${block.headers.joinToString(" ")}"
        is SolutionBlock.Gantt -> block.title
        is SolutionBlock.Mcq -> block.question
        is SolutionBlock.Chart -> block.title
        is SolutionBlock.Callout -> "${block.title} ${block.text.take(100)}"
        is SolutionBlock.FallbackText -> "${block.title} ${block.originalType}"
    }.lowercase(Locale.ROOT)

    fun isGivenCue(text: String): Boolean =
        Regex("\\b(?:given|known|parameters?|inputs?|data|معطيات|المعطى|المعطيات)\\b").containsMatchIn(text)

    fun isObjectiveCue(text: String): Boolean =
        Regex("\\b(?:objective|required|find|determine|maximize|minimize|goal|المطلوب|دالة\\s+الهدف)\\b").containsMatchIn(text)

    fun isConstraintCue(text: String): Boolean =
        Regex("\\b(?:constraints?|subject\\s+to|non-?negativ|قيود|القيد|عدم\\s+السلبية)\\b").containsMatchIn(text)

    fun isDecisionVarCue(text: String): Boolean =
        Regex("\\b(?:decision\\s+variables?|variables?|متغيرات\\s+القرار)\\b").containsMatchIn(text)

    fun isFeasibleRegionCue(text: String): Boolean =
        Regex("\\b(?:feasible\\s+region|corner\\s+points?|vertices|vertex|المنطقة\\s+الممكنة)\\b").containsMatchIn(text)

    fun isUnitCue(text: String): Boolean =
        Regex("\\b(?:unit|units|normalize|conversion|convert|si\\s+unit|وحدات|تحويل)\\b").containsMatchIn(text)

    fun isComplexityCue(text: String): Boolean =
        Regex("\\b(?:complexity|big[-\\s]?o|time\\s+complexity|space\\s+complexity|o\\(|تعقيد)\\b").containsMatchIn(text)

    fun isTraceCue(text: String): Boolean =
        Regex("\\b(?:output|trace|dry\\s+run|execution|stdout|المخرج|تتبع)\\b").containsMatchIn(text)

    fun isInterpretationCue(text: String): Boolean =
        Regex("\\b(?:interpret(?:ation|ed|ing|s)?|meaning|conclusion|insight|تفسير|استنتاج)\\b").containsMatchIn(text)

    fun isAssumptionCue(text: String): Boolean =
        Regex("\\b(?:assumption|limit|limitation|note|افتراض|قيود\\s+النموذج)\\b").containsMatchIn(text)

    fun isMethodCue(text: String): Boolean =
        Regex("\\b(?:method|approach|algorithm|strategy|simplex|graphical|branch|methodolog|الطريقة|الخوارزمية)\\b").containsMatchIn(text)

    fun isTruthOrLogicCue(text: String): Boolean =
        Regex("\\b(?:truth\\s+table|boolean|k-?map|karnaugh|predicate|logic|جدول\\s+الحقيقة|منطق)\\b").containsMatchIn(text)

    fun isProtocolCue(text: String): Boolean =
        Regex("\\b(?:protocol|tcp|udp|ip|subnet|osi|routing|http|dns|بروتوكول|شبكة)\\b").containsMatchIn(text)

    fun isModelCue(text: String): Boolean =
        Regex("\\b(?:model|distribution|law|theorem|principle|concept|reaction|hypothesis|نموذج|قانون|مبدأ)\\b").containsMatchIn(text)

    fun defaultBlockRole(block: SolutionBlock): PresentationSectionRole {
        val hint = blockHeaderText(block)
        return when (block) {
            is SolutionBlock.Code -> PresentationSectionRole.COMPLETE_CODE
            is SolutionBlock.Table -> PresentationSectionRole.TABLES_AND_DATA
            is SolutionBlock.Chart -> PresentationSectionRole.VISUALS_AND_CHARTS
            is SolutionBlock.Gantt -> PresentationSectionRole.VISUALS_AND_CHARTS
            is SolutionBlock.Formula -> PresentationSectionRole.FORMULAS_AND_EQUATIONS
            is SolutionBlock.Substitution -> PresentationSectionRole.INTERMEDIATE_CALCULATIONS
            is SolutionBlock.Callout -> when (block.variant) {
                CalloutVariant.KEY_RESULT -> PresentationSectionRole.FINAL_RESULT
                CalloutVariant.WARNING -> PresentationSectionRole.ASSUMPTIONS_AND_LIMITATIONS
                else -> when {
                    isAssumptionCue(hint) -> PresentationSectionRole.ASSUMPTIONS_AND_LIMITATIONS
                    isInterpretationCue(hint) -> PresentationSectionRole.INTERPRETATION
                    else -> PresentationSectionRole.ADDITIONAL_CONTENT
                }
            }
            is SolutionBlock.ListBlock -> when {
                isGivenCue(hint) -> PresentationSectionRole.GIVEN_DATA
                isConstraintCue(hint) -> PresentationSectionRole.CONSTRAINTS
                isObjectiveCue(hint) -> PresentationSectionRole.OBJECTIVE_OR_REQUIRED
                isAssumptionCue(hint) -> PresentationSectionRole.ASSUMPTIONS_AND_LIMITATIONS
                else -> PresentationSectionRole.STEP_BY_STEP_DERIVATION
            }
            is SolutionBlock.Mcq -> PresentationSectionRole.FINAL_RESULT
            is SolutionBlock.Heading -> when {
                isGivenCue(hint) -> PresentationSectionRole.GIVEN_DATA
                isObjectiveCue(hint) -> PresentationSectionRole.OBJECTIVE_OR_REQUIRED
                isConstraintCue(hint) -> PresentationSectionRole.CONSTRAINTS
                isMethodCue(hint) -> PresentationSectionRole.METHODOLOGY_OR_APPROACH
                isComplexityCue(hint) -> PresentationSectionRole.COMPLEXITY_ANALYSIS
                isTraceCue(hint) -> PresentationSectionRole.OUTPUT_OR_TRACE
                isInterpretationCue(hint) -> PresentationSectionRole.INTERPRETATION
                else -> PresentationSectionRole.STEP_BY_STEP_DERIVATION
            }
            is SolutionBlock.Paragraph,
            is SolutionBlock.FallbackText,
            -> when {
                isGivenCue(hint) -> PresentationSectionRole.GIVEN_DATA
                isObjectiveCue(hint) -> PresentationSectionRole.OBJECTIVE_OR_REQUIRED
                isUnitCue(hint) -> PresentationSectionRole.UNIT_NORMALIZATION
                isComplexityCue(hint) -> PresentationSectionRole.COMPLEXITY_ANALYSIS
                isTraceCue(hint) -> PresentationSectionRole.OUTPUT_OR_TRACE
                isInterpretationCue(hint) -> PresentationSectionRole.INTERPRETATION
                isAssumptionCue(hint) -> PresentationSectionRole.ASSUMPTIONS_AND_LIMITATIONS
                else -> PresentationSectionRole.STEP_BY_STEP_DERIVATION
            }
        }
    }
}

/**
 * 1. Mathematics adaptive presentation adapter.
 */
class MathematicsPresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_mathematics"
    override val supportedDomains = setOf(AcademicDomain.MATHEMATICS)
    override val profile = PresentationProfile(
        profileId = "profile_mathematics",
        displayName = "Mathematics",
        domain = AcademicDomain.MATHEMATICS,
        style = PresentationStyle.STRUCTURED_DERIVATION,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.GIVEN_DATA, "Given Data", "المعطيات", 10),
            ProfileSectionSpec(PresentationSectionRole.OBJECTIVE_OR_REQUIRED, "Required Objective", "المطلوب", 20),
            ProfileSectionSpec(PresentationSectionRole.FORMULAS_AND_EQUATIONS, "Relevant Formulas", "القوانين والصيغ", 30),
            ProfileSectionSpec(PresentationSectionRole.STEP_BY_STEP_DERIVATION, "Step-by-Step Derivation", "الاشتقاق خطوة بخطوة", 40),
            ProfileSectionSpec(PresentationSectionRole.INTERMEDIATE_CALCULATIONS, "Intermediate Calculations", "الحسابات الوسيطة", 50),
            ProfileSectionSpec(PresentationSectionRole.TABLES_AND_DATA, "Data Tables", "الجداول", 60),
            ProfileSectionSpec(PresentationSectionRole.VISUALS_AND_CHARTS, "Visuals & Charts", "الرسوم والبيانات المرئية", 65),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Result", "النتيجة النهائية", 70),
            ProfileSectionSpec(PresentationSectionRole.VERIFICATION_NOTES, "Verification Notes", "ملاحظات التحقق", 80),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean =
        context.resolvePrimaryDomain() in supportedDomains

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole =
        BlockClassificationHints.defaultBlockRole(block)
}

/**
 * 2. Operations Research / LP / ILP adaptive presentation adapter.
 */
class OperationsResearchPresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_operations_research"
    override val supportedDomains = setOf(
        AcademicDomain.OPERATIONS_RESEARCH,
        AcademicDomain.LINEAR_PROGRAMMING,
        AcademicDomain.INTEGER_PROGRAMMING,
    )
    override val profile = PresentationProfile(
        profileId = "profile_operations_research",
        displayName = "Operations Research & Optimization",
        domain = AcademicDomain.OPERATIONS_RESEARCH,
        style = PresentationStyle.OPTIMIZATION_WORKBENCH,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.DECISION_VARIABLES, "Decision Variables", "متغيرات القرار", 10),
            ProfileSectionSpec(PresentationSectionRole.OBJECTIVE_OR_REQUIRED, "Objective Function", "دالة الهدف", 20),
            ProfileSectionSpec(PresentationSectionRole.CONSTRAINTS, "Constraints", "القيود", 30),
            ProfileSectionSpec(PresentationSectionRole.FEASIBLE_REGION, "Feasible Region", "المنطقة الممكنة", 40),
            ProfileSectionSpec(PresentationSectionRole.METHODOLOGY_OR_APPROACH, "Solution Methodology", "منهجية الحل", 50),
            ProfileSectionSpec(PresentationSectionRole.INTERMEDIATE_CALCULATIONS, "Calculations & Iterations", "الحسابات والتكرارات", 60),
            ProfileSectionSpec(PresentationSectionRole.TABLES_AND_DATA, "Tableaux & Data Tables", "الجداول", 65),
            ProfileSectionSpec(PresentationSectionRole.VISUALS_AND_CHARTS, "Charts & Schedules", "المخططات والرسوم", 70),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Result", "الحل النهائي", 80),
            ProfileSectionSpec(PresentationSectionRole.VERIFICATION_NOTES, "Optimality & Feasibility Verification", "التحقق من الأمثلية والإمكانية", 90),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean =
        context.resolvePrimaryDomain() in supportedDomains

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole {
        val hint = BlockClassificationHints.blockHeaderText(block)
        return when {
            BlockClassificationHints.isDecisionVarCue(hint) -> PresentationSectionRole.DECISION_VARIABLES
            BlockClassificationHints.isConstraintCue(hint) -> PresentationSectionRole.CONSTRAINTS
            BlockClassificationHints.isFeasibleRegionCue(hint) -> PresentationSectionRole.FEASIBLE_REGION
            BlockClassificationHints.isMethodCue(hint) -> PresentationSectionRole.METHODOLOGY_OR_APPROACH
            block is SolutionBlock.Formula -> PresentationSectionRole.OBJECTIVE_OR_REQUIRED
            else -> BlockClassificationHints.defaultBlockRole(block)
        }
    }
}

/**
 * 3. Physics and Electronics adaptive presentation adapter.
 */
class PhysicsElectronicsPresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_physics_electronics"
    override val supportedDomains = setOf(AcademicDomain.PHYSICS, AcademicDomain.ELECTRONICS)
    override val profile = PresentationProfile(
        profileId = "profile_physics_electronics",
        displayName = "Physics & Electronics",
        domain = AcademicDomain.PHYSICS,
        style = PresentationStyle.ENGINEERING_SPEC,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.GIVEN_DATA, "Given Values & Units", "القيم والوحدات المعطاة", 10),
            ProfileSectionSpec(PresentationSectionRole.OBJECTIVE_OR_REQUIRED, "Required Quantity", "الكمية المطلوبة", 20),
            ProfileSectionSpec(PresentationSectionRole.FORMULAS_AND_EQUATIONS, "Governing Equations", "المعادلات الحاكمة", 30),
            ProfileSectionSpec(PresentationSectionRole.UNIT_NORMALIZATION, "Unit Normalization", "توحيد الوحدات", 40),
            ProfileSectionSpec(PresentationSectionRole.INTERMEDIATE_CALCULATIONS, "Substitution & Calculations", "التعويض والحسابات", 50),
            ProfileSectionSpec(PresentationSectionRole.STEP_BY_STEP_DERIVATION, "Derivation Steps", "خطوات الحل", 55),
            ProfileSectionSpec(PresentationSectionRole.TABLES_AND_DATA, "Measured & Derived Tables", "الجداول", 60),
            ProfileSectionSpec(PresentationSectionRole.VISUALS_AND_CHARTS, "Charts & Diagrams", "الرسوم", 65),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Result with Units", "النتيجة النهائية بالوحدات", 70),
            ProfileSectionSpec(PresentationSectionRole.VERIFICATION_NOTES, "Physical Consistency Notes", "ملاحظات الاتساق الفيزيائي", 80),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean =
        context.resolvePrimaryDomain() in supportedDomains

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole {
        val hint = BlockClassificationHints.blockHeaderText(block)
        return if (BlockClassificationHints.isUnitCue(hint) && block !is SolutionBlock.Formula) {
            PresentationSectionRole.UNIT_NORMALIZATION
        } else {
            BlockClassificationHints.defaultBlockRole(block)
        }
    }
}

/**
 * 4. Statistics and Probability adaptive presentation adapter.
 */
class StatisticsProbabilityPresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_statistics_probability"
    override val supportedDomains = setOf(AcademicDomain.STATISTICS, AcademicDomain.PROBABILITY)
    override val profile = PresentationProfile(
        profileId = "profile_statistics_probability",
        displayName = "Statistics & Probability",
        domain = AcademicDomain.STATISTICS,
        style = PresentationStyle.STATISTICAL_REPORT,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.GIVEN_DATA, "Given Data", "البيانات المعطاة", 10),
            ProfileSectionSpec(PresentationSectionRole.MODEL_OR_CONCEPT, "Statistical Model", "النموذج الإحصائي", 20),
            ProfileSectionSpec(PresentationSectionRole.FORMULAS_AND_EQUATIONS, "Formulas", "القوانين", 30),
            ProfileSectionSpec(PresentationSectionRole.INTERMEDIATE_CALCULATIONS, "Calculations", "الحسابات", 40),
            ProfileSectionSpec(PresentationSectionRole.TABLES_AND_DATA, "Data & Distribution Tables", "الجداول الإحصائية", 50),
            ProfileSectionSpec(PresentationSectionRole.VISUALS_AND_CHARTS, "Charts & Distributions", "الرسوم البيانية", 55),
            ProfileSectionSpec(PresentationSectionRole.INTERPRETATION, "Interpretation", "التفسير", 60),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Conclusion", "الاستنتاج النهائي", 70),
            ProfileSectionSpec(PresentationSectionRole.VERIFICATION_NOTES, "Verification Limitations", "قيود التحقق", 80),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean =
        context.resolvePrimaryDomain() in supportedDomains

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole {
        val hint = BlockClassificationHints.blockHeaderText(block)
        return when {
            BlockClassificationHints.isModelCue(hint) && block !is SolutionBlock.Formula -> PresentationSectionRole.MODEL_OR_CONCEPT
            BlockClassificationHints.isInterpretationCue(hint) -> PresentationSectionRole.INTERPRETATION
            else -> BlockClassificationHints.defaultBlockRole(block)
        }
    }
}

/**
 * 5. Programming and Data Structures & Algorithms adaptive presentation adapter.
 */
class ProgrammingDsaPresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_programming_dsa"
    override val supportedDomains = setOf(
        AcademicDomain.CPP,
        AcademicDomain.JAVA,
        AcademicDomain.PYTHON,
        AcademicDomain.DATA_STRUCTURES_ALGORITHMS,
    )
    override val profile = PresentationProfile(
        profileId = "profile_programming_dsa",
        displayName = "Programming & DSA",
        domain = AcademicDomain.DATA_STRUCTURES_ALGORITHMS,
        style = PresentationStyle.CODE_WALKTHROUGH,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.OBJECTIVE_OR_REQUIRED, "Problem Requirements", "متطلبات المسألة", 10),
            ProfileSectionSpec(PresentationSectionRole.ALGORITHM_OR_REPRESENTATION, "Algorithm / Approach", "الخوارزمية والنهج", 20),
            ProfileSectionSpec(PresentationSectionRole.COMPLETE_CODE, "Complete Code", "الكود الكامل", 30),
            ProfileSectionSpec(PresentationSectionRole.CODE_EXPLANATION, "Code Walkthrough", "شرح أجزاء الكود", 40),
            ProfileSectionSpec(PresentationSectionRole.OUTPUT_OR_TRACE, "Expected Output / Trace", "المخرج المتوقع أو التتبع", 50),
            ProfileSectionSpec(PresentationSectionRole.COMPLEXITY_ANALYSIS, "Complexity Analysis", "تحليل التعقيد", 60),
            ProfileSectionSpec(PresentationSectionRole.TABLES_AND_DATA, "Trace & Comparison Tables", "جداول التتبع والمقارنة", 65),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Result", "النتيجة النهائية", 70),
            ProfileSectionSpec(PresentationSectionRole.VERIFICATION_NOTES, "Static Verification Limitations", "قيود التحقق الساكن", 80),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean =
        context.resolvePrimaryDomain() in supportedDomains

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole {
        val hint = BlockClassificationHints.blockHeaderText(block)
        return when (block) {
            is SolutionBlock.Code -> PresentationSectionRole.COMPLETE_CODE
            else -> when {
                BlockClassificationHints.isComplexityCue(hint) -> PresentationSectionRole.COMPLEXITY_ANALYSIS
                BlockClassificationHints.isTraceCue(hint) -> PresentationSectionRole.OUTPUT_OR_TRACE
                BlockClassificationHints.isMethodCue(hint) -> PresentationSectionRole.ALGORITHM_OR_REPRESENTATION
                BlockClassificationHints.isObjectiveCue(hint) -> PresentationSectionRole.OBJECTIVE_OR_REQUIRED
                block is SolutionBlock.Paragraph || block is SolutionBlock.ListBlock -> PresentationSectionRole.CODE_EXPLANATION
                else -> BlockClassificationHints.defaultBlockRole(block)
            }
        }
    }
}

/**
 * 6. Digital Logic and Discrete Mathematics adaptive presentation adapter.
 */
class DigitalLogicDiscretePresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_digital_logic_discrete"
    override val supportedDomains = setOf(AcademicDomain.DIGITAL_LOGIC, AcademicDomain.DISCRETE_MATHEMATICS)
    override val profile = PresentationProfile(
        profileId = "profile_digital_logic_discrete",
        displayName = "Digital Logic & Discrete Mathematics",
        domain = AcademicDomain.DIGITAL_LOGIC,
        style = PresentationStyle.FORMAL_PROOF_LOGIC,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.ALGORITHM_OR_REPRESENTATION, "Problem Representation", "تمثيل المسألة", 10),
            ProfileSectionSpec(PresentationSectionRole.TRUTH_TABLE_OR_LOGIC, "Truth Tables & Logical Expressions", "جداول الحقيقة والتعبيرات المنطقية", 20),
            ProfileSectionSpec(PresentationSectionRole.FORMULAS_AND_EQUATIONS, "Boolean / Discrete Identities", "المتطابقات المنطقية والرياضية", 30),
            ProfileSectionSpec(PresentationSectionRole.STEP_BY_STEP_DERIVATION, "Simplification / Proof Steps", "خطوات التبسيط أو البرهان", 40),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Expression / Conclusion", "التعبير أو الاستنتاج النهائي", 50),
            ProfileSectionSpec(PresentationSectionRole.VERIFICATION_NOTES, "Verification Evidence", "أدلة التحقق", 60),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean =
        context.resolvePrimaryDomain() in supportedDomains

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole {
        val hint = BlockClassificationHints.blockHeaderText(block)
        return when {
            block is SolutionBlock.Table && BlockClassificationHints.isTruthOrLogicCue(hint) -> PresentationSectionRole.TRUTH_TABLE_OR_LOGIC
            block is SolutionBlock.Formula && BlockClassificationHints.isTruthOrLogicCue(hint) -> PresentationSectionRole.TRUTH_TABLE_OR_LOGIC
            BlockClassificationHints.isTruthOrLogicCue(hint) -> PresentationSectionRole.TRUTH_TABLE_OR_LOGIC
            else -> BlockClassificationHints.defaultBlockRole(block)
        }
    }
}

/**
 * 7. Computer Networks adaptive presentation adapter.
 */
class ComputerNetworksPresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_computer_networks"
    override val supportedDomains = setOf(AcademicDomain.COMPUTER_NETWORKS)
    override val profile = PresentationProfile(
        profileId = "profile_computer_networks",
        displayName = "Computer Networks",
        domain = AcademicDomain.COMPUTER_NETWORKS,
        style = PresentationStyle.NETWORK_ANALYSIS,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.GIVEN_DATA, "Given Network Parameters", "معلمات الشبكة المعطاة", 10),
            ProfileSectionSpec(PresentationSectionRole.MODEL_OR_CONCEPT, "Protocol / Networking Concept", "البروتوكول أو مفهوم الشبكة", 20),
            ProfileSectionSpec(PresentationSectionRole.FORMULAS_AND_EQUATIONS, "Formula & Units", "القانون والوحدات", 30),
            ProfileSectionSpec(PresentationSectionRole.UNIT_NORMALIZATION, "Unit Conversion (Bytes/bits)", "تحويل الوحدات", 40),
            ProfileSectionSpec(PresentationSectionRole.STEP_BY_STEP_DERIVATION, "Step-by-Step Calculations", "الحسابات خطوة بخطوة", 50),
            ProfileSectionSpec(PresentationSectionRole.TABLES_AND_DATA, "Addressing & Timing Tables", "الجداول", 55),
            ProfileSectionSpec(PresentationSectionRole.VISUALS_AND_CHARTS, "Timing Charts & Diagrams", "المخططات", 60),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Result", "النتيجة النهائية", 70),
            ProfileSectionSpec(PresentationSectionRole.VERIFICATION_NOTES, "Unit-Conversion & Consistency Notes", "ملاحظات التحويل والاتساق", 80),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean =
        context.resolvePrimaryDomain() in supportedDomains

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole {
        val hint = BlockClassificationHints.blockHeaderText(block)
        return when {
            BlockClassificationHints.isProtocolCue(hint) && block !is SolutionBlock.Formula -> PresentationSectionRole.MODEL_OR_CONCEPT
            BlockClassificationHints.isUnitCue(hint) && block !is SolutionBlock.Formula -> PresentationSectionRole.UNIT_NORMALIZATION
            else -> BlockClassificationHints.defaultBlockRole(block)
        }
    }
}

/**
 * 8. Chemistry and Biology adaptive presentation adapter.
 */
class ChemistryBiologyPresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_chemistry_biology"
    override val supportedDomains = setOf(AcademicDomain.CHEMISTRY, AcademicDomain.BIOLOGY)
    override val profile = PresentationProfile(
        profileId = "profile_chemistry_biology",
        displayName = "Chemistry & Biology",
        domain = AcademicDomain.CHEMISTRY,
        style = PresentationStyle.SCIENTIFIC_LAB_NOTE,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.GIVEN_DATA, "Given Information", "المعلومات المعطاة", 10),
            ProfileSectionSpec(PresentationSectionRole.MODEL_OR_CONCEPT, "Scientific Model / Concept", "النموذج أو المفهوم العلمي", 20),
            ProfileSectionSpec(PresentationSectionRole.FORMULAS_AND_EQUATIONS, "Equations / Structured Reasoning", "المعادلات والاستدلال المنظم", 30),
            ProfileSectionSpec(PresentationSectionRole.INTERMEDIATE_CALCULATIONS, "Calculations", "الحسابات", 40),
            ProfileSectionSpec(PresentationSectionRole.TABLES_AND_DATA, "Observation & Data Tables", "الجداول", 50),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Result / Interpretation", "النتيجة النهائية أو التفسير", 60),
            ProfileSectionSpec(PresentationSectionRole.ASSUMPTIONS_AND_LIMITATIONS, "Assumptions & Limitations", "الافتراضات والقيود", 70),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean =
        context.resolvePrimaryDomain() in supportedDomains

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole {
        val hint = BlockClassificationHints.blockHeaderText(block)
        return if (block !is SolutionBlock.Formula &&
            block !is SolutionBlock.Callout &&
            !BlockClassificationHints.isAssumptionCue(hint) &&
            BlockClassificationHints.isModelCue(hint)
        ) {
            PresentationSectionRole.MODEL_OR_CONCEPT
        } else {
            BlockClassificationHints.defaultBlockRole(block)
        }
    }
}

/**
 * Safe fallback presentation profile for unknown, theoretical, MCQ, or custom domains.
 */
class GeneralFallbackPresentationAdapter : DomainPresentationAdapter {
    override val adapterId = "presentation_adapter_general_fallback"
    override val supportedDomains = setOf(
        AcademicDomain.UNKNOWN_DOMAIN,
        AcademicDomain.THEORETICAL,
        AcademicDomain.INSUFFICIENT_INFORMATION,
    )
    override val profile = PresentationProfile(
        profileId = "profile_general_fallback",
        displayName = "General Academic Presentation",
        domain = AcademicDomain.UNKNOWN_DOMAIN,
        style = PresentationStyle.GENERAL_EDUCATIONAL,
        sectionSpecs = listOf(
            ProfileSectionSpec(PresentationSectionRole.GIVEN_DATA, "Given Information", "المعطيات", 10),
            ProfileSectionSpec(PresentationSectionRole.OBJECTIVE_OR_REQUIRED, "Required", "المطلوب", 20),
            ProfileSectionSpec(PresentationSectionRole.FORMULAS_AND_EQUATIONS, "Equations & Formulas", "المعادلات والصيغ", 30),
            ProfileSectionSpec(PresentationSectionRole.STEP_BY_STEP_DERIVATION, "Solution Steps", "خطوات الحل", 40),
            ProfileSectionSpec(PresentationSectionRole.INTERMEDIATE_CALCULATIONS, "Calculations", "الحسابات", 50),
            ProfileSectionSpec(PresentationSectionRole.COMPLETE_CODE, "Code", "الكود", 55),
            ProfileSectionSpec(PresentationSectionRole.TABLES_AND_DATA, "Tables", "الجداول", 60),
            ProfileSectionSpec(PresentationSectionRole.VISUALS_AND_CHARTS, "Visuals & Charts", "الرسوم", 65),
            ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Final Result", "النتيجة النهائية", 70),
            ProfileSectionSpec(PresentationSectionRole.ASSUMPTIONS_AND_LIMITATIONS, "Assumptions & Limitations", "الافتراضات والقيود", 80),
            ProfileSectionSpec(PresentationSectionRole.VERIFICATION_NOTES, "Verification Notes", "ملاحظات التحقق", 90),
        ),
    )

    override fun isApplicable(context: PresentationContext): Boolean = true

    override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole =
        BlockClassificationHints.defaultBlockRole(block)
}

object DefaultDomainPresentationRegistryFactory {
    fun createDefault(): DomainPresentationRegistry = DomainPresentationRegistry().apply {
        registerAll(
            MathematicsPresentationAdapter(),
            OperationsResearchPresentationAdapter(),
            PhysicsElectronicsPresentationAdapter(),
            StatisticsProbabilityPresentationAdapter(),
            ProgrammingDsaPresentationAdapter(),
            DigitalLogicDiscretePresentationAdapter(),
            ComputerNetworksPresentationAdapter(),
            ChemistryBiologyPresentationAdapter(),
            GeneralFallbackPresentationAdapter(),
        )
    }
}
