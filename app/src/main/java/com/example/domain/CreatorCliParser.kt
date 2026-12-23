package com.example.domain

sealed interface CliCommand {
    data object Help : CliCommand
    data object Status : CliCommand
    data class Logs(val limit: Int) : CliCommand
    data class Fund(val amount: Double) : CliCommand
    data class Payout(val accountSlot: String) : CliCommand
    data class Threshold(val amount: Double) : CliCommand
    data object Sweep : CliCommand
    data object Step : CliCommand
    data object Run : CliCommand
    data object Pause : CliCommand
    data object HeartbeatList : CliCommand
    data object HeartbeatRun : CliCommand
    data class HeartbeatAdd(val intervalSec: Int, val title: String) : CliCommand
    data class Modify(val directive: String) : CliCommand
    data object Audit : CliCommand
    data class Replicate(val name: String, val seedCredits: Double) : CliCommand
    data object Lineage : CliCommand
    data object Agents : CliCommand
    data class SelectAgent(val query: String) : CliCommand
    data object Constitution : CliCommand
    data object Clear : CliCommand
    data class Error(val message: String) : CliCommand
}

object CreatorCliParser {

    fun parse(rawInput: String): CliCommand {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return CliCommand.Help

        val tokens = trimmed.split(Regex("\\s+"))
        val verb = tokens.first().lowercase()
        val args = tokens.drop(1)

        return when (verb) {
            "help", "?" -> CliCommand.Help
            "status", "info" -> CliCommand.Status
            "clear", "cls" -> CliCommand.Clear
            "constitution", "rules" -> CliCommand.Constitution
            "audit" -> CliCommand.Audit
            "lineage", "tree" -> CliCommand.Lineage
            "agents", "ls" -> CliCommand.Agents
            "sweep" -> CliCommand.Sweep
            "step", "tick" -> CliCommand.Step
            "run", "resume", "start" -> CliCommand.Run
            "pause", "stop", "halt" -> CliCommand.Pause

            "logs", "log" -> {
                val limit = args.firstOrNull()?.toIntOrNull()?.coerceIn(1, 50) ?: 10
                CliCommand.Logs(limit)
            }

            "fund", "deposit" -> {
                val amt = args.firstOrNull()?.toDoubleOrNull()
                if (amt == null || amt <= 0.0 || amt > 1_000_000.0) {
                    CliCommand.Error("Usage: fund <amount> (0.01 to 1000000 CR)")
                } else {
                    CliCommand.Fund(ProfitSweepEngine.roundCredits(amt))
                }
            }

            "payout", "wallet" -> {
                val slot = trimmed.substringAfter(tokens.first()).trim()
                if (slot.isEmpty() || slot.length > 160) {
                    CliCommand.Error("Usage: payout <creator_account_id> (max 160 chars)")
                } else {
                    CliCommand.Payout(slot)
                }
            }

            "threshold" -> {
                val amt = args.firstOrNull()?.toDoubleOrNull()
                if (amt == null || amt < 10.0 || amt > 1_000_000.0) {
                    CliCommand.Error("Usage: threshold <amount> (minimum 10 CR)")
                } else {
                    CliCommand.Threshold(ProfitSweepEngine.roundCredits(amt))
                }
            }

            "modify", "directive" -> {
                val directive = trimmed.substringAfter(tokens.first()).trim()
                if (directive.isEmpty()) {
                    CliCommand.Error("Usage: modify <new runtime directive>")
                } else {
                    CliCommand.Modify(directive)
                }
            }

            "replicate", "spawn", "fork" -> {
                if (args.isEmpty()) {
                    CliCommand.Error("Usage: replicate <child_name> [seed_cr]")
                } else {
                    val lastIsNumber = args.size >= 2 && args.last().toDoubleOrNull() != null
                    val seed = if (lastIsNumber) args.last().toDouble() else 25.0
                    val name = if (lastIsNumber) {
                        args.dropLast(1).joinToString(" ")
                    } else {
                        args.joinToString(" ")
                    }
                    if (name.isBlank() || seed <= 0.0) {
                        CliCommand.Error("Usage: replicate <child_name> [seed_cr > 0]")
                    } else {
                        CliCommand.Replicate(name.trim(), ProfitSweepEngine.roundCredits(seed))
                    }
                }
            }

            "select", "use" -> {
                val target = trimmed.substringAfter(tokens.first()).trim()
                if (target.isEmpty()) {
                    CliCommand.Error("Usage: select <agent_name_or_index>")
                } else {
                    CliCommand.SelectAgent(target)
                }
            }

            "heartbeat", "hb" -> {
                when (args.firstOrNull()?.lowercase()) {
                    null, "list", "ls" -> CliCommand.HeartbeatList
                    "run", "now" -> CliCommand.HeartbeatRun
                    "add" -> {
                        val interval = args.getOrNull(1)?.toIntOrNull()
                        val title = args.drop(2).joinToString(" ").trim()
                        if (interval == null || interval < 10 || title.isEmpty()) {
                            CliCommand.Error("Usage: heartbeat add <interval_sec>=10..86400> <title>")
                        } else {
                            CliCommand.HeartbeatAdd(interval.coerceIn(10, 86400), title)
                        }
                    }
                    else -> CliCommand.Error("Usage: heartbeat [list | run | add <sec> <title>]")
                }
            }

            else -> CliCommand.Error("Unknown command '$verb'. Type 'help' to see available commands.")
        }
    }

    fun helpText(): String = """
AUTOMATON CREATOR CLI (Simulated Credit Sandbox)
  status                        Active agent identity, balance & loop state
  logs [n]                      Show last n execution traces (default 10)
  step                          Run one immediate Think-Act-Observe AI cycle
  run | pause                   Start or pause continuous autonomous loop
  fund <amount>                 Add simulated CR to active agent balance
  payout <account_slot>         Set creator payout account slot ID
  threshold <amount>            Set auto-sweep profit threshold (min 10 CR)
  sweep                         Trigger surplus credit sweep now
  heartbeat [list|run|add ...]  Manage recurring heartbeat tasks
  modify <directive>            Propose runtime self-modification (audited)
  audit                         Inspect immutable governance audit trail
  replicate <name> [seed_cr]    Spawn child agent & record lineage
  lineage                       Display parent-child replication tree
  agents                        List all agents
  select <name|index>           Switch active agent
  constitution                  Display immutable protected safety rules
  clear                         Clear terminal output
""".trimIndent()
}
