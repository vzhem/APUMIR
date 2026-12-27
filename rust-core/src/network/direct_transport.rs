//! # Direct transport — один QUIC-endpoint на движок (этап K1, v11.70.24)
//!
//! До v11.70.24 каждое прямое сообщение открывало **новый** endpoint: новый
//! UDP-сокет, новый самоподписанный сертификат, полное рукопожатие TLS 1.3,
//! и всё это под `block_on` в потоке вызывающего (до 10 с). Получатель видел
//! каждое сообщение как новое соединение с нового порта; отображения на NAT
//! жили ровно одно сообщение; внешний адрес спрашивали у STUN с ещё одного,
//! временного сокета - так что в presence уходил порт, за которым никто не
//! слушал.
//!
//! Теперь:
//!
//! - **Один endpoint** (`0.0.0.0:7777`) и для входящих, и для исходящих.
//!   Собеседник видит нас всегда с одного порта - того, который мы
//!   объявляем в presence. Через этот же сокет уходит запрос STUN, поэтому
//!   отражённый адрес - настоящий адрес нашего QUIC.
//! - **Пул соединений** ([`ConnectionPool`]): второе сообщение тому же
//!   узлу идёт по уже открытому соединению - микросекунды вместо сотен
//!   миллисекунд и лишнего трафика рукопожатия.
//! - **Соединения двусторонние.** Входящее соединение от узла `X` после
//!   первого кадра «усыновляется» пулом под ключом `X`: наш ответ `X` идёт
//!   по нему же. Это главное для NAT: если `X` смог дозвониться до нас, мы
//!   отвечаем ему по уже пробитому пути, даже когда сами дозвониться не
//!   смогли бы (симметричный NAT у `X`). Чем больше живых соединений в
//!   сети, тем больше пар достижимы без брокера.
//! - **Keep-alive** раз в 20 с со стороны инициатора: отображение на NAT не
//!   протухает, соединение переживает паузы в разговоре.
//! - **Отправка не держит поток вызывающего** дольше [`DIRECT_SEND_BUDGET`]:
//!   работа идёт в задачах tokio, по одному исполнителю на узел. Интерактивные
//!   кадры обгоняют ожидающие бинарные данные файла; внутри каждого класса
//!   сохраняется FIFO, а разные узлы работают параллельно.
//!
//! Формат кадра не менялся (`sender|msgId|chatId|text` в uni-стриме с
//! префиксом длины), смысл ответа `bool` = «получатель подтвердил приём
//! стрима» - тоже. Старые телефоны принимают такие соединения без
//! изменений: для них это QUIC-клиент, который не закрывает соединение
//! после первого стрима.

use std::borrow::Cow;
use std::collections::HashMap;
use std::future::Future;
use std::net::SocketAddr;
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, Instant};

use tokio::sync::{mpsc, oneshot};

use super::connection_pool::ConnectionPool;
use super::quic_client::{QuicClient, QuicConnection, UdpSideChannel};

/// Сколько вызывающий поток готов ждать ответа «доставлено / нет».
///
/// Раньше было до 10 с (5 на connect + 5 на запись). Если за этот срок
/// ответа нет - отправка считается неудачной, а сообщение уходит запасным
/// путём (брокер / relay-очередь), как и раньше при любой ошибке QUIC.
pub const DIRECT_SEND_BUDGET: Duration = Duration::from_secs(10);

/// Таймаут рукопожатия с узлом, соединения с которым ещё нет.
pub const CONNECT_TIMEOUT: Duration = Duration::from_secs(4);

/// Таймаут записи одного стрима по уже открытому соединению (кадр файла -
/// до ~175 КБ, на медленном мобильном канале это секунды).
///
/// Худший случай укладывается в бюджет: мгновенная ошибка на соединении
/// из пула + 4 с рукопожатие + 5 с запись < 10 с. После ТАЙМАУТА на
/// соединении из пула повтора нет (иначе 5 + 4 + 5 > бюджета) - вызывающий
/// получает честный ответ, а не «false, но потом всё-таки дошло».
pub const STREAM_TIMEOUT: Duration = Duration::from_secs(5);

/// Максимум одновременно живых соединений в пуле.
pub const POOL_CAPACITY: usize = 256;

/// Соединение, по которому давно ничего не ходило, закрываем сами -
/// keep-alive иначе держал бы его вечно.
/// 20 секунд достаточно для немедленного ответа собеседника и сопутствующих
/// служебных кадров окна отправки (~15 с), после чего радио засыпает.
pub const POOL_IDLE_TIMEOUT: Duration = Duration::from_secs(20);

/// Полоса узла без работы столько времени сворачивается.
const LANE_IDLE_TIMEOUT: Duration = Duration::from_secs(60);

/// Рукопожатие входящего соединения дольше этого - обрываем.
const INBOUND_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);

/// После неудачи с адресом повторные отправки на тот же адрес в этом окне
/// получают `false` сразу, без нового 4-секундного ожидания: отправитель
/// файла шлёт кадры один за другим, и каждый мёртвый адрес стоил бы ему
/// секунд. Окно короткое - узел мог как раз появиться.
const FAIL_FAST_BASE_SECS: u64 = 15;

/// Окно fail-fast по подряд идущим неудачам подключения на тот же адрес:
/// 15 с → 30 → 60 → 120 → 240 с (потолок). При длинной раздаче мёртвому
/// пиру фиксированное окно 15 с всё равно давало ~25 реальных попыток
/// подключения за 6 минут на пира (server7, v11.74.633: 305 отказов QUIC);
/// экспонента режет это в разы, а смена адреса или успех сбрасывают ряд.
fn fail_fast_window(streak: u32) -> Duration {
    let shift = streak.saturating_sub(1).min(4);
    Duration::from_secs(FAIL_FAST_BASE_SECS << shift)
}

/// Подряд идущих ошибок чтения на одном соединении больше этого - считаем
/// соединение безнадёжным (страховка от плотного цикла).
const MAX_CONSECUTIVE_READ_ERRORS: u32 = 16;

/// Ёмкость общей очереди команд и каждой из двух очередей полосы узла.
/// Файлы не занимают зарезервированное место интерактивных кадров; при
/// переполнении соответствующего класса вызывающий получает `false`.
const COMMAND_QUEUE_CAPACITY: usize = 512;
const LANE_QUEUE_CAPACITY: usize = 64;

/// Обработчик входящего кадра. Получает сырые байты стрима; возвращает
/// идентификатор отправителя (`pk_…`), если кадр разобран и принят, иначе
/// `None`. По нему пул усыновляет входящее соединение.
pub type FrameHandler = Arc<dyn Fn(Vec<u8>) -> Option<String> + Send + Sync + 'static>;

/// Discovery frames are created/verified against the real connection's TLS exporter.
/// Existing text/file handlers and their wire formats are deliberately unchanged.
pub type BoundFrameFactory = Arc<dyn Fn([u8; 32], SocketAddr) -> Option<Vec<u8>> + Send + Sync + 'static>;
pub type BoundFrameHandler = Arc<dyn Fn(&[u8], [u8; 32], SocketAddr) -> BoundFrameResult + Send + Sync + 'static>;

/// Handles a C1 file-session bidirectional stream on a connection already accepted by this shared
/// endpoint. The handler is optional: older engine setups continue to accept only legacy uni-stream
/// text/file frames. It must bound its own work and never block the direct transport read loop.
pub type FileSessionHandler = Arc<
    dyn Fn(QuicConnection) -> Pin<Box<dyn Future<Output = ()> + Send>> + Send + Sync + 'static,
>;

#[derive(Default)]
pub struct BoundFrameResult {
    pub sender: Option<String>,
    pub response: Option<Vec<u8>>,
}

enum FramePayload {
    Plain(Vec<u8>),
    Bound(BoundFrameFactory),
}


/// Хук адреса (docs/ADDRESS_BOOK.md): реальный адрес входящего
/// соединения — самый свежий адрес, который вообще возможен. Срабатывает
/// при «усыновлении» (новое входящее соединение от узла, с которым живого
/// уже нет). По умолчанию нет — старые вызовы `start()` ведут себя как
/// раньше.
pub type InboundHandler = Arc<dyn Fn(&str, SocketAddr) + Send + Sync + 'static>;

