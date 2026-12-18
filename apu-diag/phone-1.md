# APU · Логи программы (apu-diag/6) — телефон 1

Создан: 2026-12-18 12:59:19 GMT+03:00

Сессия программы: с 19:54:52 (5 дн 17 ч)

Приватность: в отчёт не попадают текст переписки, имена файлов, ключи, шифротекст, contact ID, UUID сообщений и сетевые адреса.

## [сводка]

✔ Сеть: мобильная сеть, интернет есть, тарифицируется

! Брокер: на связи, подтверждена 32 с назад · через relay по TLS-443; 34 с назад была ошибка: Mqtt state: Last pingreq isn't acked · mqtt_secondary=wss/same_as_primary

✔ Ядро: работает, пиров 3, очередь событий 0

✔ Локальные ключи: подпись legacy+ed25519-sidecar-v1, обмен ready; seed Keystore ready; до ядра подпись/обмен ready/ready; совпадение с routing ID true

✔ Прямой рой: подтверждённых соседей 2 (connected_peers=3 не гарантирует прямой канал); внешний транспорт сейчас разрешён

! Сообщения: принято 24, отправлено 9, подтверждено 41 · не вскрылось 22 попыток (адресат и причина не подтверждены) · отложено до сети 24 (возможно, ждёт и ключей; это попытки) · ACK по уже завершённой строке 34 · своё ждёт получателя 216 (по последней сводке) · отдельно сигналов и пакетов 2 · предел-своих 1000 · старейшее-своё 5 дн 16 ч · по-важности [пробуждение 9, личное 207, прочее 2]

• Передачи: в работе 0, раздаётся 1, ждут получателя 0, завершено 7, ошибок 0 за всё время

✔ Прямой канал: исходящих сессий согласовано 111, отдано 89 диапазонов (10.9 МиБ), принято 0 (0 Б)

• Батарея: 89%, на зарядке, оптимизация батареи снята

## [окружение]

app=v11.74.598 (11074598)
android=14 (SDK 34)
device=CUBOT KINGKONG X
abi=arm64-v8a,armeabi-v7a,armeabi
locale=ru · tz=Europe/Moscow
memory=33/256 МиБ (куча приложения: занято/лимит)
storage_free=292.44 ГиБ
session_uptime=5 дн 17 ч

## [сеть]

available=true
transport=мобильная сеть
internet=true
metered=true
vpn=false
validated_by_android=true · captive_portal=false
private_dns_active=false · data_saver_status=1 (1=off, 2=whitelisted, 3=enabled)
background_restricted=false
link_down_kbps=10381 · link_up_kbps=3301 (оценка Android, не замер скорости)
notifications=разрешены
proxy_tunnel=выключен
swarm=Экономный
online_helper_participation=true
im_the_server=true
power_save=false · doze=false · battery_exempt=true (на момент отчёта, не история сна)
battery=89% (зарядка)

## [обновления]

current_version=v11.74.598
latest_version=v11.74.598
last_check_trigger=startup
last_check_source=github
last_check_result=up_to_date
last_check_manual_external_window=not_manual
last_check_http_status=200
github_check_result=up_to_date
github_http_status=200
relay_check_result=not_attempted
relay_http_status=unknown
last_check_at=2026-12-18 12:59:16 GMT+03:00
last_check_ago=3 с назад
last_check_duration_ms=5973
startup_core_ready=true
startup_wait_ms=1
pending_official_version=none
last_notification_attempt_version=v11.74.598
last_notification_attempt_kind=official
last_notification_attempt_result=posted
last_notification_attempt_at=2026-12-12 19:53:29 GMT+03:00
notifications_allowed=true
update_channel_enabled=true
update_channel_importance=3

## [ядро]

running=true
build=p2p_core 0.1.0 · сборка v11.74.598 · 2 брокера
stage=готово (ядро поднято)
ready=true
network=на связи
connected_peers=3 (не число подтверждённых прямых соседей)
signed_direct_swarm_peers=2 (живые подтверждённые APUX1)
external_transport_allowed_now=true (политика на момент снимка, не факт обращения)
signing_mode_reason=ready · exchange_mode_reason=ready
signing_seed_keystore=ready
installed_signing_identity=legacy+ed25519-sidecar-v1
signing_install_before_core=ready
signing_routing_matches_core=true (без идентификаторов)
file_exchange_keystore=ready
file_exchange_install_before_core=ready
pending_events=0
relay_custody=durable-encrypted · quarantine=0
core_starts=1

