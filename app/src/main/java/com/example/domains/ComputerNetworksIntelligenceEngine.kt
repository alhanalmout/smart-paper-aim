package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemUnderstanding
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import java.util.Locale

class ComputerNetworksIntelligenceEngine : DomainIntelligenceEngine {

    override val engineId = DomainEngineIds.COMPUTER_NETWORKS
    override val displayName = "Computer Networks Intelligence Engine"
    override val supportedDomains = setOf(AcademicDomain.COMPUTER_NETWORKS)

    override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val topics = detectSubdisciplines(lower)
        val matches = understanding.primaryDomain == AcademicDomain.COMPUTER_NETWORKS ||
            AcademicDomain.COMPUTER_NETWORKS in understanding.secondaryDomains ||
            topics.isNotEmpty()
        if (!matches) return null

        val score = (if (understanding.primaryDomain == AcademicDomain.COMPUTER_NETWORKS) 0.80 else 0.45) +
            (topics.size * 0.08).coerceAtMost(0.20)
        return DomainEngineEvaluation(
            engineId = engineId,
            domain = AcademicDomain.COMPUTER_NETWORKS,
            relevanceScore = score.coerceIn(0.0, 1.0),
            confidence = if (score >= 0.75) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            reason = "Detected computer networking concepts (${topics.ifEmpty { listOf("networking") }.joinToString(", ")}).",
            isPrimaryCandidate = understanding.primaryDomain == AcademicDomain.COMPUTER_NETWORKS,
        )
    }

    override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult {
        val text = understanding.originalStatement
        val lower = text.lowercase(Locale.ROOT)
        val topics = detectSubdisciplines(lower).ifEmpty { listOf("network_architecture") }

        val bitUnits = Regex("\\b\\d+(?:\\.\\d+)?\\s*(bits|bit|kb|mb|gb|bytes|byte|kib|mib|gib|bps|kbps|mbps|gbps)\\b", RegexOption.IGNORE_CASE)
            .findAll(text).map { it.groupValues[1] }.distinct().toList()
        val hasBytesAndBits = bitUnits.any { it.endsWith("B") || it.startsWith("byte", true) } &&
            bitUnits.any { it.endsWith("bps", true) || it.startsWith("bit", true) }
        val delayUnits = Regex("\\b\\d+(?:\\.\\d+)?\\s*(ms|µs|us|ns|s)\\b", RegexOption.IGNORE_CASE)
            .findAll(text).map { it.groupValues[1].lowercase(Locale.ROOT) }.distinct().toList()

        val unitChecks = buildList {
            if (bitUnits.isNotEmpty()) {
                add(
                    DomainUnitCheck(
                        category = "data_size_and_rate",
                        detectedUnits = bitUnits,
                        hasInconsistency = hasBytesAndBits,
                        note = if (hasBytesAndBits) {
                            "Both byte units and bit/bps units detected; multiply bytes by 8 before dividing by bps."
                        } else {
                            "Detected data/rate units: ${bitUnits.joinToString(", ")}."
                        },
                    )
                )
            }
            if (delayUnits.size > 1) {
                add(
                    DomainUnitCheck(
                        category = "delay_time",
                        detectedUnits = delayUnits,
                        hasInconsistency = true,
                        note = "Mixed time units (${delayUnits.joinToString(", ")}) detected; normalize to seconds (or ms consistently).",
                    )
                )
            }
        }

        val missing = buildList {
            if ("delay_throughput" in topics && ("propagation" in lower) &&
                !Regex("\\b(?:distance|km|m\\b|propagation\\s+speed|m/s)\\b").containsMatchIn(lower)
            ) {
                add("Propagation delay requested without link distance or propagation speed.")
            }
            if ("delay_throughput" in topics && ("transmission" in lower || "store-and-forward" in lower) &&
                !Regex("\\b(?:bps|kbps|mbps|gbps|rate|bandwidth)\\b").containsMatchIn(lower)
            ) {
                add("Transmission delay requires packet size (bits) and link transmission rate (bps).")
            }
        }

        val laws = buildList {
            if ("delay_throughput" in topics) {
                add("d_trans = L / R (bits / bps); d_prop = D / s (m / (m/s)); d_total = d_proc + d_queue + d_trans + d_prop")
                add("Store-and-forward over N links: N * (L / R) for 1 packet; (N + P - 1) * (L / R) pipelined")
            }
            if ("ip_subnetting" in topics) add("Host count = 2^(32 - prefix) - 2 (IPv4 usable hosts for prefix <= 30)")
            if ("transport_tcp_udp" in topics) add("TCP flow/congestion window, 3-way handshake, RTT; UDP connectionless best-effort")
            if ("osi_tcpip" in topics) add("Layered encapsulation: Application -> Transport -> Network -> Data Link -> Physical")
            if (isEmpty()) add("End-to-end protocol correctness and throughput bounds")
        }

        val methodologies = buildList {
            if ("delay_throughput" in topics) {
                add(
                    CandidateMethodology(
                        methodId = "net_delay_budget_decomposition",
                        name = "Bit/Unit-Normalized Delay Budget Decomposition",
                        description = "Keeps transmission, propagation, processing, and queuing delays explicitly separated before summing.",
                        applicableConditions = listOf("Packet delay, latency, or store-and-forward problem"),
                        requiredInputs = listOf("Packet length L", "Link rate R", "Distance D", "Propagation speed s"),
                        expectedOutputs = listOf("Individual delay components and total delay"),
                        preconditions = listOf("Bytes converted to bits (x8); matching SI/decimal prefix convention"),
                        limitations = listOf("Do not mix queueing/processing delays with transmission or propagation delays"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.NETWORKING_ANALYSIS, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Verify dimensional consistency (bits / bps = s; m / (m/s) = s).",
                        suitabilityScore = 0.93,
                        selected = true,
                        decisionReason = "Prevents classic Byte-vs-bit and delay-component confusion.",
                    )
                )
            }
            if ("ip_subnetting" in topics) {
                add(
                    CandidateMethodology(
                        methodId = "net_cidr_binary_subnetting",
                        name = "CIDR Prefix & Binary Mask Calculation",
                        description = "Computes subnet mask, network address, broadcast address, and usable host range from prefix length.",
                        applicableConditions = listOf("IPv4 CIDR block / subnet allocation"),
                        requiredInputs = listOf("IPv4 address and /prefix length"),
                        expectedOutputs = listOf("Network, broadcast, first/last usable host, host count"),
                        preconditions = listOf("Valid IPv4 octets 0..255 and prefix 0..32"),
                        limitations = listOf("RFC 3021 (/31 point-to-point) and /32 host routes are special cases"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.NETWORKING_ANALYSIS, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Confirm subnet count * block size = parent block size.",
                        suitabilityScore = 0.92,
                        selected = true,
                        decisionReason = "Exact deterministic address arithmetic.",
                    )
                )
            }
            if (isEmpty() || "osi_tcpip" in topics || "transport_tcp_udp" in topics || "routing_switching" in topics) {
                add(
                    CandidateMethodology(
                        methodId = "net_protocol_layer_reasoning",
                        name = "Layered Protocol & State Reasoning",
                        description = "Maps question accurately to OSI/TCP-IP layer responsibilities, header fields, and forwarding/routing mechanics.",
                        applicableConditions = listOf("Architectural or protocol comparison/behavior task"),
                        requiredInputs = listOf("Protocol/layer scenario"),
                        expectedOutputs = listOf("Structured technical explanation"),
                        preconditions = listOf("None"),
                        limitations = listOf("Live RFC lookup is NOT_AVAILABLE (ExternalRetrievalTool)"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.NETWORKING_ANALYSIS),
                        verificationStrategy = "Verify layer separation (switch = L2, router = L3, TCP/UDP = L4).",
                        suitabilityScore = 0.86,
                        selected = "delay_throughput" !in topics && "ip_subnetting" !in topics,
                        decisionReason = "Avoids numerical tool invocation for conceptual networking prompts.",
                    )
                )
            }
        }

        val verifications = listOf(
            DomainVerificationRequirement(
                checkId = "net_chk_units",
                title = "Bits-vs-Bytes & Delay Component Separation Check",
                requiredCapabilityOrValidator = CapabilityIds.NETWORKING_ANALYSIS,
                mandatory = true,
                rationale = "Ensure Bytes are converted to bits (x8) and propagation/transmission/processing/queuing delays stay distinct.",
                avoidsFalseClaim = "Prevents 8x bandwidth errors and swapped delay formulas.",
            ),
        )

        return DomainAnalysisResult(
            engineId = engineId,
            domain = AcademicDomain.COMPUTER_NETWORKS,
            subdisciplines = topics,
            confidence = if (missing.isEmpty()) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            confidenceScore = if (missing.isEmpty()) 0.88 else 0.67,
            taskIntent = understanding.taskIntent,
            relevantConcepts = topics.map { it.replace('_', ' ') },
            requiredFacts = listOf("Explicit bit vs byte units", "SI (10^3) vs binary (2^10) prefix convention"),
            knownQuantities = understanding.knownData.map { DomainQuantity(it.name, it.value, it.unit, false, it.source) },
            unknownQuantities = understanding.unknowns.map { DomainQuantity(it, isUnknown = true) },
            unitChecks = unitChecks,
            constraints = understanding.constraints,
            assumptions = listOf(
                DomainAssumption("net_si_rates", "Transmission rates (Mbps, Gbps) use SI decimal powers (10^6, 10^9 bps) per networking convention.", engineId, "prefix_convention", true)
            ),
            applicableLawsOrFormulas = laws,
            candidateMethodologies = methodologies,
            stepBlueprints = listOf(
                DomainStepBlueprint(1, "Normalize Units (Bits vs Bytes & Time)", "Convert Byte quantities to bits (x8) and align prefixes/time units.", expectedOutput = "normalized_network_params"),
                DomainStepBlueprint(2, "Compute Layer/Delay/Subnet Result", "Evaluate each delay or subnet metric separately.", dependsOnOrders = listOf(1), expectedOutput = "network_metrics"),
                DomainStepBlueprint(3, "Verify Dimensional & Protocol Consistency", "Confirm units cancel cleanly and protocol behavior aligns with standards.", dependsOnOrders = listOf(2), expectedOutput = "verified_network_output"),
            ),
            missingInformation = missing,
            ambiguities = if (hasBytesAndBits) listOf("Mixed Bytes and bits/bps detected; verify exact conversion factor 8.") else emptyList(),
            edgeCases = listOf("8x Byte-to-bit factor", "/31 and /32 CIDR blocks", "Header overhead vs payload size"),
            recommendedTools = if ("delay_throughput" in topics || "ip_subnetting" in topics) {
                listOf(
                    RecommendedToolRef(
                        toolId = ToolIds.NUMERICAL_COMPUTATION,
                        operationHint = "evaluate_expression",
                        required = true,
                        expectedAvailability = ToolAvailability.AVAILABLE,
                        rationale = "Execute exact delay, throughput, or CIDR host-count arithmetic.",
                    )
                )
            } else {
                emptyList()
            },
            verificationRequirements = verifications,
            unsupportedOrUncertainConditions = if (Regex("\\blatest\\s+rfc\\b").containsMatchIn(lower)) {
                listOf("Live external RFC retrieval is NOT_AVAILABLE.")
            } else {
                emptyList()
            },
            domainSpecificMetadata = mapOf(
                "hasBytesAndBitsMix" to hasBytesAndBits.toString(),
                "delayUnitsDetected" to delayUnits.joinToString(","),
            ),
        )
    }

    private fun detectSubdisciplines(lower: String): List<String> = buildList {
        if (Regex("\\b(?:osi\\s+model|tcp/ip|encapsulation|network\\s+architecture|protocol\\s+stack)\\b").containsMatchIn(lower)) add("osi_tcpip")
        if (Regex("\\b(?:subnet|cidr|ipv4|ipv6|ip\\s+address|broadcast\\s+address|network\\s+mask|vlsm)\\b").containsMatchIn(lower)) add("ip_subnetting")
        if (Regex("\\b(?:routing|ospf|bgp|rip|distance\\s+vector|link\\s+state|switching|mac\\s+address|vlan)\\b").containsMatchIn(lower)) add("routing_switching")
        if (Regex("\\b(?:tcp|udp|handshake|congestion\\s+control|flow\\s+control|sliding\\s+window|rtt|transport\\s+layer)\\b").containsMatchIn(lower)) add("transport_tcp_udp")
        if (Regex("\\b(?:propagation\\s+delay|transmission\\s+delay|queu(?:e|ing)\\s+delay|processing\\s+delay|store-and-forward|throughput|bandwidth|packet\\s+size|mbps|kbps|gbps)\\b").containsMatchIn(lower)) add("delay_throughput")
    }
}
