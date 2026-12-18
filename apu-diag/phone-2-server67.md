# APU · Логи программы (apu-diag/6) — телефон 2 (server67)

Создан: 2026-12-18 13:06:31 GMT+03:00

Сессия программы: с 13:03:31 (3 мин 0 с)

Приватность: в отчёт не попадают текст переписки, имена файлов, ключи, шифротекст, contact ID, UUID сообщений и сетевые адреса.

## [сводка]

✔ Сеть: Wi-Fi, интернет есть
! Брокер: на связи, подтверждена 12 с назад · через брокер по TCP; 12 с назад ошибка: Mqtt serialization/deserialization error: IO: Software caused connection abort (os error 103) · mqtt_secondary=wss/starting
✔ Ядро: работает, пиров 1, очередь событий 0
✔ Локальные ключи: подпись legacy+ed25519-sidecar-v1, обмен ready
• Прямой рой: подтверждённых соседей 0 (connected_peers=1); внешний транспорт разрешён
• Сообщения: переписки в этой сессии ещё не было · своё ждёт получателя 80 · сигналов и пакетов 22 · предел-своих 1000 · старейшее-своё 6 дн 23 ч · по-важности [пробуждение 11, личное 70, прочее 21]
• Передачи: в работе 0, раздаётся 1, ждут получателя 0, завершено 3, ошибок 0
• Прямой канал: файл раздаётся
• Батарея: 77%, на зарядке

## [окружение]

app=v11.74.598 (11074598)
android=17 (SDK 37)
device=OnePlus PLR110
abi=arm64-v8a
locale=ru · tz=Europe/Moscow
memory=32/256 МиБ
storage_free=115.09 ГиБ
session_uptime=3 мин 0 с

## [сеть]

available=true · transport=Wi-Fi · internet=true · metered=false · vpn=false
validated_by_android=true · captive_portal=false
link_down_kbps=41587 · link_up_kbps=38828
swarm=Обычный · online_helper_participation=false · im_the_server=false
power_save=false · doze=false · battery_exempt=true
battery=77% (зарядка)

## [ядро]

running=true · build=p2p_core 0.1.0 · сборка v11.74.598 · 2 брокера
ready=true · network=на связи
connected_peers=1 · signed_direct_swarm_peers=0
external_transport_allowed_now=true
signing_mode_reason=ready · exchange_mode_reason=ready
signing_seed_keystore=ready · installed_signing_identity=legacy+ed25519-sidecar-v1
signing_routing_matches_core=true
pending_events=0 · relay_custody=durable-encrypted · quarantine=0 · core_starts=1

## [mqtt]

path=через брокер по TCP · connected=true · conn_ack_ago=12 с
last_error_ago=12 с
last_error=Mqtt state: Mqtt serialization/deserialization error: IO: Software caused connection abort (os error 103) · mqtt_secondary=wss/starting
raw=MQTT: tcp broker.emqx.io:1883, ConnAck 12 с назад, ошибка 12 с назад: ...

## [помощники]

local_participation_enabled=false
attempts_after_direct_failure=1 · attempts_without_candidates=1 · attempts_not_prepared=1
route_unavailable=0 · primary_legs_started=0 · reserve_legs_started=0
helper_stream_writes_succeeded=0 · reserve_after_hedge_delay=0
attempts_without_receipt=0

## [сообщения]

входящих=0 · исходящих=0 · подтверждений=0
ACK нашли ожидающую строку=0 · ACK без локальной строки=0 · ACK по завершённой=0
отложено=0 · не ушло=0
последнее входящее/исходящее/подтверждение=в этой сессии не было
не вскрылось=0 · не вскрылось рядом с успешным открытием=0
очередь ядра: своё=80 · сигналов/пакетов=22 · предел=1000 · старейшее=6 дн 23 ч · по-важности=[пробуждение 11, личное 70, прочее 21]
очередь ядра: снято по подтверждению=0 · чужая пересылка=0 · получателей=11
вытеснений=0 · смена ключа=0

## [push]

