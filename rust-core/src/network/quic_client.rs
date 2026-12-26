//! # QUIC Client — обёртка над `quinn`
//!
//! Предоставляет удобный API для установки QUIC-соединений и обмена данными.
//!
//! ## Что даёт QUIC:
//!
//! - **Встроенное TLS 1.3** — трафик всегда зашифрован на транспортном уровне
//! - **Мультиплексирование стримов** — несколько логических каналов внутри одного соединения
//! - **Connection Migration** — соединение выживает при смене IP (WiFi → 4G)
//! - **0-RTT возобновление** — быстрое переподключение к тем же узлам
//! - **Отсутствие head-of-line blocking** — потеря пакета не блокирует другие стримы
//!
//! ## Что мы делаем в MVP:
//!
//! - Самоподписанные TLS-сертификаты (генерируются на каждый запуск)
//! - Клиент принимает ЛЮБОЙ сертификат (аутентификация на E2E уровне через Ed25519)
//! - Простой API: `send_message()`, `receive_message()`

use std::io::{self, IoSliceMut};
use std::net::SocketAddr;
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context, Poll};
use std::time::Duration;

use quinn::udp::{RecvMeta, Transmit};
use quinn::{
    AsyncUdpSocket, ClientConfig, Connection, Endpoint, RecvStream, SendStream, ServerConfig,
    UdpPoller,
};
use rustls::pki_types::{CertificateDer, PrivatePkcs8KeyDer};

use super::ice::looks_like_stun;

const INTERACTIVE_STREAM_PRIORITY: i32 = 20;
const FILE_CONTROL_STREAM_PRIORITY: i32 = 10;
const FILE_DATA_STREAM_PRIORITY: i32 = -10;

/// Соединение без единого пакета столько секунд считается умершим.
///
/// После отправки пользовательского сообщения и короткого окна ответа (~20 с)
/// простаивающее соединение закрывается само без бесконечного keep-alive.
pub const MAX_IDLE_TIMEOUT_SECS: u64 = 20;

/// Короткий keep-alive на время активного окна ответа/передачи (10 с).
/// Сам пул освобождает простаивающие соединения через `POOL_IDLE_TIMEOUT`,
/// поэтому в покое пакеты не уходят.
pub const KEEP_ALIVE_INTERVAL_SECS: u64 = 10;

/// Начальный размер QUIC-датаграммы (байт).
///
/// 1200 — минимум, который обязан пропускать любой путь (RFC 9000 §14).
/// Именно это важно для IPv6: минимальный MTU IPv6 равен 1280, а туннели
/// (VPN, 6to4, часть мобильных APN) часто ровно 1280, то есть больше 1200
/// байт полезной нагрузки там просто не пройдёт. Раньше значение было
/// умолчанием quinn; фиксируем его явно, чтобы «ускорение» настройкой не
/// вернуло фрагментацию на IPv6-туннелях.
pub const QUIC_INITIAL_MTU: u16 = 1200;

/// Пол по MTU для PMTU-обнаружения quinn: ниже 1200 не опускаемся никогда.
pub const QUIC_MIN_MTU: u16 = 1200;

// ═══════════════════════════════════════════════════════════════════
// ОШИБКИ
// ═══════════════════════════════════════════════════════════════════

#[derive(Debug, thiserror::Error)]
pub enum QuicClientError {
    #[error("Ошибка создания endpoint: {0}")]
    EndpointCreation(String),

    #[error("Ошибка подключения к {addr}: {reason}")]
    ConnectionFailed { addr: String, reason: String },

    #[error("Ошибка открытия стрима: {0}")]
    StreamOpen(String),

    #[error("Ошибка отправки данных: {0}")]
    SendFailed(String),

    #[error("Ошибка приёма данных: {0}")]
    ReceiveFailed(String),

    #[error("Ошибка конфигурации TLS: {0}")]
    TlsConfig(String),

    #[error("Соединение закрыто")]
    ConnectionClosed,
}

pub type QuicResult<T> = Result<T, QuicClientError>;

// ═══════════════════════════════════════════════════════════════════
// QUIC CONNECTION — обёртка над quinn::Connection
// ═══════════════════════════════════════════════════════════════════

/// Активное QUIC-соединение с одним узлом.
///
/// Держит внутри `quinn::Connection`, предоставляет удобные методы
/// для отправки/приёма сообщений через bidirectional streams.
#[derive(Clone)]
pub struct QuicConnection {
    inner: Connection,
    remote_addr: SocketAddr,
}

impl QuicConnection {
    /// Создать обёртку из quinn::Connection.
    pub fn new(conn: Connection) -> Self {
        let remote_addr = conn.remote_address();
        QuicConnection {
            inner: conn,
            remote_addr,
        }
    }

    /// Удалённый адрес узла.
    pub fn remote_address(&self) -> SocketAddr {
        self.remote_addr
    }

    /// Отправить сообщение (одно сообщение = один uni-directional stream).
    ///
    /// Используется для fire-and-forget: отправили и забыли.
    /// Если нужен ответ — используйте `send_and_receive`.
    ///
    /// # Формат
    /// - 4 байта: длина payload (little-endian u32)
    /// - N байт: сам payload
    pub async fn send_message(&self, payload: &[u8]) -> QuicResult<()> {
        // Открываем uni-directional stream (только отправка)
        let mut send = self
            .inner
            .open_uni()
            .await
            .map_err(|e| QuicClientError::StreamOpen(e.to_string()))?;
        send.set_priority(INTERACTIVE_STREAM_PRIORITY)
            .map_err(|e| QuicClientError::StreamOpen(e.to_string()))?;

        // Отправляем длину + payload
        write_length_prefixed(&mut send, payload).await?;

        finish_send(&mut send).await
    }

