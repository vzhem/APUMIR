#!/usr/bin/env bash
# Real Kotlin/JVM history, pin-notice, splash and diagnostics-report regressions,
# without an Android SDK or native core.
# Uses the same Kotlin/coroutines/JUnit versions as the app. All downloads and
# compiled output stay in ignored target/. Requires Java 17+, curl and Python 3.
set -euo pipefail
# Логи Actions из песочницы не выкачиваются: без этой строки при падении
# видно только хвост вывода, а не команду, на которой всё встало.
# Команду печатаем укороченной: у вызова K2JVMCompiler она длиной в 4000
# символов и в хвосте лога занимала ВСЁ место, из-за чего отчёт CI показывал
# только её, а настоящая причина падения (исключение компилятора) не
# помещалась. Полный текст остаётся в логе шага.
trap 'status=$?; echo "chat-history: FAILED at line $LINENO: ${BASH_COMMAND:0:160} (exit $status)" >&2' ERR
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
python3 "$ROOT/scripts/ci/check-deferred-cancel.py"
python3 "$ROOT/scripts/ci/check-delete-read.py"
python3 "$ROOT/scripts/ci/check-story-editor.py"
python3 "$ROOT/scripts/ci/check-chat-header.py"
python3 "$ROOT/scripts/ci/check-heart-game.py"
python3 "$ROOT/scripts/ci/check-story-feedback.py"
python3 "$ROOT/scripts/ci/check-flashlight-alerts.py"
python3 "$ROOT/scripts/ci/check-ipv6-proxy-settings.py"
python3 "$ROOT/scripts/ci/check-device-profile-binding.py"
OUT="$ROOT/target/chat-history-check"
mkdir -p "$OUT/compiler" "$OUT/runtime" "$OUT/classes"
read -r KOTLIN COROUTINES JUNIT < <(python3 - "$ROOT/android-app/gradle/libs.versions.toml" <<'PY'
import re, sys
text = open(sys.argv[1]).read()
print(*(re.search(r'^' + name + r'\s*=\s*"([^"]+)"', text, re.M).group(1)
        for name in ('kotlin', 'coroutines', 'junit')))
PY
)
# ---- выбор JDK -----------------------------------------------------------
# Компилятор Kotlin 2.0.21 не умеет читать номер версии Java новее 21: на
# раннере с JDK 25 он падает не ошибкой кода, а исключением
# `java.lang.IllegalArgumentException: 25.0.5` (JavaVersion.parse) — то есть
# красным становился шаг, где виноват не наш Kotlin. Поэтому JDK выбираем
# здесь: JAVA_HOME, если он подходит, иначе первый подходящий из /usr/lib/jvm.
# Требуем 17..21 (minSdk/toolchain проекта и максимум компилятора).
supported_java() {
    local candidate="$1" major
    [ -n "$candidate" ] && [ -x "$candidate" ] || return 1
    major="$("$candidate" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p' | head -1)"
    [ -n "$major" ] && [ "$major" -ge 17 ] && [ "$major" -le 21 ]
}
JAVA=""
for candidate in "${JAVA_HOME:+$JAVA_HOME/bin/java}" \
                 /usr/lib/jvm/temurin-21-jdk-*/bin/java \
                 /usr/lib/jvm/java-21-openjdk-*/bin/java \
                 /usr/lib/jvm/temurin-17-jdk-*/bin/java \
                 /usr/lib/jvm/java-17-openjdk-*/bin/java \
                 /usr/lib/jvm/temurin-21-jdk/bin/java \
                 /usr/lib/jvm/java-21-openjdk-amd64/bin/java \
                 "$(command -v java 2>/dev/null || true)"; do
    if supported_java "$candidate"; then JAVA="$candidate"; break; fi
done
[ -n "$JAVA" ] || { echo 'Java 17..21 is required for the chat history tests'; exit 1; }
# Версия JDK — первой строкой: внутренние ошибки компилятора (exit 2) почти
# всегда про несовпадение JDK и компилятора, и без версии это гадание.
"$JAVA" -version 2>&1 | head -3
# Сеть до Maven Central иногда отдаёт 404 на существующий файл (18.11.2026:
# `curl: (22) The requested URL returned error: 404` на первом же jar, шаг
# падал без единой строки о том, ЧТО качали). Поэтому пробуем три зеркала и
# печатаем координаты артефакта: без них отчёт CI не подсказывает причину.
MAVEN_MIRRORS=(
    "https://repo.maven.apache.org/maven2"
    "https://repo1.maven.org/maven2"
    "https://maven-central.storage-download.googleapis.com/maven2"
)
fetch() {
    local group="$1" name="$2" version="$3" directory="$4"
    local path="${group//.//}/$name/$version/$name-$version.jar"
    local dest="$OUT/$directory/$name-$version.jar"
    local mirror attempt
    [ -s "$dest" ] && return 0
    attempt=0
    for mirror in "${MAVEN_MIRRORS[@]}"; do
        attempt=$((attempt + 1))
        if curl --fail --location --retry 3 --retry-all-errors --retry-delay 2 \
                --connect-timeout 15 --max-time 180 \
                --silent --show-error "$mirror/$path" -o "$dest.tmp" 2>/dev/null; then
            mv "$dest.tmp" "$dest"
            return 0
        fi
        echo "fetch: $group:$name:$version не скачался с зеркала #$attempt" >&2
    done
    echo "fetch: НЕ УДАЛОСЬ скачать $group:$name:$version ($path)" >&2
    return 1
}
# Координаты артефактов собраны заранее: если загрузка всё же не удалась,
# отчёт CI обязан назвать виновника, а не только "шаг упал".
ARTIFACTS=(
    "org.jetbrains.kotlin kotlin-compiler-embeddable $KOTLIN compiler"
    "org.jetbrains.kotlin kotlin-daemon-embeddable $KOTLIN compiler"
    "org.jetbrains.kotlin kotlin-script-runtime $KOTLIN compiler"
    "org.jetbrains.kotlin kotlin-reflect 1.6.10 compiler"
    "org.jetbrains.intellij.deps trove4j 1.0.20200330 compiler"
    "org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.6.4 compiler"
    "org.jetbrains annotations 13.0 compiler"
    "org.jetbrains.kotlin kotlin-stdlib $KOTLIN runtime"
    "org.jetbrains.kotlinx kotlinx-coroutines-core-jvm $COROUTINES runtime"
    "org.jetbrains.kotlinx kotlinx-coroutines-test-jvm $COROUTINES runtime"
    "junit junit $JUNIT runtime"
    "org.hamcrest hamcrest-core 1.3 runtime"
    # Ed25519 постов (net.i2p.crypto:eddsa) нужен мосту манифестов, на который
    # ссылается групповой конверт GroupWire. Версия - та же, что в libs.versions.toml.
    "net.i2p.crypto eddsa 0.3.0 runtime"
)
FETCH_FAILURES=()
# shellcheck disable=SC2086
for artifact in "${ARTIFACTS[@]}"; do
    # shellcheck disable=SC2086
    set -- $artifact
    fetch "$1" "$2" "$3" "$4" || FETCH_FAILURES+=("$1:$2:$3")