гейт=открыт · приём=on · адрес_службы=задан · токен=записан · маршрутов=10
фаза=registered · последний_статус_регистрации=12 с назад
восстановление_маршрута=121 раз · причина=server_unavailable
сигналов=203 · отклонено=0
сигнал_назад=3 с назад · разбудили_на_месте=да (3 с назад)
фоновая_задача_пробуждения=7 дн 15 ч назад
исходящие_попытки_пробуждения=708 · последнее=unavailable (сбой запроса без подтверждённого HTTP-ответа)
принято_службой=3 ч 33 мин назад
пробуждения_групп=84 · принято=25
служба=отвечала · отметка 3 ч 32 мин назад
эпох_собеседников=6
эпоха_своя: обычным_сообщением=709 через_ящик=0 не_ушла=0
эпоха_чужая: принято=39 отклонено=8 · повтор=418
просьб_об_эпохе=142 · придержано=13
ящик_пробуждения=ждёт, ближайшее через меньше минуты

этапы_push: 8×HTTP_TRANSPORT_ERROR, затем череда FCM_CALLBACK/FCM_HIGH_PRIORITY/INBOX_QUEUED/CORE_NUDGED/MAILBOX_STARTED/MAILBOX_RETRY/HTTP_TRANSPORT_ERROR

## [операционные метрики]

foreground_enter=3 · delivery_wake_alarm=1 · delivery_wake_start=1 · service_created=1
service_start_command=5 · core_ready=1 · seal_deferred=5 · foreground_leave=2
latency=core_ready_uptime max_ms=194 · resume_ready_uptime max_ms=270
message_pending_tracked=0 · oldest_pending_uptime_ms=-1
foreground_uptime_ms=148936 · background_uptime_ms=31586
file_last_confirmed_goodput_in_bps=-1 · out_bps=-1

## [температура и CPU]

battery_temperature_c=32.0 · android_thermal_status=none
foreground_cpu_ms=21121 · foreground_cpu_percent_one_core=14.2
background_cpu_ms=417 · background_cpu_percent_one_core=1.3
топ потоков: RenderThread=6810 мс · dimir.messenger=6120 мс · DefaultDispatch=3340 мс

## [энергия и фон]

core_wake_acquisitions=1 · core_wake_timed_upper_ms=180193
wifi_multicast_acquisitions=3 · wifi_multicast_held_ms=90564
дедуп входящих: кэш=29/4096 · повторов пропущено=45
самоконтроль нагрузки: сервер=false · бюджет=25% · окно=10% · уступал раз=0
battery_charge_uah=5642000 · battery_current_now_ua=-3458
app_uid_rx_bytes=1116148238 · app_uid_tx_bytes=76329957
piggyback_window_15s: active=false · opened=0 · flushes=0 · dirty=true
радио ядра: окна_отправки=3 · STUN=1 · mDNS_поиск=2 · mDNS_анонс=2 · PEX=18 · прямой_пульс=4
брокер и QUIC: MQTT_маяк=2 · MQTT_пересылка_исх=393 · MQTT_входящие=368 · QUIC=0
топ фоновых задач: фоновые_задачи=71940мс (21 раз, макс 13569мс), события_ядра=58507мс (615 раз), очередь_исходящих=41780мс (8 раз), ждущие_ACK=14157мс (7 раз), файлы=8046мс (3 раз)
события_ядра: message_received=19831мс (75 раз), msg_group=18935мс (29 раз), grp_handle=18928мс (29 раз), msg_open=659мс (75 раз), msg_bind=114мс (29 раз), message_status_changed=14мс (167 раз)
фоновые задачи по именам: pushwake=37577мс (6 раз), pushtoken=34161мс (6 раз), officialupdatemonitor=99мс, maintenance=85мс, incomingnotificationreco=13мс, servicewatchdog=5мс

## [очистка пересылки]

durable_expired_removed_in_window=0 · quarantine_removed_in_window=0 · cleanup_failures_in_window=0
old_markers_removed_in_window=0 · compactions_in_window=0 · ram_ack_removed_latest=0

## [доставка историй]

story_outbox=ready · pending_recipient_jobs=0 · max_jobs=256 · oldest_age_ms=-1
TTL=24ч; до 16 пакетов за цикл; retry=60с

## [видеоаватары]

собеседников с видео: 2 · роликов на месте: 2 · ждут файл: 0 · есть передача: 0
объявления: принято 1144, прямых отправок 499, не ушло сразу 697
просьбы: прямых отправок 19, не ушло сразу 4, принято 0
файлы: получено 2, отклонено 0, подготовлено 0

## [отклики на истории]

feedback_snapshot=ready · stories_with_feedback=0 · pending_tasks=0