/// Какой стрим открыть под кадр.
///
/// K3: бинарные кадры файлов (`APUF`, `file_wire`) идут с приоритетом
/// данных (FILE_DATA_STREAM_PRIORITY в `quic_client.rs`) и не ждут за
/// собой интерактивные сообщения; формат стрима (длина + payload) и
/// семантика ответа не меняются — старые телефоны принимают такой стрим
/// как очередное сообщение и молча отбрасывают неразобранный кадр.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum JobKind {
    /// Текстовый кадр `sender|msgId|chatId|text` (сообщения, пакеты).
    Interactive,
    /// Бинарный кадр файла (K3).
    FileData,
}

/// Куда вернуть результат отправки.
enum Reply {
    /// Поток вне runtime (Kotlin → uniffi): ждёт на синхронном канале.
    Blocking(std::sync::mpsc::SyncSender<bool>),
    /// Задача внутри runtime.
    Async(oneshot::Sender<bool>),
}

impl Reply {
    fn send(self, sent: bool) {
        match self {
            Reply::Blocking(tx) => {
                let _ = tx.try_send(sent);
            }
            Reply::Async(tx) => {
                let _ = tx.send(sent);
            }
        }
    }
}

/// Одна отправка в полосе узла.
struct SendJob {
    /// Адрес для НОВОГО соединения. `None` - адрес неизвестен: отправка
    /// возможна только по уже живому соединению из пула (например,
    /// усыновлённому входящему от узла за симметричным NAT).
    addr: Option<SocketAddr>,
    payload: FramePayload,
    kind: JobKind,
    reply: Reply,
    /// Когда поставлена в очередь. Если вызывающий уже отчаялся ждать
    /// (прошло больше [`DIRECT_SEND_BUDGET`]), кадр не отправляем: он уже
    /// ушёл запасным путём, второй экземпляр только съест канал.
    enqueued_at: Instant,
}

/// Команда транспорту.
enum Command {
    Send {
        peer_id: String,
        job: SendJob,
    },
    /// Забыть соединение с узлом (адрес сменился / узел пропал).
    Forget {
        peer_id: String,
    },
    /// Сменить сеть (Wi-Fi → мобильная, VPN, авиарежим): все соединения
    /// открыты со старым адресом источника и маршрутом, поэтому пул
    /// закрывается целиком. Очередь сообщений это не трогает: она живёт
    /// выше транспорта (`relay_queue`/Room), а недосланное повторится.
    ForgetAll,
}

/// Общее состояние транспорта.
/// K4: `Clone` нужен движку, чтобы отдать рукоятку отдельному потоку
/// личного presence, не держа замок `Option<DirectTransport>` на время
/// блокирующей отправки (до [`DIRECT_SEND_BUDGET`] на узел).
#[derive(Clone)]
struct Shared {
    client: Arc<QuicClient>,
    pool: Arc<ConnectionPool>,
    on_frame: FrameHandler,
    /// Хук адреса входящего соединения (docs/ADDRESS_BOOK.md). `None` —
    /// без азбуки (старые вызовы, тесты).
    on_inbound: Option<InboundHandler>,
    on_bound_frame: Option<BoundFrameHandler>,
    on_file_session: Option<FileSessionHandler>,
    /// «Только через relay» / «экономия трафика на мобильной»: прямой канал
    /// не используется ни на отправку, ни на приём. Сокет остаётся открытым
    /// (закрывать и поднимать заново дороже и рискованнее), но кадры в него
    /// не уходят, а входящие соединения закрываются сразу. Ставится из
    /// настроек: `P2PCore::set_network_path_policy`.
    relay_only: Arc<std::sync::atomic::AtomicBool>,
    /// Второй стек узла: адреса, которые пробуются, если основной не ответил.
    /// Заполняется движком, когда mDNS/QR принёс больше одного адреса
    /// (см. `mdns::DiscoveredNode::alt_addresses`). Ключ — peer_id в байтах,
    /// как в пуле.
    alternatives: Arc<std::sync::Mutex<HashMap<Vec<u8>, Vec<SocketAddr>>>>,
}

impl Shared {
    /// Усыновить входящее соединение под ключом отправителя, если живого
    /// соединения с ним ещё нет.
    async fn adopt(&self, sender: &str, conn: &QuicConnection) {
        let key = sender.as_bytes().to_vec();
        if self.pool.get(&key).await.is_some() {
            return;
        }
        match self.pool.insert(key, conn.clone()).await {
            Ok(()) => {
                // dual-stack: IPv4-пир приходит сюда как ::ffff:a.b.c.d —
                // в азбуку адресов он должен попасть обычным IPv4.
                let remote = crate::network::dual_stack::canonical(conn.remote_address());
                tracing::info!(
                    "DIRECT: adopted inbound connection from {} at {}",
                    sender,
                    remote
                );
                // Азбука адресов: реальный адрес соединения записываем
                // (раньше он жил только в пуле и умирал с ним).
                if let Some(ref on_inbound) = self.on_inbound {
                    on_inbound(sender, remote);
                }
            }
            Err(e) => tracing::debug!("DIRECT: inbound from {} not pooled: {}", sender, e),
        }
    }
}

/// Рукоятка транспорта: живёт в `P2PCore`, клонируется дёшево.
///
/// K4: клонируется (канал команд + общий `Arc`), поэтому движок может
/// держать свою копию в отдельном потоке presence и в то же время отдавать
/// `Option<DirectTransport>` из-под замка в FFI-вызовах.
#[derive(Clone)]
pub struct DirectTransport {
    tx: mpsc::Sender<Command>,
    shared: Arc<Shared>,
}

impl DirectTransport {
    /// Поднять транспорт внутри уже работающего tokio-runtime: общий
    /// endpoint, приём входящих соединений, цикл команд. Без хука адреса
    /// (азбука адресов) — см. [`DirectTransport::start_with_inbound`].
    ///
    /// Возвращает рукоятку и боковой канал общего сокета (для STUN).
    pub fn start(
        bind_addr: SocketAddr,
        on_frame: FrameHandler,
    ) -> Result<(Self, UdpSideChannel), String> {
        Self::start_with_inbound(bind_addr, on_frame, None)
    }

    /// То же, что [`DirectTransport::start`], но с необязательным хуком
    /// адреса входящего соединения (docs/ADDRESS_BOOK.md): при
    /// «усыновлении» движок узнаёт реальный адрес пира и записывает его в
    /// азбуку. `None` — как `start()`.
    pub fn start_with_inbound(
        bind_addr: SocketAddr,
        on_frame: FrameHandler,
        on_inbound: Option<InboundHandler>,
    ) -> Result<(Self, UdpSideChannel), String> {
        Self::start_with_handlers(bind_addr, on_frame, on_inbound, None, None)
    }

    pub fn start_with_handlers(
        bind_addr: SocketAddr,
        on_frame: FrameHandler,
        on_inbound: Option<InboundHandler>,
        on_bound_frame: Option<BoundFrameHandler>,
        on_file_session: Option<FileSessionHandler>,
    ) -> Result<(Self, UdpSideChannel), String> {
        let (client, side) =
            QuicClient::new_with_side_channel(bind_addr).map_err(|e| e.to_string())?;
        let shared = Arc::new(Shared {
            alternatives: Arc::new(std::sync::Mutex::new(HashMap::new())),
            relay_only: Arc::new(std::sync::atomic::AtomicBool::new(false)),
            client: Arc::new(client),
            pool: Arc::new(ConnectionPool::with_idle_timeout(
                POOL_CAPACITY,
                POOL_IDLE_TIMEOUT,
            )),
            on_frame,
            on_inbound,
            on_bound_frame,
            on_file_session,
        });
        let (tx, rx) = mpsc::channel(COMMAND_QUEUE_CAPACITY);
        tokio::spawn(run_accept_loop(Arc::clone(&shared)));
        tokio::spawn(run_command_loop(rx, Arc::clone(&shared)));
        Ok((DirectTransport { tx, shared }, side))
    }

    /// Локальный адрес endpoint'а.
    pub fn local_addr(&self) -> SocketAddr {
        self.shared.client.local_address()
    }

    /// Отправить кадр и дождаться ответа - **блокирующий** вызов для потока
    /// вне runtime (Kotlin → uniffi). Не дольше [`DIRECT_SEND_BUDGET`].
    ///
    /// `true` = получатель подтвердил приём стрима. `false` = не удалось
    /// (нет соединения, таймаут, очередь переполнена) - вызывающий уходит
    /// на запасной путь.
    pub fn send_blocking(
        &self,
        peer_id: &str,
        addr: Option<SocketAddr>,
        payload: Vec<u8>,
    ) -> bool {
        self.send_with_kind_blocking(peer_id, addr, payload, JobKind::Interactive)
    }

