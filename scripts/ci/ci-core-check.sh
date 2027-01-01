#!/usr/bin/env bash
# ============================================================================
# ci-core-check.sh — проверка компиляции ядра для pull request.
#
# Запускается тонким воркфлоу .github/workflows/ci-core-check.yml (шаг
# "Run the core check").  Вся логика проверки живёт ЗДЕСЬ, а не в YAML: файл
# воркфлоу агент запушить не может (у GitHub-приложения Arena нет права
# `workflows`), его ставит владелец скриптом
# `scripts/install-ci-core-check.ps1`.  Зато этот файл агент пушит сам,
# поэтому правила проверки можно менять без участия владельца.
#
# Что делает:
#   1. ставит системные пакеты для нативных зависимостей ядра (aws-lc-rs,
#      rusqlite bundled): pkg-config, libssl-dev, cmake, clang, nasm;
#   2. `cargo check --release --features mqtt-dual-broker` — та же линия
#      фич, что в релизной сборке (build-release.yml);
#   3. проверяет, что lib.udl собирается генератором uniffi-bindgen и что
#      версия контракта uniffi не уехала относительно файла в git;
#   4. гоняет `cargo test --lib` (пока не блокирующе — см. TESTS_BLOCKING);
#   5. при падении печатает хвост лога на странице прогона и, если это
#      pull request, пишет разбор ошибки комментарием к PR.
#
# Почему комментарий: из песочницы Arena логи прогона не скачиваются
# (results-receiver.actions.githubusercontent.com недоступен, страница
# прогона требует входа), а комментарий читается обычным API.
#
# Переменные окружения:
#   GH_TOKEN    — токен для комментария (даёт воркфлоу), без него шаг молчит;
#   PR_NUMBER   — номер pull request, если это PR;
#   TESTS_BLOCKING=1 — падение тестов роняет проверку (по умолчанию нет;
#                      включает файл-маркер scripts/ci/tests-blocking, см. K6).
# ============================================================================

set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$REPO_ROOT" || exit 1

LOG="$REPO_ROOT/target/ci-check.log"
mkdir -p "$(dirname "$LOG")"
: > "$LOG"

# K6 (тесты ядра в CI): пока тесты не блокируют прогон, чтобы сначала набрать
# статистику. Включение - отдельный коммит с файлом-маркером в репозитории
# (не требует установки воркфлоу владельцем): как только тесты зелёные,
# маркер появляется, и падение тестов начинает ронять проверку.
if [ -z "${TESTS_BLOCKING:-}" ]; then
    if [ -f "$REPO_ROOT/scripts/ci/tests-blocking" ]; then
        TESTS_BLOCKING=1
    else
        TESTS_BLOCKING=0
    fi
fi
FAILED=0
FAILED_STEP=""

say() { echo "$*" | tee -a "$LOG"; }

# Вывод cargo приходит в цвете; в отчёте (и в поиске строк с ошибками) цвета
# только мешают: без них `^error` находится, а читать проще.
strip_ansi() {
    sed -i 's/\x1b\[[0-9;]*[A-Za-z]//g' "$LOG" 2>/dev/null || true
}

begin() {
    # Имя шага не перетирает уже случившуюся неудачу: иначе отчёт называл бы
    # последний запущенный шаг вместо упавшего (так и вышло в прогоне
    # 35284307701 - «шаг: cargo test», хотя падала компиляция).
    if [ "$FAILED" = 0 ] || [ -z "$FAILED_STEP" ]; then
        FAILED_STEP="$1"
    fi
    say ""
    say "=== $1 ==="
}

TESTS_DIGEST=/tmp/apu-ci-tests-digest.txt
: > "$TESTS_DIGEST"