done
if [ "${#FETCH_FAILURES[@]}" -gt 0 ]; then
    echo "chat-history: NETWORK FAILURE - не скачались артефакты: ${FETCH_FAILURES[*]}" >&2
    echo "chat-history: это не ошибка кода; перезапуск шага обычно помогает" >&2
    exit 75
fi
CP="$(printf '%s:' "$OUT"/runtime/*.jar)${OUT}/compiler/annotations-13.0.jar"
BASE="$ROOT/android-app/app/src"
MODEL="$BASE/main/java/com/vladimir/messenger/domain/model"
OBSERVER="$BASE/main/java/com/vladimir/messenger/ui/screens/chat/ChatHistoryObserver.kt"
TEST="$BASE/test/java/com/vladimir/messenger/ui/screens/chat/ChatHistoryObserverTest.kt"
PIN_POLICY="$BASE/main/java/com/vladimir/messenger/data/local/MessagePinPolicy.kt"
PIN_TEST="$BASE/test/java/com/vladimir/messenger/data/local/MessagePinPolicyTest.kt"
SPLASH_MATH="$BASE/main/java/com/vladimir/messenger/ui/components/SplashOrbitGeometry.kt"
SPLASH_TEST="$BASE/test/java/com/vladimir/messenger/ui/components/SplashOrbitGeometryTest.kt"
SETTINGS_LAYOUT="$BASE/main/java/com/vladimir/messenger/ui/components/ApuSettingsLayout.kt"
SETTINGS_TEST="$BASE/test/java/com/vladimir/messenger/ui/components/ApuSettingsLayoutTest.kt"
# Декоративные фазы и темп webm-стикеров (задача 87): чистый Kotlin без
# Android-типов, поэтому общие часы и пауза кадра проверяются здесь же.
ANIMATION_PREFS="$BASE/main/java/com/vladimir/messenger/ui/motion/AnimationPreferences.kt"
ANIMATION_PREFS_TEST="$BASE/test/java/com/vladimir/messenger/ui/motion/AnimationPreferencesTest.kt"
DECOR_CLOCK="$BASE/main/java/com/vladimir/messenger/ui/motion/DecorClock.kt"
DECOR_CLOCK_TEST="$BASE/test/java/com/vladimir/messenger/ui/motion/DecorClockTest.kt"
STICKER_TIMING="$BASE/main/java/com/vladimir/messenger/ui/components/StickerTiming.kt"
STICKER_TIMING_TEST="$BASE/test/java/com/vladimir/messenger/ui/components/StickerTimingTest.kt"
# Кот-питомец (2027-01-01): выборка кадра, переходы и поведение — чистый Kotlin
# без Android, поэтому те же правила проверяются здесь, на runner.
CAT_MOTION="$BASE/main/java/com/vladimir/messenger/data/pet/cat/CatMotion.kt"
CAT_MOTION_TEST="$BASE/test/java/com/vladimir/messenger/data/pet/cat/CatMotionTest.kt"
HEART_WIRE="$BASE/main/java/com/vladimir/messenger/data/heart/HeartWire.kt"
HEART_TEST="$BASE/test/java/com/vladimir/messenger/data/heart/HeartWireTest.kt"
GROUP_PERMS="$BASE/main/java/com/vladimir/messenger/data/group/GroupPermissions.kt"
GROUP_PERMS_TEST="$BASE/test/java/com/vladimir/messenger/data/group/GroupPermissionsTest.kt"
# Задача 84: TopicAccess живёт в GroupModels.kt; GroupWireTest теперь ссылается на константы режимов.
GROUP_MODELS="$BASE/main/java/com/vladimir/messenger/data/group/GroupModels.kt"
# Групповой конверт (р250: ответы `mrep`, опросы `poll`/`pvot`/`pcls`,
# медленный режим `slow`). Формат критичен к обратной совместимости: прежние
# телефоны обязаны молча пропускать незнакомые виды и понимать старые `msg`/`info`.
POST_MANIFEST="$BASE/main/java/com/vladimir/messenger/data/swarm/PostManifest.kt"
GROUP_WIRE="$BASE/main/java/com/vladimir/messenger/data/group/GroupWire.kt"
# Задача 73: тематические билдеры вынесены из GroupWire в соседний файл (потолок строк); GroupWireTest зовёт buildTopicCreated.
GROUP_WIRE_TOPICS="$BASE/main/java/com/vladimir/messenger/data/group/GroupWireTopics.kt"
GROUP_AUTHORITY_WIRE="$BASE/main/java/com/vladimir/messenger/data/group/GroupAuthorityWire.kt"
# GroupWireTest ссылается на слияние ростера (частичные снимки участников).
# Без файла компиляция падала «unresolved reference: GroupRosterMerger», и гейт
# был красным на каждом PR, затрагивающем rust-core или scripts/ci.
GROUP_ROSTER_MERGER="$BASE/main/java/com/vladimir/messenger/data/group/GroupRosterMerger.kt"
# GroupWire ссылается и на них: SOS-правила и разметку цвета текста.
# Без них компиляция падала «unresolved reference: GroupSos / TextColorWire»,
# и гейт был красным на каждом PR, затрагивающем rust-core или scripts/ci.
GROUP_SOS="$BASE/main/java/com/vladimir/messenger/data/group/GroupSos.kt"
TEXT_COLOR_WIRE="$BASE/main/java/com/vladimir/messenger/data/textcolor/TextColorWire.kt"
TEXT_COLOR_PALETTE="$BASE/main/java/com/vladimir/messenger/data/textcolor/TextColorPalette.kt"
# GroupSos берёт текст тревоги из чистого SosMessage (без Android).
SOS_MESSAGE="$BASE/main/java/com/vladimir/messenger/util/SosMessage.kt"
QUIET_HOURS="$BASE/main/java/com/vladimir/messenger/data/group/GroupQuietHours.kt"
SLOW_MODE="$BASE/main/java/com/vladimir/messenger/data/group/GroupSlowMode.kt"
SLOW_MODE_TEST="$BASE/test/java/com/vladimir/messenger/data/group/GroupSlowModeTest.kt"
QUIET_HOURS_TEST="$BASE/test/java/com/vladimir/messenger/data/group/GroupQuietHoursTest.kt"
GROUP_WIRE_TEST="$BASE/test/java/com/vladimir/messenger/data/group/GroupWireTest.kt"
GROUP_AUTHORITY_WIRE_TEST="$BASE/test/java/com/vladimir/messenger/data/group/GroupAuthorityWireTest.kt"
GROUP_WIRE_UPDATE_TEST="$BASE/test/java/com/vladimir/messenger/data/group/GroupWireUpdateTest.kt"
# Отчёт «Логи» и разбор строки MQTT: чистый Kotlin без Android. Здесь они
# компилируются и проверяются на runner, то есть формат отчёта ловится до
# выпуска, а не по скриншоту с телефона владельца (2026-10-06).
DIAG_REPORT="$BASE/main/java/com/vladimir/messenger/data/diagnostics/DiagnosticsReport.kt"
# Факты ядра опросом (sess=/relayq=/pwr= …): чистый Kotlin без Android,
# DiagnosticsReport/TransferDiagnostics зовут appendExtendedCoreFacts —
# без этого файла harness падает на unresolved reference (поймано PR #185).
CORE_POLLED_FACTS="$BASE/main/java/com/vladimir/messenger/data/diagnostics/CorePolledFacts.kt"
# Раздел «окружение» отчёта живёт отдельным файлом (DiagnosticsReport.kt на
# потолке god-файла). Без него kotlinc падал на `unresolved reference
# 'EnvironmentReport'` (прогон 50322096775).
ENVIRONMENT_REPORT="$BASE/main/java/com/vladimir/messenger/data/diagnostics/EnvironmentReport.kt"
# «Логи» с 2026-11-17 берут строки присутствия из отдельного файла, а с
# v11.74.541 тест проверяет ещё и раздел push. Без этих трёх файлов тест не
# компилируется (unresolved reference PushSnapshot/PushPhase), и шаг был
# красным независимо от правок ветки.
PRESENCE_STRINGS="$BASE/main/java/com/vladimir/messenger/data/diagnostics/PresenceReportStrings.kt"
# Раздел «онлайн за сутки» (v11.74.615): суточные пики онлайна. Файлы чистые
# (без Android), поэтому едут в том же списке: без них DiagnosticsReport не
# компилируется — unresolved reference OnlineDaysReportStrings/NetworkOnlineDays,
# и харнесс check-chat-history-harness.py требует их здесь же.
ONLINE_DAYS="$BASE/main/java/com/vladimir/messenger/data/diagnostics/NetworkOnlineDays.kt"
ONLINE_DAYS_REPORT="$BASE/main/java/com/vladimir/messenger/data/diagnostics/OnlineDaysReportStrings.kt"
ONLINE_DAYS_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/NetworkOnlineDaysTest.kt"
PUSH_DIAG_REPORT="$BASE/main/java/com/vladimir/messenger/data/diagnostics/PushDiagnosticsReport.kt"
# PushDiagnosticsReport держит тип причины регистрации (PushRegisterReason);
# харнесс check-chat-history-harness.py следит, чтобы список не отставал.
PUSH_REGISTER_REASON="$BASE/main/java/com/vladimir/messenger/data/diagnostics/PushRegisterReason.kt"
# Раздел «несовпадение ключа» родился отдельным файлом (DiagnosticsReport.kt на
# потолке god-файла), поэтому харнесс его не видел, а kotlinc падал на
# `unresolved reference 'appendKeyMismatch'`. Проверка ниже (harness) теперь
# ловит и такие функции, а не только классы.
KEY_MISMATCH_REPORT="$BASE/main/java/com/vladimir/messenger/data/diagnostics/KeyMismatchReport.kt"
# Строка сводки «Брокер» тоже отдельный файл (потолок god-файла): без него
# DiagnosticsReport не компилируется — unresolved reference brokerSummaryLine.
BROKER_SUMMARY="$BASE/main/java/com/vladimir/messenger/data/diagnostics/BrokerSummaryLine.kt"
# Разбивка «своё ждёт получателя» по важности — тоже отдельный файл (потолок
# god-файла): без него DiagnosticsReport не компилируется — unresolved
# reference parseRelayQueueByClass/appendOwnQueueWaiting/byClassSummarySuffix.
OWN_QUEUE_EXPLANATION="$BASE/main/java/com/vladimir/messenger/data/diagnostics/OwnQueueExplanation.kt"
# Пояснения к разделу [помощники]: вынесены из DiagnosticsReport.kt, чтобы тот
# не рос выше потолка god-файлов. Без этой строки harness компилирует
# PushDiagnosticsReport.kt, который на них ссылается, и падает с «unresolved
# reference» — ровно так упал прогон 47490284839 (2026-12-05).
HELPER_ROUTE_REPORTS="$BASE/main/java/com/vladimir/messenger/data/diagnostics/HelperRouteReports.kt"
CORE_DIAG_STAGE="$BASE/main/java/com/vladimir/messenger/data/diagnostics/CoreDiagnosticStage.kt"
STARTUP_PROGRESS="$BASE/main/java/com/vladimir/messenger/data/diagnostics/ServiceStartupProgress.kt"
STARTUP_PROGRESS_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/ServiceStartupProgressTest.kt"
# ServiceStartupProgress печатает разбор строки запуска ядра. Этот чистый файл
# и его тест должны быть в явном списке harness, иначе kotlinc падает с
# unresolved reference EngineStartBreakdown до сборки APK.
ENGINE_START_BREAKDOWN="$BASE/main/java/com/vladimir/messenger/data/diagnostics/EngineStartBreakdown.kt"
ENGINE_START_BREAKDOWN_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/EngineStartBreakdownTest.kt"
APP_STARTUP_PROGRESS="$BASE/main/java/com/vladimir/messenger/data/diagnostics/ApplicationStartupProgress.kt"
APP_STARTUP_PROGRESS_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/ApplicationStartupProgressTest.kt"
RELAY_WAKE_YIELD="$BASE/main/java/com/vladimir/messenger/data/RelayWakeYield.kt"
RELAY_WAKE_YIELD_TEST="$BASE/test/java/com/vladimir/messenger/data/RelayWakeYieldTest.kt"
CORE_LIFECYCLE_QUEUE="$BASE/main/java/com/vladimir/messenger/data/CoreLifecycleQueue.kt"
CORE_LIFECYCLE_QUEUE_TEST="$BASE/test/java/com/vladimir/messenger/data/CoreLifecycleQueueTest.kt"
CORE_ENGINE_SLOT="$BASE/main/java/com/vladimir/messenger/data/CoreEngineSlot.kt"
CORE_ENGINE_SLOT_TEST="$BASE/test/java/com/vladimir/messenger/data/CoreEngineSlotTest.kt"
PUSH_SCHEDULE_GATE="$BASE/main/java/com/vladimir/messenger/data/push/PushWakeScheduleGate.kt"
PUSH_SCHEDULE_GATE_TEST="$BASE/test/java/com/vladimir/messenger/data/push/PushWakeScheduleGateTest.kt"
PUSH_SOURCE="$BASE/main/java/com/vladimir/messenger/data/push"
PUSH_TESTS="$BASE/test/java/com/vladimir/messenger/data/push"
PUSH_INBOX_MODEL="$OUT/stubs/com/vladimir/messenger/data/push/PushWakeInbox.kt"
# Extract only result types from the real Android inbox. The implementation is
# SQLite-dependent; the tests below use fake queues and do not exercise storage.
python3 "$ROOT/scripts/ci/generate-push-inbox-model.py" "$PUSH_SOURCE/PushWakeInbox.kt" "$PUSH_INBOX_MODEL"
CORE_SERVICE_GATE="$BASE/main/java/com/vladimir/messenger/service/CoreServiceGate.kt"
CORE_SERVICE_GATE_TEST="$BASE/test/java/com/vladimir/messenger/service/CoreServiceGateTest.kt"
PROCESS_HEARTBEAT="$BASE/main/java/com/vladimir/messenger/service/ProcessHeartbeat.kt"
PROCESS_HEARTBEAT_TEST="$BASE/test/java/com/vladimir/messenger/service/ProcessHeartbeatTest.kt"
DELIVERY_WAKE_POLICY="$BASE/main/java/com/vladimir/messenger/service/DeliveryWakePolicy.kt"
DELIVERY_WAKE_POLICY_TEST="$BASE/test/java/com/vladimir/messenger/service/DeliveryWakePolicyTest.kt"
UPDATE_DIAG_REPORT="$BASE/main/java/com/vladimir/messenger/data/diagnostics/UpdateDiagnosticsReport.kt"
RELAY_STORAGE="$BASE/main/java/com/vladimir/messenger/data/diagnostics/RelayStorageDiagnostics.kt"
RELAY_STORAGE_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/RelayStorageDiagnosticsTest.kt"
RUNTIME_HEALTH="$BASE/main/java/com/vladimir/messenger/data/diagnostics/RuntimeHealth.kt"
# Сторож затыков: RuntimeHealth зовёт StuckOperationWatch.coerceDetail и несёт
# StuckThread в снимке; без файла — unresolved reference (v11.74.562).
STUCK_WATCH="$BASE/main/java/com/vladimir/messenger/data/diagnostics/StuckOperationWatch.kt"
RUNTIME_HEALTH_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/RuntimeHealthTest.kt"
OP_HEALTH="$BASE/main/java/com/vladimir/messenger/data/diagnostics/OperationalHealth.kt"
OP_BOUNDED_READ="$BASE/main/java/com/vladimir/messenger/data/diagnostics/BoundedDiagnosticRead.kt"
OP_CLEANUP="$BASE/main/java/com/vladimir/messenger/data/diagnostics/RelayCleanupWindow.kt"
OP_HEALTH_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/OperationalHealthTest.kt"
STORY_QUEUE="$BASE/main/java/com/vladimir/messenger/data/story/StoryDeliveryQueue.kt"
STORY_QUEUE_TEST="$BASE/test/java/com/vladimir/messenger/data/story/StoryDeliveryQueueTest.kt"
# Отклики на истории (реакции и комментарии, запрос владельца 2026-10-14):
# провод, книга слияния и очередь - чистый Kotlin, поэтому формат и правила
# «побеждает последний по времени» ловятся здесь, до сборки APK.
STORY_FEEDBACK_WIRE="$BASE/main/java/com/vladimir/messenger/data/story/StoryFeedbackWire.kt"
STORY_FEEDBACK_LEDGER="$BASE/main/java/com/vladimir/messenger/data/story/StoryFeedbackLedger.kt"
STORY_FEEDBACK_OUTBOX="$BASE/main/java/com/vladimir/messenger/data/story/StoryFeedbackOutbox.kt"
STORY_FEEDBACK_WIRE_TEST="$BASE/test/java/com/vladimir/messenger/data/story/StoryFeedbackWireTest.kt"
STORY_FEEDBACK_LEDGER_TEST="$BASE/test/java/com/vladimir/messenger/data/story/StoryFeedbackLedgerTest.kt"
STORY_FEEDBACK_OUTBOX_TEST="$BASE/test/java/com/vladimir/messenger/data/story/StoryFeedbackOutboxTest.kt"
DIAG_MQTT="$BASE/main/java/com/vladimir/messenger/data/diagnostics/MqttLinkText.kt"
DIAG_REPORT_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/DiagnosticsReportTest.kt"
DIAG_MQTT_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/MqttLinkTextTest.kt"
# Чистая JVM-модель, которую теперь использует проверка выбора uCoz APK.
APK_UPDATE="$BASE/main/java/com/vladimir/messenger/data/update/ApkUpdate.kt"
UPDATE_POLICY="$BASE/main/java/com/vladimir/messenger/service/UpdateCheckPolicy.kt"
UPDATE_POLICY_TEST="$BASE/test/java/com/vladimir/messenger/service/UpdateCheckerTest.kt"
# Порядок источников и обработка повторных/отложенных событий загрузки.
OFFICIAL_UPDATE_POLICY="$BASE/main/java/com/vladimir/messenger/service/OfficialUpdatePolicy.kt"
OFFICIAL_UPDATE_POLICY_TEST="$BASE/test/java/com/vladimir/messenger/service/OfficialUpdatePolicyTest.kt"
COMPLETED_APK_ADOPTION="$BASE/main/java/com/vladimir/messenger/data/update/CompletedApkAdoption.kt"
COMPLETED_APK_ADOPTION_TEST="$BASE/test/java/com/vladimir/messenger/data/update/CompletedApkAdoptionTest.kt"
# Fail-closed личных сообщений и безопасный cooldown тяжёлого самосева:
# чистые Kotlin-правила проверяются тем же runner без Android SDK.
CALL_WIRE="$BASE/main/java/com/vladimir/messenger/data/call/CallWire.kt"
FILE_CODEC="$BASE/main/java/com/vladimir/messenger/data/file/FileTransferPacketCodec.kt"
FILE_WIRE="$BASE/main/java/com/vladimir/messenger/data/file/FileTransferWire.kt"
FILE_UDP="$BASE/main/java/com/vladimir/messenger/data/file/FileUdpWire.kt"
SEALED_WIRE="$BASE/main/java/com/vladimir/messenger/data/security/SealedWire.kt"
OUTGOING_POLICY="$BASE/main/java/com/vladimir/messenger/data/security/OutgoingPayloadPolicy.kt"
CONTACT_RESET_WIRE="$BASE/main/java/com/vladimir/messenger/data/contactreset/ContactResetWire.kt"
OUTGOING_POLICY_TEST="$BASE/test/java/com/vladimir/messenger/data/security/OutgoingPayloadPolicyTest.kt"
DEFERRED_WIRE="$BASE/main/java/com/vladimir/messenger/data/schedule/DeferredWire.kt"
DEFERRED_POLICY="$BASE/main/java/com/vladimir/messenger/data/schedule/DeferredDeliveryPolicy.kt"
DEFERRED_WIRE_TEST="$BASE/test/java/com/vladimir/messenger/data/schedule/DeferredWireTest.kt"
DEFERRED_POLICY_TEST="$BASE/test/java/com/vladimir/messenger/data/schedule/DeferredDeliveryPolicyTest.kt"
SEND_TIME_POLICY="$BASE/main/java/com/vladimir/messenger/data/schedule/SendTimePolicy.kt"
SEND_TIME_TEST="$BASE/test/java/com/vladimir/messenger/data/schedule/SendTimePolicyTest.kt"
SELF_SEED_POLICY="$BASE/main/java/com/vladimir/messenger/data/update/SelfSeedRetryPolicy.kt"
SELF_SEED_POLICY_TEST="$BASE/test/java/com/vladimir/messenger/data/update/SelfSeedRetryPolicyTest.kt"
# Сроки хранения «потеряшек» (владелец 2026-10-07: тяжёлое — сутки, текст и
# малое — неделя). Файл чистый, поэтому проверяется здесь же на runner.
STORY_PUBLISH="$BASE/main/java/com/vladimir/messenger/ui/components/StoryPublish.kt"
STORY_PUBLISH_TEST="$BASE/test/java/com/vladimir/messenger/ui/components/StoryPublishTest.kt"
RETENTION="$BASE/main/java/com/vladimir/messenger/data/file/FileTransferRetention.kt"
RETENTION_MODE="$BASE/main/java/com/vladimir/messenger/data/file/FileRetentionMode.kt"
RETENTION_TEST="$BASE/test/java/com/vladimir/messenger/data/file/FileTransferRetentionTest.kt"
# Дата рождения (владелец 2026-10-15): правила даты, книга слияния и конверт
# «bday» в групповом проводе - чистый Kotlin. Здесь они компилируются и
# проверяются на runner, поэтому «29 февраля» и отзыв даты ловятся до выпуска.
BIRTHDAY="$BASE/main/java/com/vladimir/messenger/data/profile/Birthday.kt"
BIRTHDAY_BOOK="$BASE/main/java/com/vladimir/messenger/data/profile/BirthdayBook.kt"
BIRTHDAY_TEST="$BASE/test/java/com/vladimir/messenger/data/profile/BirthdayTest.kt"
BIRTHDAY_WIRE_TEST="$BASE/test/java/com/vladimir/messenger/data/group/BirthdayWireTest.kt"
# «Телефон молчит»: причина состояния без Android (ключ не читается, не успел,
# первый запуск). Файл чистый, поэтому проверяется здесь же на runner.
IDENTITY_HEALTH="$BASE/main/java/com/vladimir/messenger/data/security/IdentityHealth.kt"
IDENTITY_HEALTH_TEST="$BASE/test/java/com/vladimir/messenger/data/security/IdentityHealthTest.kt"
STORY_VIDEO_DRAFT="$BASE/main/java/com/vladimir/messenger/data/story/StoryVideoDraft.kt"
STORY_VIDEO_DRAFT_TEST="$BASE/test/java/com/vladimir/messenger/data/story/StoryVideoDraftTest.kt"
# Видеоаватар (запрос владельца 2026-11-06): редактор общий с видеоисторией, а
# пределы свои (15 секунд, кадр-постер наружу). Правила чистые, поэтому окно
# аватара и приведение черновика после «сбросить всё» ловятся здесь, на runner.
VIDEO_AVATAR_POLICY="$BASE/main/java/com/vladimir/messenger/data/profile/VideoAvatarPolicy.kt"
VIDEO_AVATAR_POLICY_TEST="$BASE/test/java/com/vladimir/messenger/data/profile/VideoAvatarPolicyTest.kt"
# Видеоаватары СОБЕСЕДНИКОВ (запрос владельца 2026-11-06): анонс своего ролика и
# просьба отдать чужой - чистый провод, проверяется здесь же на runner.
AVATAR_VIDEO_WIRE="$BASE/main/java/com/vladimir/messenger/data/avatavideo/AvatarVideoWire.kt"
AVATAR_VIDEO_WIRE_TEST="$BASE/test/java/com/vladimir/messenger/data/avatavideo/AvatarVideoWireTest.kt"
FLASHLIGHT_POLICY="$BASE/main/java/com/vladimir/messenger/data/notification/FlashlightAlertPolicy.kt"
FLASHLIGHT_POLICY_TEST="$BASE/test/java/com/vladimir/messenger/data/notification/FlashlightAlertPolicyTest.kt"
IPV6_PROXY_CONFIG="$BASE/main/java/com/vladimir/messenger/data/swarm/Ipv6ProxyConfig.kt"
IPV6_PROXY_RUNTIME="$BASE/main/java/com/vladimir/messenger/data/swarm/Ipv6ProxyRuntime.kt"
IPV6_PROXY_TEST="$BASE/test/java/com/vladimir/messenger/data/swarm/Ipv6NetworkProxyTest.kt"
PROFILE_CALLSIGN="$BASE/main/java/com/vladimir/messenger/util/ProfileCallsign.kt"
DEVICE_ANCHOR="$BASE/main/java/com/vladimir/messenger/data/security/DeviceProfileAnchor.kt"
DEVICE_ANCHOR_TEST="$BASE/test/java/com/vladimir/messenger/data/security/ProfileCallsignAndDeviceAnchorTest.kt"
OUTGOING_PIGGYBACK_POLICY="$BASE/main/java/com/vladimir/messenger/service/OutgoingPiggybackPolicy.kt"
OUTGOING_PIGGYBACK_TEST="$BASE/test/java/com/vladimir/messenger/service/OutgoingPiggybackPolicyTest.kt"
POWER_ACTIVITY_REPORT="$BASE/main/java/com/vladimir/messenger/data/diagnostics/PowerActivityReport.kt"
# PowerActivityReport печатает строку «фоновые задачи по именам» через
# WorkLoadLabels. Файл чистый (только Kotlin), поэтому едет в том же списке:
# без него изолированная компиляция отчёта падала на «unresolved reference».
WORK_LOAD_LABELS="$BASE/main/java/com/vladimir/messenger/data/diagnostics/WorkLoadLabels.kt"
POWER_ACTIVITY_REPORT_TEST="$BASE/test/java/com/vladimir/messenger/data/diagnostics/PowerActivityReportTest.kt"
# TextColorPalette в этом окружении не компилируется: ему нужны Compose Color и
# сгенерированный R.string. Поэтому TextColorWire (он здесь настоящий, его
# формат и проверяем) собирается с заглушкой палитры, а список id берётся ИЗ
# прод-файла - разойтись с продуктом заглушка не может.
STUB_DIR="$OUT/stubs/com/vladimir/messenger/data/textcolor"
mkdir -p "$STUB_DIR"
python3 - "$TEXT_COLOR_PALETTE" "$STUB_DIR/TextColorPalette.kt" <<'PYGEN'
import re
import sys
from pathlib import Path

