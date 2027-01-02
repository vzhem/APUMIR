use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::time::{Duration, Instant};
use tokio::sync::Mutex;

/// Порт MQTT по умолчанию: если адрес задан без порта.
pub const DEFAULT_MQTT_PORT: u16 = 1883;

/// Сколько ждём ответа порта при выборе брокера.
///
/// Это «строгий таймаут» из правил работы с внешними ресурсами
/// (`docs/CORE_ROADMAP.md`, раздел 3): свой брокер может быть выключен или
/// недоступен из мобильной сети, и приложение не должно ждать его дольше,
/// чем нужно, чтобы перейти на публичный.
pub const BROKER_PROBE_TIMEOUT: Duration = Duration::from_secs(6);

/// Разобрать адрес брокера из настроек.
///
/// Принимаем то, что человек напишет руками: `mqtt://host:1883`,
/// `host:1883`, просто `host` (тогда порт по умолчанию). Пустая строка и
/// чужие схемы (`http://`, `ws://`) не принимаются: молча ходить не туда
/// хуже, чем честно остаться на публичных брокерах.
pub fn parse_broker_endpoint(text: &str) -> Option<(String, u16)> {
    let trimmed = text.trim();
    if trimmed.is_empty() {
        return None;
    }
    let without_scheme = match trimmed.split_once("://") {
        None => trimmed,
        Some((scheme, rest)) => {
            if !scheme.eq_ignore_ascii_case("mqtt") && !scheme.eq_ignore_ascii_case("tcp") {
                return None;
            }
            rest
        }
    };
    let without_path = without_scheme
        .split(['/', '#', '?'])
        .next()
        .unwrap_or(without_scheme)
        .trim();
    if without_path.is_empty() {
        return None;
    }
    let (host, port) = if let Some(inner) = without_path.strip_prefix('[') {
        // `[addr]` или `[addr]:port`. Скобки сохраняем: rumqttc собирает
        // `format!("{host}:{port}")` и разбирает это как SocketAddr
        // (`[::1]:1883` — валидный), WSS-ветка снимает их в split_url, а
        // SOCKS5-мост — в connect_request_bytes. Содержимое обязано быть
        // литералом IPv6, иначе `[abc]:1883` прошёл бы разбор и молча не
        // заработал. Пробу брокера чинит `probe_broker` (см. ниже).
        let (addr, tail) = inner.split_once(']')?;
        addr.parse::<std::net::Ipv6Addr>().ok()?;
        let port = match tail {
            "" => DEFAULT_MQTT_PORT,
            _ => tail.strip_prefix(':')?.parse::<u16>().ok()?,
        };
        (&without_path[..addr.len() + 2], port)
    } else {
        // Без скобок — только `host` и `host:port`. Голый IPv6 неоднозначен:
        // `rsplit_once` на `2a00:1fa0::1` даёт хост `2a00:1fa0:` и порт `1`.
        // Второе двоеточие не пройдёт `parse::<u16>()`.
        match without_path.split_once(':') {
            Some((host, text)) => (host.trim(), text.trim().parse::<u16>().ok()?),
            None => (without_path, DEFAULT_MQTT_PORT),
        }
    };
    if host.is_empty()
        || port == 0
        || host.contains('@')
        || host.chars().any(char::is_whitespace)
    {
        return None;
    }
    Some((host.to_string(), port))
}

/// CONNECT пробы: 10 12 | 00 04 "MQTT" | 04 (уровень 3.1.1) | 02 (clean session)
/// | 00 3C (keep-alive 60 c) | 00 06 "pXXXXX".
///
/// Client ID каждый раз новый: по MQTT брокер обязан отключить прежнего
/// клиента с тем же ID, и с общим "probe1" одновременные пробы разных
/// телефонов выбивали друг друга.
fn probe_connect_packet(nonce: u32) -> [u8; 20] {
    let mut packet = *b"\x10\x12\x00\x04MQTT\x04\x02\x00\x3c\x00\x06p00000";
    let suffix = format!("{:05x}", nonce & 0xF_FFFF);
    packet[15..].copy_from_slice(suffix.as_bytes());
    packet
}

