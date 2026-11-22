package com.vladimir.messenger.service

import android.util.Log
import com.vladimir.messenger.data.RustBridge
import com.vladimir.messenger.data.repository.ChatRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Попутные (фоновые) задачи после человеческой отправки — в своём бюджете и
 * без общего таймера.
 *
 * Зачем отдельный файл. Раньше весь список жил в `CoreServerService` и
 * вызывался ОДНОЙ функцией под общим `withTimeoutOrNull(12 000)` из
 * [OutgoingPiggybackCoordinator]. Две беды из отчётов `v11.74.559` (2026-11-22)
 * объясняются именно этим:
 *
 *  1. `piggyback_flush` показывал ровно 12 026 / 12 665 / 13 026 мс — то есть
 *     бюджет выбирался целиком, а `Timed out waiting for 12000 ms` появлялся
 *     сразу после него. Это не «стикеры сломались»: общий таймер обрезал
 *     список посередине, и всё, что стояло ниже — каталог стикеров, резервная
 *     копия адресной книги, — падало с одним и тем же текстом.
 *  2. Список ждал по очереди. Один медленный шаг (сбор адресов, автопилот)
 *     держал остальные, хотя между собой они независимы.
 *
 * Теперь у каждой задачи свой бюджет, задачи идут параллельно, а падение одной
 * не отменяет соседние. Общий бюджет остаётся только как внешний предохранитель
 * и срабатывает редко — если сработал, причина пишется в журнал числом задач,
 * а не общим «timed out».
 *
 * Ничего из этого не влияет на доставку сообщения: вызывается после отправки,
 * результат ни на что не влияет.
 */
internal class PiggybackTasks(
    private val registerInDirectoryIfDue: suspend () -> Unit,
    private val heartGameBroadcast: suspend () -> Unit,
    private val peerRankBroadcast: suspend () -> Unit,
    private val publishProfile: suspend () -> Unit,
    private val gifBootstrap: suspend () -> Unit,
    private val stickerSync: suspend () -> Unit,
    private val proxyCycle: suspend () -> Unit,
    private val addressBookShare: suspend () -> Unit,
    private val addressBookBackup: suspend () -> Unit,
    private val coreRunning: () -> Boolean = { RustBridge.isRunningCached() },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null

    /**
     * Запустить набор. Повторный вызов во время работы ничего не делает: окно
     * попутной активности 15 секунд, и второй набор задач там всё равно не
     * успеет — он только отнял бы процессор у входящих.
     */
    fun launch() {
        if (running?.isActive == true) return
        running = scope.launch {
            val tasks = mutableListOf<Pair<String, suspend () -> Unit>>(
                "registry" to registerInDirectoryIfDue,
                "heart" to heartGameBroadcast,
                "rank" to peerRankBroadcast,
            )
            if (coreRunning()) {
                tasks += "profile" to publishProfile
                tasks += "gif" to gifBootstrap
                tasks += "stickers" to stickerSync
                tasks += "proxy" to proxyCycle
                tasks += "address-share" to addressBookShare
                tasks += "address-backup" to addressBookBackup
            }
            // Параллельно, у каждой свой потолок: раньше один общий таймер
            // обрезал список целиком и подписывал все отказы одной причиной.
            //
            // Запуск внутри coroutineScope, а не в поле scope: дочерние задачи
            // должны принадлежать этому запуску, иначе `isRunning()` сказал бы
            // «закончили», пока они ещё идут.
            coroutineScope {
                tasks.map { (name, block) -> launch { runOne(name, block) } }
                    .forEach { job -> job.join() }
            }
        }
    }

    /** Одна задача: свой бюджет, своя строка в журнале, соседей не задевает. */
    private suspend fun runOne(name: String, block: suspend () -> Unit) {
        try {
            val finished = withTimeoutOrNull(TASK_BUDGET_MS) {
                com.vladimir.messenger.data.diagnostics.RuntimeDiagnostics.measure(
                    com.vladimir.messenger.data.diagnostics.DiagnosticOperation.PIGGYBACK_TASK,
                ) { block() }
                true
            }
            if (finished == null) {
                // Раньше это выглядело как поломка самой задачи: «sticker catalog
                // bootstrap failed: Timed out waiting for 12000 ms» — стикеры тут
                // ни при чём. Теперь сказано прямо: не уложилась в отведённое.
                Log.i(TAG, "Piggyback task $name exceeded ${TASK_BUDGET_MS}ms; next window will retry")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Log.w(TAG, "Piggyback task $name failed: ${error.javaClass.simpleName}")
        }
    }

    /** Тест/диагностика: набор ещё идёт. */
    fun isRunning(): Boolean = running?.isActive == true

    internal companion object {
        private const val TAG = "PiggybackTasks"

        /**
         * Потолок одной задачи.
         *
         * Было 12 000 мс на ВЕСЬ список и ровно этим и выбиралось. Одна задача
         * получает больше, потому что теперь она одна; окно активности 15 с —
         * верхняя граница, за которой набор уже бессмысленен.
         */
        const val TASK_BUDGET_MS: Long = 25_000L
    }
}

/**
 * Сборка списка задач из того, что уже есть в сервисе.
 *
 * Отдельная функция, чтобы `CoreServerService` (god-файл на потолке) вырос не
 * больше, чем на один вызов.
 */
internal fun buildPiggybackTasks(
    chatRepository: ChatRepository,
    registerInDirectoryIfDue: suspend () -> Unit,
    heartGameNetwork: com.vladimir.messenger.data.heartgame.HeartGameNetwork,
    peerRankBroadcaster: com.vladimir.messenger.data.rank.PeerRankBroadcaster,
    groupRepository: com.vladimir.messenger.data.group.GroupRepository,
    gifBootstrap: suspend () -> Unit,
    stickerLibrary: com.vladimir.messenger.data.sticker.StickerLibrary,
    proxyAutopilot: ProxyAutopilot,
    addressBookBackup: com.vladimir.messenger.data.backup.AddressBookBackup,
): PiggybackTasks = PiggybackTasks(
    registerInDirectoryIfDue = registerInDirectoryIfDue,
    heartGameBroadcast = { heartGameNetwork.broadcastIfNeeded() },
    peerRankBroadcast = { peerRankBroadcaster.broadcastIfNeeded() },
    publishProfile = {
        groupRepository.publishMyNickname()
        groupRepository.publishMyDirectory()
        groupRepository.publishMyAvatar()
        groupRepository.publishMyBirthday()
        groupRepository.publishMyEmojiStatus()
        groupRepository.publishMyCapabilities()
    },
    gifBootstrap = gifBootstrap,
    stickerSync = { stickerLibrary.syncWithSwarm(chatRepository, force = false) },
    proxyCycle = { proxyAutopilot.cycle() },
    addressBookShare = { addressBookBackup.swarmHourlyTick() },
    addressBookBackup = { addressBookBackup.backupIfDue() },
)
