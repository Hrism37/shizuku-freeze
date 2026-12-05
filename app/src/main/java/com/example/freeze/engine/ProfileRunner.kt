package com.example.freeze.engine

import com.example.freeze.core.SafetyGuard
import com.example.freeze.data.AppCatalog
import com.example.freeze.data.ConfigStore
import com.example.freeze.data.LogDirection
import com.example.freeze.data.LogResult
import com.example.freeze.data.LogStore
import com.example.freeze.model.Action
import com.example.freeze.model.FreezeAppAction
import com.example.freeze.model.TileProfile
import com.example.freeze.shell.GatewayState
import com.example.freeze.shell.ShellRunner
import com.example.freeze.shell.blocksExecution
import com.example.freeze.shell.describeGateway
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

enum class RunMode { AUTO, APPLY, RESTORE }

enum class OutcomeResult { DONE, SKIPPED, FAILED, REJECTED }

data class ActionOutcome(
    val action: Action,
    val result: OutcomeResult,
    val message: String
)

data class RunReport(
    val slotId: Int,
    val mode: RunMode,
    val outcomes: List<ActionOutcome>,
    val appliedAfter: Boolean,
    val error: String? = null,
    val ignored: Boolean = false
) {
    fun hasFailure(): Boolean =
        outcomes.any { it.result == OutcomeResult.FAILED || it.result == OutcomeResult.REJECTED }

    fun summary(): String {
        if (ignored) return "上一次操作还在执行中，已忽略本次点击"
        error?.let { return it }
        val done = outcomes.count { it.result == OutcomeResult.DONE }
        val skipped = outcomes.count { it.result == OutcomeResult.SKIPPED }
        val failed = outcomes.count { it.result == OutcomeResult.FAILED }
        val rejected = outcomes.count { it.result == OutcomeResult.REJECTED }
        val action = if (mode == RunMode.RESTORE) "恢复" else "生效"
        val state = if (appliedAfter) "当前已生效" else "当前未生效"
        return action + "完成：成功 $done，跳过 $skipped，失败 $failed，拦截 $rejected；$state"
    }
}

data class ActionState(val action: Action, val state: QueryResult)

data class ProfileEvaluation(
    val states: List<ActionState>,
    val allSatisfied: Boolean,
    val unknownReason: String?
)

sealed interface SlotPhase {
    data object NotConfigured : SlotPhase
    data object Applied : SlotPhase
    data object Restored : SlotPhase
}

data class SlotSnapshot(
    val slotId: Int,
    val profileName: String,
    val enabled: Boolean,
    val gatewayReady: Boolean,
    val phase: SlotPhase,
    val detail: String
)

/**
 * 执行引擎：顺序执行、单条失败不中断、执行前幂等判断、执行后回读校验、
 * 同槽位并发保护。磁贴点击与界面按钮都只调这里。
 */