/// Отвечает ли брокер на порт в пределах [`BROKER_PROBE_TIMEOUT`].
///
/// Проба - НАСТОЯЩЕЕ MQTT-рукопожатие: шлём минимальный CONNECT (MQTT 3.1.1,
/// чистая сессия, случайный client ID) и ждём CONNACK с кодом успеха. Раньше
/// проверяли только установку TCP-соединения - и в сетях, где порт «приоткрыт»,
/// а полезный трафик режется (белые списки оператора, DPI), проба говорила
/// «жив», движок садился на мёртвого адреса и никогда не добирался до
/// WSS-моста. Настоящий брокер всегда отвечает CONNACK сразу; заглушки,
/// чёрные дыры и перехватчики - нет. Сессию не закрываем вежливо (без
/// DISCONNECT): чистая сессия и так сгорит по keep-alive, а соединение
/// рвём сразу. Ошибка разбора адреса - тоже `false`.
pub async fn probe_broker(host: &str, port: u16) -> bool {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    // Имя CONNECT сохранено: на него опирается check-network-settings-fixes.py.
    #[allow(non_snake_case)]
    let CONNECT: &[u8] = &probe_connect_packet(rand::random::<u32>());
    let handshake = async {
        let io_err = |error: std::io::Error| error.to_string();
        let mut stream = if let Some(proxy) = crate::network::socks5::mqtt_socks5_proxy_config() {
            // SOCKS5-мост сам снимает скобки перед передачей адреса.
            crate::network::socks5::connect_through(&proxy, host.to_string(), port)
                .await
                .map_err(io_err)?
        } else {
            // `TcpStream::connect((host, port))` не принимает `[::1]`: кортеж
            // сначала пробует разобрать host как `Ipv6Addr` (со скобками это
            // не литерал), а потом уходит в DNS, который `[::1]` не знает.
            // Сама сессия MQTT скобки переживает: rumqttc собирает
            // `format!("{host}:{port}")` и tokio разбирает `[::1]:1883` как
            // `SocketAddr` (а WSS-`split_url` снимает скобки сам). Поэтому
            // чистим хост только на пробе, результат разбора не меняем.
            let dial_host = host.trim_start_matches('[').trim_end_matches(']');
            tokio::net::TcpStream::connect((dial_host, port)).await.map_err(io_err)?
        };
        stream.write_all(CONNECT).await.map_err(io_err)?;
        let mut header = [0u8; 2];
        stream.read_exact(&mut header).await.map_err(io_err)?;
        // CONNACK: 0x20, remaining length 2. Всё остальное - не MQTT-брокер.
        if header[0] != 0x20 || header[1] != 0x02 {
            return Err("в ответ на CONNECT не CONNACK".to_string());
        }
        let mut body = [0u8; 2];
        stream.read_exact(&mut body).await.map_err(io_err)?;
        if body[1] != 0x00 {
            return Err("CONNACK с кодом отказа".to_string());
        }
        Ok::<(), String>(())
    };
    match tokio::time::timeout(BROKER_PROBE_TIMEOUT, handshake).await {
        Ok(Ok(())) => true,
        Ok(Err(error)) => {
            tracing::info!(
                // «OWN BROKER» здесь было неправдой: пробуем и публичные.
                // Отчёт 2026-11-25 13:42 читается как «наш брокер сломался»,
                // хотя это отказ DNS у `broker.emqx.io`.
                "MQTT BROKER PROBE: {}:{} не ответил ({}) - дальше по списку",
                host,
                port,
                error
            );
            false
        }
        Err(_) => {
            tracing::info!(
                "MQTT BROKER PROBE: {}:{} молчит дольше {} с (нет TCP или нет CONNACK) - дальше по списку",
                host,
                port,
                BROKER_PROBE_TIMEOUT.as_secs()
            );
            false
        }
    }
}

/// Список публичных MQTT broker (без авторизации)
const BROKERS: &[(&str, u16)] = &[
    ("broker.hivemq.com", 1883),
    ("test.mosquitto.org", 1883),
    ("broker.emqx.io", 1883),
    ("mqtt.eclipseprojects.io", 1883),
    ("public.mqtthq.com", 1883),
];

/// Менеджер нескольких MQTT broker.
/// Автоматически переключается на следующий при падении.
pub struct MultiBroker {
    /// Свой брокер из настроек (например, свой Worker/сервер владельца).
    /// Идёт первым, пока отвечает.
    own: Option<(String, u16)>,
    /// Свой брокер не ответил: больше к нему не возвращаемся.
    own_failed: AtomicBool,
    /// Индекс текущего публичного broker
    current: AtomicUsize,
    /// Время последнего успешного соединения
    last_success: Mutex<Instant>,
    /// Количество последовательных ошибок
    errors: AtomicUsize,
    /// Максимум ошибок до переключения
    max_errors: usize,
}

impl MultiBroker {
    pub fn new() -> Self {
        Self {
            own: None,
            own_failed: AtomicBool::new(false),
            current: AtomicUsize::new(0),
            last_success: Mutex::new(Instant::now()),
            errors: AtomicUsize::new(0),
            max_errors: 3,
        }
    }

    /// Менеджер со своим брокером из настроек: он идёт первым, публичные -
    /// запасной путь. `None` - поведение прежнее, только публичные.
    pub fn with_own(own: Option<(String, u16)>) -> Self {
        let mut broker = Self::new();
        broker.own = own;
        broker
    }

