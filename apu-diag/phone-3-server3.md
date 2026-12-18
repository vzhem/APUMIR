# APU · Логи программы (apu-diag/6) — телефон 3 (server3)

Создан: 2026-12-18 13:10:34 GMT+03:00
Сессия программы: с 07:28:15 (1 дн 5 ч)

## [сводка]

✔ Сеть: Wi-Fi, интернет есть, тарифицируется
✔ Брокер: на связи, подтверждена 21 с назад · через брокер по TCP
✔ Ядро: работает, пиров 1, очередь событий 0
✔ Локальные ключи: подпись legacy+ed25519-sidecar-v1, обмен ready
• Прямой рой: подтверждённых соседей 0 (connected_peers=1); внешний транспорт разрешён
✔ Сообщения: принято 44, отправлено 1, подтверждено 2 · последнее входящее 41 мин назад · отложено до сети 1 · ACK по завершённой строке 5
• Передачи: в работе 0, раздаётся 1, завершено 7, ошибок 0
✔ Прямой канал: согласовано 0, отдано 0 (0 Б), принято 37 (4.5 МиБ)
• Батарея: 77%, оптимизация батареи снята

## [окружение]

app=v11.74.598 (11074598)
android=17 (SDK 37)
device=HONOR MTN-NX1
abi=arm64-v8a
locale=ru · tz=Europe/Moscow
memory=20/384 МиБ
storage_free=148.54 ГиБ
session_uptime=1 дн 5 ч

## [сеть]

transport=Wi-Fi · internet=true · metered=true · vpn=false
swarm=Обычный · online_helper_participation=true · im_the_server=true
power_save=false · doze=false · battery_exempt=true
battery=77% (разряд)

## [обновления]

last_notification_attempt_kind=peer · last_notification_attempt_result=already_notified
last_notification_attempt_at=2026-12-12 20:12:44

## [ядро]

running=true · connected_peers=1 · signed_direct_swarm_peers=0
pending_events=0 · relay_custody=durable-encrypted · quarantine=0 · core_starts=1

## [mqtt]

path=через брокер по TCP · connected=true · conn_ack_ago=21 с
last_error_ago=620 с
last_error=не удалось найти адрес узла (I/O: failed to lookup address information: No address associated with hostname · mqtt_secondary=wss/ready)
raw=MQTT: tcp broker.emqx.io:1883, ConnAck 21 с назад, ошибка 620 с назад: ...

## [помощники]

local_participation_enabled=true
attempts_after_direct_failure=2 · attempts_without_candidates=2 · attempts_not_prepared=2
route_unavailable=0 · primary_legs_started=0 · reserve_legs_started=0
helper_stream_writes_succeeded=0 · attempts_without_receipt=1

## [сообщения]

входящих=44 · исходящих=1 · подтверждений=2
ACK нашли ожидающую строку=2 · ACK по завершённой=5 · ACK без локальной=0
отложено=1 · не ушло=0
последнее входящее=12:29:06 (41 мин назад) · последнее исходящее=10:17:03 (2 ч назад) · последнее подтверждение=08:28:35 (4 ч назад)
не вскрылось=0
очередь ядра: своё=нет данных · чужая пересылка=нет данных · получателей=нет данных
вытеснений=0 · смена ключа=0

## [push]

маршрутов=11 · фаза=registered · последний_статус_регистрации=23 с назад
восстановление_маршрута=156 раз · причина=server_unavailable
сигналов=1143 · отклонено=0
сигнал_назад=10 мин 21 с назад · разбудили_на_месте=да
исходящие_попытки_пробуждения=929 · последнее=accepted (23 с назад)
принято_службой=23 с назад · пробуждения_групп=35 · принято=3
эпох_собеседников=7
эпоха_своя: обычным_сообщением=1293 через_ящик=0 не_ушла=6
эпоха_чужая: принято=92 отклонено=0 · повтор=1121
просьб_об_эпохе=238 · придержано=172
ящик_пробуждения=ждёт, ближайшее через меньше минуты

этапы_push: 7×HTTP_TRANSPORT_ERROR, затем FCM_CALLBACK/FCM_HIGH_PRIORITY/INBOX_QUEUED/CORE_NUDGED/MAILBOX_STARTED/HTTP_ACCEPTED; позже MAILBOX_STARTED×срыв с MAILBOX_RETRY (13:00:47–13:00:51 — пачка MAILBOX_STARTED/RETRY), снова FCM_CALLBACK и HTTP_TRANSPORT_ERROR/HTTP_ACCEPTED.

