package ai.alal.app.mcp

/**
 * What an agent run with nobody watching may do: read freely, use a write tool only when the
 * user pre-approved that tool for the schedule, and never anything destructive. Enforced twice:
 * disallowed tools are not offered to the model, and the approval gate rejects them anyway.
 */
object UnattendedPolicy {
    fun tools(all: List<McpTool>, allowedWrite: Set<String>): List<McpTool> = all.filter { allowed(it, allowedWrite) }

    fun allowed(tool: McpTool, allowedWrite: Set<String>): Boolean = when (tool.risk) {
        ToolRisk.READ -> !tool.requiresApproval
        ToolRisk.WRITE -> tool.name in allowedWrite
        ToolRisk.DESTRUCTIVE -> false
    }

    /** The answer the approval gate gives when no user is there to ask. */
    fun decide(step: AgentStep, allowedWrite: Set<String>): ApprovalDecision =
        if (step.kind == AgentStepKind.TOOL && step.risk == ToolRisk.WRITE && step.toolName in allowedWrite) ApprovalDecision.Approve
        else ApprovalDecision.Reject

    /** Tools a user can tick for a schedule. */
    fun preApprovable(all: List<McpTool>): List<McpTool> = all.filter { it.risk == ToolRisk.WRITE }

    fun parse(stored: String): Set<String> = stored.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
}
