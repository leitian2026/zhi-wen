package com.example.multiaccount

import java.util.PriorityQueue

/**
 * 只仲裁浏览器自己发起的非必要后台任务。
 * 不接触 Gecko 导航、网页请求、渲染、AdGuard 或扩展运行时必需工作。
 *
 * 所有方法由调用方在主线程调用；任务本身自行切到后台线程，并在结束时调用 done。
 * 前台页面加载时只更新一个布尔状态，不等待队列，也不进入网页加载的同步路径。
 */
internal class BackgroundTaskScheduler {

    enum class Priority(val rank: Int) {
        VISIBLE_PAGE_ICON(0),
        EXTENSION_REFRESH(1),
        BACKGROUND_ICON(2),
        MAINTENANCE(3)
    }

    private data class Task(
        val id: String,
        val priority: Priority,
        val sequence: Long,
        val start: ((() -> Unit) -> Unit)
    )

    private val queued = PriorityQueue<Task>(
        compareBy<Task> { it.priority.rank }.thenBy { it.sequence }
    )
    private val queuedIds = HashSet<String>()
    private var sequence = 0L
    private var foregroundLoading = false
    private var appInForeground = false
    private var runningId: String? = null

    /** 后台时不启动新任务；回到前台后由生命周期事件恢复队列。 */
    fun setAppInForeground(foreground: Boolean) {
        appInForeground = foreground
        if (foreground) dispatch()
    }

    fun setForegroundLoading(loading: Boolean) {
        foregroundLoading = loading
        if (!loading) dispatch()
    }

    fun enqueue(id: String, priority: Priority, start: ((() -> Unit) -> Unit)) {
        if (id == runningId || !queuedIds.add(id)) return
        queued.add(Task(id, priority, sequence++, start))
        dispatch()
    }

    /**
     * 将一个长任务按自然阶段执行。每阶段完成后释放运行槽并重新入队下一阶段，
     * 因此前台导航事件可在阶段边界暂停它；不创建监控线程，也不轮询网页状态。
     */
    fun enqueueSteps(
        id: String,
        priority: Priority,
        steps: List<((() -> Unit) -> Unit)>
    ) {
        if (steps.isEmpty()) return
        fun runStage(index: Int, done: () -> Unit) {
            try {
                steps[index] {
                    if (index + 1 < steps.size) {
                        yieldToQueue(id, priority) { nextDone -> runStage(index + 1, nextDone) }
                    } else {
                        done()
                    }
                }
            } catch (_: Exception) {
                done()
            }
        }
        enqueue(id, priority) { done -> runStage(0, done) }
    }

    /** 完成当前阶段并将下一阶段放回队列，网页加载期间不会启动它。 */
    private fun yieldToQueue(id: String, priority: Priority, start: ((() -> Unit) -> Unit)) {
        if (runningId != id) return
        runningId = null
        queuedIds.add(id)
        queued.add(Task(id, priority, sequence++, start))
        dispatch()
    }

    fun complete(id: String) {
        if (runningId != id) return
        runningId = null
        dispatch()
    }

    fun cancelQueued(id: String) {
        if (!queuedIds.remove(id)) return
        queued.removeAll { it.id == id }
    }

    private fun dispatch() {
        if (!appInForeground || foregroundLoading || runningId != null) return
        while (queued.isNotEmpty()) {
            val task = queued.poll()
            if (!queuedIds.remove(task.id)) continue
            runningId = task.id
            var completed = false
            val done = {
                if (!completed) {
                    completed = true
                    complete(task.id)
                }
            }
            try {
                task.start(done)
            } catch (_: Exception) {
                done()
            }
            return
        }
    }
}