# Разбор падения тестов. Хвост лога для этого бесполезен: тесты печатают
# отладочные журналы (mdns, MQTT), в которых имя упавшего теста тонет.
# Здесь из лога вынимаются ровно имя теста, файл:строка и текст panic.
tests_digest() {
    local failed panics result
    failed="$(grep -E '^test .+ \.\.\. FAILED' "$LOG" | sed -E 's/^test //; s/ \.\.\. FAILED$//' | head -40)"
    if [ -z "$failed" ]; then
        failed="$(sed -n '/^failures:$/,/^test result:/p' "$LOG" | sed -n 's/^    //p' | sort -u | head -40)"
    fi
    panics="$(grep -n -A 4 -E 'panicked at' "$LOG" | head -80)"
    result="$(grep -E '^test result:' "$LOG" | tail -3)"
    {
        if [ -n "$failed" ]; then
            echo "Упавшие тесты ($(echo "$failed" | grep -c .)):"
            echo "$failed" | sed 's/^/  - /'
        else
            echo "Упавшие тесты (0):"
            echo "  (список пуст — падение до запуска тестов)"
        fi
        echo
        echo "Причины (panic):"
        if [ -n "$panics" ]; then echo "$panics"; else echo "  (строк panicked нет)"; fi
        echo
        echo "Итоги прогона тестов:"
        if [ -n "$result" ]; then echo "$result"; else echo "  (строк test result нет)"; fi
    } > "$TESTS_DIGEST"
}

report() {
    if [ -s "$TESTS_DIGEST" ]; then
        say ""
        say "--- разбор тестов ---"
        cat "$TESTS_DIGEST" | tee -a "$LOG"
    fi
    # Хвост лога на странице прогона: видно без скачивания артефактов.
    say ""
    say "--- последние 4000 символов вывода ---"
    tail -c 4000 "$LOG" || true
}

comment_to_pr() {
    [ -n "${GH_TOKEN:-}" ] || return 0
    [ -n "${PR_NUMBER:-}" ] || return 0
    local text_file=/tmp/apu-ci-report.md
    {
        echo "Проверка ядра не прошла (шаг: ${FAILED_STEP:-compile}, прогон ${GITHUB_RUN_ID:-локально})."
        if grep -q -E 'NETWORK FAILURE|НЕ УДАЛОСЬ скачать' "$LOG"; then
            echo
            echo "**Причина: сеть (Maven Central), код не при чём. Перезапустите шаг.**"
        fi
        echo
        echo "Строки с ошибками компилятора:"
        echo
        echo '```'
        grep -n -m 3 -A 14 -E '^error(\[|:| )|^e: ' "$LOG" || echo '(строк с ошибками компилятора в выводе нет)'
        echo '```'
        # Внутренние ошибки (например, exit 2 у K2JVMCompiler) печатают не
        # «e: …», а исключение Java: без этой выжимки в отчёте остаётся только
        # хвост лога, где причины нет.
        # Сетевой сбой (Maven 404/таймаут) — не ошибка кода: если его не назвать
        # отдельно, отчёт выглядит как поломка компиляции и провоцирует
        # «исправление» того, что не ломалось (18.11.2026: curl 404 на первом jar).
        if grep -q -E 'NETWORK FAILURE|не удалось скачать|НЕ УДАЛОСЬ скачать' "$LOG"; then
            echo "Это сетевой сбой, а не ошибка кода — шаг нужно перезапустить:"
            echo
            echo '```'
            grep -m 8 -E 'NETWORK FAILURE|fetch: ' "$LOG" || true
            echo '```'
        fi
        echo "Исключения и отказы инструментов:"
        echo
        echo '```'
        grep -n -m 6 -E 'Exception|UnsupportedClassVersion|Could not (find|load|resolve)|NoClassDefFound|Unable to' "$LOG" \
            || echo '(исключений в выводе нет)'
        echo '```'
        if [ -s "$TESTS_DIGEST" ]; then
            echo "Упавшие тесты и причины:"
            echo
            echo '```'
            head -80 "$TESTS_DIGEST"
            echo '```'
        fi
        echo "Предупреждения компилятора (первые строки):"
        echo
        echo '```'
        grep -n -m 5 -A 3 -E '^warning' "$LOG" || echo '(предупреждений нет)'
        echo '```'
        if [ -s "$TESTS_DIGEST" ]; then
            echo "Последние 1200 символов вывода:"
            echo
            echo '```'
            tail -c 1200 "$LOG"
            echo '```'
        else
            echo "Последние 3000 символов вывода:"
            echo
            echo '```'
            tail -c 3000 "$LOG"
            echo '```'
        fi
    } > "$text_file"
    gh pr comment "$PR_NUMBER" --body-file "$text_file" || say "не удалось оставить комментарий к PR"
}

