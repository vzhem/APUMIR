#!/usr/bin/env python3
"""Контракт общей карточки профиля: она одна и ничего не теряет.

Зачем. Владелец, 01.01.2027 (два скриншота): в таблице лидеров карточка
участника открывалась вообще без кнопок («Кнопка добавить в друзья
потерялась»), а в списке «Приглашённые друзья» не было видно, кто уже VIP.
Причина не в самой карточке — она одна на всё приложение (`PeerProfileSheet`),
а в том, что каждый вызывающий сам решал, какой набор действий передать; экран
«Ранги и возможности» звал `HeartGameSettings()` без колбэков навигации, и
кнопки молча пропадали.

Что держит этот контракт:
  1) навигационные колбэки таблицы лидеров обязательны (не имеют значения по
     умолчанию) — забыть их теперь не даст компилятор;
  2) «Ранги и возможности» передают оба колбэка в `HeartGameSettings`;
  3) общий хост `PeerProfileCardHost` собирает VIP, присутствие, сердечки,
     анти-рейтинг и контактность сам, а «Написать» и «Добавить в контакт»
     отдаёт всегда (кнопка не исчезает, а становится серой «Уже в контактах»);
  4) список «Приглашённые друзья» показывает VIP-значок и открывает ту же
     общую карточку;
  5) `PeerRankStore` доступен через entry point (иначе VIP в карточке неоткуда
     взять);
  6) узел сравнивается с VIP-множеством в каноническом виде (регистр не
     должен «разжаловать» элиту).

Запуск: python3 scripts/ci/check-peer-profile-card.py
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"


def read(path):
    return path.read_text(encoding="utf-8")


def signature(text, name):
    """Тело объявления функции: от `fun name(` до следующей функции верхнего уровня."""
    start = text.index("fun " + name + "(")
    tail = text[start:]
    nxt = re.search(r"\n(?:@Composable\n)?(?:private |internal |public )?(?:suspend )?fun ", tail[1:])
    return tail[: nxt.start() + 1] if nxt else tail


class PeerProfileCardContracts(unittest.TestCase):
    def test_leaderboard_navigation_callbacks_are_required(self):
        # Раньше `onOpenChat`/`onAddContact` были необязательными с null по
        # умолчанию: экран, забывший их, получал карточку без кнопок.
        ui = read(SRC / "ui/components/HeartGameSettings.kt")
        settings = signature(ui, "HeartGameSettings")
        self.assertIn("onOpenChat: (chatId: String, contactName: String, contactId: String) -> Unit,",
                      settings, "навигация в таблицу лидеров снова необязательна")
        self.assertIn("onAddContact: (peerId: String, peerName: String) -> Unit,", settings)
        self.assertNotRegex(settings, r"onOpenChat:.*\? = null",
                            "колбэк «Написать» вернулся к значению по умолчанию")
        self.assertNotRegex(settings, r"onAddContact:.*\? = null",
                            "колбэк «Добавить» вернулся к значению по умолчанию")
        dialog = signature(ui, "HeartGameLeaderboardDialog")
        self.assertIn("onOpenChat: (chatId: String, contactName: String, contactId: String) -> Unit,", dialog)
        self.assertIn("onAddContact: (peerId: String, peerName: String) -> Unit,", dialog)
        self.assertNotIn("onOpenChat?.let", ui, "карточка снова строится только при наличии колбэка")

    def test_rank_screen_passes_navigation_into_heart_game(self):
        # Экран «Ранги и возможности» — тот самый, со скриншота владельца.
        screen = read(SRC / "ui/screens/settings/RankBenefitsScreen.kt")
        self.assertIn("onOpenChat = onOpenPeerChat", screen)
        self.assertIn("onAddContact = onAddPeerContact", screen)
        # Проверяем код без комментариев: в пояснении к правке сам дефект
        # назван по имени, и наивная проверка ловила бы собственный текст.
        code = "\n".join(
            line for line in screen.splitlines() if not line.lstrip().startswith("*")
            and not line.lstrip().startswith("//") and not line.lstrip().startswith("/*")
        )
        self.assertNotIn("HeartGameSettings()", code,
                         "экран снова зовёт игровой блок без навигации: кнопки пропадут")
        sig = signature(screen, "RankBenefitsScreen")
        self.assertIn("onOpenPeerChat: (chatId: String, contactName: String, contactId: String) -> Unit,",
                      sig, "переход в чат из карточки снова необязателен")
        self.assertIn("onAddPeerContact: (peerId: String, peerName: String) -> Unit,", sig)
        self.assertNotRegex(sig, r"onAddPeerContact:.*= \{ _, _ -> \}",
                            "у «Добавить в контакт» снова есть пустое значение по умолчанию")

    def test_settings_screen_requires_both_navigation_callbacks(self):
        screen = read(SRC / "ui/screens/settings/SettingsScreen.kt")
        self.assertNotIn("onAddContact: ((peerId: String, peerName: String) -> Unit)? = null", screen,
                         "в настройках «Добавить в контакт» снова необязательно")

    def test_shared_host_collects_profile_data_and_keeps_actions(self):
        host = read(SRC / "ui/components/PeerProfileCardHost.kt")
        for marker in (
            "fun PeerProfileCardHost(",
            "onOpenChat: (chatId: String, contactName: String, contactId: String) -> Unit,",
            "onAddContact: (peerId: String, peerName: String) -> Unit,",
            ".peerRankStore()",
            "rememberVipNode(",
            "rememberPeerOnline(context, nodeId)",
            "heartRepository()",
            "hearts?.observeCount(nodeId)",
            "hearts?.observeAntiState(nodeId)",
            "hearts?.toggleAntiRating(nodeId)",
            "peerActions.openChat(nodeId, name)",
            "messageEnabled = true",
        ):
            self.assertIn(marker, host, "в общей карточке пропал кусок: " + marker)
        # «Добавить в контакт» не гаснет у того, кто уже в адресной книге: она
        # серая «Уже в контактах», как в группах и каналах, а не исчезает.
        self.assertNotIn("if (!knownContacts)", host,
                         "«Добавить в контакт» снова пропадает у контакта")
        self.assertNotIn("onAddContact = if (!isSelf && onAddContact != null)", host)
        self.assertIn("onAddContact = if (!isSelf)", host)
        # VIP-сверка канонизирует узел: регистр не должен «разжаловать» элиту.
        self.assertIn("RankWire.canonicalNodeId(nodeId)", host)

    def test_leaderboard_and_invitees_use_the_shared_card(self):
        ui = read(SRC / "ui/components/HeartGameSettings.kt")
        self.assertIn("PeerProfileCardHost(", ui,
                      "таблица лидеров снова собирает карточку по-своему")
        self.assertNotIn("PeerProfileSheet(", ui,
                         "таблица лидеров снова рисует свою карточку мимо общего хоста")
        self.assertIn("rememberVipNodeIds()", ui)
        self.assertIn("ApuVipBadge(compact = true)", ui,
                      "VIP-значок пропал из таблицы лидеров")

        invitees = read(SRC / "ui/screens/settings/ConfirmedFriendsDialog.kt")
        self.assertIn("PeerProfileCardHost(", invitees,
                      "«Приглашённые друзья» снова открывают не общую карточку")
        self.assertNotIn("PeerProfileSheet(", invitees)
        self.assertIn("rememberVipNodeIds()", invitees, "VIP пропал из списка приглашённых")
        self.assertIn("ApuVipBadge(compact = true)", invitees,
                      "VIP-значок не показан в списке приглашённых")
        self.assertIn("isVipNode(invitee, vipNodeIds)", invitees)
        # Кнопка «Добавить» у контакта больше не выключается в null.
        self.assertNotIn("onAddContact = if (!isContactNow)", invitees,
                         "«Добавить в контакт» снова исчезает у того, кто уже в контактах")

    def test_peer_rank_store_is_reachable_from_composable_entry_point(self):
        main = read(SRC / "MainActivity.kt")
        self.assertIn("fun peerRankStore(): com.vladimir.messenger.data.rank.PeerRankStore", main,
                      "VIP-поток недоступен из Compose: карточка не узнает элиту")

    def test_other_cards_keep_presence_and_messaging(self):
        # Карточка канала раньше писала «в сети» всегда — присутствие должно
        # быть настоящим, как в группе.
        channel = read(SRC / "ui/screens/channels/ChannelPeerProfileDialog.kt")
        self.assertIn("rememberPeerOnline(context, peerId)", channel)
        self.assertNotIn("isOnline = true,", channel,
                         "карточка канала снова всегда «в сети»")
        self.assertIn("messageEnabled = true", channel,
                      "постороннему автору канала снова нельзя написать")
        # Все места, где рисуется общая карточка, передают «Написать».
        for relative in (
            "ui/screens/groups/GroupPeerProfileDialog.kt",
            "ui/screens/channels/ChannelPeerProfileDialog.kt",
            "ui/screens/chat/DirectPeerProfileDialogs.kt",
        ):
            text = read(SRC / relative)
            self.assertIn("onMessage = ", text, relative)
            self.assertIn("onAddContact = ", text, relative)
            self.assertIn("PeerProfileSheet(", text, relative)


if __name__ == "__main__":
    unittest.main(verbosity=2)