    /// Отправить бинарный кадр файла (K3): тот же формат «длина + payload»
    /// и тот же uni-стрим на кадр, но стрим получает низкий приоритет
    /// [`FILE_DATA_STREAM_PRIORITY`] — интерактивные сообщения и служебные
    /// кадры файла не ждут за кусками данных.
    ///
    /// Старые телефоны принимают такой стрим без изменений (для них это
    /// очередное сообщение) и молча отбрасывают кадр: магик `APUF` не
    /// разбирается их движком как конверт `sender|…`.
    pub async fn send_file_data(&self, payload: &[u8]) -> QuicResult<()> {
        let mut send = self
            .inner
            .open_uni()
            .await
            .map_err(|e| QuicClientError::StreamOpen(e.to_string()))?;
        Self::prioritize_file_data_stream(&send)?;

        write_length_prefixed(&mut send, payload).await?;

        finish_send(&mut send).await
    }

    /// Принять одно сообщение (ожидает открытия входящего uni stream).
    pub async fn receive_message(&self) -> QuicResult<Vec<u8>> {
        // Принимаем входящий uni-directional stream
        let mut recv = self
            .inner
            .accept_uni()
            .await
            .map_err(|e| QuicClientError::ReceiveFailed(e.to_string()))?;

        let payload = read_length_prefixed(&mut recv).await?;
        super::quic_stream::consume_to_fin(&mut recv)
            .await
            .map_err(QuicClientError::ReceiveFailed)?;
        Ok(payload)
    }

    /// Отправить запрос и получить ответ в том же bidirectional stream.
    ///
    /// Используется для request-response взаимодействия (например DHT queries).
    pub async fn send_and_receive(&self, payload: &[u8]) -> QuicResult<Vec<u8>> {
        // Открываем bidirectional stream
        let (mut send, mut recv) = self
            .inner
            .open_bi()
            .await
            .map_err(|e| QuicClientError::StreamOpen(e.to_string()))?;

        // Отправляем запрос
        write_length_prefixed(&mut send, payload).await?;
        send.finish()
            .map_err(|e| QuicClientError::SendFailed(e.to_string()))?;

        // Читаем ответ
        read_length_prefixed(&mut recv).await
    }

    /// Принять входящий bidirectional запрос, обработать через handler, отправить ответ.
    ///
    /// `handler` — функция которая принимает request и возвращает response.
    pub async fn accept_request<F>(&self, handler: F) -> QuicResult<()>
    where
        F: FnOnce(Vec<u8>) -> Vec<u8>,
    {
        let (mut send, mut recv) = self
            .inner
            .accept_bi()
            .await
            .map_err(|e| QuicClientError::ReceiveFailed(e.to_string()))?;

        let request = read_length_prefixed(&mut recv).await?;
        let response = handler(request);

        write_length_prefixed(&mut send, &response).await?;
        send.finish()
            .map_err(|e| QuicClientError::SendFailed(e.to_string()))?;

        Ok(())
    }

    /// Закрыть соединение с указанием причины.
    pub fn close(&self, reason: &[u8]) {
        // Код 0 = штатное закрытие
        self.inner.close(0u32.into(), reason);
    }

    /// Проверить, закрыто ли соединение.
    pub fn is_closed(&self) -> bool {
        self.inner.close_reason().is_some()
    }

    /// Устойчивый номер соединения (не меняется при миграции адреса).
    /// Нужен пулу, чтобы удалить именно «своё» умершее соединение, а не
    /// новое, успевшее лечь под тот же ключ.
    pub fn stable_id(&self) -> usize {
        self.inner.stable_id()
    }

    /// Open the one ordered bidirectional stream owned by an F4 file session.
    pub(crate) async fn open_file_session_stream(
        &self,
    ) -> QuicResult<(SendStream, RecvStream)> {
        let (send, recv) = self
            .inner
            .open_bi()
            .await
            .map_err(|error| QuicClientError::StreamOpen(error.to_string()))?;
        send.set_priority(FILE_CONTROL_STREAM_PRIORITY)
            .map_err(|error| QuicClientError::StreamOpen(error.to_string()))?;
        Ok((send, recv))
    }

    /// Accept the one ordered bidirectional stream owned by an F4 file session.
    pub(crate) async fn accept_file_session_stream(
        &self,
    ) -> QuicResult<(SendStream, RecvStream)> {
        let (send, recv) = self
            .inner
            .accept_bi()
            .await
            .map_err(|error| QuicClientError::ReceiveFailed(error.to_string()))?;
        send.set_priority(FILE_CONTROL_STREAM_PRIORITY)
            .map_err(|error| QuicClientError::ReceiveFailed(error.to_string()))?;
        Ok((send, recv))
    }

    /// File ciphertext is deliberately lower priority than interactive/control streams on the same
    /// QUIC connection. This affects only local scheduling; all byte/window limits remain unchanged.
    pub(crate) fn prioritize_file_data_stream(send: &SendStream) -> QuicResult<()> {
        send.set_priority(FILE_DATA_STREAM_PRIORITY)
            .map_err(|error| QuicClientError::StreamOpen(error.to_string()))
    }

    /// Cumulative transport measurements used by the adaptive file scheduler. Callers subtract two
    /// snapshots; no wall-clock timer or guessed network class is involved.
    pub(crate) fn file_path_metrics(&self) -> (Duration, u64, u64, u64) {
        let path = self.inner.stats().path;
        (
            path.rtt,
            path.sent_packets,
            path.lost_packets,
            path.congestion_events,
        )
    }

    /// Separate exporter domain for peer discovery: a captured signed directory frame
    /// cannot be replayed on another QUIC session or as a file-session handshake.
    pub(crate) fn peer_exchange_channel_binding(&self) -> QuicResult<[u8; 32]> {
        let mut binding = [0u8; 32];
        self.inner.export_keying_material(
            &mut binding, b"EXPORTER-APU-PEER-EXCHANGE-v1", b"",
        ).map_err(|_| QuicClientError::TlsConfig("peer exchange TLS exporter failed".into()))?;
        Ok(binding)
    }