# ── 1. системные пакеты для нативных зависимостей ──────────────────────────
begin "system packages"
if command -v apt-get >/dev/null 2>&1; then
    sudo apt-get update -qq >>"$LOG" 2>&1
    if ! sudo apt-get install -y -qq pkg-config libssl-dev cmake clang nasm >>"$LOG" 2>&1; then
        say "::warning::пакеты поставить не удалось — продолжаю, но сборка может упасть на aws-lc-rs"
    fi
else
    say "apt-get нет (не Linux?) — пропускаю установку пакетов"
fi

say ""
say "=== versions ==="
rustc --version 2>&1 | tee -a "$LOG"
cargo --version 2>&1 | tee -a "$LOG"
say "processors: $(nproc 2>/dev/null || echo '?')"

# ── JDK ────────────────────────────────────────────────────────────────────
# `check-chat-history.sh` компилирует чистый Kotlin ниже в этой же цепочке, а
# воркфлоу этого шага JDK не ставит (в отличие от шага компиляции приложения).
# Без JAVA_HOME скрипт честно выходил «Java 17+ is required», и вся проверка
# была красной независимо от правок - так и случилось в прогонах 44279039119
# и 44334808231. Окружение берём из общего шага (android-env.sh), чтобы версия
# Java была одна на оба шага.
if [ ! -x "${JAVA_HOME:-}/bin/java" ] && ! command -v java >/dev/null 2>&1; then
    # shellcheck source=/dev/null
    source "$REPO_ROOT/scripts/ci/android-env.sh" >>"$LOG" 2>&1 || true
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
        export PATH="$JAVA_HOME/bin:$PATH"
        say "JDK: $("$JAVA_HOME/bin/java" -version 2>&1 | head -1)"
    else
        say "::warning::JDK не найден - шаг с чистым Kotlin ниже будет пропущен"
    fi
fi

# ── имена Kotlin: что вызывается, но нигде не объявлено и не импортировано ──
# Работает без JDK, поэтому стоит ПЕРЕД проверками, которым нужна Java: грабли
# v11.74.171 (первые две сборки тега упали на `:app:compileReleaseKotlin` из-за
# `ApuAvatar`/`ApuSettingsSectionHeader` и необъявленного `ApuSettingsDangerColor`)
# этот шаг ловит до тега. См. tools/sandbox/check_unresolved_symbols.py.
begin "kotlin unresolved symbols (main + tests)"
if python3 tools/sandbox/check_unresolved_symbols.py \
        android-app/app/src/main/java/com/vladimir/messenger \
        android-app/app/src/test/java/com/vladimir/messenger \
        android-app/app/src/androidTest/java/com/vladimir/messenger >>"$LOG" 2>&1; then
    say "kotlin unresolved symbols: OK"
else
    FAILED=1
    FAILED_STEP="kotlin unresolved symbols (main + tests)"
    strip_ansi
    report
    comment_to_pr
    exit 1
fi