source = Path(sys.argv[1]).read_text()
ids = re.findall(r'Choice\(\s*(DEFAULT_ID|"[^"]*")\s*,', source)
if not ids:
    raise SystemExit("не разобрать палитру цветов: " + sys.argv[1])
values = ", ".join('""' if value == "DEFAULT_ID" else value for value in ids)
Path(sys.argv[2]).write_text(
    "package com.vladimir.messenger.data.textcolor\n"
    "// Сгенерировано scripts/ci/check-chat-history.sh из прод-палитры: настоящий\n"
    "// TextColorPalette требует Compose Color и R.string и здесь не компилируется.\n"
    "object TextColorPalette {\n"
    '    const val DEFAULT_ID = ""\n'
    "    private val ids = setOf(" + values + ")\n"
    "    fun normalize(id: String?): String = id.orEmpty().takeIf { it in ids } ?: DEFAULT_ID\n"
    "}\n",
    encoding="utf-8",
)
PYGEN

"$JAVA" -cp "$OUT/compiler/*:$OUT/runtime/kotlin-stdlib-$KOTLIN.jar" \
    org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -classpath "$CP" -d "$OUT/classes" \
    "$STORY_VIDEO_DRAFT" "$STORY_VIDEO_DRAFT_TEST" "$VIDEO_AVATAR_POLICY" "$VIDEO_AVATAR_POLICY_TEST" "$AVATAR_VIDEO_WIRE" "$AVATAR_VIDEO_WIRE_TEST" "$MODEL/Message.kt" "$MODEL/MessageStatus.kt" "$MODEL/MessageChannel.kt" "$OBSERVER" "$TEST" "$PIN_POLICY" "$PIN_TEST" "$SPLASH_MATH" "$SPLASH_TEST" "$SETTINGS_LAYOUT" "$SETTINGS_TEST" "$ANIMATION_PREFS" "$ANIMATION_PREFS_TEST" "$DECOR_CLOCK" "$DECOR_CLOCK_TEST" "$STICKER_TIMING" "$STICKER_TIMING_TEST" "$CAT_MOTION" "$CAT_MOTION_TEST" "$HEART_WIRE" "$HEART_TEST" "$GROUP_PERMS" "$GROUP_PERMS_TEST" "$GROUP_MODELS" \
    "$SLOW_MODE" "$SLOW_MODE_TEST" "$QUIET_HOURS" "$QUIET_HOURS_TEST" "$POST_MANIFEST" "$BASE/main/java/com/vladimir/messenger/data/group/GroupWallpaper.kt" "$BASE/test/java/com/vladimir/messenger/data/group/GroupWallpaperTest.kt" "$GROUP_WIRE" "$GROUP_WIRE_TOPICS" "$BASE/main/java/com/vladimir/messenger/data/group/GroupBlockMutationWire.kt" "$BASE/main/java/com/vladimir/messenger/data/group/JoinRequestReplayPolicy.kt" "$GROUP_AUTHORITY_WIRE" "$GROUP_ROSTER_MERGER" "$GROUP_SOS" "$SOS_MESSAGE" "$TEXT_COLOR_WIRE" "$STUB_DIR/TextColorPalette.kt" "$GROUP_WIRE_TEST" "$GROUP_AUTHORITY_WIRE_TEST" "$GROUP_WIRE_UPDATE_TEST" \
    "$OP_HEALTH" "$OP_BOUNDED_READ" "$OP_CLEANUP" "$OP_HEALTH_TEST" "$STORY_QUEUE" "$STORY_QUEUE_TEST" "$RUNTIME_HEALTH" "$RUNTIME_HEALTH_TEST" "$STUCK_WATCH" "$DIAG_REPORT" "$CORE_POLLED_FACTS" "$ENVIRONMENT_REPORT" "$PRESENCE_STRINGS" "$ONLINE_DAYS" "$ONLINE_DAYS_REPORT" "$ONLINE_DAYS_TEST" "$PUSH_DIAG_REPORT" "$PUSH_REGISTER_REASON" "$KEY_MISMATCH_REPORT" "$BROKER_SUMMARY" "$OWN_QUEUE_EXPLANATION" "$HELPER_ROUTE_REPORTS" "$CORE_DIAG_STAGE" "$ENGINE_START_BREAKDOWN" "$ENGINE_START_BREAKDOWN_TEST" "$STARTUP_PROGRESS" "$STARTUP_PROGRESS_TEST" "$APP_STARTUP_PROGRESS" "$APP_STARTUP_PROGRESS_TEST" "$RELAY_WAKE_YIELD" "$RELAY_WAKE_YIELD_TEST" "$CORE_LIFECYCLE_QUEUE" "$CORE_LIFECYCLE_QUEUE_TEST" "$CORE_ENGINE_SLOT" "$CORE_ENGINE_SLOT_TEST" "$PUSH_SCHEDULE_GATE" "$PUSH_SCHEDULE_GATE_TEST" "$CORE_SERVICE_GATE" "$CORE_SERVICE_GATE_TEST" "$PROCESS_HEARTBEAT" "$PROCESS_HEARTBEAT_TEST" "$DELIVERY_WAKE_POLICY" "$DELIVERY_WAKE_POLICY_TEST" "$UPDATE_DIAG_REPORT" "$RELAY_STORAGE" "$RELAY_STORAGE_TEST" "$DIAG_MQTT" "$DIAG_REPORT_TEST" "$DIAG_MQTT_TEST" \
    "$PUSH_INBOX_MODEL" "$PUSH_SOURCE/PushWakeQueue.kt" "$PUSH_SOURCE/PushWakeDrain.kt" "$PUSH_TESTS/PushWakeDrainTest.kt" \
    "$PUSH_SOURCE/PushEpochProtocol.kt" "$PUSH_SOURCE/PushRegistrationState.kt" "$PUSH_SOURCE/PushWakeAdmission.kt" "$PUSH_TESTS/PushWakeAdmissionTest.kt" \
    "$PUSH_SOURCE/PushWakeIntake.kt" "$PUSH_TESTS/PushWakeIntakeTest.kt" "$PUSH_SOURCE/PushWakeDispatcher.kt" "$PUSH_TESTS/PushWakeDispatcherTest.kt" \
    "$PUSH_SOURCE/PushWakeRunLoop.kt" "$PUSH_TESTS/PushWakeRunLoopTest.kt" \
    "$PUSH_SOURCE/PushWakePeriodicRecovery.kt" "$PUSH_TESTS/PushWakePeriodicRecoveryTest.kt" \
    "$STORY_FEEDBACK_WIRE" "$STORY_FEEDBACK_LEDGER" "$STORY_FEEDBACK_OUTBOX" \
    "$STORY_FEEDBACK_WIRE_TEST" "$STORY_FEEDBACK_LEDGER_TEST" "$STORY_FEEDBACK_OUTBOX_TEST" \
    "$APK_UPDATE" "$UPDATE_POLICY" "$UPDATE_POLICY_TEST" "$OFFICIAL_UPDATE_POLICY" "$OFFICIAL_UPDATE_POLICY_TEST" "$COMPLETED_APK_ADOPTION" "$COMPLETED_APK_ADOPTION_TEST" \
    "$CALL_WIRE" "$FILE_CODEC" "$FILE_WIRE" "$FILE_UDP" "$SEALED_WIRE" "$OUTGOING_POLICY" "$OUTGOING_POLICY_TEST" "$CONTACT_RESET_WIRE" \
    "$DEFERRED_WIRE" "$DEFERRED_POLICY" "$DEFERRED_WIRE_TEST" "$DEFERRED_POLICY_TEST" \
    "$SELF_SEED_POLICY" "$SELF_SEED_POLICY_TEST" "$SEND_TIME_POLICY" "$SEND_TIME_TEST" \
    "$STORY_PUBLISH" "$STORY_PUBLISH_TEST" "$RETENTION" "$RETENTION_TEST" "$RETENTION_MODE" \
    "$BIRTHDAY" "$BIRTHDAY_BOOK" "$BIRTHDAY_TEST" "$BIRTHDAY_WIRE_TEST" \
    "$IDENTITY_HEALTH" "$IDENTITY_HEALTH_TEST" \
    "$FLASHLIGHT_POLICY" "$FLASHLIGHT_POLICY_TEST" \
    "$IPV6_PROXY_CONFIG" "$IPV6_PROXY_RUNTIME" "$IPV6_PROXY_TEST" \
    "$PROFILE_CALLSIGN" "$DEVICE_ANCHOR" "$DEVICE_ANCHOR_TEST" \
    "$OUTGOING_PIGGYBACK_POLICY" "$OUTGOING_PIGGYBACK_TEST" \
    "$POWER_ACTIVITY_REPORT" "$WORK_LOAD_LABELS" "$POWER_ACTIVITY_REPORT_TEST"