    /// Export a per-connection TLS channel binding for the signed F4 handshake.
    pub(crate) fn file_session_channel_binding(
        &self,
        initiator_record_id: &[u8],
    ) -> QuicResult<[u8; 32]> {
        let mut binding = [0u8; 32];
        self.inner
            .export_keying_material(
                &mut binding,
                b"EXPORTER-APU-FILE-SESSION-v1",
                initiator_record_id,
            )
            .map_err(|_| {
                QuicClientError::TlsConfig("QUIC TLS exporter failed".to_string())
            })?;
        Ok(binding)
    }
}

// ═══════════════════════════════════════════════════════════════════
// QUIC CLIENT — фабрика соединений
// ═══════════════════════════════════════════════════════════════════

// ═══════════════════════════════════════════════════════════════════
// ОБЩИЙ UDP-СОКЕТ: QUIC + STUN С ОДНОГО ПОРТА
// ═══════════════════════════════════════════════════════════════════

/// Датаграмма, не относящаяся к QUIC (сейчас - только ответы STUN).
pub type SideDatagram = (SocketAddr, Vec<u8>);

/// Обёртка над сокетом quinn, которая отводит STUN-ответы в боковой канал.
///
/// Зачем: внешний адрес имеет смысл только для ТОГО сокета, с которого
/// его спросили - NAT заводит отображение на пару «локальный порт →
/// внешний порт». Раньше STUN ходил с временного сокета, и в presence
/// попадал внешний порт, за которым никто не слушал. Теперь запрос STUN
/// уходит с самого QUIC-сокета (порт 7777), и ответ возвращается сюда же;
/// эта обёртка вынимает его из потока входящих датаграмм до того, как
/// quinn попробует разобрать его как QUIC-пакет.
pub struct SharedUdpSocket {
    inner: Arc<dyn AsyncUdpSocket>,
    side_tx: tokio::sync::mpsc::Sender<SideDatagram>,
}

/// Ёмкость бокового канала. Канал ограничен намеренно: чужие/запоздалые
/// STUN-подобные датаграммы не должны копиться, пока их никто не читает;
/// лишнее просто отбрасывается, а перед каждым запросом канал вычищается
/// (`UdpSideChannel::drain`).
const SIDE_CHANNEL_CAPACITY: usize = 64;

impl std::fmt::Debug for SharedUdpSocket {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("SharedUdpSocket").finish_non_exhaustive()
    }
}

impl AsyncUdpSocket for SharedUdpSocket {
    fn create_io_poller(self: Arc<Self>) -> Pin<Box<dyn UdpPoller>> {
        Arc::clone(&self.inner).create_io_poller()
    }

    fn try_send(&self, transmit: &Transmit<'_>) -> io::Result<()> {
        self.inner.try_send(transmit)
    }

    fn poll_recv(
        &self,
        cx: &mut Context<'_>,
        bufs: &mut [IoSliceMut<'_>],
        meta: &mut [RecvMeta],
    ) -> Poll<io::Result<usize>> {
        let count = std::task::ready!(self.inner.poll_recv(cx, bufs, meta))?;
        let limit = count.min(meta.len()).min(bufs.len());
        for i in 0..limit {
            let len = meta[i].len;
            // GRO может склеить несколько датаграмм в один буфер (len >
            // stride); STUN-ответ всегда приходит отдельной датаграммой,
            // склейки не трогаем - quinn сам отбросит непонятное.
            let coalesced = meta[i].stride != 0 && meta[i].stride < len;
            if len == 0 || len > bufs[i].len() || coalesced {
                continue;
            }
            if looks_like_stun(&bufs[i][..len]) {
                let _ = self.side_tx.try_send((meta[i].addr, bufs[i][..len].to_vec()));
                // Пустая датаграмма: quinn пропускает записи с len == 0.
                meta[i].len = 0;
                meta[i].stride = 0;
            }
        }
        Poll::Ready(Ok(count))
    }

    fn local_addr(&self) -> io::Result<SocketAddr> {
        self.inner.local_addr()
    }

    fn max_transmit_segments(&self) -> usize {
        self.inner.max_transmit_segments()
    }

    fn max_receive_segments(&self) -> usize {
        self.inner.max_receive_segments()
    }

    fn may_fragment(&self) -> bool {
        self.inner.may_fragment()
    }
}

/// Боковой канал общего сокета: отправка сырых датаграмм с QUIC-порта и
/// приём того, что обёртка отвела от quinn (ответы STUN).
pub struct UdpSideChannel {
    socket: Arc<SharedUdpSocket>,
    rx: tokio::sync::mpsc::Receiver<SideDatagram>,
}

impl UdpSideChannel {
    /// Отправить датаграмму с того же порта, на котором слушает QUIC.
    ///
    /// Ждёт готовности сокета к записи так же, как это делает quinn
    /// (до первого тика реактора tokio `try_send` отвечает `WouldBlock`).
    pub async fn send_to(&self, destination: SocketAddr, contents: &[u8]) -> io::Result<()> {
        let transmit = Transmit {
            destination,
            ecn: None,
            contents,
            segment_size: None,
            src_ip: None,
        };
        let mut poller = Arc::clone(&self.socket).create_io_poller();
        loop {
            match self.socket.try_send(&transmit) {
                Ok(()) => return Ok(()),
                Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                    std::future::poll_fn(|cx| poller.as_mut().poll_writable(cx)).await?;
                }
                Err(e) => return Err(e),
            }
        }
    }

    /// Следующая отведённая датаграмма; `None` - сокет закрыт.
    pub async fn recv(&mut self) -> Option<SideDatagram> {
        self.rx.recv().await
    }

    /// Выбросить всё накопившееся (перед новым STUN-запросом).
    pub fn drain(&mut self) {
        while self.rx.try_recv().is_ok() {}
    }