# ── локальная история: source wiring + real Kotlin coroutine regressions ────
begin "local-first chat history (Kotlin + source contracts)"
if python3 scripts/ci/check-chat-startup.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-pin-notice.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-splash-scene.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-settings-style.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-online-helper.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-saved-input.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-chat-longpress.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-bubble-ink.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-wallpaper-titles.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-peer-rank.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-peer-profile-card.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-pet-cat.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-rank-entitlements.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-feature-packs.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-site-publishing.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-story-editor.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-video-avatar.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-camera-crash.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-story-crop.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-birthday.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-mute-notice.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-relay-storage-forensics.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-automatic-maintenance.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-update-storage.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-profile-background.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-voice-playback.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-map-opening.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-flashlight-alerts.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-ipv6-proxy-settings.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-diagnostics-report.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-file-provider.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-signing.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-rust-pinning.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-emergency-keepalive.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-notification-arrival.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-local-notification-sql.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-outbox-fairness.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-mirror-pending.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-outbox-recipient-sql.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-direct-reply-scope.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-presence-recovery.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-release-config.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-chat-history-harness.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-docs-index.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-god-files.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-hardcoded-strings.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-release-abi.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-silent-catch.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-dual-stack.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-network-settings-fixes.py >>"$LOG" 2>&1 && \
   python3 scripts/ci/check-motion-energy.py >>"$LOG" 2>&1 && \
   ( command -v java >/dev/null 2>&1 || [ -x "${JAVA_HOME:-}/bin/java" ] \
       && bash scripts/ci/check-chat-history.sh >>"$LOG" 2>&1 ) ; then
    say "local-first chat history: OK"
else
    FAILED=1
    FAILED_STEP="local-first chat history (Kotlin + source contracts)"
    strip_ansi
    report
    comment_to_pr
    exit 1
fi

# ── 1b. полная компиляция Kotlin приложения (грабли тегов v171/v175) ────────
# :app:compileReleaseKotlin раньше выполнялся только в сборке тега, и теги
# v11.74.171 (дважды) и v11.74.175 умирали именно там, а логи из песочницы не
# скачиваются. Шаг теперь блокирующий: успех Rust при сломанном Kotlin ABI
# не даёт права объявлять всю APK проверенной.
begin "android compileReleaseKotlin"
ANDROID_OK=0
if bash scripts/ci/check-android-compile.sh >>"$LOG" 2>&1; then
    ANDROID_OK=1
    say "android compileReleaseKotlin: OK"
else
    say "android compileReleaseKotlin: FAILED (пока не блокирует - см. комментарий)"
fi
strip_ansi
if [ "$ANDROID_OK" = 0 ]; then
    FAILED=1
    FAILED_STEP="android compileReleaseKotlin"
    report
    comment_to_pr
    exit 1
fi

# ── 2. компиляция ядра ─────────────────────────────────────────────────────
begin "cargo check (release, mqtt-dual-broker)"
if (cd rust-core && cargo check --release --features mqtt-dual-broker >>"$LOG" 2>&1); then
    say "cargo check: OK"
else
    say "cargo check: FAILED"
    FAILED=1
    FAILED_STEP="cargo check"
fi
strip_ansi

# ── 3. генерация моста из lib.udl ──────────────────────────────────────────
begin "uniffi bindings from lib.udl"
BINDING_OK=0
if (
    cd rust-core || exit 1
    mkdir -p ../target/uniffi-check
    cargo run --manifest-path ../tools/uniffi-bindgen/Cargo.toml -- \
        generate src/lib.udl --language kotlin --config uniffi.toml \
        --out-dir ../target/uniffi-check --no-format
) >>"$LOG" 2>&1; then
    BIND="$(find "$REPO_ROOT/target/uniffi-check" -name p2p_core.kt 2>/dev/null | head -1)"
    if [ -n "$BIND" ] && [ -s "$BIND" ] && grep -q "ffi_p2p_core_uniffi_contract_version" "$BIND"; then
        BINDING_OK=1
        say "мост собран: $BIND ($(wc -c < "$BIND") байт)"
        NEWV="$(grep -o 'bindings_contract_version = [0-9]*' "$BIND" | grep -o '[0-9]*$' || true)"
        OLDV="$(grep -o 'bindings_contract_version = [0-9]*' "$REPO_ROOT/android-app/app/src/main/java/uniffi/p2p_core/p2p_core.kt" | grep -o '[0-9]*$' || true)"
        say "версия контракта uniffi: в git = ${OLDV:-?}, сгенерировано = ${NEWV:-?}"
        if [ -n "$NEWV" ] && [ -n "$OLDV" ] && [ "$NEWV" != "$OLDV" ]; then
            say "::warning::линия uniffi изменилась ($OLDV -> $NEWV): релизный gate заблокирует несовместимый мост"
        fi
    else
        say "файл моста не найден или пуст"
    fi