    /// Свой брокер из настроек, если он задан.
    pub fn own(&self) -> Option<(&str, u16)> {
        self.own.as_ref().map(|(host, port)| (host.as_str(), *port))
    }

    /// Отметить, что свой брокер не отвечает: дальше только публичные.
    pub fn mark_own_failed(&self) {
        if !self.own_failed.swap(true, Ordering::Relaxed) {
            if let Some((host, port)) = self.own.as_ref() {
                tracing::warn!(
                    "MQTT: свой брокер {}:{} недоступен, переходим на публичные",
                    host,
                    port
                );
            }
        }
    }

    /// Свой брокер сейчас в игре?
    pub fn own_is_usable(&self) -> bool {
        self.own.is_some() && !self.own_failed.load(Ordering::Relaxed)
    }

    /// Порядок перебора: свой брокер первым, затем публичные.
    pub fn candidates(&self) -> Vec<(String, u16)> {
        let mut list: Vec<(String, u16)> = Vec::with_capacity(BROKERS.len() + 1);
        if self.own_is_usable() {
            if let Some((host, port)) = self.own.as_ref() {
                list.push((host.clone(), *port));
            }
        }
        for (host, port) in BROKERS.iter() {
            list.push(((*host).to_string(), *port));
        }
        list
    }

    /// Текущий broker (host, port)
    pub fn current_broker(&self) -> (&'static str, u16) {
        let idx = self.current.load(Ordering::Relaxed) % BROKERS.len();
        BROKERS[idx]
    }

    /// URL текущего broker
    pub fn current_url(&self) -> String {
        let (host, port) = self.current_broker();
        format!("mqtt://{}:{}", host, port)
    }

    /// Все URL (для перебора)
    pub fn all_urls(&self) -> Vec<String> {
        BROKERS.iter().map(|(h, p)| format!("mqtt://{}:{}", h, p)).collect()
    }

    /// Отметить успешное соединение
    pub async fn mark_success(&self) {
        self.errors.store(0, Ordering::Relaxed);
        let mut last = self.last_success.lock().await;
        *last = Instant::now();
    }

    /// Отметить ошибку. Возвращает true если нужно переключить broker
    pub fn mark_error(&self) -> bool {
        let errs = self.errors.fetch_add(1, Ordering::Relaxed) + 1;
        if errs >= self.max_errors {
            self.switch_next();
            true
        } else {
            false
        }
    }

    /// Переключиться на следующий broker
    pub fn switch_next(&self) {
        let old = self.current.load(Ordering::Relaxed);
        let new = (old + 1) % BROKERS.len();
        self.current.store(new, Ordering::Relaxed);
        self.errors.store(0, Ordering::Relaxed);
        let (host, port) = BROKERS[new];
        tracing::warn!("MQTT broker switch: {} -> {}:{}", old, host, port);
    }

    /// Переключиться на конкретный broker (по индексу)
    pub fn switch_to(&self, idx: usize) {
        self.current.store(idx % BROKERS.len(), Ordering::Relaxed);
        self.errors.store(0, Ordering::Relaxed);
    }

    /// Индекс текущего broker
    pub fn current_index(&self) -> usize {
        self.current.load(Ordering::Relaxed)
    }

    /// Количество broker
    pub fn broker_count(&self) -> usize {
        BROKERS.len()
    }

    /// Проверка: давно ли было успешное соединение
    pub async fn is_stale(&self, timeout: Duration) -> bool {
        let last = self.last_success.lock().await;
        last.elapsed() > timeout
    }
}

impl Default for MultiBroker {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn probe_connect_uses_a_distinct_client_id_and_stays_well_formed() {
        let first = probe_connect_packet(1);
        let second = probe_connect_packet(2);
        assert_ne!(first[14..], second[14..]);
        assert_eq!(usize::from(first[1]), first.len() - 2);
        assert_eq!(&first[14..], b"p00001");
        assert_eq!(&probe_connect_packet(u32::MAX)[14..], b"pfffff");
    }

    #[test]
    fn broker_endpoint_forms_are_accepted() {
        assert_eq!(
            parse_broker_endpoint("mqtt://broker.example.com:1883"),
            Some(("broker.example.com".to_string(), 1883))
        );
        assert_eq!(
            parse_broker_endpoint("broker.example.com:8883"),
            Some(("broker.example.com".to_string(), 8883))
        );
        assert_eq!(
            parse_broker_endpoint("  broker.example.com  "),
            Some(("broker.example.com".to_string(), DEFAULT_MQTT_PORT))
        );
        assert_eq!(
            parse_broker_endpoint("tcp://10.0.0.5:1883/"),
            Some(("10.0.0.5".to_string(), 1883))
        );
    }