    /// K3: бинарный кадр файла (см. [`JobKind::FileData`]). Семантика
    /// ответа та же, что у [`DirectTransport::send_blocking`].
    pub fn send_file_blocking(
        &self,
        peer_id: &str,
        addr: Option<SocketAddr>,
        payload: Vec<u8>,
    ) -> bool {
        self.send_with_kind_blocking(peer_id, addr, payload, JobKind::FileData)
    }

    fn send_with_kind_blocking(
        &self,
        peer_id: &str,
        addr: Option<SocketAddr>,
        payload: Vec<u8>,
        kind: JobKind,
    ) -> bool {
        // Настройка «только через relay» / «экономия трафика на мобильной»:
        // прямой канал не используем вовсе. Возвращаем `false` сразу -
        // вызывающий уходит на запасной путь без ожидания таймаутов.
        if self.is_relay_only() {
            return false;
        }
        let (reply_tx, reply_rx) = std::sync::mpsc::sync_channel(1);
        let command = Command::Send {
            peer_id: peer_id.to_string(),
            job: SendJob {
                addr,
                payload: FramePayload::Plain(payload),
                kind,
                reply: Reply::Blocking(reply_tx),
                enqueued_at: Instant::now(),
            },
        };
        if let Err(e) = self.tx.try_send(command) {
            note_direct_queue_fail();
            tracing::warn!("DIRECT: command queue unavailable ({}), fallback", e);
            return false;
        }
        match reply_rx.recv_timeout(DIRECT_SEND_BUDGET) {
            Ok(sent) => sent,
            Err(std::sync::mpsc::RecvTimeoutError::Timeout) => {
                // Заявка простояла в очереди команд дольше бюджета: это
                // отказ заведения (lane занят), а не сети.
                note_direct_queue_fail();
                tracing::warn!(
                    "DIRECT: no answer within {:?} for {} at {:?}, fallback",
                    DIRECT_SEND_BUDGET,
                    peer_id,
                    addr
                );
                false
            }
            Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => {
                note_direct_queue_fail();
                false
            }
        }
    }

    /// Асинхронная отправка (для задач внутри runtime, например повторов из
    /// очереди при появлении соседа по mDNS).
    pub async fn send(&self, peer_id: &str, addr: Option<SocketAddr>, payload: Vec<u8>) -> bool {
        self.send_with_kind(peer_id, addr, payload, JobKind::Interactive).await
    }

    async fn send_with_kind(
        &self,
        peer_id: &str,
        addr: Option<SocketAddr>,
        payload: Vec<u8>,
        kind: JobKind,
    ) -> bool {
        if self.is_relay_only() {
            return false;
        }
        let (reply_tx, reply_rx) = oneshot::channel();
        let command = Command::Send {
            peer_id: peer_id.to_string(),
            job: SendJob {
                addr,
                payload: FramePayload::Plain(payload),
                kind,
                reply: Reply::Async(reply_tx),
                enqueued_at: Instant::now(),
            },
        };
        if self.tx.send(command).await.is_err() {
            note_direct_queue_fail();
            return false;
        }
        match tokio::time::timeout(DIRECT_SEND_BUDGET, reply_rx).await {
            Ok(Ok(sent)) => sent,
            _ => {
                note_direct_queue_fail();
                false
            }
        }
    }

    /// Prepare a signed discovery frame only after selecting the actual (possibly pooled)
    /// connection. The factory is short, synchronous and must not do filesystem/network I/O.
    pub async fn send_bound(
        &self, peer_id: &str, addr: Option<SocketAddr>, factory: BoundFrameFactory,
    ) -> bool {
        if self.is_relay_only() {
            return false;
        }
        let (reply_tx, reply_rx) = oneshot::channel();
        let command = Command::Send {
            peer_id: peer_id.to_string(),
            job: SendJob { addr, payload: FramePayload::Bound(factory), kind: JobKind::Interactive,
                reply: Reply::Async(reply_tx), enqueued_at: Instant::now() },
        };
        // Discovery never waits for space behind a large file/message queue.
        if self.tx.try_send(command).is_err() { note_direct_queue_fail(); return false; }
        match tokio::time::timeout(DIRECT_SEND_BUDGET, reply_rx).await {
            Ok(Ok(sent)) => sent,
            _ => { note_direct_queue_fail(); false }
        }
    }

    pub fn send_bound_blocking(&self, peer_id: &str, addr: Option<SocketAddr>, factory: BoundFrameFactory) -> bool {
        if self.is_relay_only() {
            return false;
        }
        let (tx, rx) = std::sync::mpsc::sync_channel(1);
        let command = Command::Send { peer_id: peer_id.into(), job: SendJob {
            addr, payload: FramePayload::Bound(factory), kind: JobKind::Interactive,
            reply: Reply::Blocking(tx), enqueued_at: Instant::now(),
        }};
        if self.tx.try_send(command).is_err() { note_direct_queue_fail(); return false; }
        match rx.recv_timeout(DIRECT_SEND_BUDGET) {
            Ok(sent) => sent,
            _ => { note_direct_queue_fail(); false }
        }
    }

    /// Есть ли живое соединение с узлом (исходящее или усыновлённое).
    pub async fn has_connection(&self, peer_id: &str) -> bool {
        self.shared.pool.get(peer_id.as_bytes()).await.is_some()
    }

    /// A non-mutating sample of the QUIC pool for actual signed PEX peers.
    /// Do not mistake MQTT presence, address-book entries or unauthenticated
    /// pooled connections for live swarm reachability.
    pub async fn has_authenticated_connection(&self, peer_ids: &[&str]) -> bool {
        self.shared.pool.has_any_live_of(peer_ids).await
    }

    pub async fn authenticated_connection_ids(&self, peer_ids: &[&str]) -> Vec<String> {
        self.shared.pool.live_of(peer_ids).await
    }

    /// Purely local pool check: an already-open direct connection is enough
    /// to defer idle history probes, regardless of whether it is a contact.
    pub async fn has_any_connection(&self) -> bool {
        self.shared.pool.len().await > 0
    }

    /// Включить/выключить «только через relay» (см. `Shared::relay_only`).
    pub fn set_relay_only(&self, value: bool) {
        self.shared
            .relay_only
            .store(value, std::sync::atomic::Ordering::Release);
    }

    /// Прямой канал сейчас запрещён настройкой?
    pub fn is_relay_only(&self) -> bool {
        self.shared.relay_only.load(std::sync::atomic::Ordering::Acquire)
    }

    /// Запомнить второй стек узла (см. `Shared::alternatives`).
    ///
    /// Отдельный адрес нужен там, где первый недостижим: телефон в чужой
    /// сети, IPv6 за туннелем, закрытый UDP в одном из стеков. Список
    /// ограничен тремя адресами: это подсказка, а не таблица маршрутов.
    pub fn set_alternatives(&self, peer_id: &str, mut addrs: Vec<SocketAddr>) {
        use crate::network::dual_stack;
        addrs = addrs
            .into_iter()
            .map(dual_stack::canonical)
            .filter(|addr| dual_stack::rank(addr.ip()).is_some())
            .collect();
        addrs.sort_by_key(|addr| dual_stack::rank(addr.ip()).unwrap_or(u8::MAX));
        addrs.dedup();
        addrs.truncate(3);
        if let Ok(mut guard) = self.shared.alternatives.lock() {
            if addrs.is_empty() {
                guard.remove(peer_id.as_bytes());
            } else {
                guard.insert(peer_id.as_bytes().to_vec(), addrs);
            }
        }
    }

    /// Сменить сеть: закрыть все соединения пула и забыть подсказки адресов.
    ///
    /// Сокет `[::]` остаётся тем же — он слушает на всех интерфейсах, поэтому
    /// при смене Wi-Fi/LTE пересоздавать endpoint не нужно (и нельзя: старый
    /// порт 7777 мог бы остаться занятым). Устаревают именно соединения:
    /// их адрес источника и маршрут уже не существуют.
    pub fn network_changed(&self) {
        let _ = self.tx.try_send(Command::ForgetAll);
    }

    /// Забыть соединение с узлом: следующая отправка откроет новое.
    pub fn forget(&self, peer_id: &str) {
        let _ = self.tx.try_send(Command::Forget {
            peer_id: peer_id.to_string(),
        });
    }