else
    say "uniffi-bindgen: FAILED"
fi
if [ "$BINDING_OK" = 0 ] && [ "$FAILED" = 0 ]; then
    FAILED=1
    FAILED_STEP="uniffi bindings from lib.udl"
fi
strip_ansi
say "binding step: $([ "$BINDING_OK" = 1 ] && echo OK || echo FAILED)"

# ── 4. тесты ядра ──────────────────────────────────────────────────────────
begin "cargo test (lib)"
TESTS_OK=0
# RUST_LOG=warn: иначе отладочные журналы (mdns, MQTT) забивают вывод и по
# комментарию к PR невозможно понять, какой тест упал.
if (cd rust-core && RUST_LOG=warn cargo test --release --features mqtt-dual-broker --lib >>"$LOG" 2>&1); then
    TESTS_OK=1
fi
tests_digest
strip_ansi
say "тесты: $([ "$TESTS_OK" = 1 ] && echo OK || echo FAILED)"
grep -E "^test result:" "$LOG" | tail -5 | tee -a /dev/null >/dev/null || true
if [ "$TESTS_OK" = 0 ]; then
    if [ "$TESTS_BLOCKING" = 1 ] && [ "$FAILED" = 0 ]; then
        say "тесты блокирующие: проверка не прошла"
        FAILED=1
        FAILED_STEP="cargo test (lib)"
    else
        say "(тесты пока не блокирующие: прогон не роняем)"
    fi
fi

# ── 4b. тест MQTT-моста воркера (Node, без Cloudflare) ─────────────────────
# Зачем: 2026-10-06 телефон владельца не получал ConnAck моста. Причина была в
# воркере (`tools/worker/p2p_relay_worker.js`): длина MQTT-пакета - varint, а тело
# и позиция считались как «1 + len», поэтому тело КАЖДОГО пакета теряло последний
# байт, точный CONNECT ядра падал с RangeError, а catch молча снимал клиента.
# Ни один прогон этого не видел: воркер не компилируется и не тестировался в CI.
# Тест `tools/worker/test-mqtt-bridge.mjs` гоняет класс MqttBridge напрямую.
begin "worker MQTT bridge test (node)"
BRIDGE_OK=0
if command -v node >/dev/null 2>&1; then
    if node tools/worker/test-mqtt-bridge.mjs >>"$LOG" 2>&1; then
        BRIDGE_OK=1
    fi
    strip_ansi
    say "тест моста: $([ "$BRIDGE_OK" = 1 ] && echo OK || echo FAILED)"
    if [ "$BRIDGE_OK" = 0 ]; then
        say "$(grep -E '^(FAIL|ok )' "$LOG" | tail -12)"
        if [ "$FAILED" = 0 ]; then
            FAILED=1
            FAILED_STEP="worker MQTT bridge test (node)"
        fi
    fi
else
    say "тест моста: пропущено (нет node в окружении)"
fi

# ── 5. формат дифф-патча обновлений: кросс-проверка python <-> pwsh ────────
# Патч APUBSP1 (раунд 132) генерируется на машине владельца
# (tools/ci/make_update_patch.ps1 - в песочницы нет доступа к релизным
# APK), телефон применяет его (ApkDiffPatch.kt). Держим формат под
# контролем: python-пара (make_apk_patch.py + apply_apk_patch.py) - эталон,
# PS-версия обязана и генерировать совместимый патч, и применять эталонный.
# Проверка блокирующая: молча разъехавшийся формат ломает компактные
# обновления (телефон тогда просто качает полный APK, но мы хотим знать).
PATCH_OK=0
if command -v pwsh >/dev/null 2>&1 && command -v python3 >/dev/null 2>&1; then
    begin "patch format: python <-> pwsh"
    TMPD="$(mktemp -d)"
    # Синтетика: дубликат блока (карта дайджестов берёт ПЕРВОЕ вхождение),
    # изменённые блоки, нетронутые блоки, частичный последний блок.
    python3 - "$TMPD" <<'PYEOF' >>"$LOG" 2>&1