## [операционные метрики]

service_created=1 · service_start_command=31 · core_ready=1
foreground_enter=29 · foreground_leave=28 · delivery_wake_alarm=15 · seal_deferred=13
message_ack=2 · message_ack_untracked=1 · message_persisted=3
message_attempts=65 · message_retries=62 · message_deferred=60 · message_transport_accepted=4
latency=core_ready_uptime max_ms=286 · resume_ready_uptime max_ms=1
latency=message_first_transport_uptime n=2 max_ms=6447131
latency=message_ack_uptime n=1 max_ms=18843665
message_pending_tracked=2 · oldest_pending_uptime_ms=6353692
foreground_uptime_ms=2568664 · background_uptime_ms=64752408

## [температура и CPU]

battery_temperature_c=28.0 · android_thermal_status=none
foreground_cpu_percent_one_core=10.8 · background_cpu_percent_one_core=0.3
топ потоков: RenderThread=67370 мс · dimir.messenger=36720 мс · tokio-rt-worker=25240 мс

## [энергия и фон]

core_wake_acquisitions=132 · core_wake_timed_upper_ms=32886514
wifi_multicast_acquisitions=31 · wifi_multicast_held_ms=1058753
дедуп входящих: кэш=266/4096 · повторов пропущено=2406
самоконтроль нагрузки: сервер=true · бюджет=60% · окно=1% · уступал раз=0
battery_charge_uah=5965 · battery_current_now_ua=-162
app_uid_rx_bytes=1492532573 · app_uid_tx_bytes=158000949
piggyback_window_15s: active=false · opened=3 · flushes=3 · last_flush_ago_ms=2374060
радио ядра: окна_отправки=150 · STUN=69 · mDNS_поиск=142 · mDNS_анонс=48 · PEX=376 · прямой_пульс=165
брокер и QUIC: MQTT_маяк=51 · MQTT_слухи=5 · MQTT_пересылка_исх=7502 · MQTT_входящие=16871 · QUIC_исх_соед=121 · QUIC_вх_соед=58 · QUIC_исх_кадров=2064 · QUIC_вх_кадров=1558 · QUIC_закрыто_по_простою=131

топ фоновых задач: ожидание_очереди_файлов=36177072мс (88 раз, макс 4852998мс), события_ядра=2750323мс (14780 раз, макс 104315мс), файлы=1945678мс (388 раз, макс 113219мс), фоновые_задачи=1484047мс (501 раз, макс 77905мс), ждущие_ACK=1346711мс (105 раз, макс 117154мс), очередь_исходящих=656433мс (168 раз, макс 73727мс)

события_ядра: message_received=939550мс (5028 раз, макс 104315мс), msg_group=868031мс (341 раз, макс 104137мс), grp_handle=867855мс (191 раз), msg_open=30707мс (3484 раз), msg_bind=24677мс (1016 раз), peer_discovered=18692мс (1096 раз), message_status_changed=291мс (1226 раз), file_chunk_received=183мс (37 раз)

фоновые задачи по именам: pushtoken=699539мс (68 раз, макс 77422мс), pushwake=474046мс (182 раз, макс 75078мс), pushwakerecovery=272870мс (37 раз, макс 77905мс), relaywake=23886мс (4 раз), groupinforesync=6524мс (3 раз), maintenance=2972мс (5 раз)

## [очистка пересылки]

durable_expired_removed_in_window=0 · quarantine_removed_in_window=0 · cleanup_failures_in_window=0
old_markers_removed_in_window=0 · compactions_in_window=0 · ram_ack_removed_latest=-1

## [доставка историй]

story_outbox=ready · pending_recipient_jobs=0 · max_jobs=256 · oldest_age_ms=-1

## [видеоаватары]

собеседников с видео: 2 · роликов на месте: 2
объявления: принято 3646, прямых отправок 2062, не ушло сразу 2852
просьбы: прямых отправок 47, не ушло сразу 17, принято 0
файлы: получено 2, отклонено 0

## [отклики на истории]

feedback_snapshot=ready · stories_with_feedback=0 · pending_tasks=0

## [Автоматическое обслуживание]