    /// Локальный адрес общего сокета.
    pub fn local_addr(&self) -> io::Result<SocketAddr> {
        self.socket.local_addr()
    }
}

/// Основной клиент QUIC для приложения.
///
/// Держит:
/// - Endpoint (объединяет клиента и сервера в одном сокете)
/// - Локальный адрес для входящих соединений
pub struct QuicClient {
    endpoint: Endpoint,
    local_addr: SocketAddr,
}

impl QuicClient {
    /// Создать новый QUIC endpoint, привязанный к указанному порту.
    ///
    /// # Аргументы
    /// - `bind_addr` — адрес для привязки. «Любой» адрес (`0.0.0.0:7777`,
    ///   `0.0.0.0:0`) означает dual-stack: сокет встаёт на `[::]:порт` с
    ///   `only_v6 = false` и принимает и IPv6, и IPv4. Явный адрес (тест на
    ///   `127.0.0.1:0`, привязка к конкретному интерфейсу) уважается как есть.
    pub fn new(bind_addr: SocketAddr) -> QuicResult<Self> {
        // Устанавливаем криптопровайдер aws-lc-rs как default
        // (нужно один раз на процесс — второй вызов будет проигнорирован)
        let _ = rustls::crypto::aws_lc_rs::default_provider().install_default();

        // Генерируем самоподписанный сертификат
        let (cert, key) = generate_self_signed_cert()?;

        // Настройка сервера (для входящих соединений)
        let server_config = make_server_config(cert.clone(), key)?;

        // Настройка клиента (для исходящих соединений)
        let client_config = make_client_config()?;

        // Сокет создаём сами: только так можно выставить `only_v6 = false`
        // явно и получить true dual-stack (см. `dual_stack::bind_udp_dual`).
        let std_socket = endpoint_socket(bind_addr)?;
        let runtime = current_runtime()?;

        // Создаём endpoint
        let mut endpoint = Endpoint::new(
            quinn::EndpointConfig::default(),
            Some(server_config),
            std_socket,
            runtime,
        )
        .map_err(|e| QuicClientError::EndpointCreation(e.to_string()))?;

        // Устанавливаем клиентскую конфигурацию (для исходящих connect())
        endpoint.set_default_client_config(client_config);

        let local_addr = endpoint
            .local_addr()
            .map_err(|e| QuicClientError::EndpointCreation(e.to_string()))?;

        Ok(QuicClient {
            endpoint,
            local_addr,
        })
    }

    /// То же, что [`QuicClient::new`], но сокет общий: вместе с клиентом
    /// возвращается [`UdpSideChannel`] для STUN с того же порта.
    ///
    /// Вызывать внутри tokio-runtime (quinn берёт runtime из контекста).
    pub fn new_with_side_channel(bind_addr: SocketAddr) -> QuicResult<(Self, UdpSideChannel)> {
        let _ = rustls::crypto::aws_lc_rs::default_provider().install_default();

        let (cert, key) = generate_self_signed_cert()?;
        let server_config = make_server_config(cert, key)?;
        let client_config = make_client_config()?;

        let std_socket = endpoint_socket(bind_addr)?;
        let runtime = current_runtime()?;
        let inner = runtime
            .wrap_udp_socket(std_socket)
            .map_err(|e| QuicClientError::EndpointCreation(e.to_string()))?;

        let (side_tx, side_rx) = tokio::sync::mpsc::channel(SIDE_CHANNEL_CAPACITY);
        let shared = Arc::new(SharedUdpSocket { inner, side_tx });
        // Приведение к трейт-объекту: сначала клон конкретного Arc, затем
        // unsized coercion (Arc::clone(&x) сам тип не меняет).
        let shared_clone = Arc::clone(&shared);
        let socket_for_quinn: Arc<dyn AsyncUdpSocket> = shared_clone;

        let mut endpoint = Endpoint::new_with_abstract_socket(
            quinn::EndpointConfig::default(),
            Some(server_config),
            socket_for_quinn,
            runtime,
        )
        .map_err(|e| QuicClientError::EndpointCreation(e.to_string()))?;
        endpoint.set_default_client_config(client_config);

        let local_addr = endpoint
            .local_addr()
            .map_err(|e| QuicClientError::EndpointCreation(e.to_string()))?;

        let side = UdpSideChannel {
            socket: shared,
            rx: side_rx,
        };
        Ok((
            QuicClient {
                endpoint,
                local_addr,
            },
            side,
        ))
    }

    /// Локальный адрес на котором мы слушаем.
    pub fn local_address(&self) -> SocketAddr {
        self.local_addr
    }

    /// Установить исходящее соединение с удалённым узлом.
    ///
    /// # Аргументы
    /// - `addr` — адрес удалённого узла
    /// - `server_name` — SNI имя (в MVP используем "p2p-messenger")
    pub async fn connect(&self, addr: SocketAddr, server_name: &str) -> QuicResult<QuicConnection> {
        let connecting = self.endpoint.connect(addr, server_name).map_err(|e| {
            QuicClientError::ConnectionFailed {
                addr: addr.to_string(),
                reason: e.to_string(),
            }
        })?;

        let connection = connecting
            .await
            .map_err(|e| QuicClientError::ConnectionFailed {
                addr: addr.to_string(),
                reason: e.to_string(),
            })?;

        Ok(QuicConnection::new(connection))
    }

    /// Принять следующее входящее соединение, НЕ дожидаясь рукопожатия.
    ///
    /// Возвращает future рукопожатия, которую вызывающий доводит в
    /// отдельной задаче: так медленный или враждебный клиент не задерживает
    /// приём остальных. `None` - endpoint закрыт.
    pub async fn accept_pending(&self) -> Option<quinn::Connecting> {
        loop {
            let incoming = self.endpoint.accept().await?;
            match incoming.accept() {
                Ok(connecting) => return Some(connecting),
                Err(e) => {
                    tracing::warn!("QUIC: incoming rejected: {}", e);
                    continue;
                }
            }
        }
    }

