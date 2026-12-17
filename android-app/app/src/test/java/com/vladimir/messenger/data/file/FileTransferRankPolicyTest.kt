package com.vladimir.messenger.data.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTransferRankPolicyTest {

    @Test
    fun exactReferralThresholdsSelectExpectedRanks() {
        val expected = listOf(
            0 to "Гость",
            1 to "Первый связной",
            3 to "Круг друзей",
            10 to "Проводник",
            20 to "Организатор",
            30 to "Навигатор",
            50 to "Амбассадор",
            100 to "Строитель сообщества",
            200 to "Хранитель сети",
            300 to "Маяк APU",
            500 to "Лидер сообщества",
            700 to "Легенда APU",
            1000 to "Создатель сети",
        )
        expected.forEach { (count, name) ->
            assertEquals(name, FileTransferRankPolicy.entitlement(count).rankName)
        }
        assertEquals("Первый связной", FileTransferRankPolicy.entitlement(2).rankName)
        assertEquals("Создатель сети", FileTransferRankPolicy.entitlement(10_000).rankName)
    }

    @Test
    fun attachmentSendingOpensAtThirdQualifiedReferral() {
        // Раньше медиа отправлялось на любом ранге. Решение владельца от
        // 2026-08-27: до «Круга друзей» доступен только текст.
        listOf(0, 1, 2).forEach { rank ->
            assertThrows(IllegalStateException::class.java) {
                FileTransferRankPolicy.requireCanSend(rank, "image/jpeg", 1)
            }
            assertFalse(FileTransferRankPolicy.canSendAttachments(rank))
        }
        canSend(3, "image/jpeg", 1)
        canSend(3, "application/pdf", 1)
        canSend(1_000, "image/gif", 1)
        assertTrue(FileTransferRankPolicy.canSendAttachments(3))
        // Видео — отдельный, более высокий порог (решение владельца 2026-11-03).
        assertThrows(IllegalStateException::class.java) {
            FileTransferRankPolicy.requireCanSend(3, "video/mp4", 1)
        }
        canSend(10, "video/mp4", 1)
    }

    @Test
    fun refusalMessageExplainsWhatIsMissing() {
        val failure = assertThrows(IllegalStateException::class.java) {
            FileTransferRankPolicy.requireCanSend(1, "image/gif", 1)
        }
        val message = failure.message.orEmpty()
        assertTrue(message.contains("Круг друзей"))
        assertTrue(message.contains("Текстовые сообщения доступны"))

        // Видео объясняет свой, более высокий ранг — иначе человек ищет
        // несуществующую проблему на «Круге друзей».
        val videoFailure = assertThrows(IllegalStateException::class.java) {
            FileTransferRankPolicy.requireCanSend(3, "video/mp4", 1)
        }
        val videoMessage = videoFailure.message.orEmpty()
        assertTrue(videoMessage.contains("Проводник"))
        assertTrue(videoMessage.contains("10"))
    }

    @Test
    fun rankDoesNotCapFileBytes() {
        // Ранг открывает саму отправку, но размер не ограничивает никогда.
        val mib = 1024L * 1024
        canSend(3, "image/png", Long.MAX_VALUE)
        canSend(3, "application/zip", 10 * mib + 1)
        // Видео открывается с «Проводника», но размер и там не ограничен.
        canSend(10, "video/mp4", Long.MAX_VALUE)
        assertEquals("Проводник", FileTransferRankPolicy.entitlement(10).rankName)
    }

    @Test
    fun unknownMimeIsConservativelyTreatedAsGenericFile() {
        assertEquals(
            FileTransferRankPolicy.Category.FILE,
            FileTransferRankPolicy.categoryFor("application/octet-stream"),
        )
        canSend(3, "application/octet-stream", 1)
        assertThrows(IllegalStateException::class.java) {
            FileTransferRankPolicy.requireCanSend(2, "application/octet-stream", 1)
        }
    }

    @Test
    fun groupAndChannelCreationUnlockAtTen() {
        assertTrue(!FileTransferRankPolicy.canCreateGroup(9))
        assertTrue(FileTransferRankPolicy.canCreateGroup(10))
        assertTrue(FileTransferRankPolicy.canCreateGroup(1_000))
        assertTrue(!FileTransferRankPolicy.canCreateChannel(9))
        assertTrue(FileTransferRankPolicy.canCreateChannel(10))
        assertTrue(FileTransferRankPolicy.canCreateChannel(1_000))
    }

    @Test
    fun automaticProxyUnlocksAtTenAndManualAtOne() {
        assertTrue(!FileTransferRankPolicy.canUseAutomaticProxy(9))
        assertTrue(FileTransferRankPolicy.canUseAutomaticProxy(10))
        assertTrue(FileTransferRankPolicy.canUseAutomaticProxy(1_000))
        // Прокси временно выключены и не рекламируются на экране рангов,
        // хотя пороги политики сохраняются для будущего включения.
        assertTrue("Автосбор и автоматический выбор прокси" !in
            FileTransferRankPolicy.entitlement(9).unlockedFeatureSummary())
        assertTrue("Автосбор и автоматический выбор прокси" !in
            FileTransferRankPolicy.entitlement(10).unlockedFeatureSummary())
        assertTrue(!FileTransferRankPolicy.canUseManualProxy(0))
        assertTrue(FileTransferRankPolicy.canUseManualProxy(1))
        assertTrue("Ручное добавление прокси" !in
            FileTransferRankPolicy.entitlement(0).unlockedFeatureSummary())
        assertTrue("Ручное добавление прокси" !in
            FileTransferRankPolicy.entitlement(1).unlockedFeatureSummary())
    }

    @Test
    fun freshInstallKeepsBasicCommunicationAndJoining() {
        assertTrue(FileTransferRankPolicy.canSendTextAtAnyRank())
        assertTrue(FileTransferRankPolicy.canJoinGroupsAtAnyRank())
        assertTrue(FileTransferRankPolicy.canJoinChannelsAtAnyRank())
        assertTrue(FileTransferRankPolicy.canReceiveAtAnyRank())
        val base = FileTransferRankPolicy.entitlement(0).unlockedFeatureSummary()
        assertTrue("Текстовые сообщения" in base)
        assertTrue("Вступление в группы и каналы" in base)
        // Приём входящих не ограничивается рангом отправителя или получателя.
        assertTrue("Получение файлов, фото и видео" in base)
        // А отправка до «Круга друзей» закрыта, поэтому в списке её нет.
        assertTrue("Отправка фото" !in base)
        assertTrue("Отправка файлов" !in base)
        assertTrue("Отправка видео" !in base)
        assertTrue("Создание групп" !in base)
        assertTrue("Создание каналов" !in base)
    }

    @Test
    fun attachmentSendingAppearsInSummaryFromThirdRank() {
        val second = FileTransferRankPolicy.entitlement(2).unlockedFeatureSummary()
        assertTrue("Отправка файлов" !in second)
        val circle = FileTransferRankPolicy.entitlement(3).unlockedFeatureSummary()
        assertTrue("Отправка фото" in circle)
        assertTrue("Отправка файлов" in circle)
        assertTrue("Голосовые сообщения" in circle)
        // Видео на «Круге друзей» ещё закрыто — оно в списке «Проводника».
        assertTrue("Отправка видео" !in circle)
        assertTrue("Отправка видео" in FileTransferRankPolicy.entitlement(10).unlockedFeatureSummary())
    }

    @Test
    fun rankSummariesDescribeCommunityUnlocks() {
        val conductor = FileTransferRankPolicy.entitlement(10).unlockedFeatureSummary()
        assertTrue("Создание групп" in conductor)
        assertTrue("Создание каналов" in conductor)
        // С «Проводника» открыто всё: у «Навигатора» тот же полный список.
        val navigator = FileTransferRankPolicy.entitlement(30).unlockedFeatureSummary()
        assertEquals(conductor, navigator)
    }

    @Test
    fun vipStartsAtTheTenthRank() {
        // Решение владельца от 2026-10-07: «Нужно чтобы ранг 10 Проводник уже
        // был VIP». Десятка - «Проводник»: он уже VIP, а девятка - ещё нет.
        assertFalse(FileTransferRankPolicy.entitlement(9).isVip)
        assertTrue(FileTransferRankPolicy.entitlement(10).isVip)
        assertTrue(FileTransferRankPolicy.entitlement(20).isVip)
        assertTrue(FileTransferRankPolicy.entitlement(1_000).isVip)
        assertFalse(FileTransferRankPolicy.isVip(0))
        assertTrue(FileTransferRankPolicy.isVip(10))
        assertTrue(FileTransferRankPolicy.isVip(FileTransferRankPolicy.vipMinimumReferrals))
        // Порог и ступень элиты совпадают: VIP начинается ровно с «Проводника».
        assertEquals(10, FileTransferRankPolicy.vipMinimumReferrals)
        assertTrue(FileTransferRankPolicy.tiers.first { it.isVip }.rankName == "Проводник")
    }

    @Test
    fun tierSplitKeepsEveryRankExactlyOnce() {
        val regular = FileTransferRankPolicy.regularTiers
        val vip = FileTransferRankPolicy.vipTiers
        // Разделение не должно терять или дублировать ступени: список рангов на
        // экране строится именно из этих двух половин.
        assertEquals(FileTransferRankPolicy.tiers.size, regular.size + vip.size)
        assertEquals(
            FileTransferRankPolicy.tiers.map { it.minimumQualifiedReferrals },
            (regular + vip).map { it.minimumQualifiedReferrals }.sorted(),
        )
        assertTrue(regular.none { it.isVip })
        assertTrue(vip.all { it.isVip })
        assertEquals("Круг друзей", regular.last().rankName)
        assertEquals("Проводник", vip.first().rankName)
        assertEquals("Создатель сети", vip.last().rankName)
    }

    @Test
    fun referralsToVipCountsDownAndStopsAtZero() {
        // Подсказка «осталось N до VIP» не должна показывать отрицательное число.
        assertEquals(10, FileTransferRankPolicy.referralsToVip(0))
        assertEquals(9, FileTransferRankPolicy.referralsToVip(1))
        assertEquals(1, FileTransferRankPolicy.referralsToVip(9))
        assertEquals(0, FileTransferRankPolicy.referralsToVip(10))
        assertEquals(0, FileTransferRankPolicy.referralsToVip(500))
    }

    private fun canSend(referrals: Int, mediaType: String, bytes: Long) {
        FileTransferRankPolicy.requireCanSend(referrals, mediaType, bytes)
    }

}