    /// Закрыть endpoint без ожидания (для `stop()`).
    pub fn shutdown(&self) {
        self.shared.client.close_now();
    }
}

// ═══════════════════════════════════════════════════════════════════
// ВХОДЯЩИЕ
// ═══════════════════════════════════════════════════════════════════

/// Приём входящих соединений на общем endpoint.
///
/// Рукопожатие каждого соединения доводится в своей задаче: раньше
/// `accept()` ждал его прямо в цикле, и один медленный клиент задерживал
/// всех остальных, а неудачное рукопожатие (сканер портов, чужой ALPN)
/// вовсе останавливало приём (`break`).
async fn run_accept_loop(shared: Arc<Shared>) {
    tracing::info!("DIRECT: accepting on {}", shared.client.local_address());
    while let Some(connecting) = shared.client.accept_pending().await {
        let shared = Arc::clone(&shared);
        tokio::spawn(async move {
            match tokio::time::timeout(INBOUND_HANDSHAKE_TIMEOUT, connecting).await {
                Ok(Ok(connection)) => {
                    let conn = QuicConnection::new(connection);
                    if shared.relay_only.load(std::sync::atomic::Ordering::Acquire) {
                        // Настройка запрещает прямой канал: не принимаем и не
                        // усыновляем, чтобы путь был ровно один - relay.
                        // `return`, а не `continue`: это тело задачи
                        // (`tokio::spawn`), цикла вокруг нет.
                        conn.close(b"relay only");
                        return;
                    }
                    crate::engine::outgoing_activity::POWER_COUNTERS
                        .quic_accepts_in
                        .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    tracing::info!("QUIC: incoming connection from {}", conn.remote_address());
                    read_loop(conn, shared, true).await;
                }
                Ok(Err(e)) => tracing::warn!("QUIC: inbound handshake failed: {}", e),
                Err(_) => tracing::warn!("QUIC: inbound handshake timed out"),
            }
        });
    }
    tracing::info!("DIRECT: endpoint closed, accept loop exits");
}

/// Чтение кадров с одного соединения - и входящего, и исходящего.
///
/// Исходящие тоже читаем: собеседник (новой версии) отвечает по этому же
/// соединению, а непрочитанные стримы копились бы в буфере до лимита 256.
async fn read_loop(conn: QuicConnection, shared: Arc<Shared>, inbound: bool) {
    // C1 uses a bidirectional stream while legacy direct frames use uni streams. Quinn exposes
    // these accepts independently, so the bounded file handler can run alongside this loop without
    // consuming, reordering, or delaying interactive traffic.
    if let Some(handler) = &shared.on_file_session {
        tokio::spawn(handler(conn.clone()));
    }
    let mut adopted_key: Option<Vec<u8>> = None;
    let mut consecutive_errors = 0u32;
    loop {
        let payload = match conn.receive_message().await {
            Ok(p) => {
                consecutive_errors = 0;
                crate::engine::outgoing_activity::POWER_COUNTERS
                    .quic_frames_in
                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                p
            }
            // Ошибка уровня соединения (таймаут, закрытие) - выходим.
            // Ошибка одного стрима (оборван, слишком длинный) - соединение
            // живо, следующие кадры читаем дальше: раньше первый же битый
            // стрим глушил приём от этого узла.
            Err(_) if conn.is_closed() => break,
            Err(e) => {
                consecutive_errors += 1;
                tracing::warn!("QUIC: bad stream from {}: {}", conn.remote_address(), e);
                if consecutive_errors >= MAX_CONSECUTIVE_READ_ERRORS {
                    conn.close(b"too many bad streams");
                    break;
                }
                continue;
            }
        };
        let (sender, response) = if payload.starts_with(super::peer_exchange::EXCHANGE_MAGIC)
            || payload.starts_with(super::peer_assistance::ASSIST_MAGIC) {
            let Some(handler) = &shared.on_bound_frame else { continue; };
            let Ok(binding) = conn.peer_exchange_channel_binding() else { continue; };
            let result = handler(
                &payload,
                binding,
                crate::network::dual_stack::canonical(conn.remote_address()),
            );
            (result.sender, result.response)
        } else {
            ((shared.on_frame)(payload), None)
        };
        // Reply on THIS connection, including behind NAT. No dial-back and no 5-second
        // presence-thread queue; the reply itself is bound to the same TLS session.
        if let Some(response) = response {
            if response.len() <= super::peer_assistance::MAX_ASSIST_BYTES {
                let reply_conn = conn.clone();
                tokio::spawn(async move {
                    let _ = tokio::time::timeout(STREAM_TIMEOUT, reply_conn.send_message(&response)).await;
                });
            }
        }
        if !inbound {
            continue;
        }
        let Some(sender) = sender else {
            continue;
        };
        if adopted_key.is_none() {
            adopted_key = Some(sender.as_bytes().to_vec());
            shared.adopt(&sender, &conn).await;
        } else {
            // Живой отправитель - освежаем метку «использовалось», чтобы
            // уборка не закрыла соединение, по которому к нам ходят.
            let _ = shared.pool.get(sender.as_bytes()).await;
        }
    }
    tracing::debug!(
        "DIRECT: connection with {} ended ({})",
        conn.remote_address(),
        if inbound { "inbound" } else { "outbound" }
    );
}

// ═══════════════════════════════════════════════════════════════════
// ИСХОДЯЩИЕ
// ═══════════════════════════════════════════════════════════════════

/// Полоса одного узла: своя очередь и задача-исполнитель.
struct PeerLane {
    tx: super::direct_priority::PrioritySender<SendJob>,
    last_used: Instant,
}

/// Главный цикл: раскладывает команды по полосам узлов, убирает простой.
async fn run_command_loop(mut rx: mpsc::Receiver<Command>, shared: Arc<Shared>) {
    let mut lanes: HashMap<String, PeerLane> = HashMap::new();
    let mut cleanup = tokio::time::interval(Duration::from_secs(15));
    cleanup.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    cleanup.tick().await; // первый тик срабатывает сразу - пропускаем
    loop {
        tokio::select! {
            command = rx.recv() => {
                let Some(command) = command else {
                    tracing::info!("DIRECT: command channel closed, transport loop exits");
                    break;
                };
                match command {
                    Command::Send { peer_id, job } => {
                        let lane = lanes
                            .entry(peer_id.clone())
                            .or_insert_with(|| spawn_lane(&peer_id, &shared));
                        lane.last_used = Instant::now();
                        let interactive = job.kind == JobKind::Interactive;
                        let job = match lane.tx.try_send(interactive, job) {
                            Ok(()) => continue,
                            Err(mpsc::error::TrySendError::Full(job)) => {
                                tracing::warn!("DIRECT: lane to {} is full, fallback", peer_id);
                                job.reply.send(false);
                                continue;
                            }
                            Err(mpsc::error::TrySendError::Closed(job)) => job,
                        };
                        // Полоса умерла (не должно случаться) - поднимаем заново.
                        let lane = spawn_lane(&peer_id, &shared);
                        if let Err(e) = lane.tx.try_send(interactive, job) {
                            match e {
                                mpsc::error::TrySendError::Full(job)
                                | mpsc::error::TrySendError::Closed(job) => job.reply.send(false),
                            }
                        }
                        lanes.insert(peer_id, lane);
                    }
                    Command::ForgetAll => {
                        lanes.clear();
                        shared.pool.shutdown().await;
                        if let Ok(mut guard) = shared.alternatives.lock() {
                            guard.clear();
                        }
                        tracing::info!("DIRECT: network changed, pooled connections closed");
                    }
                    Command::Forget { peer_id } => {
                        lanes.remove(&peer_id);
                        if shared.pool.remove(peer_id.as_bytes()).await {
                            tracing::info!("DIRECT: dropped pooled connection to {}", peer_id);
                        }
                    }
                }
            }
            _ = cleanup.tick() => {
                lanes.retain(|_, lane| lane.last_used.elapsed() < LANE_IDLE_TIMEOUT);
                let removed = shared.pool.cleanup_idle().await;
                if removed > 0 {
                    crate::engine::outgoing_activity::POWER_COUNTERS
                        .quic_idle_closed
                        .fetch_add(removed as u64, std::sync::atomic::Ordering::Relaxed);
                    tracing::info!("DIRECT: closed {} idle connection(s)", removed);
                }
            }
        }
    }
}

