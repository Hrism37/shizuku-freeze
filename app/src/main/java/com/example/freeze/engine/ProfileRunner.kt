package com.example.freeze.engine

import com.example.freeze.core.SafetyGuard
import com.example.freeze.data.AppCatalog
import com.example.freeze.data.ConfigStore
import com.example.freeze.data.LogDirection
import com.example.freeze.data.LogResult
import com.example.freeze.data.LogStore
import com.example.freeze.data.SlotDirectionStore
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
    private val directionStore: SlotDirectionStore,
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

        val gateway = shell.state.value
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
            val effectiveMode = when (requestedMode) {
                RunMode.AUTO -> decideAutoMode(slotId, profile)
                else -> requestedMode
            }
            val direction =
                if (effectiveMode == RunMode.RESTORE) LogDirection.RESTORE else LogDirection.APPLY
            val orderedActions: List<Action> = if (effectiveMode == RunMode.RESTORE) {
                // 逆序执行反向动作：A,B,C -> reverse(C), reverse(B), reverse(A)。
                // 未勾选「参与逆向」的条目整条跳过，保持原状不产生任何命令。
                profile.actions.filter { it.reverseOnSecondTap }
                    .asReversed()
                    .map { it.reversed() }
            } else {
                profile.actions
            }

            if (effectiveMode == RunMode.RESTORE && orderedActions.isEmpty()) {
                logStore.add(
                    slotId, LogDirection.INFO, "INFO", profile.name, LogResult.IGNORED,
                    "没有勾选参与逆向的动作，本次恢复未做任何变更"
                )
                return RunReport(slotId, effectiveMode, emptyList(), false, "没有勾选参与逆向的动作")
            }
            val outcomes = ArrayList<ActionOutcome>(orderedActions.size)
            for (action in orderedActions) {
                outcomes.add(executeOne(slotId, direction, action))
            }

            val after = evaluate(profile)
            val hasFailure = outcomes.any {
                it.result == OutcomeResult.FAILED || it.result == OutcomeResult.REJECTED
            }
            // 只有整组都成功才记住方向。若有失败，下一次仍按原方向重试，
            // 而不是跳到反向把半生效的状态搅得更乱。
            if (!hasFailure) {
                directionStore.put(
                    slotId,
                    if (effectiveMode == RunMode.RESTORE) {
                        SlotDirectionStore.Direction.RESTORE
                    } else {
                        SlotDirectionStore.Direction.APPLY
                    }
                )
            }
            val resultFlag = if (hasFailure) LogResult.FAILED else LogResult.DONE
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

    /**
     * AUTO 模式该"生效"还是"恢复"。
     *
     * 判定顺序（v1.3.0 修复"再次点击无法恢复"）：
     * 1) 开关关闭 → 永远 APPLY，用户要的单向行为；
     * 2) 有明确的"上次方向"记录 → 取反。这与回读结果解耦，是主判据：
     *    只要上次真的成功生效过，这次一定是恢复，不受 Unknown 影响；
     * 3) 没有历史记录（首次使用 / 清过数据）→ 回读兜底：全部达标则恢复，否则生效。
     *
     * 修复前的写法只看 3)，而 evaluate() 只要有一条状态查询返回 Unknown，
     * allSatisfied 就恒为 false，导致每次点击都 APPLY——这就是"无法恢复"。
     */
    private suspend fun decideAutoMode(slotId: Int, profile: TileProfile): RunMode {
        if (!profile.autoRestoreOnSecondTap) return RunMode.APPLY
        when (directionStore.last(slotId)) {
            SlotDirectionStore.Direction.APPLY -> return RunMode.RESTORE
            SlotDirectionStore.Direction.RESTORE -> return RunMode.APPLY
            null -> Unit
        }
        val evaluation = evaluate(profile)
        return if (evaluation.allSatisfied) RunMode.RESTORE else RunMode.APPLY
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
            // 状态读不出来时不再直接放弃：读不到不代表已经生效，反而常常说明
            // 目标正处于要被切换的状态（例如刚被冻结，pm 列表还没刷新）。
            // 继续执行，成败交给执行器 + 执行后回读判定，这样"恢复"才点得动。
            is QueryResult.Unknown -> Unit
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
                    is QueryResult.Unknown -> {
                        // 执行器已成功、只是回读读不出来：记为 DONE 并在消息里注明，
                        // 不要判 FAILED。否则用户看到"失败"会反复点，状态越点越乱。
                        log(slotId, direction, action, LogResult.DONE, "已执行，回读未确认：${verify.reason}")
                        ActionOutcome(action, OutcomeResult.DONE, "已执行（回读未确认）")
                    }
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
        // 磁贴高亮同样优先看方向记录：回读 Unknown 时不再误显示成"未生效"，
        // 否则用户看到磁贴没亮，会以为根本没执行成功。
        val lastDirection = directionStore.last(slotId)
        val applied = when {
            lastDirection == SlotDirectionStore.Direction.APPLY -> true
            lastDirection == SlotDirectionStore.Direction.RESTORE -> false
            else -> evaluation.allSatisfied
        }
        val phase = if (applied) SlotPhase.Applied else SlotPhase.Restored
        return SlotSnapshot(
            slotId = slotId,
            profileName = profile.name,
            enabled = profile.enabled,
            gatewayReady = true,
            phase = phase,
            detail = evaluation.unknownReason ?: if (applied) "已生效" else "未生效"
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