## [mqtt]

path=через relay по TLS-443
connected=true
conn_ack_ago=32 с
last_error_ago=34 с
last_error=Mqtt state: Last pingreq isn't acked · mqtt_secondary=wss/same_as_primary
raw=MQTT: наш брокер на relay-домене (прямые брокеры не ответили), ConnAck 32 с назад, ошибка 34 с назад: Mqtt state: Last pingreq isn't acked · mqtt_secondary=wss/same_as_primary

## [помощники]

scope=обычные сообщения после неудачи прямой отправки; file chunks не включены
source=ограниченная выборка последних строк logcat процесса, не полный журнал
local_participation_enabled=true
attempts_after_direct_failure=4
selected_helper_slots_total=8
attempts_without_candidates=0
attempts_skipped_identity_pending=0
route_unavailable=2
route_unavailable_runtime=0
route_unavailable_local_identity=0
route_unavailable_recipient_identity=2
relay_packet_rejected=0
attempts_not_prepared=2
primary_legs_started=2
reserve_legs_started=3
helper_stream_writes_succeeded=5 (не подтверждение доставки)
helper_stream_writes_failed=0
reserve_after_primary_failure=0
reserve_after_hedge_delay=3
signed_declines_received=0
recipient_signed_receipts_issued=0
recipient_signed_receipts_verified=0
verified_receipt_return_leg_1=0
verified_receipt_return_leg_2=0
verified_receipt_return_leg_unknown=0
attempts_without_receipt=3
verified_receipt_average_elapsed_ms=нет данных

## [сообщения]

входящих показано=24
исходящих отправлено=9
подтверждений доставки=41
ACK нашли ожидающую исходящую строку=41
ACK без локальной строки=0
ACK по строке не с этого телефона=0
ACK по уже завершённой/неподходящей строке=34
ACK на служебный кадр (без строки по устройству)=0
ACK на чужой служебный кадр (пересылали, не наше)=0
отложено (ожидает связь/ключи; число попыток)=24
не ушло (узел отказал или нет сети)=0
последнее входящее=10:55:57 (2 ч назад)
последнее исходящее=10:01:30 (2 ч назад)
последнее подтверждение=10:01:40 (2 ч назад)
не вскрылось (попытки; адресат/причина не подтверждены)=22
из них при неготовой локальной identity при старте=0
не вскрылось рядом с успешным открытием (возможны копии в пути)=186
отправитель не узел (обрывок служебной строки)=0
ядро передало сигналов=0
пересылка: отброшено из-за полной очереди=0
очередь ядра: своё ждёт получателя=216 · отдельно сигналов и пакетов=2 · предел-своих=1000 · старейшее-своё=5 дн 16 ч · по-важности=[пробуждение 9, личное 207, прочее 2]
очередь ядра: снято по подтверждению=217
очередь ядра: чужая пересылка=462
очередь ядра: получателей=16
вытеснений своих из RAM-кэша=0
смена ключа у собеседника (раз)=0
последняя смена ключа=не было

## [push]

гейт=открыт
приём=on
адрес_службы=задан
токен=записан
маршрутов=13
фаза=registered
последний_статус_регистрации=8 с назад
восстановление_маршрута=285 раз · последнее=запуск приложения (не было)
причина=server_unavailable
сигналов=136 · отклонено=0
сигнал_назад=3 ч 26 мин назад
разбудили_на_месте=да (3 ч 26 мин назад)
фоновая_задача_пробуждения=10 дн 15 ч назад
исходящие_попытки_пробуждения=30722 · последнее=within_budget (32 с назад)
принято_службой=53 с назад
пробуждения_групп=190 · принято=97
служба=отвечала · отметка 53 с назад
эпох_собеседников=8
эпоха_своя: обычным_сообщением=5021 через_ящик=0 не_ушла=13 (анонс ушёл)
эпоха_чужая: принято=67 отклонено=72
эпоха_чужая: повтор=4285
просьб_об_эпохе=2466 · придержано=1891
ящик_пробуждения=пусто
последняя_ошибка=-