"$JAVA" -cp "$OUT/classes:$CP" org.junit.runner.JUnitCore \
    com.vladimir.messenger.data.group.GroupWallpaperTest \
    com.vladimir.messenger.ui.screens.chat.ChatHistoryObserverTest \
    com.vladimir.messenger.data.local.MessagePinPolicyTest \
    com.vladimir.messenger.ui.components.StoryPublishTest \
    com.vladimir.messenger.data.profile.BirthdayTest \
    com.vladimir.messenger.data.group.BirthdayWireTest \
    com.vladimir.messenger.data.security.IdentityHealthTest \
    com.vladimir.messenger.ui.components.SplashOrbitGeometryTest \
    com.vladimir.messenger.ui.components.ApuSettingsLayoutTest \
    com.vladimir.messenger.ui.motion.AnimationPreferencesTest \
    com.vladimir.messenger.ui.motion.DecorClockTest \
    com.vladimir.messenger.ui.components.StickerTimingTest \
    com.vladimir.messenger.data.pet.cat.CatMotionTest \
    com.vladimir.messenger.data.heart.HeartWireTest \
    com.vladimir.messenger.data.group.GroupPermissionsTest \
    com.vladimir.messenger.data.story.StoryVideoDraftTest \
    com.vladimir.messenger.data.profile.VideoAvatarPolicyTest \
    com.vladimir.messenger.data.avatavideo.AvatarVideoWireTest \
    com.vladimir.messenger.data.group.GroupSlowModeTest \
    com.vladimir.messenger.data.group.GroupQuietHoursTest \
    com.vladimir.messenger.data.group.GroupWireTest \
    com.vladimir.messenger.data.group.GroupAuthorityWireTest \
    com.vladimir.messenger.data.group.GroupWireUpdateTest \
    com.vladimir.messenger.data.diagnostics.DiagnosticsReportTest \
    com.vladimir.messenger.data.diagnostics.NetworkOnlineDaysTest \
    com.vladimir.messenger.data.diagnostics.EngineStartBreakdownTest \
    com.vladimir.messenger.data.diagnostics.ServiceStartupProgressTest \
    com.vladimir.messenger.data.diagnostics.ApplicationStartupProgressTest \
    com.vladimir.messenger.data.RelayWakeYieldTest \
    com.vladimir.messenger.data.CoreLifecycleQueueTest \
    com.vladimir.messenger.data.CoreEngineSlotTest \
    com.vladimir.messenger.data.push.PushWakeScheduleGateTest \
    com.vladimir.messenger.data.push.PushWakeAdmissionTest \
    com.vladimir.messenger.data.push.PushWakeIntakeTest \
    com.vladimir.messenger.data.push.PushWakeDispatcherTest \
    com.vladimir.messenger.data.push.PushWakeDrainTest \
    com.vladimir.messenger.data.push.PushWakeRunLoopTest \
    com.vladimir.messenger.data.push.PushWakePeriodicRecoveryTest \
    com.vladimir.messenger.service.CoreServiceGateTest \
    com.vladimir.messenger.service.ProcessHeartbeatTest \
    com.vladimir.messenger.service.DeliveryWakePolicyTest \
    com.vladimir.messenger.data.diagnostics.RelayStorageDiagnosticsTest \
    com.vladimir.messenger.data.diagnostics.RuntimeHealthTest \
    com.vladimir.messenger.data.diagnostics.OperationalHealthTest \
    com.vladimir.messenger.data.story.StoryDeliveryQueueTest \
    com.vladimir.messenger.data.story.StoryFeedbackWireTest \
    com.vladimir.messenger.data.story.StoryFeedbackLedgerTest \
    com.vladimir.messenger.data.story.StoryFeedbackOutboxTest \
    com.vladimir.messenger.data.diagnostics.MqttLinkTextTest \
    com.vladimir.messenger.service.UpdateCheckerTest \
    com.vladimir.messenger.service.OfficialUpdatePolicyTest \
    com.vladimir.messenger.data.update.CompletedApkAdoptionTest \
    com.vladimir.messenger.data.security.OutgoingPayloadPolicyTest \
    com.vladimir.messenger.data.update.SelfSeedRetryPolicyTest \
    com.vladimir.messenger.data.schedule.DeferredWireTest \
    com.vladimir.messenger.data.schedule.DeferredDeliveryPolicyTest \
    com.vladimir.messenger.data.schedule.SendTimePolicyTest \
    com.vladimir.messenger.data.file.FileTransferRetentionTest \
    com.vladimir.messenger.data.notification.FlashlightAlertPolicyTest \
    com.vladimir.messenger.data.swarm.Ipv6NetworkProxyTest \
    com.vladimir.messenger.data.security.ProfileCallsignAndDeviceAnchorTest \
    com.vladimir.messenger.service.OutgoingPiggybackPolicyTest \
    com.vladimir.messenger.data.diagnostics.PowerActivityReportTest

# Изолированные симуляции компилируются в отдельных classpath со своими заглушками.
bash "$ROOT/scripts/ci/check-update-download-sim.sh" "$JAVA" "$CP" "$OUT" "$KOTLIN"
bash "$ROOT/scripts/ci/check-update-check-sim.sh" "$JAVA" "$CP" "$OUT" "$KOTLIN"