fn spawn_lane(peer_id: &str, shared: &Arc<Shared>) -> PeerLane {
    // A single worker still owns connection establishment. Only jobs waiting
    // behind it are reprioritized; an already-started stream is not cancelled.
    let (tx, mut rx) = super::direct_priority::channel::<SendJob>(
        LANE_QUEUE_CAPACITY, LANE_QUEUE_CAPACITY,
    );
    let peer_id = peer_id.to_string();
    let shared = Arc::clone(shared);
    tokio::spawn(async move {
        // Адрес, к которому недавно не удалось ПОДКЛЮЧИТЬСЯ. Ошибки уже
        // открытого соединения сюда не попадают: узел мог перезапуститься по
        // тому же адресу, и новое рукопожатие имеет смысл.
        let mut unreachable: Option<(SocketAddr, Instant, u32)> = None;
        while let Some(job) = rx.recv().await {
            if job.enqueued_at.elapsed() >= DIRECT_SEND_BUDGET {
                note_direct_queue_fail();
                tracing::warn!(
                    "DIRECT: frame to {} waited {:?} in lane, caller gave up - dropped",
                    peer_id,
                    job.enqueued_at.elapsed()
                );
                job.reply.send(false);
                continue;
            }
            if let (Some((failed_addr, at, streak)), Some(addr)) = (unreachable, job.addr) {
                if failed_addr == addr
                    && at.elapsed() < fail_fast_window(streak)
                    && shared.pool.get(peer_id.as_bytes()).await.is_none()
                {
                    tracing::debug!(
                        "DIRECT: {} at {} unreachable {:?} ago, fast fallback",
                        peer_id,
                        addr,
                        at.elapsed()
                    );
                    job.reply.send(false);
                    continue;
                }
            }
            let outcome = send_one(&shared, &peer_id, job.addr, &job.payload, job.kind).await;
            unreachable = match (outcome, job.addr) {
                (SendOutcome::ConnectFailed, Some(addr)) => Some(match unreachable {
                    Some((prev, _, streak)) if prev == addr => {
                        (addr, Instant::now(), streak.saturating_add(1))
                    }
                    _ => (addr, Instant::now(), 1),
                }),
                (SendOutcome::Sent, _) => None,
                _ => unreachable,
            };
            job.reply.send(matches!(outcome, SendOutcome::Sent));
        }
    });
    PeerLane {
        tx,
        last_used: Instant::now(),
    }
}

/// Заявка не дождалась своей дорожки в бюджете вызывающего (очередь lane
/// занята файлом/дискавери): причина отказа №1 в поле, считаем отдельным
/// счётчиком, а не прячем в общий false (диаг 2026-12-26, п. F).
fn note_direct_queue_fail() {
    crate::engine::outgoing_activity::POWER_COUNTERS
        .quic_fail_queue
        .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
}

/// Одна отправка: адрес есть, открыть соединение не удалось ни по одному.
fn note_direct_connect_fail() {
    crate::engine::outgoing_activity::POWER_COUNTERS
        .quic_fail_connect
        .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
}

/// Одна отправка: ни живого соединения, ни пригодного адреса.
fn note_direct_no_route() {
    crate::engine::outgoing_activity::POWER_COUNTERS
        .quic_fail_no_route
        .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
}

/// Одна отправка уперлась в соединение и не ушла по нему (таймаут записи
/// стрима отделяем от прочих обрывов).
fn note_direct_stream_fail(timed_out: bool) {
    let counters = &crate::engine::outgoing_activity::POWER_COUNTERS;
    if timed_out {
        counters.quic_fail_stream_timeout.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    } else {
        counters.quic_fail_stream.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    }
}

/// Чем кончилась одна отправка.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum SendOutcome {
    /// Получатель подтвердил приём стрима.
    Sent,
    /// Соединения нет и открыть не удалось (нет адреса, таймаут, отказ).
    ConnectFailed,
    /// Соединение было, но запись не прошла (обрыв, таймаут записи).
    StreamFailed,
}

/// Откуда взялось соединение для отправки.
struct Acquired {
    conn: QuicConnection,
    /// Только что открыто (а не взято из пула).
    fresh: bool,
    /// Лежит в пуле (иначе - разовое, закрываем после отправки).
    pooled: bool,
}

/// Одна отправка: соединение из пула (или новое), запись стрима; при
/// ошибке на соединении из пула - выбросить его и повторить по новому.
/// Повтор нужен, потому что о смерти соединения quinn узнаёт только по
/// idle-таймауту, а до того пул честно его отдаёт.
async fn send_one(
    shared: &Arc<Shared>,
    peer_id: &str,
    addr: Option<SocketAddr>,
    payload: &FramePayload,
    kind: JobKind,
) -> SendOutcome {
    let key = peer_id.as_bytes().to_vec();
    let mut last_timed_out = false;
    for attempt in 1..=2u8 {
        let Some(acquired) = acquire(shared, &key, addr).await else {
            return SendOutcome::ConnectFailed;
        };
        let conn = acquired.conn;
        let bytes: Cow<'_, [u8]> = match payload {
            FramePayload::Plain(bytes) => Cow::Borrowed(bytes.as_slice()),
            FramePayload::Bound(factory) => {
                let Ok(binding) = conn.peer_exchange_channel_binding() else { return SendOutcome::StreamFailed; };
                let peer_addr = crate::network::dual_stack::canonical(conn.remote_address());
                let Some(bytes) = factory(binding, peer_addr) else { return SendOutcome::StreamFailed; };
                if bytes.len() > super::peer_assistance::MAX_ASSIST_BYTES { return SendOutcome::StreamFailed; }
                Cow::Owned(bytes)
            }
        };
        let mut timed_out = false;
        let write = async {
            match kind {
                JobKind::Interactive => conn.send_message(&bytes).await,
                JobKind::FileData => conn.send_file_data(&bytes).await,
            }
        };
        match tokio::time::timeout(STREAM_TIMEOUT, write).await {
            Ok(Ok(())) => {
                crate::engine::outgoing_activity::POWER_COUNTERS
                    .quic_frames_out
                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                tracing::info!(
                    "DIRECT: sent {} bytes to {} at {} ({})",
                    bytes.len(),
                    peer_id,
                    conn.remote_address(),
                    if !acquired.pooled {
                        "one-shot"
                    } else if acquired.fresh {
                        "new connection"
                    } else {
                        "pooled"
                    }
                );
                if !acquired.pooled {
                    if matches!(payload, FramePayload::Bound(_)) {
                        // A full pool must not close the discovery session before its signed reply.
                        let response_conn = conn.clone();
                        tokio::spawn(async move {
                            tokio::time::sleep(Duration::from_millis(super::peer_exchange::REPLY_TIMEOUT_MS as u64)).await;
                            response_conn.close(b"one-shot discovery done");
                        });
                    } else { conn.close(b"one-shot done"); }
                }
                return SendOutcome::Sent;
            }
            Ok(Err(e)) => tracing::warn!(
                "DIRECT: send to {} at {} failed (attempt {}): {}",
                peer_id,
                conn.remote_address(),
                attempt,
                e
            ),
            Err(_) => {
                timed_out = true;
                tracing::warn!(
                    "DIRECT: send to {} at {} timed out (attempt {})",
                    peer_id,
                    conn.remote_address(),
                    attempt
                );
            }
        }
        // Соединение подвело: закрываем и убираем из пула (именно его, а не
        // новое, успевшее лечь под тот же ключ). Свежее соединение повторять
        // смысла нет - узел недоступен; после таймаута повтор не уложится в
        // бюджет вызывающего.
        conn.close(b"send failed");
        if acquired.pooled {
            shared.pool.remove_if_same(&key, conn.stable_id()).await;
        }
        if acquired.fresh || timed_out {
            note_direct_stream_fail(timed_out);
            return SendOutcome::StreamFailed;
        }
        last_timed_out = timed_out;
    }
    note_direct_stream_fail(last_timed_out);
    SendOutcome::StreamFailed
}

