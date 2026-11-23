# Передача новому ИИ-чату: push-воркер, файлы, прокрутка (срез 2026-11-22, ночь)

> **ВЫПУЩЕНО:** [v11.74.561](https://github.com/vzhem/APUMIR/releases/tag/v11.74.561) —
> Latest, тег на `main` = `562c73c`. Сборка `45095744419` success: `app-release.apk`
> 79 116 325 Б и `app-full.apk` 235 429 063 Б, три ABI (arm64-v8a, armeabi-v7a,
> x86_64), JVM 2319 тестов 0 падений, сайт опубликован. Дедлайн круга насоса
> теперь проверяется внутри кадра (`FileTransferSender.PumpBudgetExhausted`).
>
> **Осталось одно решение владельца:** включить `PUSH_ENABLED`/`MAILBOX_ENABLED`
> в рабочем сервисе. `deploy-push.yml` из `main` запускается только коммитом с
> меткой `[deploy-push]` либо ручным `workflow_dispatch` (ему нужно право
> `actions:write`, которого у бота нет — HTTP 403). До «да» на названный SHA
> флаги не включались.
>
> **Это срез на дату, а не «текущее состояние».** Текущее состояние читается из
> `docs/APP_DELIVERY_TRACKER.md`; карта документов — `docs/README.md`. Здесь
> записано, что именно было сделано в ветке `arena/cef33cd2-apumir`, что
> проверено и какие вопросы остались незакрытыми.

## 1. Где смотреть, если что-то не работает

| Что | Файл |
|---|---|
| Правила работы (назначенная ветка, трекер, запрет релиза без «да») | `AGENTS.md` |
| Состояние проекта, история задач | `docs/APP_DELIVERY_TRACKER.md` |
| Раздел `[push]` отчёта «Логи» | `data/diagnostics/PushDiagnosticsReport.kt` |
| Почему регистрация встала (`причина=…`) | `data/diagnostics/PushRegisterReason.kt`, `data/push/PushRegistrationRunner.kt` |
| Насос файлов и маршруты | `data/file/FileTransferSender.kt`, `data/file/FileTransferRouter.kt` |
| LAN-канал и поиск собеседника в подсети | `data/file/LanDirectChannel.kt` |
| Счётчики операций и пауз | `data/diagnostics/RuntimeHealth.kt`, `RuntimeDiagnostics.kt` |
| Сервис-воркер (Cloudflare) | `tools/worker/push/` |
| Деплой воркера (CI) | `.github/workflows/deploy-push.yml`, `scripts/ci/push-deploy.py` |

## 2. Что сделано в этой ветке (по коммитам)

`f7eaea7` … `364c311` — линия до этой сессии (см. трекер).
Далее:

| Коммит | Что |
|---|---|
| `a722ffd` | Деплой воркера разрешён из `main`: `deploy-push.yml` (`on.push` → `main`), `push-infra-preflight.py` (`BRANCHES` + `main`), тесты переписаны на «не назначенную ветку». |
| `e87a82b` | Скан LAN не на каждый кусок (`DISCOVERY_RETRY_TTL_MS`), подписи `file_route` и «топ фоновых задач», подсказка 429. |
| `c3dc2d4` | Ограничитель скана не продлевает себя отказом (падение теста в CI). |
| `364c311` | Запись в трекер. |
| `317ea0f` | `/health` печатает `version`/`buckets`; ожидание очереди насоса отделено от работы (`FILE_PUMP_WAIT`). |
| `4869e57` | Инструкция для нового чата (`docs/HANDOFF_2026-11-22_PUSH_AND_FILES.md`). |
| `eb2c338` | `FilePumpWait.around` принимает suspend-блок: CI поймал `Suspension functions can only be called within coroutine body` (`FileTransferRouter.kt:814`). |
| (после) | Деплой сверяет `/health version`/`buckets` с `version.mjs`: `HEALTH=VERSION_MISMATCH` — красный шаг, а не тихий успех. |

**Ключевые решения и почему:**

1. **`file_route` 738/738 и `файлы` 69 889 411 мс — одна причина, не две.**
   `sendFilePayload` на каждый кадр заново шёл LAN → UDP → QUIC → брокер, а
   LAN-ветка при отсутствии канала сканировала `/24` (254 подключения × 300 мс,
   24 одновременно). Собеседник был в мобильной сети → скан не мог найтись
   никогда. Теперь скан одной пары не чаще раза в минуту, и **отметку двигает
   только настоящий скан** (иначе частые вызовы не дали бы скану случиться).
2. **Сумма ≠ задержка.** `файлы` считается как `measure { pumpOutgoing() }`, а
   вызовов насоса много (служба, экран чата, рой групп) — каждый ждал общий
   мьютекс, и ожидание попадало в ту же сумму. Введена отдельная операция
   `FILE_PUMP_WAIT` и строка `файлы: сумма · ожидание_очереди · работа`.
3. **`/health` обязан называть версию.** Раньше он отвечал одинаково до и после
   деплоя, поэтому «залил или нет» снаружи не проверялось. Теперь
   `version` + `buckets` + `mailbox`. Версия живёт в `tools/worker/push/version.mjs`,
   потому что workerd отвергает `export const` в точке входа
   (`Incorrect type for map entry`).
4. **Прокрутка.** Сторож `scripts/ci/check-dialog-scroll.py` расширен с одного
   диалога на весь UI: разбор файла целиком (комментарии/строки обнуляются,
   `LazyColumn { … }` без скобок учитывается), конечная высота требуется у любого
   прокручиваемого узла внутри другого. У сторожа свой тест
   `scripts/ci/test-dialog-scroll.py` (5 сценариев).
5. **429 — не «сломанная служба».** Подсказка `server_throttled` переписана:
   это лимит общего адреса оператора; раздельные корзины `reg:`/`wake:` снимают
   его сами.

## 3. Проверки, которые реально прогонялись

В песочнице **нет `cargo`/`java`/`gradle`** — Rust и Kotlin проверяются только CI.

```bash
# все контракты, кроме требующих аргументов (эмулятор/логи/секреты)
for f in scripts/ci/check-*.py; do python3 "$f" || echo "FAIL $f"; done
python3 scripts/ci/test-dialog-scroll.py
python3 scripts/ci/test-push-deploy.py
python3 scripts/ci/test-push-infra-preflight.py
python3 scripts/ci/test-push-disabled-deploy.py
python3 scripts/ci/check-god-files.py          # потолок 1811 у FileTransferRouter
cd tools/worker/push && npm ci && npm test     # 68 тестов в workerd, fake FCM
npx wrangler deploy --dry-run --outdir /tmp/push-dry --config wrangler.push.toml
```

Что нельзя подделать: `check-android-instrumentation-phase.py`,
`check-android-navigation-results.py`, `check-android-notification-results.py`,
`check-chat-history-harness.py`, `check-firebase-client-config.py`,
`check-push-mailbox-jvm-results.py` — им нужны аргументы (результаты эмулятора,
логи Gradle) или секрет Firebase.

## 4. Деплой воркера: два пути

Код воркера в `main` и в этой ветке идентичен (`git diff origin/main HEAD -- tools/worker/push`),
поэтому деплоить можно из любого свежего клона.

**A. Руками** — порядок обязателен: воркер → секреты → флаги.

```bash
cd tools/worker/push && npm ci
export CLOUDFLARE_ACCOUNT_ID='…' CLOUDFLARE_API_TOKEN='…'
npx wrangler deploy --config wrangler.push.toml --name apu-push \
  --var PUSH_ENABLED:false --var MAILBOX_ENABLED:false
# четыре секрета через `wrangler secret put … --name apu-push --config wrangler.push.toml`:
# FCM_PROJECT_ID, FCM_CLIENT_EMAIL, FCM_PRIVATE_KEY (из JSON сервис-аккаунта),
# PUSH_RATE_KEY (openssl rand -hex 32)
npx wrangler deploy --config wrangler.push.toml --name apu-push \
  --var PUSH_ENABLED:true --var MAILBOX_ENABLED:true
curl -s https://apu-push.apuchat.workers.dev/health   # ждём ok:true и version:2
```

**B. CI** — `Deploy the push service` → `workflow_dispatch`. Требует: правку
`BRANCHES` в `main` (эта ветка), окружение `apu-push-staging` с ревью владельца и
секреты `APU_PUSH_CLOUDFLARE_ACCOUNT_ID`, `APU_PUSH_CLOUDFLARE_DEPLOY_TOKEN`,
`APU_PUSH_FCM_SERVICE_ACCOUNT`, `APU_PUSH_RATE_KEY`.

Откуда что брать: Account ID — Cloudflare → Workers & Pages; токен — My Profile →
API Tokens → шаблон *Edit Cloudflare Workers*; `FCM_*` — Firebase Console → Project
settings → Service accounts → *Generate new private key* (`project_id`,
`client_email`, `private_key`); `google-services.json` (клиентский) — оттуда же, в
Git не коммитится.

**Деплой теперь самопроверяемый.** `/health` называет `version` и `buckets`, а
`scripts/ci/push-deploy.py` сверяет их с `tools/worker/push/version.mjs`:
`HEALTH=OK version=2` — новый код; `HEALTH=VERSION_MISMATCH` — служба ответила
200, но работает предыдущая версия; `HEALTH=BUCKETS_MISMATCH` — корзины не
раздельные. Поэтому «залил» и «проверил» больше не расходятся.

**Флаги и релиз включаются только по явному «да» владельца на названный SHA**
(`AGENTS.md` п.15). «Разрешаю всё доделать» этого не отменяет.

## 5. Что осталось непроверенным (вопросы за мной)

1. **Поведение на телефоне.** Ни APK, ни Rust не собирались локально; всё
   подтверждено только зелёным `build-release.yml`.
2. **`file_route`/`файлы` — причина найдена не полностью.** Убрано главное (скан
   `/24` на каждый кадр) и разделено ожидание/работа. Но 738 попыток × ~3 с ≈ 40 мин,
   а 69 889 411 мс ≈ 19 ч — остаток складывается из `awaitChannel` (до 5 с раз в
   15 с) и ожидания мьютекса. Делить дальше по отчёту нельзя: нужен новый отчёт с
   полем `file_pump_wait`.
3. **Отдельный backoff на маршрут** в пути отправки пока не введён: сначала
   смотрим, ушло ли `file_pump_wait` в ноль.
4. **Падение прокрутки не воспроизведено на устройстве.** Место в отчёте не было
   названо; сторож теперь покрывает весь UI, но это статика. Нужен отчёт с трассой.
5. **Room 2.6.1 → 2.7+** не поднимал: миграции проверяются сборкой, вслепую нельзя.
6. **`PUSH_RATE_KEY` в CI-пути нестабилен**: `push-deploy.py` при отсутствии
   секрета генерирует новый ключ на каждый деплой → хеш IP меняется, лимиты
   обнуляются. Не дефект доставки, но секрет стоит завести.
7. **Аудит публичного `/health`.** Он теперь отдаёт номер версии и лимиты
   корзин: это не секрет, но и не «ничего» — новый чат должен решить осознанно,
   оставлять ли это на публичном хосте (сейчас оставлено: без версии деплой
   недоказуем, а лимиты видны и так по ответам 429).
8. **Реальный FCM не проверен** — из песочницы TLS до `workers.dev` не проходит.
   Доказательство: `фаза=registered` вместо `причина=server_throttled` в следующем
   отчёте с телефона + `version:2` в `/health`.

## 6. С чего продолжать

1. Прочитать `AGENTS.md` и свежий раздел `docs/APP_DELIVERY_TRACKER.md`.
2. Прогнать блок проверок из §3 — он ловит почти все регрессии без компилятора.
3. Если пришёл новый отчёт с телефона: смотреть `file_pump_wait`, `file_route`
   (это попытки пути на кадр), `[push] фаза/причина`, `[последнее падение]`.
4. Любая правка Rust/Kotlin заканчивается зелёным `build-release.yml`; объявлять
   готовым без него нельзя (`AGENTS.md` п.4).