этапы_push:
1797333938274 INBOX_QUEUED
1797333938277 CORE_NUDGED
1797333938319 MAILBOX_STARTED
1797333938867 MAILBOX_COMPLETED
1797341427846 RELAY_STARTED
1797341427904 RELAY_GOSSIP_TRIGGERED
1797363028017 RELAY_STARTED
1797363028102 RELAY_GOSSIP_TRIGGERED
1797384628170 RELAY_STARTED
1797384628270 RELAY_GOSSIP_TRIGGERED
1797406228402 RELAY_STARTED
1797406228481 RELAY_GOSSIP_TRIGGERED
1797427857628 RELAY_STARTED
1797427857693 RELAY_GOSSIP_TRIGGERED
1797449504499 RELAY_STARTED
1797449504600 RELAY_GOSSIP_TRIGGERED
1797473449165 RELAY_STARTED
1797473450352 RELAY_GOSSIP_TRIGGERED
1797495050381 RELAY_STARTED
1797495050429 RELAY_GOSSIP_TRIGGERED
1797516654131 RELAY_STARTED
1797516654162 RELAY_GOSSIP_TRIGGERED
1797538254245 RELAY_STARTED
1797538254300 RELAY_GOSSIP_TRIGGERED
1797559854332 RELAY_STARTED
1797559854396 RELAY_GOSSIP_TRIGGERED
1797575591815 FCM_CALLBACK
1797575591815 FCM_HIGH_PRIORITY
1797575591829 INBOX_QUEUED
1797575591829 CORE_NUDGED
1797581454524 RELAY_STARTED
1797581454585 RELAY_GOSSIP_TRIGGERED
1797585872441 HTTP_ACCEPTED
1797586000439 HTTP_ACCEPTED
1797586128488 HTTP_ACCEPTED
1797586255710 HTTP_ACCEPTED
1797586392770 HTTP_ACCEPTED
1797586530444 HTTP_ACCEPTED
1797586668027 HTTP_ACCEPTED
1797586805638 HTTP_ACCEPTED
1797586943140 HTTP_ACCEPTED
1797587080819 HTTP_ACCEPTED
1797587218440 HTTP_ACCEPTED
1797587356011 HTTP_ACCEPTED
1797587493675 HTTP_ACCEPTED
1797587631181 HTTP_ACCEPTED
1797587768844 HTTP_ACCEPTED
1797587906467 HTTP_ACCEPTED

## [операционные метрики]

delivery_wake_alarm=545
delivery_wake_start=1
service_created=1
service_start_command=83
core_ready=1
foreground_enter=81
foreground_leave=80
message_persisted=49
message_attempts=25239
message_deferred=25176
expired_file_copies=6
message_retries=25190
message_transport_accepted=61
message_ack=41
expired_file_rows=2
story_received=1
story_feedback_sent=4
story_enqueued=1
story_packet_attempts=3890
story_packet_accepted=2
story_transport_round_complete=2
story_packet_deferred=3888
story_feedback_deferred=7
story_feedback_broadcast=1
file_wait_attempts=1100
story_presence_wake=2
file_retry=1171
story_expired=7
seal_deferred=157
delete_requested=1
delete_retry=2
delete_ack_matched=1
file_route_changes=6
file_complete_out=1
file_confirmed_bytes_out=3426992

истории: попыток=3890 · отдано напрямую=2 · не отдано напрямую=3888

latency=core_ready_uptime · n=1 · p50_upper_ms=500 · p95_upper_ms=500 · max_ms=268
latency=resume_ready_uptime · n=81 · p50_upper_ms=10 · p95_upper_ms=10 · max_ms=1
latency=message_first_transport_uptime · n=40 · p50_upper_ms=-1 · p95_upper_ms=-1 · max_ms=369066940
latency=message_ack_uptime · n=41 · p50_upper_ms=-1 · p95_upper_ms=-1 · max_ms=369067049
latency=file_complete_out_wall · n=1 · p50_upper_ms=-1 · p95_upper_ms=-1 · max_ms=32286577

core_ready_uptime: от создания службы до отметки запуска ядра; resume_ready_uptime: от появления экрана до отметки запуска или ранее подтверждённого кэша.

file_route=lan · attempts=7380 · failed=6502
file_route=udp · attempts=6502 · failed=3931
file_route=quic · attempts=3931 · failed=1145
file_route=broker · attempts=1145 · failed=1143
file_route=binary · attempts=130 · failed=41
file_route — попытки ПУТИ на каждый кадр, а не число передач: всего=19088 · отказов=12762

message_pending_tracked=8 · oldest_pending_uptime_ms=465412268
foreground_uptime_ms=6270495 · background_uptime_ms=467172691
file_last_confirmed_goodput_in_bps=-1 · out_bps=106