/// Живое соединение из пула (любое: исходящее или усыновлённое входящее -
/// адрес из presence лишь подсказка для НОВОГО соединения) или новое.
async fn acquire(
    shared: &Arc<Shared>,
    key: &[u8],
    addr: Option<SocketAddr>,
) -> Option<Acquired> {
    if let Some(existing) = shared.pool.get(key).await {
        return Some(Acquired {
            conn: (*existing).clone(),
            fresh: false,
            pooled: true,
        });
    }

    let Some(addr) = addr else {
        note_direct_no_route();
        tracing::debug!(
            "DIRECT: no address and no live connection for {}",
            String::from_utf8_lossy(key)
        );
        return None;
    };
    // Адрес пришёл из адресной книги, mDNS или QR: v4-mapped сводим к IPv4,
    // чтобы ключи пула и проверки «публичный/локальный» видели один и тот же адрес.
    let addr = crate::network::dual_stack::canonical(addr);

    // Основной адрес и второй стек узла. Порядок: сначала подсказка, затем
    // альтернативы в их собственном порядке предпочтения. Дубликаты убираем:
    // одна и та же попытка дважды только ест бюджет отправки.
    let mut targets = vec![addr];
    if let Ok(guard) = shared.alternatives.lock() {
        if let Some(extra) = guard.get(key) {
            for candidate in extra {
                if !targets.contains(candidate) {
                    targets.push(*candidate);
                }
            }
        }
    }
    // Устройство без своего IPv6 не может дойти до IPv6-цели: попытка кончится
    // `NetworkUnreachable` после таймаута, а quinn будет повторять отправку.
    // Отчёт с рабочего компьютера (2026-11-24 22:01) показывал такое
    // предупреждение каждые 30–60 с. Оставляем только те адреса, до которых у
    // устройства есть путь; IPv4-цели не трогаем.
    let local_ipv6 = crate::network::dual_stack::local_ipv6_available();
    let targets = crate::network::dual_stack::routable_targets(targets, local_ipv6);
    if targets.is_empty() {
        note_direct_no_route();
        tracing::debug!(
            "DIRECT: no routable address for {} (local IPv6: {})",
            String::from_utf8_lossy(key),
            local_ipv6
        );
        return None;
    }

    let mut connected: Option<(QuicConnection, SocketAddr)> = None;
    for (index, target) in targets.iter().enumerate() {
        match tokio::time::timeout(
            CONNECT_TIMEOUT,
            shared.client.connect(*target, "p2p-messenger"),
        )
        .await
        {
            Ok(Ok(conn)) => {
                connected = Some((conn, *target));
                break;
            }
            Ok(Err(e)) => tracing::warn!("DIRECT: connect to {} failed: {}", target, e),
            Err(_) => {
                // Молчание цели (таймаут) отличаем от явного отказа: в
                // диагностике @server7 было 26 отказов — теперь видно, все
                // ли это таймауты (2026-12-27).
                crate::engine::outgoing_activity::POWER_COUNTERS
                    .quic_fail_connect_timeout
                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                tracing::warn!("DIRECT: connect to {} timed out", target);
            }
        }
        if index + 1 < targets.len() {
            // Второй стек: сосед мог сменить сеть, а старый адрес ещё в книге.
            let next = targets[index + 1];
            tracing::info!("DIRECT: trying alternative address {} for {}", next, String::from_utf8_lossy(key));
        }
    }
    let Some((conn, addr)) = connected else {
        note_direct_connect_fail();
        return None;
    };
    crate::engine::outgoing_activity::POWER_COUNTERS
        .quic_connects_out
        .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    tracing::info!("QUIC connect ok to {}", addr);

    // Читаем и исходящее соединение: собеседник может отвечать по нему.
    tokio::spawn(read_loop(conn.clone(), Arc::clone(shared), false));

    let pooled = match shared.pool.insert(key.to_vec(), conn.clone()).await {
        Ok(()) => true,
        Err(_) => {
            shared.pool.cleanup_idle().await;
            shared.pool.insert(key.to_vec(), conn.clone()).await.is_ok()
        }
    };
    if !pooled {
        tracing::warn!("DIRECT: pool full, one-shot connection to {}", addr);
    }
    Some(Acquired {
        conn,
        fresh: true,
        pooled,
    })
}

// ═══════════════════════════════════════════════════════════════════
// STUN С QUIC-ПОРТА
// ═══════════════════════════════════════════════════════════════════

/// Спросить у STUN-сервера наш внешний адрес **с общего QUIC-сокета**.
///
/// Серверы пробуются по очереди, каждый с таймаутом `per_server`. Ответы
/// приходят через боковой канал (обёртка сокета отводит всё, что похоже на
/// STUN, см. `SharedUdpSocket`).
///
/// Резолв теперь dual-stack: раньше из ответа DNS брался только IPv4
/// (`find(|a| a.is_ipv4())`), то есть в сети с IPv6 мы заведомо ходили по
/// IPv4 и получали внешний адрес чужого стека. Теперь адреса сервера идут в
/// порядке предпочтения (IPv6 → IPv4), и при неудаче на одном адресе
/// пробуется следующий: у `stun.l.google.com` AAAA нет вовсе, у
/// `stun.cloudflare.com` есть оба.
///
/// Возвращается нормализованный адрес: на dual-stack сокете отражение IPv4
/// приходит как `::ffff:a.b.c.d`, а публиковать его как IPv6 нельзя.
pub async fn stun_via_side_channel(
    side: &mut UdpSideChannel,
    servers: &[&str],
    per_server: Duration,
    prefer_ipv4: bool,
) -> Option<SocketAddr> {
    stun_via_side_channel_ordered(side, servers, per_server, None, prefer_ipv4).await
}

/// То же, но можно ограничить семейство адресов сервера.
///
/// `Some(true)` — спрашивать только IPv6-адреса серверов, `Some(false)` —
/// только IPv4. Нужно затем, чтобы узнать отражение **второго** стека: двойной
/// путь (IPv6 + IPv4) — это два разных отражения с одного и того же сокета, и
/// одно из них бесполезно для пира в другом стеке (часть 4: «оба стека в
/// каталоге адресов»).
pub async fn stun_via_side_channel_family(
    side: &mut UdpSideChannel,
    servers: &[&str],
    per_server: Duration,
    only_ipv6: Option<bool>,
) -> Option<SocketAddr> {
    stun_via_side_channel_ordered(side, servers, per_server, only_ipv6, false).await
}

async fn stun_via_side_channel_ordered(
    side: &mut UdpSideChannel,
    servers: &[&str],
    per_server: Duration,
    only_ipv6: Option<bool>,
    prefer_ipv4: bool,
) -> Option<SocketAddr> {
    use super::ice::{decode_binding_response, encode_binding_request};

    let request = match encode_binding_request() {
        Ok(r) => r,
        Err(e) => {
            tracing::warn!("STUN(7777): encode failed: {}", e);
            return None;
        }
    };

    for server in servers {
        let server_owned = server.to_string();
        // DNS-резолв блокирующий - выносим из реактора.
        let targets = tokio::task::spawn_blocking(move || {
            crate::network::dual_stack::resolve_ordered(&server_owned)
        })
        .await
        .unwrap_or_default();
        // Устройство без своего IPv6 не дойдёт до IPv6-сервера STUN: попытка
        // съедает весь `per_server` в ожидании ответа, который не придёт
        // (в отчёте с рабочего компьютера 2026-11-24 — `STUN(7777): [[ipv6]]:3478
        // timed out` перед рабочим IPv4-раундом). Такие цели убираем заранее.
        let local_ipv6 = crate::network::dual_stack::local_ipv6_available();
        let mut targets: Vec<SocketAddr> = targets
            .into_iter()
            .filter(|target| only_ipv6.map(|v6| target.is_ipv6() == v6).unwrap_or(true))
            .filter(|target| !target.is_ipv6() || local_ipv6)
            .collect();
        if prefer_ipv4 {
            targets.sort_by_key(SocketAddr::is_ipv6);
        }
        if targets.is_empty() {
            // Причина провала видна в диагностике (2026-12-27): DNS мёртв —
            // это не «UDP мёртв», и лечится иначе.
            crate::engine::outgoing_activity::POWER_COUNTERS
                .stun_fail_resolve
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            tracing::warn!("STUN(7777): cannot resolve {} for the requested stack", server);
            continue;
        }
        for target in targets {
            side.drain();
            if let Err(e) = side.send_to(target, &request).await {
                crate::engine::outgoing_activity::POWER_COUNTERS
                    .stun_fail_send
                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                tracing::warn!("STUN(7777): send to {} failed: {}", target, e);
                continue;
            }
            let deadline = tokio::time::Instant::now() + per_server;
            loop {
                let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
                if remaining.is_zero() {
                    crate::engine::outgoing_activity::POWER_COUNTERS
                        .stun_fail_timeout
                        .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    tracing::warn!("STUN(7777): {} timed out", target);
                    break;
                }
                match tokio::time::timeout(remaining, side.recv()).await {
                    Ok(Some((from, bytes))) => {
                        // Сравниваем нормализованно: ответ на IPv4-запрос
                        // приходит с v4-mapped источником.
                        if crate::network::dual_stack::canonical(from)
                            != crate::network::dual_stack::canonical(target)
                        {
                            // Чужая/запоздалая датаграмма - не наш ответ.
                            continue;
                        }
                        match decode_binding_response(&bytes) {
                            Ok(addr) => {
                                let addr = crate::network::dual_stack::canonical(addr);
                                tracing::info!("STUN(7777): {} sees us as {}", target, addr);
                                return Some(addr);
                            }
                            Err(e) => {
                                crate::engine::outgoing_activity::POWER_COUNTERS
                                    .stun_fail_bad_response
                                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                                tracing::warn!("STUN(7777): bad response from {}: {}", target, e);
                                break;
                            }
                        }
                    }
                    Ok(None) => return None, // сокет закрыт
                    Err(_) => {
                        crate::engine::outgoing_activity::POWER_COUNTERS
                            .stun_fail_timeout
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        tracing::warn!("STUN(7777): {} timed out", target);
                        break;
                    }
                }
            }
        }
    }
    None
}