    /// Принять следующее входящее соединение.
    ///
    /// Обычно вызывается в цикле в отдельной задаче.
    pub async fn accept(&self) -> QuicResult<QuicConnection> {
        let incoming = self
            .endpoint
            .accept()
            .await
            .ok_or_else(|| QuicClientError::EndpointCreation("endpoint closed".into()))?;

        let connection = incoming
            .await
            .map_err(|e| QuicClientError::ConnectionFailed {
                addr: "incoming".to_string(),
                reason: e.to_string(),
            })?;

        Ok(QuicConnection::new(connection))
    }

    /// Закрыть endpoint (graceful shutdown).
    pub async fn close(&self) {
        self.endpoint.close(0u32.into(), b"shutdown");
        // Ждём завершения всех соединений (с таймаутом)
        let _ = tokio::time::timeout(Duration::from_secs(5), self.endpoint.wait_idle()).await;
    }

    /// Закрыть endpoint, не дожидаясь собеседников (для `stop()` движка:
    /// вызывающий поток держит мьютекс ядра, ждать до 5 с там нельзя).
    pub fn close_now(&self) {
        self.endpoint.close(0u32.into(), b"shutdown");
    }
}

// ═══════════════════════════════════════════════════════════════════
// ВСПОМОГАТЕЛЬНЫЕ ФУНКЦИИ
// ═══════════════════════════════════════════════════════════════════

/// Finish either public send path and preserve a peer reset as a send error.
async fn finish_send(send: &mut SendStream) -> QuicResult<()> {
    super::quic_stream::finish_and_await_stopped(send)
        .await
        .map_err(QuicClientError::SendFailed)
}

/// Записать в стрим сообщение с префиксом длины.
async fn write_length_prefixed(send: &mut SendStream, payload: &[u8]) -> QuicResult<()> {
    let len = payload.len() as u32;
    send.write_all(&len.to_le_bytes())
        .await
        .map_err(|e| QuicClientError::SendFailed(e.to_string()))?;
    send.write_all(payload)
        .await
        .map_err(|e| QuicClientError::SendFailed(e.to_string()))?;
    Ok(())
}

/// Прочитать сообщение с префиксом длины.
async fn read_length_prefixed(recv: &mut RecvStream) -> QuicResult<Vec<u8>> {
    // Читаем 4 байта длины
    let mut len_buf = [0u8; 4];
    recv.read_exact(&mut len_buf)
        .await
        .map_err(|e| QuicClientError::ReceiveFailed(e.to_string()))?;
    let len = u32::from_le_bytes(len_buf) as usize;

    // Защита от gigantic сообщений (16 MB максимум как в protocol)
    if len > 16 * 1024 * 1024 {
        return Err(QuicClientError::ReceiveFailed(format!(
            "Сообщение слишком большое: {} байт",
            len
        )));
    }

    // Читаем payload
    let mut payload = vec![0u8; len];
    recv.read_exact(&mut payload)
        .await
        .map_err(|e| QuicClientError::ReceiveFailed(e.to_string()))?;

    Ok(payload)
}

/// Сгенерировать самоподписанный сертификат для QUIC.
/// В MVP это ОК, потому что аутентификация узлов идёт на E2E уровне через Ed25519.
fn generate_self_signed_cert() -> QuicResult<(CertificateDer<'static>, PrivatePkcs8KeyDer<'static>)>
{
    let cert = rcgen::generate_simple_self_signed(vec!["p2p-messenger".to_string()])
        .map_err(|e| QuicClientError::TlsConfig(e.to_string()))?;

    let cert_der = CertificateDer::from(cert.cert.der().to_vec());
    let key_der = PrivatePkcs8KeyDer::from(cert.key_pair.serialize_der());

    Ok((cert_der, key_der))
}

/// Сокет endpoint'а.
///
/// «Любой» IPv4-адрес (`0.0.0.0:порт`) трактуется как «любой вообще»: берём
/// `[::]:порт` с `only_v6 = false`, то есть один сокет на оба стека. Если
/// IPv6 недоступен, `dual_stack::bind_udp_dual` сам откатывается на IPv4 —
/// телефон без IPv6 продолжает работать как раньше.
fn endpoint_socket(bind_addr: SocketAddr) -> QuicResult<std::net::UdpSocket> {
    let socket = if bind_addr.ip().is_unspecified() && bind_addr.is_ipv4() {
        crate::network::dual_stack::bind_udp_dual(bind_addr.port())
    } else {
        std::net::UdpSocket::bind(bind_addr)
    };
    socket.map_err(|e| QuicClientError::EndpointCreation(e.to_string()))
}

/// Runtime, из которого создаётся endpoint (quinn берёт его из контекста).
fn current_runtime() -> QuicResult<Arc<dyn quinn::Runtime>> {
    quinn::default_runtime().ok_or_else(|| {
        QuicClientError::EndpointCreation("no async runtime in scope".to_string())
    })
}

