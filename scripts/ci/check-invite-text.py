#!/usr/bin/env python3
"""Контракт приглашения: простое, как у топовых мессенджеров, и без личного в ссылке.

Владелец 2026-10-30 (скрин приглашения в Telegram): «Сделай проще приглашение,
как у топовых мессенджеров» и «`vzhem` и `1985` — личная информация, в видимом
тексте их быть не должно».

Что проверяем:

1. Текст приглашения живёт одной чистой функцией (`util/InviteText.kt`) и это
   одно предложение плюс ссылка отдельной строкой: без «вставь ссылку»,
   без «Скачать APU», без установочной ссылки в тексте (файл приложен ниже).
2. В адресе сервиса нет личных данных: хост берётся из `data.link.ServiceHost`
   и равен `p2p-relay.apuchat.workers.dev`.
3. Хост совпадает везде, где Android и Rust не умеют ссылаться на Kotlin:
   `AndroidManifest.xml` (intent-filter) и `rust-core` (мост MQTT).
4. Старого поддомена (`1985vzhem.workers.dev`) не осталось ни в одном месте.
5. Правило проверено JVM-тестом `InviteTextTest`.
6. Контракт включён в сборку релиза.
"""
import json
import re
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"
NEW_HOST = "p2p-relay.apuchat.workers.dev"
OLD_HOST_PATTERN = re.compile(r"1985vzhem\.workers\.dev")


def read(path):
    return path.read_text(encoding="utf-8")


def code_only(source):
    """Без комментариев: в пояснениях слова прошлых версий остаются нарочно."""
    source = re.sub(r"/\*.*?\*/", "", source, flags=re.S)
    return "\n".join(line.split("//")[0] for line in source.splitlines())