class ProfileRunner(
    private val shell: ShellRunner,
    private val configStore: ConfigStore,
    private val logStore: LogStore,
    private val catalog: AppCatalog,
    private val ownPackageName: String,
    private val registry: ActionRegistry = ActionRegistry()
) {

    /** id 固定 1..3，用 4 个锁避免取模带来的边界问题。 */
    private val slotLocks: List<Mutex> = (0..3).map { Mutex() }

    private val _runningSlots = MutableStateFlow<Set<Int>>(emptySet())
    val runningSlots: StateFlow<Set<Int>> = _runningSlots.asStateFlow()

    /**
     * 磁贴/按钮的统一切换入口。
     * AUTO：先回读真实状态，若动作组合已全部达标 -> 逆序执行反向动作（恢复）；
     * 否则按配置顺序执行（生效）。重复点击在并发保护下被忽略。
     */
    suspend fun run(slotId: Int, requestedMode: RunMode = RunMode.AUTO): RunReport {
        val profile = configStore.profile(slotId)
            ?: return RunReport(slotId, requestedMode, emptyList(), false, "槽位 $slotId 配置不存在")
        if (profile.actions.isEmpty()) {
            return RunReport(slotId, requestedMode, emptyList(), false, "该槽位还没有配置任何动作")
        }
        if (!profile.enabled) {
            return RunReport(slotId, requestedMode, emptyList(), false, "该槽位已停用")
        }

        var gateway = shell.state.value
        // 只有"确定不能执行"才拦；NotRunning 是可疑状态，refresh() 会真的去绑一次。
        if (gateway.blocksExecution) {
            val reason = describeGateway(gateway)
            logStore.add(slotId, LogDirection.INFO, "INFO", "Shizuku", LogResult.FAILED, reason)
            return RunReport(slotId, requestedMode, emptyList(), false, reason)
        }

        val lock = slotLocks[slotId.coerceIn(0, 3)]
        if (!lock.tryLock()) {
            logStore.add(
                slotId,
                LogDirection.INFO,
                "INFO",
                profile.name,
                LogResult.IGNORED,
                "槽位正在执行，忽略重复点击"
            )
            return RunReport(slotId, requestedMode, emptyList(), false, ignored = true)
        }

        _runningSlots.value = _runningSlots.value + slotId
        try {
            val evaluation = evaluate(profile)
            val effectiveMode = when (requestedMode) {
                RunMode.AUTO ->
                    if (evaluation.allSatisfied) RunMode.RESTORE else RunMode.APPLY
                else -> requestedMode
            }
            val direction =
                if (effectiveMode == RunMode.RESTORE) LogDirection.RESTORE else LogDirection.APPLY
            val orderedActions: List<Action> = if (effectiveMode == RunMode.RESTORE) {
                // 逆序执行反向动作：A,B,C -> reverse(C), reverse(B), reverse(A)
                profile.actions.asReversed().map { it.reversed() }
            } else {
                profile.actions
            }

            val outcomes = ArrayList<ActionOutcome>(orderedActions.size)
            for (action in orderedActions) {
                outcomes.add(executeOne(slotId, direction, action))
            }

            val after = evaluate(profile)
            val resultFlag = if (outcomes.any {
                    it.result == OutcomeResult.FAILED || it.result == OutcomeResult.REJECTED
                }) LogResult.FAILED else LogResult.DONE
            logStore.add(
                slotId,
                LogDirection.INFO,
                "INFO",
                profile.name,
                resultFlag,
                "执行结束，回读结果：" + if (after.allSatisfied) "已生效" else "未生效"
            )
            return RunReport(
                slotId = slotId,
                mode = effectiveMode,
                outcomes = outcomes,
                appliedAfter = after.allSatisfied
            )
        } finally {
            _runningSlots.value = _runningSlots.value - slotId
            lock.unlock()
        }
    }

    private suspend fun executeOne(
        slotId: Int,
        direction: LogDirection,
        action: Action
    ): ActionOutcome {
        val query = runCatching { registry.query(action) }.getOrElse {
            return failed(slotId, direction, action, "未注册状态查询器: ${it.message}")
        }
        val before = runCatching { query.query(action, shell) }.getOrElse {
            return failed(slotId, direction, action, "状态查询异常: ${it.javaClass.simpleName}: ${it.message}")
        }
        when (before) {
            is QueryResult.Satisfied -> {
                log(slotId, direction, action, LogResult.SKIPPED, "无需变更：当前状态已满足")
                return ActionOutcome(action, OutcomeResult.SKIPPED, "无需变更")
            }
            is QueryResult.Unknown -> {
                return failed(slotId, direction, action, before.reason)
            }
            is QueryResult.Unsatisfied -> Unit
        }

        if (action is FreezeAppAction) {
            val isSystem = runCatching { catalog.isSystemApp(action.targetPackageName) }.getOrDefault(false)
            when (val decision = SafetyGuard.checkFreeze(action.targetPackageName, isSystem)) {
                is SafetyGuard.FreezeDecision.Blocked -> {
                    log(slotId, direction, action, LogResult.REJECTED, decision.reason)
                    return ActionOutcome(action, OutcomeResult.REJECTED, decision.reason)
                }
                is SafetyGuard.FreezeDecision.RequireConfirm -> {
                    if (!action.systemAppConfirmed) {
                        val message = "拒绝冻结系统应用 ${action.targetPackageName}：需先在配置界面二次确认"
                        log(slotId, direction, action, LogResult.REJECTED, message)
                        return ActionOutcome(action, OutcomeResult.REJECTED, message)
                    }
                }
                is SafetyGuard.FreezeDecision.Allow -> Unit
            }
            // 防御性检查：即使导入的配置里出现本应用自身，也一律拒绝冻结。
            if (action.targetPackageName == ownPackageName) {
                val message = "拒绝冻结本应用自身"
                log(slotId, direction, action, LogResult.REJECTED, message)
                return ActionOutcome(action, OutcomeResult.REJECTED, message)
            }
        }

        val executor = runCatching { registry.executor(action) }.getOrElse {
            return failed(slotId, direction, action, "未注册执行器: ${it.message}")
        }
        val execResult = runCatching { executor.execute(action, shell) }.getOrElse {
            return failed(slotId, direction, action, "执行异常: ${it.javaClass.simpleName}: ${it.message}")
        }

        return when (execResult) {
            is ExecResult.Success -> {
                // 执行后回读校验：以真实状态为准，不以命令退出码为准。
                val verify = runCatching { query.query(action, shell) }.getOrElse {
                    QueryResult.Unknown("回读异常: ${it.message}")
                }
                when (verify) {
                    is QueryResult.Satisfied -> {
                        log(slotId, direction, action, LogResult.DONE, execResult.detail)
                        ActionOutcome(action, OutcomeResult.DONE, execResult.detail.ifBlank { "成功" })
                    }
                    is QueryResult.Unknown -> failed(slotId, direction, action, "回读失败: ${verify.reason}")
                    is QueryResult.Unsatisfied -> failed(
                        slotId,
                        direction,
                        action,
                        "命令已执行但回读未生效（${execResult.detail}）"
                    )
                }
            }
            is ExecResult.Failure -> failed(slotId, direction, action, execResult.error)
        }
    }

    private suspend fun evaluate(profile: TileProfile): ProfileEvaluation {
        val states = ArrayList<ActionState>(profile.actions.size)
        val unknownReasons = ArrayList<String>()
        for (action in profile.actions) {
            val query = registry.query(action)
            val state = runCatching { query.query(action, shell) }.getOrElse {
                QueryResult.Unknown("状态查询异常: ${it.message}")
            }
            if (state is QueryResult.Unknown) unknownReasons.add(state.reason)
            states.add(ActionState(action, state))
        }
        val allSatisfied = profile.actions.isNotEmpty() && states.all { it.state is QueryResult.Satisfied }
        return ProfileEvaluation(
            states = states,
            allSatisfied = allSatisfied,
            unknownReason = unknownReasons.takeIf { it.isNotEmpty() }?.joinToString("；")
        )
    }

    /** 磁贴与界面共用的状态快照（回读真实状态，不做写操作）。 */
    suspend fun snapshot(slotId: Int): SlotSnapshot {
        val profile = configStore.profile(slotId)
            ?: return SlotSnapshot(slotId, "冻结 $slotId", false, false, SlotPhase.NotConfigured, "槽位不存在")
        var gateway = shell.state.value
        if (gateway !is GatewayState.Ready && !gateway.blocksExecution) {
            // 状态未知：真的去绑一次，拿到可信结论
            shell.refresh()
            gateway = shell.state.value
        }
        val ready = !gateway.blocksExecution
        if (profile.actions.isEmpty()) {
            return SlotSnapshot(slotId, profile.name, profile.enabled, ready, SlotPhase.NotConfigured, "未配置动作")
        }
        if (!ready) {
            return SlotSnapshot(slotId, profile.name, profile.enabled, false, SlotPhase.Restored, describeGateway(gateway))
        }
        val evaluation = evaluate(profile)
        val phase = if (evaluation.allSatisfied) SlotPhase.Applied else SlotPhase.Restored
        return SlotSnapshot(
            slotId = slotId,
            profileName = profile.name,
            enabled = profile.enabled,
            gatewayReady = true,
            phase = phase,
            detail = evaluation.unknownReason ?: if (evaluation.allSatisfied) "已生效" else "未生效"
        )
    }

    /** 界面"立即执行/立即恢复"用：先刷新再跑，返回报告。 */
    suspend fun runNow(slotId: Int, mode: RunMode): RunReport {
        shell.refresh()
        return run(slotId, mode)
    }

    private fun failed(slotId: Int, direction: LogDirection, action: Action, message: String): ActionOutcome {
        log(slotId, direction, action, LogResult.FAILED, message)
        return ActionOutcome(action, OutcomeResult.FAILED, message)
    }

    private fun log(
        slotId: Int,
        direction: LogDirection,
        action: Action,
        result: LogResult,
        message: String
    ) {
        val target = action.componentClassName?.let { "${action.targetPackageName}/$it" }
            ?: action.targetPackageName
        logStore.add(slotId, direction, action.type.name, target, result, message)
    }
}