    #[test]
    fn broken_broker_endpoints_are_rejected() {
        for text in [
            "",
            "   ",
            "http://broker.example.com:1883",
            "ws://broker.example.com",
            ":1883",
            "broker.example.com:not-a-port",
            "broker.example.com:99999",
        ] {
            assert_eq!(parse_broker_endpoint(text), None, "принято: {text:?}");
        }
    }

    #[test]
    fn bare_ipv6_is_rejected_and_bracketed_ipv6_is_kept() {
        // Голый IPv6 неоднозначен: последнее двоеточие выглядит как порт
        // (`2a00:1fa0::1` → хост `2a00:1fa0:`, порт `1`). Только скобки.
        for text in [
            "2a00:1fa0::1",
            "::1",
            "user@host:1883",
            "host:0",
            "[abc]:1883",
            "[]:1883",
            "[1:2:3:4:5:6:7]:1883",
            "[gggg::1]:1883",
            "[2a00:1fa0::1]extra",
            "[2a00:1fa0::1]:",
        ] {
            assert_eq!(parse_broker_endpoint(text), None, "принято: {text:?}");
        }
        assert_eq!(
            parse_broker_endpoint("[::1]"),
            Some(("[::1]".to_string(), DEFAULT_MQTT_PORT))
        );
        assert_eq!(
            parse_broker_endpoint("[2a00:1fa0::1]:8883"),
            Some(("[2a00:1fa0::1]".to_string(), 8883))
        );
        assert_eq!(
            parse_broker_endpoint("[::ffff:1.2.3.4]:1883"),
            Some(("[::ffff:1.2.3.4]".to_string(), 1883))
        );
        assert_eq!(
            parse_broker_endpoint("host"),
            Some(("host".to_string(), DEFAULT_MQTT_PORT))
        );
        assert_eq!(
            parse_broker_endpoint("mqtt://host:1883"),
            Some(("host".to_string(), 1883))
        );
    }

    /// Проба обязана работать с bracketed IPv6: `TcpStream::connect` не принимает
    /// `[::1]`, поэтому хост для дозвона очищаем от скобок. Поднимаем настоящий
    /// loopback-слушатель и отвечаем CONNACK, как настоящий брокер.
    #[tokio::test]
    async fn bracketed_ipv6_loopback_probe_succeeds() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        let listener = tokio::net::TcpListener::bind((std::net::Ipv6Addr::LOCALHOST, 0))
            .await
            .expect("loopback IPv6 доступен");
        let port = listener.local_addr().expect("локальный адрес").port();
        let broker = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.expect("connect");
            let mut connect = [0u8; 20];
            socket.read_exact(&mut connect).await.expect("CONNECT");
            // MQTT CONNECT: байт 0 — тип/флаги, байт 1 — длина, байты 2..4 — длина
            // имени протокола (00 04), само имя «MQTT» лежит в 4..8.
            assert_eq!(&connect[4..8], b"MQTT".as_slice());
            socket
                .write_all(&[0x20, 0x02, 0x00, 0x00])
                .await
                .expect("CONNACK");
        });
        assert!(probe_broker("[::1]", port).await);
        broker.await.expect("сервер пробы");
    }

    #[test]
    fn own_broker_goes_first_and_public_ones_stay_as_bundle() {
        let own = ("my-broker.example.com".to_string(), 1883);
        let broker = MultiBroker::with_own(Some(own.clone()));
        assert_eq!(broker.own(), Some(("my-broker.example.com", 1883)));
        let candidates = broker.candidates();
        assert_eq!(candidates.first().cloned(), Some(own));
        assert_eq!(candidates.len(), BROKERS.len() + 1);
        assert!(broker.own_is_usable());
    }

    #[test]
    fn failed_own_broker_steps_aside_for_the_public_list() {
        let broker = MultiBroker::with_own(Some(("my-broker.example.com".to_string(), 1883)));
        broker.mark_own_failed();
        assert!(!broker.own_is_usable());
        assert_eq!(broker.candidates().len(), BROKERS.len());
        assert_eq!(
            broker.candidates().first().cloned(),
            Some((BROKERS[0].0.to_string(), BROKERS[0].1))
        );
        // Без своего брокера поведение прежнее.
        let plain = MultiBroker::new();
        assert_eq!(plain.candidates().len(), BROKERS.len());
        assert_eq!(plain.own(), None);
    }

    #[test]
    fn probe_timeout_stays_strict() {
        assert!(BROKER_PROBE_TIMEOUT >= Duration::from_secs(3));
        assert!(BROKER_PROBE_TIMEOUT <= Duration::from_secs(10));
    }
}