class InviteTextContractTest(unittest.TestCase):
    def setUp(self):
        self.text = code_only(read(MAIN / "util/InviteText.kt"))
        self.app_share = code_only(read(MAIN / "util/AppShare.kt"))
        self.host = read(MAIN / "data/link/ServiceHost.kt")

    def test_the_invite_is_one_sentence_and_one_link(self):
        self.assertIn('"Привет! Это $who. Я в APU — давай общаться.\\n\\n"', self.text)
        self.assertIn("fun personal(", self.text)

    def test_the_invite_carries_no_instructions_and_no_install_line(self):
        for forbidden in ("вставь", "вставьте", "Добавь меня в контакты", "Скачать APU", "скачай"):
            self.assertNotIn(forbidden, self.text, "в тексте приглашения лишняя инструкция")
        # Установочной ссылки в тексте нет: APK приложен к сообщению ниже.
        self.assertNotIn("/update/apk", self.text)

    def test_app_share_uses_the_shared_text(self):
        self.assertIn("InviteText.personal(displayName, contactLink)", self.app_share)
        self.assertIn("InviteText.community(", self.app_share)
        self.assertNotIn("Добавь меня в контакты", self.app_share)

    def test_the_service_host_has_no_personal_data(self):
        host_value = re.search(r'const val HOST = "([^"]+)"', self.host)
        self.assertIsNotNone(host_value)
        self.assertEqual(NEW_HOST, host_value.group(1))
        self.assertNotIn("vzhem", host_value.group(1))
        self.assertNotIn("1985", host_value.group(1))

    def test_every_place_that_cannot_read_kotlin_uses_the_same_host(self):
        manifest = read(ROOT / "android-app/app/src/main/AndroidManifest.xml")
        self.assertIn('android:host="' + NEW_HOST + '"', manifest)
        rust = read(ROOT / "rust-core/src/network/mqtt_transport.rs")
        self.assertIn("wss://" + NEW_HOST + "/mqtt", rust)

    def test_the_old_personal_subdomain_is_gone(self):
        offenders = []
        for base in (
            ROOT / "android-app/app/src/main",
            ROOT / "android-app/app/src/test",
            ROOT / "rust-core/src",
            ROOT / "tools/worker",
        ):
            for path in base.rglob("*"):
                if path.suffix not in {".kt", ".xml", ".rs", ".py", ".ps1", ".js", ".mjs"}:
                    continue
                # UpdateLinksTest держит адрес прежнего домена нарочно: это
                # пример ответа, который приложение обязано отвергнуть.
                if path.name == "UpdateLinksTest.kt":
                    continue
                if OLD_HOST_PATTERN.search(read(path)):
                    offenders.append(str(path.relative_to(ROOT)))
        self.assertEqual([], offenders, "старый личный поддомен остался в коде")

    def test_the_service_never_hands_out_a_link_on_a_previous_domain(self):
        # Владелец 2026-10-30: ответ сервиса принёс apk_url прежнего домена —
        # адрес лежал в кэше вместе с версией. Теперь адрес собирается от
        # домена текущего запроса, а в кэш не попадает вовсе.
        worker = read(ROOT / "tools/worker/p2p_relay_worker.js")
        self.assertIn("function withCurrentApkUrl(cached, request)", worker)
        self.assertIn('payload.apk_url = new URL("/update/apk", request.url).toString();', worker)
        self.assertIn("delete stored.apk_url;", worker)
        # Один вход в кэш — последняя надежда после двух сетевых попыток.
        self.assertEqual(1, len(re.findall(r"await serveLatestCache\(request, env, ", worker)))

    def test_a_stale_version_cannot_stick_because_of_github_limits(self):
        # Владелец 2026-10-30: сервис отдавал версию недельной давности, хотя
        # релизы выходили каждый день. Лимит GitHub API не должен замораживать
        # номер версии: настоящий тег берём редиректом /releases/latest.
        worker = read(ROOT / "tools/worker/p2p_relay_worker.js")
        self.assertIn("async function latestTagFromRedirect()", worker)
        self.assertIn('redirect: "manual"', worker)
        self.assertIn("const tag = await latestTagFromRedirect();", worker)
        self.assertIn('"X-Apu-Cache": "redirect"', worker)

    def test_the_app_downloads_only_from_our_host(self):
        checker = read(MAIN / "service/UpdateChecker.kt")
        self.assertIn("UpdateLinks.apkDownloadUrl(", checker)
        links = read(MAIN / "service/UpdateLinks.kt")
        self.assertIn("if (!parsed.host.equals(ServiceHost.HOST, ignoreCase = true)) return fallback",
                      links)
        self.assertIn("if (!parsed.scheme.equals(\"https\", ignoreCase = true)) return fallback", links)

    def test_the_worker_serves_readable_russian(self):
        # 2026-10-30: воркер задеплоили, вставив файл через буфер обмена Windows
        # PowerShell 5.1. Get-Content без -Encoding прочитал UTF-8 как ANSI, и
        # страницы приглашений показывали «РћС‚РєСЂС‹С‚СЊ РІ APU». Файл в
        # репозитории обязан оставаться чистым UTF-8, а JSON - с charset.
        worker_path = ROOT / "tools/worker/p2p_relay_worker.js"
        raw = worker_path.read_bytes()
        self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), "BOM ломает вставку в дашборд")
        text = raw.decode("utf-8")  # иначе исключение: файл перекодирован
        for marker in ("Открыть в APU", "счётчики сбрасываются при спячке объекта"):
            self.assertIn(marker, text)
        self.assertNotIn("\ufffd", text, "в воркере битые символы")
        self.assertNotIn("РЎ", text, "в воркере мойибаке вместо русского текста")
        self.assertIn('"Content-Type": "application/json; charset=utf-8"', text)

    def test_the_rule_has_a_unit_test(self):
        test = read(
            ROOT / "android-app/app/src/test/java/com/vladimir/messenger/util/InviteTextTest.kt"
        )
        self.assertIn("`the invite carries no instructions and no install line`", test)
        self.assertIn("`the invite shows no personal data in the visible text`", test)
        links_test = read(
            ROOT / "android-app/app/src/test/java/com/vladimir/messenger/service/UpdateLinksTest.kt"
        )
        self.assertIn("`a link from the previous domain is replaced`", links_test)

    def test_contract_is_wired_into_release_build(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-invite-text.py", workflow)


class InviteExistingMemberContractTest(unittest.TestCase):
    """Группы, где абонент уже состоит, видны серыми и не выбираются.

    Владелец 2026-12-24 (скриншот «Пригластить Server3»): «Нужно чтобы
    нельзя было пригласить в группы которые абонент уже состоит», затем
    уточнение: «Да такие группы должны быть видны серыми в которых абонент
    уже состоит». Список показывает такие группы серыми (признак
    peerIsMember), выбрать их нельзя, отправка повторно проверяет состав.
    И там же: в профиле человека — кнопка «Общие группы и каналы» со
    списком, где мы состоим одновременно.
    """

    DAO = MAIN / "data/local/dao/GroupDao.kt"
    CHAT_VM = MAIN / "ui/screens/chat/ChatCommunityInviteViewModel.kt"
    CHAT_DIALOG = MAIN / "ui/screens/chat/ChatCommunityInviteDialog.kt"
    CONTACTS_VM = MAIN / "ui/screens/contacts/ContactsViewModel.kt"
    CONTACTS_SCREEN = MAIN / "ui/screens/contacts/ContactsScreen.kt"
    PROFILE_SHEET = MAIN / "ui/components/PeerProfileSheet.kt"
    COMMON_GROUPS = MAIN / "ui/components/PeerCommonGroups.kt"

    def query_for(self, method):
        """SQL из @Query перед fun method( — и suspend, и Flow-возвращающий."""
        source = self.DAO.read_text(encoding="utf-8")
        end = source.index("fun " + method + "(")
        start = source.rfind("@Query(", 0, end)
        literals = re.findall(r'"(?:[^"\\]|\\.)*"', source[start:end])
        return "".join(json.loads(literal) for literal in literals)

    def test_dao_query_marks_groups_where_the_peer_is_a_member(self):
        dao = read(self.DAO)
        self.assertIn("data class InvitableGroupForPeer(", dao)
        self.assertIn("fun observeInvitableFor(nodeId: String): Flow<List<InvitableGroupForPeer>>", dao)
        sql = self.query_for("observeInvitableFor")
        self.assertIn("AS peerIsMember", sql)
        self.assertIn("EXISTS (SELECT 1 FROM group_members m WHERE m.groupId = groups.id", sql)
        self.assertIn("m.nodeId = :nodeId COLLATE NOCASE", sql)

    def test_the_query_behaves_against_real_sqlite(self):
        db = sqlite3.connect(":memory:")
        db.row_factory = sqlite3.Row
        db.executescript(
            """
            CREATE TABLE groups(id TEXT PRIMARY KEY, title TEXT, isLeft INTEGER, inviteSlug TEXT);
            CREATE TABLE group_members(groupId TEXT, nodeId TEXT, isBanned INTEGER);
            """
        )
        db.executemany("INSERT INTO groups VALUES(?,?,?,?)", [
            ("in", "Где состоит", 0, "slug-in"),
            ("banned", "Где забанен", 0, "slug-banned"),
            ("free", "Свободная", 0, "slug-free"),
            ("left", "Покинутая", 1, "slug-left"),
            ("noslug", "Без ссылки", 0, ""),
            ("other", "Другой участник", 0, "slug-other"),
            ("case", "Регистр узла", 0, "slug-case"),
            ("zed", "Я", 0, "slug-zed"),
        ])
        db.executemany("INSERT INTO group_members VALUES(?,?,?)", [
            ("in", "pk_peer", 0),
            ("banned", "pk_peer", 1),
            ("other", "pk_someone_else", 0),
            ("case", "PK_PEER", 0),  # тот же узел в другом регистре
            ("zed", "pk_peer", 0),
        ])
        rows = [(row["id"], row["peerIsMember"]) for row in
                db.execute(self.query_for("observeInvitableFor"), {"nodeId": "pk_peer"})]
        # Видны ВСЕ группы со ссылкой (кроме покинутой), но у «своих» стоит
        # признак — диалог покажет их серыми. Порядок — по названию.
        self.assertEqual(
            [("banned", 1), ("in", 1), ("other", 0), ("case", 1), ("free", 0), ("zed", 1)],
            rows,
        )
        db.close()

    def test_both_invite_dialogs_show_member_groups_gray_and_disabled(self):
        chat_vm = read(self.CHAT_VM)
        self.assertIn("fun availableFor(peerId: String): Flow<List<InvitableGroupForPeer>?>", chat_vm)
        self.assertIn("groups.observeInvitableFor(peerId.trim())", chat_vm)
        chat_dialog = read(self.CHAT_DIALOG)
        self.assertIn("vm.availableFor(peerId)", chat_dialog)
        # Строка участника: видна, но выбрать нельзя.
        self.assertIn("val member = row.peerIsMember", chat_dialog)
        self.assertIn("val enabled = !sending && !member", chat_dialog)
        self.assertIn("chat_invite_already_member", chat_dialog)
        contacts_vm = read(self.CONTACTS_VM)
        self.assertIn("fun invitableGroupsFor(contactId: String): Flow<List<InvitableGroup>?>", contacts_vm)
        self.assertIn("alreadyMember = row.peerIsMember", contacts_vm)
        contacts_screen = read(self.CONTACTS_SCREEN)
        self.assertIn("viewModel.invitableGroupsFor(contact.id)", contacts_screen)
        self.assertIn("val member = group.alreadyMember", contacts_screen)
        self.assertIn("clickable(enabled = !member)", contacts_screen)
        self.assertIn("chat_invite_already_member", contacts_screen)
        # Пустой список снова означает только «групп нет вовсе».
        self.assertIn("contacts_no_invite_groups", chat_dialog)
        self.assertIn("contacts_no_invite_groups", contacts_screen)

    def test_sending_rechecks_membership_instead_of_trusting_the_open_dialog(self):
        chat_vm = read(self.CHAT_VM)
        self.assertIn(".filter { groups.getMember(it.id, peerId) == null }", chat_vm)
        contacts_vm = read(self.CONTACTS_VM)
        self.assertIn("val invitable = groupIds.filter { groupDao.getMember(it, contactId) == null }", contacts_vm)

    def test_the_gray_row_label_is_translated_to_english(self):
        ru = read(ROOT / "android-app/app/src/main/res/values/strings.xml")
        en = read(ROOT / "android-app/app/src/main/res/values-en/strings.xml")
        self.assertIn('name="chat_invite_already_member"', ru)
        self.assertIn('name="chat_invite_already_member"', en)
        self.assertNotIn("contacts_no_invite_groups_for_peer", ru)

    def test_the_profile_has_a_common_groups_button(self):
        # Владелец 2026-12-24: «добавить кнопку через которую можно было зайти
        # и посмотреть общий список групп и каналов в котором я и он состоим
        # одновременно».
        dao = read(self.DAO)
        self.assertIn("fun observeCommonWith(myNodeId: String, peerNodeId: String): Flow<List<GroupEntity>>", dao)
        sql = self.query_for("observeCommonWith")
        self.assertIn("g.isLeft = 0", sql)
        self.assertIn("m.nodeId = :peerNodeId COLLATE NOCASE AND m.isBanned = 0", sql)
        # Мой собственный бан исключает группу из общих.
        self.assertIn("me.nodeId = :myNodeId COLLATE NOCASE AND me.isBanned = 1", sql)
        sheet = read(self.PROFILE_SHEET)
        self.assertIn("PeerCommonGroupsButton(contactId = contactId, contactName = name, isSelf = isSelf, onBeforeNavigate = onDismiss)", sheet)
        self.assertIn("isSelf: Boolean = false", sheet)
        common = read(self.COMMON_GROUPS)
        self.assertIn("fun PeerCommonGroupsButton(", common)
        self.assertIn("onBeforeNavigate: () -> Unit = {}", common)
        self.assertIn("if (isSelf || contactId.isBlank()) return", common)
        ru = read(ROOT / "android-app/app/src/main/res/values/strings.xml")
        en = read(ROOT / "android-app/app/src/main/res/values-en/strings.xml")
        for name in ("pps_common_groups", "pps_common_groups_count", "pps_common_groups_empty"):
            self.assertIn('name="' + name + '"', ru)
            self.assertIn('name="' + name + '"', en)

    def test_tapping_a_common_group_opens_that_group_or_channel(self):
        # Владелец 2026-12-24: «Нужно чтобы когда нажимаешь на группу или
        # канал чтобы переходил в группу или канал».
        common = read(self.COMMON_GROUPS)
        self.assertIn("openCommunity(context, group.id)", common)
        self.assertIn("onBeforeNavigate()", common)
        self.assertIn("private fun openCommunity(context: Context, communityId: String)", common)
        self.assertIn("Intent(context, MainActivity::class.java)", common)
        self.assertIn("NotificationHelper.EXTRA_CHAT_ID, communityId", common)
        sheet = read(self.PROFILE_SHEET)
        self.assertIn("onBeforeNavigate = onDismiss", sheet)
        # Сам путь «открыть по id» — тот же, что у тапа по уведомлению:
        # MainActivity singleTask принимает onNewIntent, NavGraph по базе
        # решает, группа это или канал. Держим цепочку целиком.
        nav_graph = read(MAIN / "ui/navigation/NavGraph.kt")
        self.assertIn("pendingChatLink", nav_graph)
        self.assertIn("notificationCommunityRoutes(chatId, topicId, group.isChannel)", nav_graph)
        routes = read(MAIN / "ui/navigation/NotificationCommunityNavigation.kt")
        self.assertIn("isChannel -> listOf(Screen.Channel.createRoute(communityId))", routes)
        self.assertIn("else -> listOf(Screen.GroupChat.createRoute(communityId))", routes)

    def test_the_common_groups_dialog_can_invite_to_a_community(self):
        # Владелец 2026-12-24 (скриншот «Нет общих групп и каналов»):
        # «Нужно добавить кнопку пригласить в сообщество».
        common = read(self.COMMON_GROUPS)
        self.assertIn("pps_invite_community", common)
        self.assertIn("ProfileCommunityInviteDialog(", common)
        # Диалог выбора — тот же список с серыми «уже состоит».
        self.assertIn("fun invitableFor(peerId: String): Flow<List<InvitableGroupForPeer>?>", common)
        self.assertIn("val member = row.peerIsMember", common)
        self.assertIn("chat_invite_already_member", common)
        self.assertIn("MAX_CHAT_COMMUNITY_INVITES", common)
        # Отправка — конвертом «Вступить»/«Подписаться», как из контактов,
        # и с повторной проверкой состава.
        self.assertIn("GroupInviteRequestWire.build(invites)", common)
        self.assertIn("val invitable = ids.filter { groupDao.getMember(it, contactId) == null }", common)
        self.assertIn("chatRepository.getOrCreateChat(contactId, contactName)", common)
        self.assertIn("chatRepository.sendMessage(chat.id, contactId, envelope).isSuccess", common)
        ru = read(ROOT / "android-app/app/src/main/res/values/strings.xml")
        en = read(ROOT / "android-app/app/src/main/res/values-en/strings.xml")
        self.assertIn('name="pps_invite_community"', ru)
        self.assertIn('name="pps_invite_community"', en)

    def test_the_invite_rule_and_the_profile_button_are_wired_into_release_build(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-invite-text.py", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