/// Конфигурация сервера (для приёма входящих соединений).
fn make_server_config(
    cert: CertificateDer<'static>,
    key: PrivatePkcs8KeyDer<'static>,
) -> QuicResult<ServerConfig> {
    // Сначала создаём rustls-конфиг вручную чтобы установить ALPN
    let mut server_crypto = rustls::ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(vec![cert], key.into())
        .map_err(|e| QuicClientError::TlsConfig(e.to_string()))?;

    // ═══ КРИТИЧНО: ALPN должен совпадать с клиентом! ═══
    server_crypto.alpn_protocols = vec![b"p2p-msg-v1".to_vec()];

    // Оборачиваем в QUIC-совместимую конфигурацию
    let quic_server_config = quinn::crypto::rustls::QuicServerConfig::try_from(server_crypto)
        .map_err(|e| QuicClientError::TlsConfig(e.to_string()))?;

    // ═══ ВАЖНО: сначала создаём transport, потом ServerConfig ═══
    let mut transport = quinn::TransportConfig::default();
    transport.max_concurrent_uni_streams(256_u32.into());
    transport.max_concurrent_bidi_streams(256_u32.into());
    // См. `QUIC_INITIAL_MTU`: путь IPv6-туннеля не пропустит больше 1200 байт.
    transport.initial_mtu(QUIC_INITIAL_MTU);
    transport.min_mtu(QUIC_MIN_MTU);
    transport.max_idle_timeout(Some(
        Duration::from_secs(MAX_IDLE_TIMEOUT_SECS).try_into().unwrap(),
    ));

    let mut server_config = ServerConfig::with_crypto(Arc::new(quic_server_config));
    server_config.transport_config(Arc::new(transport));

    Ok(server_config)
}

/// Конфигурация клиента (для исходящих соединений).
///
/// **ВАЖНО:** принимает ЛЮБОЙ сертификат.
/// Аутентификация узлов идёт на E2E уровне через Ed25519 в handshake.
fn make_client_config() -> QuicResult<ClientConfig> {
    let mut client_crypto = rustls::ClientConfig::builder()
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(SkipServerVerification::new()))
        .with_no_client_auth();

    // Обязательно для QUIC
    client_crypto.alpn_protocols = vec![b"p2p-msg-v1".to_vec()];

    let quic_client_config = quinn::crypto::rustls::QuicClientConfig::try_from(client_crypto)
        .map_err(|e| QuicClientError::TlsConfig(e.to_string()))?;

    let mut client_config = ClientConfig::new(Arc::new(quic_client_config));

    // Настройки транспорта
    let mut transport = quinn::TransportConfig::default();
    transport.initial_mtu(QUIC_INITIAL_MTU);
    transport.min_mtu(QUIC_MIN_MTU);
    transport.max_idle_timeout(Some(
        Duration::from_secs(MAX_IDLE_TIMEOUT_SECS).try_into().unwrap(),
    ));
    // Keep-alive шлёт только инициатор соединения: так на пару узлов
    // приходится один PING за период, а не два.
    transport.keep_alive_interval(Some(Duration::from_secs(KEEP_ALIVE_INTERVAL_SECS)));
    transport.max_concurrent_uni_streams(256_u32.into());
    transport.max_concurrent_bidi_streams(256_u32.into());
    client_config.transport_config(Arc::new(transport));

    Ok(client_config)
}

// ═══════════════════════════════════════════════════════════════════
// VERIFIER — принимает ЛЮБОЙ сертификат (только для MVP!)
// ═══════════════════════════════════════════════════════════════════

/// Верификатор который принимает любой сертификат.
///
/// Это безопасно ТОЛЬКО потому что мы аутентифицируем узлы через Ed25519
/// на прикладном уровне (в X3DH handshake, см. crypto/handshake.rs).
/// QUIC/TLS даёт только защиту от пассивного перехвата, но не аутентификацию.
#[derive(Debug)]
struct SkipServerVerification(Arc<rustls::crypto::CryptoProvider>);

impl SkipServerVerification {
    fn new() -> Self {
        Self(Arc::new(rustls::crypto::aws_lc_rs::default_provider()))
    }
}