op=core_events · completed=14780 · failed=0 · total_ms=2750323 · max_ms=104315 · paused=51 · paused_max_ms=2989437
op=file_pump · completed=388 · total_ms=1945678 · max_ms=113219 · paused=82 · paused_max_ms=4947941
op=group_file_pump · completed=186 · total_ms=12513
op=apk_pump · completed=186 · total_ms=45460
op=direct_delete_pump · completed=242 · total_ms=832
op=group_delete_pump · completed=242 · total_ms=128
op=story_pump · completed=248 · total_ms=28009 · max_ms=18923 · paused=1 · paused_max_ms=2004627
op=report_facts · completed=2 · total_ms=141
op=logcat_read · completed=2 · total_ms=143
op=storage_audit · completed=2 · total_ms=51
op=key_mode_probe · completed=2 · total_ms=77
op=feature_pack_pump · completed=186 · total_ms=13
op=outbox_pump · completed=168 · total_ms=656433 · max_ms=73727 · paused=6 · paused_max_ms=517634
op=unconfirmed_outbox_pump · completed=105 · total_ms=1346711 · max_ms=117154 · paused=34 · paused_max_ms=2562385
op=custody_reconcile · completed=138 · total_ms=123460 · max_ms=74637 · paused=4 · paused_max_ms=2007649
op=deferred_delivery_pump · completed=98 · total_ms=489
op=piggyback_flush · completed=3 · total_ms=4
op=piggyback_task · completed=27 · total_ms=81980 · max_ms=21679
op=file_pump_wait · completed=88 · total_ms=36177072 · max_ms=4852998
op=worker · completed=501 · failed=0 · cancelled=11 · total_ms=1484047 · max_ms=77905 · paused=28 · paused_max_ms=5398867

## [предыдущие завершения]

os_exit_history=ready
reason=other · ago_ms=107027802
reason=other · ago_ms=197048418
reason=other · ago_ms=237533786

## [хранилище пересылки]

storage_audit=ready · elapsed_ms=7
db_bytes=13189120 · wal_bytes=0 · shm_bytes=32768
page_size=4096 · page_count=3220 · freelist_count=2889
reusable_page_bytes=11833344 · non_freelist_page_bytes=1355776 · auto_vacuum_mode=2
tombstones=44 · tombstone_older_than_7d=8 · oldest_removed_epoch_ms=1796926716812 · newest_removed_epoch_ms=1797571717642
table=legacy · rows=0
table=encrypted · rows=631 · sampled=512 · sampled_bytes=677236 · largest_sampled_record_bytes=4102 · live_total_rows=631 · earliest_expiry_epoch_ms=1797590007093
  распределение by peer: peer-4=103, peer-5=95, peer-2=73, peer-3=79, peer-7=70, peer-6=60, peer-8=8, peer-12=7, peer-1=7, peer-13=4, peer-9=2, peer-10=1, peer-11=1, peer-14=2
table=quarantine · rows=0
store=legacy · status=missing

## [передачи]

в работе=0 · раздаётся=1 · завершено=7 · ошибок=0 · отменено=0
held_custody_bytes=0 · срок хранения новых файлов=24 ч · убрано просроченного=0
state.COMPLETE=7 · state.SEEDING=1

## [сессия]

передач начато=0 · приёмов начато=0 · завершено=0 · ошибок=0
F4-диапазонов принято=37 · F4-байт принято=4770337
событий сети=38 · запусков ядра=1 · отказов старта=0

## [присутствие]

режим маяка: обычный (известных соседей 1, широкий с 50) · подтверждённых прямых соседей 0
наблюдений принято: 966 (впервые вышли в сеть: 97) · тяжёлых 220 · лёгких 746
отброшено: 129 (устаревших 129)
ВНИМАНИЕ: наблюдений без контакта в телефоне — 35
сейчас «в сети»: 0 из 0 отслеживаемых
снято: молчанием свыше 200 с — 106

## [журнал] (последние события этой сессии)