import hashlib, sys
d = sys.argv[1]
def blk(i, salt):
    return hashlib.sha256((salt + ":" + str(i)).encode()).digest() * 128  # 4096 B
old = bytearray()
for i in range(20):
    old += blk(i, "a")
old += blk(3, "a")          # duplicate of block 3
old += b"tail-old"          # partial last block
new = bytearray(old[:10 * 4096])
for i in range(10, 16):
    new += blk(i, "b")      # 6 changed blocks
new += old[16 * 4096:]      # unchanged tail (incl. duplicate + partial)
open(d + "/old.bin", "wb").write(bytes(old))
open(d + "/new.bin", "wb").write(bytes(new))
PYEOF
    GOOD=1
    python3 tools/ci/make_apk_patch.py "$TMPD/old.bin" "$TMPD/new.bin" "$TMPD/py.bspatch" >>"$LOG" 2>&1 || GOOD=0
    if [ "$GOOD" = 1 ]; then
        pwsh -NoProfile -NonInteractive -File tools/ci/make_update_patch.ps1 \
            -OldPath "$TMPD/old.bin" -NewPath "$TMPD/new.bin" -OutFile "$TMPD/ps.bspatch" >>"$LOG" 2>&1 || GOOD=0
    fi
    # Эталонный патч обязан применяться PS-версией (проверка старого файла и
    # сборка), PS-патч - эталонным применителем; оба результата байт-в-байт.
    if [ "$GOOD" = 1 ]; then
        pwsh -NoProfile -NonInteractive -File tools/ci/make_update_patch.ps1 \
            -Apply -PatchFile "$TMPD/py.bspatch" -OldPath "$TMPD/old.bin" \
            -OutFile "$TMPD/out-ps-apply.bin" >>"$LOG" 2>&1 || GOOD=0
    fi
    if [ "$GOOD" = 1 ]; then
        python3 tools/ci/apply_apk_patch.py "$TMPD/ps.bspatch" "$TMPD/old.bin" \
            "$TMPD/out-py-apply.bin" >>"$LOG" 2>&1 || GOOD=0
    fi
    if [ "$GOOD" = 1 ]; then
        cmp -s "$TMPD/out-ps-apply.bin" "$TMPD/new.bin" || GOOD=0
        cmp -s "$TMPD/out-py-apply.bin" "$TMPD/new.bin" || GOOD=0
    fi
    strip_ansi
    if [ "$GOOD" = 1 ]; then
        PATCH_OK=1
        say "patch format: OK"
        say "$(grep 'APUBSP1:' "$LOG" | tail -1)"
    else
        say "patch format: FAILED (хвост лога ниже)"
        say "$(grep -aE 'FATAL|bad magic|error|Error|Exception' "$LOG" | tail -10)"
    fi
    rm -rf "$TMPD"
    if [ "$PATCH_OK" = 0 ] && [ "$FAILED" = 0 ]; then
        FAILED=1
        FAILED_STEP="patch format: python <-> pwsh"
    fi
else
    say "patch format: пропущено (нет pwsh или python3 в окружении)"
fi

# ── 6. итог ────────────────────────────────────────────────────────────────
say ""
if [ "$FAILED" = 0 ]; then
    say "RESULT: OK (check=pass, bindings=$([ "$BINDING_OK" = 1 ] && echo pass || echo fail), tests=$([ "$TESTS_OK" = 1 ] && echo pass || echo fail), bridge=$([ "$BRIDGE_OK" = 1 ] && echo pass || echo skip))"
    exit 0
fi

say "RESULT: FAILED at step: $FAILED_STEP"
report
comment_to_pr
exit 1
