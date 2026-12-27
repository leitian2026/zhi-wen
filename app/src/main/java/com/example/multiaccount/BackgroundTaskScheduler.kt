package com.example.multiaccount

import java.util.PriorityQueue

/**
 * 只仲裁浏览器自己发起的非必要后台任务。
 * 不接触 Gecko 导航、网页请求、渲染、AdGuard 或扩展运行时必需工作。
 * 所有方法由调用方在主线程调用；任务自行切到后台线程，并在结束时调用 done。
 */
internal class BackgroundTaskScheduler {

    enum class Priority(val rank: Int) {
        VISIBLE_PAGE_ICON(0),
        EXTENSION_REFRESH(1),
        BACKGROUND_ICON(2),
        MAINTENANCE(3)
    }

    class TaskControl internal constructor() {
        @Volatile private var cancelled = false
        fun isCancelled(): Boolean = cancelled
        internal fun cancel() { cancelled = true }
    }

    private data class Task(
        val id: String,
        val priority: Priority,
        val sequence: Long,
        val control: TaskControl,
        val start: (TaskControl, () -> Unit) -> Unit
    )

    private val queued = PriorityQueue<Task>(
        compareBy<Task> { it.priority.rank }.thenBy { it.sequence }
    )
    private val queuedIds = HashSet<String>()
    private var sequence = 0L
    private var foregroundLoading = false
    private var appInForeground = false
    private var runningId: String? = null
    private var runningControl: TaskControl? = null

    /** 离开前台时通知正在运行的非必要任务取消；不强行中断数据库或 Gecko 操作。 */
    fun setAppInForeground(foreground: Boolean) {
        appInForeground = foreground
        if (!foreground) runningControl?.cancel() else dispatch()
    }

    /** 加载状态变化时通知（调用方线程，即主线程）。 */
    var onForegroundLoadingChanged: ((Boolean) -> Unit)? = null
    val isForegroundLoading: Boolean get() = foregroundLoading

    fun setForegroundLoading(loading: Boolean) {
        val changed = foregroundLoading != loading
        foregroundLoading = loading
        if (changed) onForegroundLoadingChanged?.invoke(loading)
        if (!loading) dispatch()
    }

    /** 兼容不需要读取取消状态的旧任务。 */
    fun enqueue(id: String, priority: Priority, start: ((() -> Unit) -> Unit)) {
        enqueueCancellable(id, priority) { _, done -> start(done) }
    }

    /** 任务可在异步操作完成或阶段切换前检查取消状态。 */
    fun enqueueCancellable(
        id: String,
        priority: Priority,
        start: (TaskControl, () -> Unit) -> Unit
    ) {
        if (id == runningId || !queuedIds.add(id)) return
        queued.add(Task(id, priority, sequence++, TaskControl(), start))
        dispatch()
    }

    /** 阶段之间让出调度权；每个阶段开始前都会检查统一取消状态。 */
    fun enqueueCancellableSteps(
        id: String,
        priority: Priority,
        steps: List<(TaskControl, () -> Unit) -> Unit>
    ) {
        if (steps.isEmpty()) return
        lateinit var control: TaskControl
        fun runStage(index: Int, done: () -> Unit) {
            if (control.isCancelled()) {
                done()
                return
            }
            try {
                steps[index](control, {
                    if (control.isCancelled()) {
                        done()
                    } else if (index + 1 < steps.size) {
                        yieldToQueue(id, priority, control) { _, nextDone ->
                            runStage(index + 1, nextDone)
                        }
                    } else {
                        done()
                    }
                })
            } catch (_: Exception) {
                done()
            }
        }
        enqueueCancellable(id, priority) { taskControl, done ->
            control = taskControl
            runStage(0, done)
        }
    }

    /** 兼容旧阶段任务。 */
    fun enqueueSteps(
        id: String,
        priority: Priority,
        steps: List<((() -> Unit) -> Unit)>
    ) {
        enqueueCancellableSteps(id, priority, steps.map { stage ->
            { _: TaskControl, done: () -> Unit -> stage(done) }
        })
    }

    private fun yieldToQueue(
        id: String,
        priority: Priority,
        control: TaskControl,
        start: (TaskControl, () -> Unit) -> Unit
    ) {
        if (runningId != id || control.isCancelled()) return
        runningId = null
        runningControl = null
        queuedIds.add(id)
        queued.add(Task(id, priority, sequence++, control, start))
        dispatch()
    }

    fun complete(id: String) {
        if (runningId != id) return
        runningId = null
        runningControl = null
        dispatch()
    }

    /** 同时处理排队任务与运行任务；运行任务收到取消信号后自行安全收尾。 */
    fun cancel(id: String) {
        if (queuedIds.remove(id)) queued.removeAll { it.id == id }
        if (runningId == id) runningControl?.cancel()
    }

    fun cancelQueued(id: String) = cancel(id)

    private fun dispatch() {
        if (!appInForeground || foregroundLoading || runningId != null) return
        while (queued.isNotEmpty()) {
            val task = queued.poll()
            if (!queuedIds.remove(task.id)) continue
            if (task.control.isCancelled()) continue
            runningId = task.id
            runningControl = task.control
            var completed = false
            val done = {
                if (!completed) {
                    completed = true
                    complete(task.id)
                }
            }
            try {
                task.start(task.control, done)
            } catch (_: Exception) {
                done()
            }
            return
        }
    }
}