07:28:15 app: процесс приложения запущен
07:28:15 core: служба ядра запускается
07:28:15 net: мобильная сеть, internet=true
07:28:16 _______: чужие сообщения не берём: роль сервера выключена
07:28:16 ✔ core: ядро поднято
07:28:16 F4: прямой канал: принят диапазон куска=1/16/10 байт=131088
07:31:50 ✔ msg: входящие доходят: в переписку легло 1-е сообщение
12:37:24 _______: чужие сообщения берём: включён режим «Я сервер»
13:17:10 net: VPN → потеряна активная сеть → мобильная сеть
16:30:47 net: потеряна активная сеть → мобильная сеть → VPN
17:04:05 net: Wi-Fi
19:03:38 net: потеряна активная сеть → мобильная сеть → Wi-Fi
19:31:18 net: VPN
21:21:40 net: потеряна активная сеть → Wi-Fi
07:04:04 net: потеряна активная сеть → мобильная сеть → Wi-Fi
07:19:33 net: VPN → потеряна активная сеть → мобильная сеть
10:14:33 net: Wi-Fi
10:17:03 msg: исходящее отправлено: с этого телефона ушло 1
10:45:05 net: потеряна активная сеть → Wi-Fi
11:22:58 net: мобильная сеть → Wi-Fi
11:49:28 net: мобильная сеть → Wi-Fi → VPN → потеряна активная сеть → Wi-Fi
12:28:42 ✔ msg: входящие доходят: в переписку легло 20-е сообщение
12:29:05 ✔ msg: входящие доходят: в переписку легло 40-е сообщение
12:31:00 msg: исходящее ожидает условий (1-я попытка): нужны связь и доступные ключи; доставка не подтверждена
12:31:27 rank: запрос ранга поставлен в очередь ядра: собеседник сейчас не в прямой связи
итого журнала событий: записей 90, предупреждений 11, ошибок 0

## [лог процесса]

уровни в ограниченной выборке logcat: предупреждений W=99, ошибок/фатальных E/F=5
13:10:09 W p2p_core: MQTT SESSION RESTART FAILED: target_generation=93 attempt=1 error=наш брокер не ответил ConnAck за 20 с - пробуем публичных; next_retry_in=2s
13:10:09 W p2p_core: MQTT SESSION RESTART SCHEDULED: from_generation=92 to_generation=93 attempt=2 delay=2s
13:10:09 I p2p_core: ONLINE_HELPER event=attempt_result outcome=local_wait_timeout elapsed_ms=60708
13:10:09 I p2p_core: ONLINE_HELPER event=attempt_started cause=direct_send_failed
13:10:09 I FileTransferRouter: File HELLO sent to 62eba62d (force=false)
13:10:09 I p2p_core: ONLINE_HELPER event=candidates selected=0 / no_candidates / attempt_result outcome=not_prepared elapsed_ms=6
13:10:09 W p2p_core: STUN(7777): [ip] timed out
13:10:09 W p2p_core: DIRECT: connect to [ip] failed: timed out
13:10:09 W p2p_core: DIRECT: connect to [[ipv6]]:7777 failed: timed out
13:10:09 W p2p_core: quinn_udp: sendmsg error: NetworkUnreachable, destination [[ipv6]]:7777
13:10:09 W p2p_core: QUIC: inbound handshake failed: aborted by peer (×7)
13:10:09 I p2p_core: APU_POWER: window_active=true windows=150 stun=69 mdns_scan=142 mdns_pub=48 pex=376 ppres=165 mqtt_pres=51 mqtt_gossip=5 mqtt_relay_out=7502 mqtt_in=16871 quic_conn_out=121 quic_conn_in=58 quic_out=2064 quic_in=1558 quic_idle_closed=131
13:10:12 I p2p_core: MQTT: initializing primary session broker.emqx.io:1883
13:10:12 I p2p_core: MQTT: secondary via WSS p2p-relay.apuchat.workers.dev/mqtt:443
13:10:12 I p2p_core: MQTT SECONDARY STATUS: state=starting mode=dual_publish max_fanout=2
13:10:12 I p2p_core: MQTT SESSION: presence request queued after ConnAck generation=93
13:10:12 I p2p_core: MQTT SESSION RECOVERED: generation=93 ConnAck=true subscription_request=true
13:10:12 I p2p_core: MQTT: manual presence announce queued (addr=Some/None)
13:10:12 I p2p_core: MQTT SECONDARY READY: ConnAck and subscription request queued
13:10:13 I FileTransferRouter: lan-seek [contact]: signal send failed, falling back to mesh
13:10:13 I FileTransferRouter: File HELLO sent to 62eba62d (force=false)
13:10:14 W p2p_core: STUN(7777): [[ipv6]]:443 timed out
13:10:19 W p2p_core: STUN(7777): [ip] timed out
13:10:24 W p2p_core: STUN(7777): [[ipv6]]:19302 timed out
13:10:29 W p2p_core: STUN(7777): [ip] timed out