// ═══════════════════════════════════════════════════════════════════
// ТЕСТЫ
// ═══════════════════════════════════════════════════════════════════

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{IpAddr, Ipv4Addr};

    fn any_port() -> SocketAddr {
        SocketAddr::new(IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1)), 0)
    }

    #[test]
    fn fail_fast_window_grows_exponentially_and_caps() {
        assert_eq!(fail_fast_window(0), Duration::from_secs(15));
        assert_eq!(fail_fast_window(1), Duration::from_secs(15));
        assert_eq!(fail_fast_window(2), Duration::from_secs(30));
        assert_eq!(fail_fast_window(3), Duration::from_secs(60));
        assert_eq!(fail_fast_window(4), Duration::from_secs(120));
        assert_eq!(fail_fast_window(5), Duration::from_secs(240));
        assert_eq!(fail_fast_window(99), Duration::from_secs(240));
    }

    /// STUN через боковой канал целиком (2026-12-27): фейковый сервер на
    /// loopback отвечает вручную собранным RFC 5389 Binding Response, и путь
    /// «запрос с QUIC-порта -> ответ в боковой канал -> разбор» обязан вернуть
    /// адрес сокета. Раньше STUN по-настоящему проверялся только ignored-
    /// тестом с живым интернетом; регрессия захватки ответов видна только
    /// теперь в CI.
    #[tokio::test]
    async fn test_stun_via_side_channel_loopback_round_trip() {
        use std::time::Duration as StdDuration;

        fn binding_response(request: &[u8], mapped: SocketAddr) -> Vec<u8> {
            let mut out = Vec::with_capacity(32);
            // Success Response, длина тела 12 (заголовок атрибута 4 + значение 8),
            // magic cookie, тот же transaction id.
            out.extend_from_slice(&[0x01, 0x01, 0x00, 0x0C]);
            out.extend_from_slice(&[0x21, 0x12, 0xA4, 0x42]);
            out.extend_from_slice(&request[8..20]);
            // XOR-MAPPED-ADDRESS: reserved=0, family=IPv4, порт/адрес XOR cookie.
            out.extend_from_slice(&[0x00, 0x20, 0x00, 0x08]);
            out.extend_from_slice(&[0x00, 0x01]);
            out.extend_from_slice(&(mapped.port() ^ 0x2112).to_be_bytes());
            let ip = match mapped.ip() {
                IpAddr::V4(v4) => u32::from(v4),
                other => panic!("тест только про IPv4, получен {other}"),
            };
            out.extend_from_slice(&(ip ^ 0x2112_A442).to_be_bytes());
            out
        }

        let server_sock = std::net::UdpSocket::bind("127.0.0.1:0").unwrap();
        let server_addr = server_sock.local_addr().unwrap();
        let server_thread = std::thread::spawn(move || {
            server_sock
                .set_read_timeout(Some(StdDuration::from_secs(5)))
                .unwrap();
            let mut buf = [0u8; 2048];
            let (n, from) = server_sock.recv_from(&mut buf).expect("STUN-запрос на loopback");
            let response = binding_response(&buf[..n], from);
            server_sock.send_to(&response, from).unwrap();
        });

        let (client, mut side) = QuicClient::new_with_side_channel(any_port()).unwrap();
        let expected = crate::network::dual_stack::canonical(side.local_addr().unwrap());
        let server_arg = format!("127.0.0.1:{}", server_addr.port());
        let result = stun_via_side_channel(
            &mut side,
            &[server_arg.as_str()],
            Duration::from_secs(3),
            false,
        )
        .await;
        server_thread.join().unwrap();
        assert_eq!(result, Some(expected));
        drop(client);
    }

    /// Обработчик, который складывает кадры в канал и считает отправителем
    /// `sender` (в реальном ядре отправитель берётся из самого кадра).
    fn recording_handler(
        sender: &'static str,
    ) -> (FrameHandler, mpsc::UnboundedReceiver<Vec<u8>>) {
        let (tx, rx) = mpsc::unbounded_channel();
        let handler: FrameHandler = Arc::new(move |payload: Vec<u8>| {
            let _ = tx.send(payload);
            Some(sender.to_string())
        });
        (handler, rx)
    }

    fn noop_handler() -> FrameHandler {
        Arc::new(|_payload: Vec<u8>| -> Option<String> { None })
    }

    /// Два кадра одному узлу идут по ОДНОМУ соединению: сервер принимает
    /// ровно одно соединение и читает из него оба сообщения.
    #[tokio::test]
    async fn second_send_reuses_pooled_connection() {
        let (transport, _side) = DirectTransport::start(any_port(), noop_handler()).unwrap();
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();

        let server_clone = Arc::clone(&server);
        let server_task = tokio::spawn(async move {
            let conn = server_clone.accept().await.unwrap();
            let first = conn.receive_message().await.unwrap();
            let second = conn.receive_message().await.unwrap();
            (first, second)
        });

        assert!(transport.send("pk_peer", Some(server_addr), b"one".to_vec()).await);
        assert!(transport.send("pk_peer", Some(server_addr), b"two".to_vec()).await);

        let (first, second) = tokio::time::timeout(Duration::from_secs(5), server_task)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(first, b"one");
        assert_eq!(second, b"two");
        println!("✅ Второй кадр ушёл по соединению из пула");
    }

    /// K3: бинарный кадр файла уезжает тем же образом (пул, один кадр =
    /// один стрим), байты доходят без искажений — сервер видит магик APUF.
    ///
    /// Отправка блокирующая, поэтому зовём её со своего потока
    /// (`std::thread::spawn`), а не из тела асинхронного теста: в
    /// однопоточном рантайме блокирующий вызов ждёт ответа, который должен
    /// выдать таск на том же самом потоке, — так тест сам себя запирает и
    /// получает `false` по бюджету. Так же, как из Kotlin через uniffi.
    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn file_frame_goes_through_pool_as_binary() {
        let (transport, _side) = DirectTransport::start(any_port(), noop_handler()).unwrap();
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();

        let mut frame = vec![b'A', b'P', b'U', b'F', 1, 2, 0, 0, 0, 0, 0, 25];
        frame.extend_from_slice(&vec![0xA5u8; 13_000]);

        let server_clone = Arc::clone(&server);
        let server_task = tokio::spawn(async move {
            let conn = server_clone.accept().await.unwrap();
            let first = conn.receive_message().await.unwrap();
            let second = conn.receive_message().await.unwrap();
            (first, second)
        });

        let sender = transport.clone();
        let frames = frame.clone();
        let (first_sent, second_sent) = std::thread::spawn(move || {
            let first = sender.send_file_blocking("pk_peer", Some(server_addr), frames.clone());
            // Второй кадр тому же узлу — по тому же соединению из пула.
            let second = sender.send_file_blocking("pk_peer", Some(server_addr), frames);
            (first, second)
        })
        .join()
        .unwrap();
        assert!(first_sent, "первый кадр файла не ушёл");
        assert!(second_sent, "второй кадр файла не ушёл по соединению из пула");

        let (first, second) = tokio::time::timeout(Duration::from_secs(5), server_task)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(first, frame);
        assert_eq!(second, frame);
        println!("✅ Бинарные кадры APUF прошли через транспорт (пул)");
    }

    /// Двусторонность: A дозвонился до B, B отвечает A по тому же
    /// соединению - даже если «адрес A» у B заведомо неверный.
    #[tokio::test]
    async fn inbound_connection_is_reused_for_reply() {
        let (handler_a, mut frames_a) = recording_handler("pk_b");
        let (handler_b, mut frames_b) = recording_handler("pk_a");
        let (a, _side_a) = DirectTransport::start(any_port(), handler_a).unwrap();
        let (b, _side_b) = DirectTransport::start(any_port(), handler_b).unwrap();

        assert!(a.send("pk_b", Some(b.local_addr()), b"hi from A".to_vec()).await);
        let got = tokio::time::timeout(Duration::from_secs(5), frames_b.recv())
            .await
            .unwrap()
            .unwrap();
        assert_eq!(got, b"hi from A");

        // Усыновление происходит после разбора первого кадра - даём мгновение.
        tokio::time::sleep(Duration::from_millis(100)).await;

        // Адреса A у B «нет» (None): единственный путь - усыновлённое
        // входящее соединение. Успех = ответ ушёл по нему.
        assert!(b.has_connection("pk_a").await);
        assert!(b.send("pk_a", None, b"hi back from B".to_vec()).await);
        let got = tokio::time::timeout(Duration::from_secs(5), frames_a.recv())
            .await
            .unwrap()
            .unwrap();
        assert_eq!(got, b"hi back from B");
        println!("✅ Ответ ушёл по входящему соединению без нового рукопожатия");
    }

    /// Ни адреса, ни соединения → `false` сразу.
    #[tokio::test]
    async fn no_address_and_no_connection_fails_fast() {
        let (transport, _side) = DirectTransport::start(any_port(), noop_handler()).unwrap();
        let started = Instant::now();
        assert!(!transport.send("pk_unknown", None, b"?".to_vec()).await);
        assert!(started.elapsed() < Duration::from_secs(1));
    }

    /// Никто не слушает → `false` не позже бюджета, без паники.
    #[tokio::test]
    async fn unreachable_peer_returns_false_within_budget() {
        let (transport, _side) = DirectTransport::start(any_port(), noop_handler()).unwrap();
        // Порт 9 (discard) на loopback: почти наверняка никто не слушает UDP.
        let dead = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1)), 9);
        let started = Instant::now();
        let sent = transport.send("pk_dead", Some(dead), b"hello?".to_vec()).await;
        assert!(!sent);
        assert!(started.elapsed() < DIRECT_SEND_BUDGET + Duration::from_secs(1));
        println!("✅ Недоступный узел: false за {:?}", started.elapsed());
    }

    /// Блокирующая отправка с чужого потока (как из Kotlin через uniffi):
    /// не паникует и возвращает результат.
    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn blocking_send_from_foreign_thread() {
        let (transport, _side) = DirectTransport::start(any_port(), noop_handler()).unwrap();
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let s = Arc::clone(&server);
        let server_task = tokio::spawn(async move {
            let conn = s.accept().await.unwrap();
            conn.receive_message().await.unwrap()
        });

        let t = transport.clone();
        let sent = std::thread::spawn(move || {
            t.send_blocking("pk_peer", Some(server_addr), b"blocking".to_vec())
        })
        .join()
        .unwrap();
        assert!(sent);
        assert_eq!(server_task.await.unwrap(), b"blocking");
        println!("✅ Блокирующая отправка с чужого потока работает");
    }

    /// Второй кадр на мёртвый адрес отвечает `false` сразу (окно
    /// быстрого отказа), а не после нового ожидания рукопожатия.
    #[tokio::test]
    async fn repeated_failure_is_fast() {
        let (transport, _side) = DirectTransport::start(any_port(), noop_handler()).unwrap();
        let dead = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1)), 9);
        assert!(!transport.send("pk_dead", Some(dead), b"1".to_vec()).await);
        let started = Instant::now();
        assert!(!transport.send("pk_dead", Some(dead), b"2".to_vec()).await);
        assert!(started.elapsed() < Duration::from_secs(1));
        println!("✅ Повторный отказ за {:?}", started.elapsed());
    }

    /// `forget` закрывает соединение из пула: следующая отправка идёт по
    /// новому (сервер принимает второе соединение).
    #[tokio::test]
    async fn forget_drops_pooled_connection() {
        let (transport, _side) = DirectTransport::start(any_port(), noop_handler()).unwrap();
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let s = Arc::clone(&server);
        let server_task = tokio::spawn(async move {
            let first = s.accept().await.unwrap();
            let m1 = first.receive_message().await.unwrap();
            let second = s.accept().await.unwrap();
            let m2 = second.receive_message().await.unwrap();
            (m1, m2)
        });

        assert!(transport.send("pk_x", Some(server_addr), b"1".to_vec()).await);
        // Даём серверу дочитать первый кадр до закрытия соединения.
        tokio::time::sleep(Duration::from_millis(300)).await;
        transport.forget("pk_x");
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(transport.send("pk_x", Some(server_addr), b"2".to_vec()).await);

        let (m1, m2) = tokio::time::timeout(Duration::from_secs(5), server_task)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(m1, b"1");
        assert_eq!(m2, b"2");
        println!("✅ forget → новое соединение");
    }
    #[tokio::test]
    async fn signed_directory_uses_real_tls_session_and_returns_on_same_connection() {
        use super::super::peer_exchange::{Candidate, PeerExchange};
        use crate::crypto::signing_identity::InstalledSigningIdentity;
        let identity = |n: u8| Arc::new(InstalledSigningIdentity::from_seed(
            1, format!("pk_{}", format!("{n:02x}").repeat(32)), &[n; 32],
        ).unwrap());
        let a = identity(1); let b = identity(2);
        let da = Arc::new(PeerExchange::open(None)); let db = Arc::new(PeerExchange::open(None));
        let (tx, mut rx) = mpsc::unbounded_channel();
        let a_handler: BoundFrameHandler = {
            let a = Arc::clone(&a); let da = Arc::clone(&da);
            Arc::new(move |bytes, binding, remote| {
                match da.handle(&a, bytes, binding, remote, None, crate::storage::models::now_ms()) {
                    Some(effect) => {
                        let _ = tx.send(effect.sender_id.clone());
                        BoundFrameResult { sender: Some(effect.sender_id), response: effect.response }
                    }
                    None => BoundFrameResult::default(),
                }
            })
        };
        let b_handler: BoundFrameHandler = {
            let b = Arc::clone(&b); let db = Arc::clone(&db);
            Arc::new(move |bytes, binding, remote| {
                match db.handle(&b, bytes, binding, remote, None, crate::storage::models::now_ms()) {
                    Some(effect) => BoundFrameResult { sender: Some(effect.sender_id), response: effect.response },
                    None => BoundFrameResult::default(),
                }
            })
        };
        let (server, _) = DirectTransport::start_with_handlers(any_port(), noop_handler(), None, Some(b_handler), None).unwrap();
        let (client, _) = DirectTransport::start_with_handlers(any_port(), noop_handler(), None, Some(a_handler), None).unwrap();
        let now = crate::storage::models::now_ms();
        // A public candidate is just a hint. The local test deliberately routes it through a
        // different real endpoint, proving that the factory uses the actual selected session.
        let request = da.plan(&a, None, vec![Candidate {
            node_id: b.legacy_routing_node_id().into(), endpoint: "8.8.8.8:7777".parse().unwrap(),
            learned_at_ms: now, live_connection: false,
        }], &[], now).remove(0);
        let factory: BoundFrameFactory = {
            let a = Arc::clone(&a); let da = Arc::clone(&da); let request = request.clone();
            Arc::new(move |binding, remote| {
                if !da.bind_request(&request, binding, remote) { return None; }
                request.encode(&a, binding)
            })
        };
        assert!(client.send_bound(b.legacy_routing_node_id(), Some(server.local_addr()), factory).await);
        let sender = tokio::time::timeout(Duration::from_secs(3), rx.recv()).await.unwrap().unwrap();
        assert_eq!(sender, b.legacy_routing_node_id());
        assert!(server.has_connection(a.legacy_routing_node_id()).await, "NAT-side requester is adopted for replies");
        client.shutdown(); server.shutdown();
    }

}