impl rustls::client::danger::ServerCertVerifier for SkipServerVerification {
    fn verify_server_cert(
        &self,
        _end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &rustls::pki_types::ServerName<'_>,
        _ocsp: &[u8],
        _now: rustls::pki_types::UnixTime,
    ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
        Ok(rustls::client::danger::ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &rustls::DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.0.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &rustls::DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.0.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<rustls::SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}

// ═══════════════════════════════════════════════════════════════════
// ТЕСТЫ
// ═══════════════════════════════════════════════════════════════════

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{IpAddr, Ipv4Addr};

    /// Хелпер: адрес loopback с указанным портом
    fn loopback(port: u16) -> SocketAddr {
        SocketAddr::new(IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1)), port)
    }

    /// Хелпер: любой свободный порт на loopback
    fn any_port() -> SocketAddr {
        loopback(0)
    }

    #[tokio::test]
    async fn test_create_endpoint() {
        let client = QuicClient::new(any_port()).unwrap();
        let addr = client.local_address();

        assert_eq!(addr.ip(), IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1)));
        assert!(addr.port() > 0);
        println!("✅ QUIC endpoint создан на {}", addr);
    }

    #[tokio::test]
    async fn test_two_endpoints_connect() {
        // Создаём "сервер"
        let server = QuicClient::new(any_port()).unwrap();
        let server_addr = server.local_address();

        // Создаём "клиента"
        let client = QuicClient::new(any_port()).unwrap();

        // Сервер принимает соединение в отдельной задаче
        let server_task = tokio::spawn(async move {
            let conn = server.accept().await.unwrap();
            conn.remote_address()
        });

        // Клиент подключается
        let client_conn = client.connect(server_addr, "p2p-messenger").await.unwrap();
        assert_eq!(client_conn.remote_address(), server_addr);

        // Сервер должен был получить соединение
        let client_addr_on_server = server_task.await.unwrap();
        assert_eq!(client_addr_on_server, client.local_address());

        println!("✅ Два endpoint успешно установили QUIC-соединение");
    }

    #[tokio::test]
    async fn peer_reset_fails_shared_send_confirmation() {
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let client = QuicClient::new(any_port()).unwrap();
        let server_task = tokio::spawn(async move {
            let connection = server.accept().await.unwrap();
            let mut recv = connection.inner.accept_uni().await.unwrap();
            assert_eq!(read_length_prefixed(&mut recv).await.unwrap(), b"reset");
            recv.stop(7u32.into()).unwrap();
            (connection, recv)
        });

        let connection = client.connect(server_addr, "p2p-messenger").await.unwrap();
        let mut send = connection.inner.open_uni().await.unwrap();
        write_length_prefixed(&mut send, b"reset").await.unwrap();
        // Do not finish yet: None requires a local FIN, so this wait can only
        // observe the peer's reset. Both public send methods delegate to the
        // same finish_send confirmation below.
        let stopped = tokio::time::timeout(Duration::from_secs(5), send.stopped())
            .await
            .expect("peer reset was not observed")
            .unwrap();
        assert_eq!(stopped, Some(7u32.into()));
        let error = tokio::time::timeout(
            Duration::from_secs(5),
            finish_send(&mut send),
        )
        .await
        .expect("send confirmation did not finish")
        .unwrap_err();
        match error {
            QuicClientError::SendFailed(reason) => {
                assert!(reason.contains("peer stopped stream"), "{reason}");
                assert!(reason.contains('7'), "{reason}");
            }
            other => panic!("unexpected send error: {other:?}"),
        }
        let (_server_connection, _recv) = tokio::time::timeout(Duration::from_secs(5), server_task)
            .await
            .unwrap()
            .unwrap();
    }

    #[tokio::test]
    async fn normal_fin_is_transport_ack_not_application_or_durable_receipt() {
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let client = QuicClient::new(any_port()).unwrap();
        let server_task = tokio::spawn(async move {
            let connection = server.accept().await.unwrap();
            // There is deliberately no application response and no durable
            // sink: success can only mean transport acknowledgement of FIN.
            let message = connection.receive_message().await.unwrap();
            let file = connection.receive_message().await.unwrap();
            (connection, message, file)
        });

        let connection = client.connect(server_addr, "p2p-messenger").await.unwrap();
        connection.send_message(b"message").await.unwrap();
        connection.send_file_data(b"file").await.unwrap();
        let (_server_connection, message, file) =
            tokio::time::timeout(Duration::from_secs(5), server_task)
                .await
                .unwrap()
                .unwrap();
        assert_eq!(message, b"message");
        assert_eq!(file, b"file");
    }

    #[tokio::test]
    async fn test_send_and_receive_message() {
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let client = QuicClient::new(any_port()).unwrap();

        // Сервер принимает и читает сообщение
        let server_clone = server.clone();
        let server_task = tokio::spawn(async move {
            let conn = server_clone.accept().await.unwrap();
            let received = conn.receive_message().await.unwrap();
            // Держим соединение открытым чтобы данные точно дошли
            tokio::time::sleep(Duration::from_millis(100)).await;
            received
        });

        // Клиент подключается и отправляет
        let client_conn = client.connect(server_addr, "p2p-messenger").await.unwrap();
        client_conn.send_message(b"Hello P2P!").await.unwrap();

        // Небольшая пауза чтобы данные точно долетели до сервера
        tokio::time::sleep(Duration::from_millis(50)).await;

        // Проверяем что сервер получил
        let received = server_task.await.unwrap();
        assert_eq!(received, b"Hello P2P!");

        println!("✅ Сообщение прошло через QUIC-стрим");
    }

    #[tokio::test]
    async fn test_send_large_message() {
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let client = QuicClient::new(any_port()).unwrap();

        // 1 MB данных
        let large_data = vec![42u8; 1_048_576];
        let expected = large_data.clone();

        let server_clone = server.clone();
        let server_task = tokio::spawn(async move {
            let conn = server_clone.accept().await.unwrap();
            let received = conn.receive_message().await.unwrap();
            // Держим соединение открытым
            tokio::time::sleep(Duration::from_millis(100)).await;
            received
        });

        let client_conn = client.connect(server_addr, "p2p-messenger").await.unwrap();
        client_conn.send_message(&large_data).await.unwrap();

        // Пауза для доставки большого объёма данных
        tokio::time::sleep(Duration::from_millis(200)).await;

        let received = server_task.await.unwrap();
        assert_eq!(received.len(), expected.len());
        assert_eq!(received, expected);

        println!("✅ 1 MB сообщение прошло через QUIC");
    }

    /// K3: бинарный кадр файла тем же стримом «длина + payload», но с
    /// приоритетом данных — байты доходят, соединение переживает кадр.
    #[tokio::test]
    async fn test_send_file_data_delivers_bytes() {
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let client = QuicClient::new(any_port()).unwrap();

        let frame: Vec<u8> = (0..=255u8).chain(vec![b'F'; 300_000]).collect();
        let expected = frame.clone();

        let server_clone = Arc::clone(&server);
        let server_task = tokio::spawn(async move {
            let conn = server_clone.accept().await.unwrap();
            let received = conn.receive_message().await.unwrap();
            tokio::time::sleep(Duration::from_millis(100)).await;
            received
        });

        let client_conn = client.connect(server_addr, "p2p-messenger").await.unwrap();
        client_conn.send_file_data(&frame).await.unwrap();

        tokio::time::sleep(Duration::from_millis(200)).await;
        let received = server_task.await.unwrap();
        assert_eq!(received, expected);
        println!("✅ Бинарный кадр данных (300 КБ) прошёл через QUIC-стрим");
    }

    /// Данные не блокируют интерактивные кадры на том же соединении:
    /// пока кадр данных ещё в стриме, следующее сообщение отправляется.
    #[tokio::test]
    async fn test_interactive_message_follows_file_data_on_same_connection() {
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let client = QuicClient::new(any_port()).unwrap();

        let server_clone = Arc::clone(&server);
        let server_task = tokio::spawn(async move {
            let conn = server_clone.accept().await.unwrap();
            let data = conn.receive_message().await.unwrap();
            let text = conn.receive_message().await.unwrap();
            (data, text)
        });

        let client_conn = client.connect(server_addr, "p2p-messenger").await.unwrap();
        client_conn.send_file_data(&vec![0xABu8; 150_000]).await.unwrap();
        client_conn.send_message(b"hello after data").await.unwrap();

        let (data, text) = tokio::time::timeout(Duration::from_secs(5), server_task)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(data, vec![0xABu8; 150_000]);
        assert_eq!(text, b"hello after data");
        println!("✅ Данные и интерактивный кадр сосуществуют на соединении");
    }

    #[tokio::test]
    async fn test_multiple_messages_same_connection() {
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let client = QuicClient::new(any_port()).unwrap();

        let server_clone = server.clone();
        let server_task = tokio::spawn(async move {
            let conn = Arc::new(server_clone.accept().await.unwrap());
            let mut received = Vec::new();
            for _ in 0..5 {
                received.push(conn.receive_message().await.unwrap());
            }
            // Держим соединение открытым
            tokio::time::sleep(Duration::from_millis(100)).await;
            received
        });

        let client_conn = client.connect(server_addr, "p2p-messenger").await.unwrap();

        // Отправляем 5 сообщений подряд по одному соединению
        for i in 0..5 {
            let msg = format!("Message {}", i);
            client_conn.send_message(msg.as_bytes()).await.unwrap();
        }

        // Пауза чтобы все данные дошли
        tokio::time::sleep(Duration::from_millis(100)).await;

        let received = server_task.await.unwrap();
        assert_eq!(received.len(), 5);
        for (i, msg) in received.iter().enumerate() {
            let expected = format!("Message {}", i);
            assert_eq!(msg, expected.as_bytes());
        }

        println!("✅ 5 сообщений через одно соединение");
    }

    #[tokio::test]
    async fn test_connect_to_nonexistent_server_fails() {
        let client = QuicClient::new(any_port()).unwrap();

        // Пробуем подключиться к порту, где никого нет
        let bad_addr = loopback(1); // Порт 1 — скорее всего никто не слушает

        let result = tokio::time::timeout(
            Duration::from_secs(3),
            client.connect(bad_addr, "p2p-messenger"),
        )
        .await;

        // Ожидаем либо таймаут, либо ошибку подключения
        match result {
            Ok(Err(_)) => println!("✅ Подключение к несуществующему серверу отклонено"),
            Err(_) => println!("✅ Таймаут при подключении к несуществующему серверу"),
            Ok(Ok(_)) => panic!("Не должно было подключиться!"),
        }
    }

    #[tokio::test]
    async fn test_client_close_graceful() {
        let client = QuicClient::new(any_port()).unwrap();
        client.close().await;
        println!("✅ Graceful shutdown работает");
    }

    #[tokio::test]
    async fn test_bidirectional_communication() {
        let server = Arc::new(QuicClient::new(any_port()).unwrap());
        let server_addr = server.local_address();
        let client = QuicClient::new(any_port()).unwrap();

        // Сервер: принимает соединение, обрабатывает bidirectional запрос
        let server_clone = server.clone();
        let server_task = tokio::spawn(async move {
            let conn = server_clone.accept().await.unwrap();
            conn.accept_request(|request| {
                assert_eq!(request, b"PING");
                b"PONG".to_vec()
            })
            .await
            .unwrap();
            // Держим соединение открытым до конца теста
            tokio::time::sleep(Duration::from_millis(100)).await;
        });

        // Клиент отправляет запрос и получает ответ в одном стриме
        let client_conn = client.connect(server_addr, "p2p-messenger").await.unwrap();
        let response = client_conn.send_and_receive(b"PING").await.unwrap();
        assert_eq!(response, b"PONG");

        server_task.await.unwrap();
        println!("✅ Двусторонняя связь: PING → PONG");
    }

    /// Общий сокет: QUIC-соединение через него работает, а STUN-подобная
    /// датаграмма на тот же порт уходит в боковой канал, а не в quinn.
    #[tokio::test]
    async fn test_shared_socket_routes_stun_aside_and_quic_through() {
        let (server, mut side) = QuicClient::new_with_side_channel(any_port()).unwrap();
        let server = Arc::new(server);
        let server_addr = server.local_address();
        assert_eq!(side.local_addr().unwrap(), server_addr);

        // 1. Обычное QUIC-соединение через общий сокет.
        let client = QuicClient::new(any_port()).unwrap();
        let server_clone = Arc::clone(&server);
        let server_task = tokio::spawn(async move {
            let conn = server_clone.accept().await.unwrap();
            conn.receive_message().await.unwrap()
        });
        let conn = client.connect(server_addr, "p2p-messenger").await.unwrap();
        conn.send_message(b"via shared socket").await.unwrap();
        assert_eq!(server_task.await.unwrap(), b"via shared socket");

        // 2. Датаграмма с сигнатурой STUN - в боковой канал.
        let stun_like = crate::network::ice::encode_binding_request().unwrap();
        let plain = std::net::UdpSocket::bind("127.0.0.1:0").unwrap();
        plain.send_to(&stun_like, server_addr).unwrap();
        let (from, bytes) = tokio::time::timeout(Duration::from_secs(3), side.recv())
            .await
            .expect("боковой канал должен получить датаграмму")
            .expect("канал открыт");
        assert_eq!(from, plain.local_addr().unwrap());
        assert_eq!(bytes, stun_like);

        // 3. И обратно: отправка с QUIC-порта через боковой канал.
        side.send_to(plain.local_addr().unwrap(), b"hello from 7777")
            .await
            .unwrap();
        plain
            .set_read_timeout(Some(Duration::from_secs(3)))
            .unwrap();
        let mut buf = [0u8; 64];
        let (n, from) = plain.recv_from(&mut buf).unwrap();
        assert_eq!(&buf[..n], b"hello from 7777");
        assert_eq!(from, server_addr);
        println!("✅ Общий сокет: QUIC проходит, STUN отводится в сторону");
    }
}