## [температура и CPU]

battery_temperature_c=39.1 · android_thermal_status=none
foreground_cpu_ms=1929284 · foreground_awake_ms=6270200 · foreground_cpu_percent_one_core=30.8
background_cpu_ms=14133772 · background_awake_ms=467173288 · background_cpu_percent_one_core=3.0
топ потоков по CPU: tokio-rt-worker=1478750 мс · apu-core-lifecy=922440 мс · HeapTaskDaemon=708670 мс · RenderThread=675470 мс · mDNS_daemon=446170 мс · dimir.messenger=294560 мс

## [запуск процесса: Application.onCreate]

application_phase=finished · application_elapsed_ms=597
application_injection_ms=120 · application_preparing_ms=89 · application_restore_ms=1 · application_identity_history_ms=6 · application_obsolete_cleanup_ms=276 · application_after_cleanup_ms=105

## [запуск службы: текущий процесс]

startup_phase=finished · startup_elapsed_ms=266
preparing_keys_ms=114 · waiting_lifecycle_ms=1 · initializing_engine_ms=108
engine_step=returned · engine_step_ms=checking_existing:0,reserving_slot:1,preparing_core:13,creating_engine:14,applying_policy:12,starting_engine:65,reading_node:0,reading_public_key:1

## [динамика хранилища]

baseline_age_ms=2850 · physical_delta_bytes=0
live_rows_delta=0 · expired_rows_delta=0

## [устойчивый журнал фаз]

phase_journal=ready · max_entries=64 · max_read_bytes=32768 · local_only=true
(64 записей background/foreground, последняя: phase=foreground · ago_ms=9424)

## [энергия и фон]

core_wake_acquisitions=4517 · core_wake_timed_upper_ms=396098577
call_wake_acquisitions=0 · call_wake_timed_upper_ms=0
wifi_multicast_acquisitions=86 · wifi_multicast_held_ms=3180381
дедуп входящих: кэш=3858/4096 · повторов пропущено=42790

## [расход энергии по узлам]

самоконтроль нагрузки: сервер=true · бюджет=60% · окно=1% · состояние=работаем полностью · уступал раз=12
battery_charge_uah=2621940 · battery_current_now_ua=886200 · app_uid_rx_bytes=2550933264 · app_uid_tx_bytes=3751227938

piggyback_window_15s: active=false · remaining_ms=0 · opened=27 · flushes=48 · last_flush_ago_ms=7371163 · dirty=false

радио ядра: окна_отправки=7569 · STUN=1184 · mDNS_поиск=3664 · mDNS_анонс=446 · PEX=7461 · прямой_пульс=20261
брокер и QUIC: MQTT_маяк=7649 · MQTT_слухи=463 · MQTT_пересылка_исх=257261 · MQTT_входящие=583329 · QUIC_исх_соед=2196 · QUIC_вх_соед=1242 · QUIC_исх_кадров=57195 · QUIC_вх_кадров=63325 · QUIC_закрыто_по_простою=2503

топ фоновых задач: очередь_исходящих=26280180мс (5961 раз, макс 50167мс), события_ядра=20128114мс (302638 раз, макс 72902мс), фоновые_задачи=9512830мс (1479 раз, макс 685904мс), ждущие_ACK=6891122мс (5747 раз, макс 13571мс), файлы=6288334мс (7746 раз, макс 225402мс), ожидание_очереди_файлов=2105291мс (229 раз, макс 160483мс)

события_ядра по типам: message_received=8378708мс (81601 раз, макс 72902мс), msg_group=3718178мс (2613 раз, макс 53648мс), grp_handle=3715789мс (584 раз, макс 53648мс), msg_file=2571251мс (11166 раз, макс 72869мс), msg_open=1184446мс (71982 раз, макс 220мс), msg_bind=422050мс (27858 раз, макс 1069мс), peer_discovered=113277мс (40241 раз, макс 2734мс), message_status_changed=19359мс (42914 раз, макс 11мс)

фоновые задачи по именам: pushwakerecovery=5075282мс (350 раз, макс 70260мс), profilesync=1741467мс (22 раз, макс 557295мс), groupinforesync=1626387мс (6 раз, макс 685904мс), pushtoken=1049971мс (235 раз, макс 20291мс), maintenance=9933мс (24 раз, макс 735мс), relaywake=2703мс (23 раз, макс 1191мс)
