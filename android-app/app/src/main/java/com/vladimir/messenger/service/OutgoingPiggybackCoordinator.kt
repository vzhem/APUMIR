package com.vladimir.messenger.service

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Process-wide singleton coordinator used by repositories and foreground service
 * workers to attach auxiliary network syncs to genuine user outgoing sends.
 */
object OutgoingPiggybackCoordinator {
    val policy = OutgoingPiggybackPolicy()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val triggerChannel = Channel<Unit>(Channel.CONFLATED)
    private val flushListeners = CopyOnWriteArrayList<suspend () -> Unit>()
    private val wakeListeners = CopyOnWriteArrayList<() -> Unit>()

    init {
        scope.launch {
            for (signal in triggerChannel) {
                // These tasks include profile, stickers and backup. Do not
                // launch all of them alongside the user's initial message.
                PiggybackFlushGate.awaitHeadStart(triggerChannel)
                if (!isWindowActive()) {
                    // The process may have slept through the whole window.
                    // Keep auxiliary work eligible on the next real send.
                    policy.markDirty()
                    continue
                }
                val snapshot = flushListeners.toList()
                for (listener in snapshot) {
                    if (!isWindowActive()) break
                    // Своего таймера здесь больше нет: бюджет у каждой задачи
                    // свой, внутри [com.vladimir.messenger.service.PiggybackTasks].
                    //
                    // Общий `withTimeoutOrNull(12 000)` на весь список был
                    // главной причиной отчётов `v11.74.559` (2026-11-22):
                    // `piggyback_flush` ровно 12 026 мс, а следующая строка —
                    // `sticker catalog bootstrap failed: Timed out waiting for
                    // 12000 ms`. Хвост списка обрезался молча и выглядел как
                    // поломка каждой из задач по отдельности.
                    try {
                        com.vladimir.messenger.data.diagnostics.RuntimeDiagnostics.measure(
                            com.vladimir.messenger.data.diagnostics.DiagnosticOperation.PIGGYBACK_FLUSH,
                        ) {
                            listener()
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        com.vladimir.messenger.data.diagnostics.TransferDiagnostics.recordWarning(
                            "piggyback",
                            "фоновая попутная задача не завершилась: ${error.javaClass.simpleName}",
                        )
                    }
                }
            }
        }
    }

    /** Called ONLY on genuine user-initiated correspondence sends. */
    fun onUserOutgoing(nowMs: Long = System.currentTimeMillis()) {
        val shouldFlush = policy.noteUserOutgoing(nowMs)
        for (wake in wakeListeners) {
            runCatching { wake() }
        }
        if (shouldFlush) {
            triggerChannel.trySend(Unit)
        }
    }

    /** Mark auxiliary state dirty so it flushes on the next user send (or immediately if active). */
    fun markDirty(nowMs: Long = System.currentTimeMillis()) {
        policy.markDirty()
        if (policy.isActive(nowMs)) {
            triggerChannel.trySend(Unit)
        }
    }

    /** True while inside the ~15 s window after a genuine user outgoing send. */
    fun isWindowActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        policy.isActive(nowMs)

    /** Register a suspend callback executed inside the piggyback window after user sends. */
    fun registerFlushListener(listener: suspend () -> Unit): () -> Unit {
        flushListeners.add(listener)
        return { flushListeners.remove(listener) }
    }

    /** Register a lightweight non-blocking callback invoked immediately on user sends. */
    fun registerWakeListener(listener: () -> Unit): () -> Unit {
        wakeListeners.add(listener)
        return { wakeListeners.remove(listener) }
    }
}
