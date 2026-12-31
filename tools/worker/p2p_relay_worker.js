// =============================================================================
// p2p-relay — worker целиком. Заменить содержимое редактора Cloudflare этим.
// =============================================================================
// Раунд 214 (разгрузка): /stats — счётчики вызовов по маршрутам (в памяти
// изолята, приблизительно, обнуляются при перезапуске); посадочные страницы
// /i и /s/<код> кэшируются на edge 5 минут (кэшированный ответ НЕ считается
// вызовом воркера). Приложение больше не поллит релей (маршрутов /poll и
// /send здесь нет и не было — поллинг давал 8 640 пустых 404 в сутки
// с телефона и выжигал дневной лимит).
// =============================================================================
// Что делает:
//   /register, /lookup   — реестр узлов (как было);
//   /version             — сведения об обновлении (как было);
//   /update/latest       — сведения о последнем релизе (worker сам ходит на GitHub);
//   /update/apk          — поток APK последнего релиза (белый список мобильных сетей);
//   /mqtt                — НАШ MQTT-брокер (Durable Object MQTT_BRIDGE, привязка
//                          в дашборде): единый рой для всех телефонов, без
//                          сторонних брокеров (v11.74.7). WebSocket Hibernation:
//                          простой открытый сокет больше не держит DO активным;
//   /mqtt/health         — обычный HTTPS-ответ (не WebSocket) о мосте: жив ли,
//                          сколько клиентов и что происходило со кадрами.
//                          Открывается с телефона в браузере — быстрая проверка
//                          «мост развёрнут и работает» без ожидания ConnAck;
//   /health              — проверка живости;
//   /vault/put, /vault/get — хранилище личности;
//   /addrbook/put, /addrbook/get — резервные копии азбуки адресов (зашифрованы
//                          на телефоне; v11.74.8);
//   /gif/search            — каталог GIF через Tenor, ключ в TENOR_KEY
//                          (v11.74.14); выбранная гифка едет через файловый рой;
//   /i?slug=...          — страница пересланной ссылки старого (длинного) вида:
//                          открыть в APU или установить его;
//   /s/<код>             — КОРОТКАЯ ссылка: та же страница, но адрес не выдаёт
//                          ни канал, ни владельца, ни запись (код непрозрачен);
//   POST /short          — приложение регистрирует короткую ссылку;
//   GET  /short/<код>    — приложение узнаёт, куда ведёт короткая ссылка;
//   /.well-known/assetlinks.json — подтверждение для Android, что ссылки
//                          этого хоста можно открывать сразу в APU (App Links).
//
// Про App Links: Android 12+ открывает https-ссылку в приложении БЕЗ вопроса
// только если хост опубликовал этот файл с отпечатком ключа подписи APK.
// Иначе ссылка уходит в браузер, и человеку нужно лишнее нажатие «Открыть в
// APU». Отпечаток ключа - публичная величина (он лежит в каждом APK), секрета
// здесь нет. Порядок важен: сначала опубликовать worker, потом ставить APK -
// Android проверяет файл в момент установки/обновления приложения.
//
// Про хранилище личности: сервер НЕ МОЖЕТ прочитать то, что хранит. Сундук
// запирается паролем на телефоне, сюда приходят непрозрачные байты в base64.
// Полка (shelf) — отпечаток никнейма, а не сам никнейм, поэтому по содержимому
// хранилища нельзя понять, кто в нём есть.
//
// Про короткие ссылки: пересланная ссылка на пост выглядела так:
//   https://<хост>/i?slug=...&g=<канал>&o=pk_<владелец>&p=<запись>&c=1
// и выдавала посторонним идентификаторы канала и владельца. Теперь приложение
// присылает сюда длинную ссылку (POST /short), получает код из 10 знаков, и
// наружу уходит только
//   https://<хост>/s/<код>
// Код считает сервер - это отпечаток (SHA-256) самой ссылки в алфавите без
// похожих знаков (0 O 1 I l): 10 знаков, 57^10 ≈ 3,6·10^17 сочетаний. Одна и
// та же ссылка всегда даёт один и тот же код, а подобрать код нельзя.
//
// Хранится в той же привязке REGISTRY под ключом short:<код>, без срока
// жизни: пересланная ссылка должна открываться и через год. Перед записью
// ключ НЕ читается нарочно: KV на минуту запоминает и ответ «ключа нет», и
// получатель по соседству увидел бы «такой ссылки нет». Запись идёт сразу;
// повторная запись той же ссылки кладёт то же значение. Бесплатный план KV
// даёт 1000 записей в сутки на всё вместе; при бурном росте пересылок
// понадобится платный план Workers.
//
// Путь /s/ нарочно другой, чем /i: старые версии APU перехватывают только /i,
// поэтому короткая ссылка у них откроется в браузере, а страница уже отдаст
// полную ссылку p2pmessenger://, которую старое приложение понимает.
//
// Требуется привязка KV с именем APU_VAULT (см. docs/IDENTITY_VAULT_SETUP.md).
// Существующая привязка REGISTRY используется как раньше.
// =============================================================================

// НАШ MQTT-БРОКЕР (задача владельца 2026-09-19, "полноценный
// маленький сервер"): все телефоны WebSocket'ом сходятся в один
// Durable Object (idFromName константа), поэтому он сам может
// раздавать публикации подписчикам - это и есть брокер.
// Реализован минимальный MQTT 3.1.1 для сигнального трафика
// роя: CONNECT/CONNACK, SUBSCRIBE/SUBACK, PUBLISH (QoS0 вер; QoS1
// входящие подтверждаем PUBACK), retain (нужен presence),
// LastWill, PINGREQ/PINGRESP, дискретные вайлдкарды + #.
// Старые сборки (v11.74.4/5) попадают сюда же - рой единый.

const MQTT_MAX_CLIENTS = 400;
const MQTT_MAX_PUBLISH_BYTES = 256 * 1024;
const MQTT_MAX_BUFFER_BYTES = MQTT_MAX_PUBLISH_BYTES + 65536 + 8;
// Cloudflare limits WebSocket attachments to 16 KiB. Small partial packets and
// the core's empty LastWill live on the socket; larger ones spill into this
// SQLite-backed DO's synchronous KV. Never rely on process memory across sleep.
const MQTT_INLINE_BYTES = 2048;
const MQTT_MAX_SUBS = 12;
const MQTT_MAX_FILTER_BYTES = 256;
const MQTT_MAX_RETAINED_TOPIC_BYTES = 1024;
const MQTT_RETAINED_INDEX = "mqtt:retained:index";
const MQTT_RETAINED_PREFIX = "mqtt:retained:topic:";
// Версия моста для /mqtt/health: 1 — само-брокер v11.74.7;
// 2 — исправлен разбор длины пакета (varint), отказ MQTT 5.0, счётчики,
// громкая ошибка разбора кадра вместо тихого снятия клиента.
const MQTT_BRIDGE_VERSION = 2;

function encLen(n) {
  const out = [];
  do { let b = n % 128; n = Math.floor(n / 128); if (n > 0) b += 128; out.push(b); } while (n > 0);
  return out;
}

function buildPublish(topic, payload, retain) {
  const t = new TextEncoder().encode(topic);
  const body = new Uint8Array(2 + t.length + payload.length);
  body[0] = t.length >> 8; body[1] = t.length & 255;
  body.set(t, 2); body.set(payload, 2 + t.length);
  const head = [0x30 | (retain ? 1 : 0), ...encLen(body.length)];
  return new Uint8Array([...head, ...body]);
}

function topicMatch(filter, topic) {
  if (filter === topic) return true;
  if (filter === "#") return true;
  if (filter.endsWith("/#")) {
    const prefix = filter.slice(0, -2);
    return topic === prefix || topic.startsWith(prefix + "/");
  }
  const f = filter.split("/"); const t = topic.split("/");
  if (f.length !== t.length) return false;
  for (let i = 0; i < f.length; i++) {
    if (f[i] !== "+" && f[i] !== t[i]) return false;
  }
  return true;
}

class MqttClient {
  constructor(ws, saved = null, kv = null) {
    this.ws = ws;
    this.id = saved?.id || crypto.randomUUID();
    this.subs = saved?.subs || []; // фильтры подписок (в attachment)
    this.bufKey = saved?.bufKey || null;
    this.willKey = saved?.willKey || null;
    // SQL-backed synchronous KV: big fragments survive sleep without exceeding
    // the 16 KiB serializeAttachment limit. Keys are removed on completion/close.
    this.buf = this.bufKey ? kv.get(this.bufKey) : saved?.buf || new Uint8Array(0);
    this.will = this.willKey ? kv.get(this.willKey) : saved?.will || null;
    if (!this.buf || (this.willKey && !this.will)) throw new Error("mqtt attachment state missing");
    this.closed = false;
  }
  send(bytes) { try { this.ws.send(bytes); } catch (_) {} }
}

export class MqttBridge {
  constructor(state, env) {
    this.state = state;
    this.env = env;
    this.ensureMem();
  }

  // При пробуждении DO constructor вызывается заново. Живые сокеты возвращает
  // state.getWebSockets(), их подписки/LastWill/неполный пакет — attachment или
  // SQLite KV. Эти счётчики диагностические и сбрасываются при спячке.
  ensureMem() {
    if (!this.clients) this.clients = new Map();
    if (!this.stats) {
      this.stats = {
        connects: 0,
        connacks: 0,
        subscribes: 0,
        publishes_in: 0,
        publishes_out: 0,
        parse_errors: 0,
        drops: 0,
        v5_refused: 0,
        upgrade_failures: 0,
        last_upgrade_error: null,
        last_error: null,
      };
    }
  }

  /** Отказ на рукопожатии: считаем и запоминаем причину для /mqtt/health. */
  noteUpgradeFailure(error, stage) {
    this.ensureMem();
    this.stats.upgrade_failures = (this.stats.upgrade_failures || 0) + 1;
    this.stats.last_upgrade_error = [stage, short(error)].filter(Boolean).join(": ");
    console.error("MQTT bridge: upgrade failed (" + this.stats.last_upgrade_error + ")");
  }

  mqttSockets() {
    return this.state.getWebSockets("mqtt").filter((ws) => ws.readyState === 1);
  }

  clientFor(ws) {
    this.ensureMem();
    let client = this.clients.get(ws);
    if (!client) {
      const saved = ws.deserializeAttachment();
      if (saved?.kind !== "mqtt") throw new Error("mqtt socket without attachment");
      client = new MqttClient(ws, saved, this.state.storage.kv);
      this.clients.set(ws, client);
    }
    return client;
  }

  saveClient(client) {
    const kv = this.state.storage.kv;
    const attachment = { kind: "mqtt", id: client.id, subs: client.subs,
      buf: null, bufKey: null, will: null, willKey: null };
    if (client.buf.length > MQTT_INLINE_BYTES) {
      client.bufKey ||= "mqtt:buffer:" + client.id;
      kv.put(client.bufKey, client.buf);
      attachment.bufKey = client.bufKey;
    } else {
      attachment.buf = client.buf;
      if (client.bufKey) kv.delete(client.bufKey);
      client.bufKey = null;
    }
    if (client.will &&
        new TextEncoder().encode(client.will.topic).length + client.will.payload.length > MQTT_INLINE_BYTES) {
      if (!client.willKey) {
        client.willKey = "mqtt:will:" + client.id;
        kv.put(client.willKey, client.will);
      }
      attachment.willKey = client.willKey;
    } else {
      attachment.will = client.will;
      if (client.willKey) kv.delete(client.willKey);
      client.willKey = null;
    }
    client.ws.serializeAttachment(attachment);
  }

  // Retained presence/receipts must survive hibernation too. Values are stored
  // individually (up to 256 KiB each); the bounded index preserves the former
  // 512-topic eviction order. SQLite-backed DO KV is synchronous and atomic.
  retainedTopics() {
    return this.state.storage.kv.get(MQTT_RETAINED_INDEX) || [];
  }

  async fetch(request) {
    this.ensureMem();
    const url = new URL(request.url);
    if (url.pathname.startsWith("/mirror/")) {
      return this.mirrorJoin(request, url);
    }
    if (url.pathname === "/mqtt/health") {
      const clients = this.mqttSockets().length;
      return json({
        ok: true,
        broker: "apu-mqtt-bridge",
        bridge_version: MQTT_BRIDGE_VERSION,
        hibernation: true,
        clients,
        max_clients: MQTT_MAX_CLIENTS,
        retained: this.retainedTopics().length,
        subscribed: clients,
        stats: this.stats,
        stats_note: "счётчики сбрасываются при спячке объекта; clients и retained точные",
      });
    }
    if (this.mqttSockets().length >= MQTT_MAX_CLIENTS) {
      this.noteUpgradeFailure("broker busy");
      return json({ error: "broker busy", max_clients: MQTT_MAX_CLIENTS }, 503);
    }
    // Рукопожатие — единственное место, где отказ виден телефону как HTTP-код.
    // Раньше исключение отсюда уходило наружу и превращалось в 500 без
    // причины: в отчётах с четырёх телефонов (2026-11-21) стояло
    // «вторичный: Websocket: HTTP error: 500 Internal Server Error» и никто
    // не мог сказать, что именно сломалось. Теперь причина называется в
    // ответе и считается в /mqtt/health (`upgrade_failures`, `last_upgrade_error`),
    // а код остаётся 5xx — телефон по нему понимает «мост болен» и уходит в
    // длинную паузу, не долбя его каждые 30 секунд.
    let pair;
    try {
      pair = new WebSocketPair();
    } catch (error) {
      this.noteUpgradeFailure(error, "WebSocketPair");
      return json({ error: "websocket upgrade unavailable", detail: short(error) }, 503);
    }
    const server = pair[1];
    try {
      // НЕ server.accept(): обычный WS закрепляет DO в памяти на все сутки.
      this.state.acceptWebSocket(server, ["mqtt"]);
    } catch (error) {
      this.noteUpgradeFailure(error, "acceptWebSocket");
      try { server.close(1011, "broker unavailable"); } catch (_) {}
      return json({ error: "broker unavailable", detail: short(error) }, 503);
    }
    const client = new MqttClient(server);
    this.clients.set(server, client);
    try {
      this.saveClient(client);
    } catch (error) {
      // Состояние сессии обязательно: без него первый же кадр потеряется
      // молча. Честнее отказать на рукопожатии, чем принять и замолчать.
      this.noteUpgradeFailure(error, "saveClient");
      try { server.close(1011, "broker state unavailable"); } catch (_) {}
      return json({ error: "broker state unavailable", detail: short(error) }, 503);
    }
    this.stats.connects += 1;
    // rumqttc требует эхо субпротокола mqtt. Cloudflare отвечает 500, если
    // выставить заголовок, а клиент его не просил.
    const requested = (request.headers.get("Sec-WebSocket-Protocol") || "")
      .split(",")
      .map((s) => s.trim().toLowerCase());
    const headers = {};
    if (requested.includes("mqtt")) headers["Sec-WebSocket-Protocol"] = "mqtt";
    return new Response(null, { status: 101, webSocket: pair[0], headers });
  }

  // CF вызывает эти методы после пробуждения даже для старых открытых WS.
  webSocketMessage(ws, data) {
    const saved = ws.deserializeAttachment();
    if (saved?.kind === "mirror") {
      this.mirrorMessage(ws, data);
      return;
    }
    try {
      const client = this.clientFor(ws);
      this.onMessage(client, data);
      if (!client.closed) this.saveClient(client);
    } catch (error) {
      console.error("MQTT bridge: cannot restore/save session", error);
      try { ws.close(1011, "mqtt session state unavailable"); } catch (_) {}
    }
  }

  webSocketClose(ws, code, reason) {
    if (ws.deserializeAttachment()?.kind === "mqtt") {
      try { this.drop(this.clientFor(ws)); }
      catch (error) { console.error("MQTT bridge: close failed", error); }
    }
    // Старый compatibility_date не отвечает на WebSocket Close автоматически.
    try { ws.close(code, reason); } catch (_) {}
  }

  webSocketError(ws, error) {
    if (ws.deserializeAttachment()?.kind === "mqtt") {
      try { this.drop(this.clientFor(ws)); }
      catch (e) { console.error("MQTT bridge: socket error", e, error); }
    }
    try { ws.close(1011, "socket error"); } catch (_) {}
  }

  /// Один кадр от клиента. Раньше ошибка разбора молча снимала клиента, а
  /// WebSocket оставался открытым и тихим: телефон ждал ConnAck 5 с, писал
  /// "Network timeout" и уходил на публичные брокеры, а причина нигде не была
  /// видна. Теперь ошибка всегда идёт через failFrame (счётчики + лог + закрытие).
  onMessage(client, data) {
    this.ensureMem();
    let chunk;
    try {
      chunk = typeof data === "string" ? new TextEncoder().encode(data) : new Uint8Array(data);
    } catch (error) {
      this.failFrame(client, error);
      return;
    }
    try {
      this.feed(client, chunk);
    } catch (error) {
      this.failFrame(client, error);
    }
  }

  /// Ошибка разбора кадра: громко (лог + счётчики) и с закрытием WebSocket -
  /// клиент должен увидеть отказ сразу, а не ждать таймаута в тишине.
  failFrame(client, error) {
    this.ensureMem();
    const message = String((error && error.message) || error).slice(0, 160);
    this.stats.parse_errors += 1;
    this.stats.last_error = "frame parse error: " + message;
    console.error("MQTT bridge: frame parse error (clients=" + this.mqttSockets().length + "): " + message);
    this.drop(client); // clear LastWill attachment before the Close event
    try { client.ws.close(1002, "mqtt frame parse error"); } catch (_) {}
  }

  drop(client, graceful = false) {
    this.ensureMem();
    if (client.closed) return;
    client.closed = true;
    const will = graceful ? null : client.will;
    client.will = null;
    client.buf = new Uint8Array(0);
    // Clear will on the socket BEFORE fanout, so error+close cannot publish it
    // twice, even if the DO sleeps between events.
    try { this.saveClient(client); } catch (error) {
      console.error("MQTT bridge: clear LastWill failed", error);
    }
    const kv = this.state.storage.kv;
    if (client.bufKey) kv.delete(client.bufKey);
    if (client.willKey) kv.delete(client.willKey);
    this.clients.delete(client.ws);
    this.stats.drops += 1;
    if (will) this.publish(client, will.topic, will.payload, will.retain);
  }

  // ---- р226: комната живого зеркала --------------------------------------
  async mirrorJoin(request, url) {
    const dev = (url.searchParams.get("dev") || "").replace(/[^A-Za-z0-9_-]/g, "").slice(0, 32);
    if (!dev) return json({ error: "dev required" }, 400);
    if (this.state.getWebSockets("mirror").filter((ws) => ws.readyState === 1).length >= 4) {
      return json({ error: "room full" }, 503);
    }
    const pair = new WebSocketPair();
    const server = pair[1];
    this.state.acceptWebSocket(server, ["mirror"]);
    server.serializeAttachment({ kind: "mirror", dev });
    return new Response(null, { status: 101, webSocket: pair[0] });
  }

  mirrorMessage(from, data) {
    if (typeof data !== "string" || data.length > 512 * 1024) return;
    for (const other of this.state.getWebSockets("mirror")) {
      if (other !== from && other.readyState === 1) {
        try { other.send(data); } catch (_) { /* кадр не критичен */ }
      }
    }
  }

  feed(client, chunk) {
    if (client.buf.length + chunk.length > MQTT_MAX_BUFFER_BYTES) {
      throw new Error("mqtt packet exceeds bridge buffer limit");
    }
    const buf = new Uint8Array(client.buf.length + chunk.length);
    buf.set(client.buf); buf.set(chunk, client.buf.length);
    let pos = 0;
    while (pos + 2 <= buf.length) {
      // Length пакета MQTT - varint: 1 байт до 127, дальше 2..4 байта.
      // Раньше тело и позиция считались как "1 + len", то есть байт самой длины
      // в счёт не входил: тело теряло последний байт ВСЕГДА (на точном CONNECT
      // ядра это RangeError при разборе LastWill - мост молча снимал клиента и
      // не отвечал ConnAck), а с 128 байт начинался ещё и сдвиг всего потока.
      let len = 0, mult = 1, i = pos + 1, byte = 0, lengthBytes = 0;
      do {
        if (i >= buf.length) { client.buf = buf.slice(pos); return; }
        byte = buf[i++]; lengthBytes += 1; len += (byte & 127) * mult; mult *= 128;
        if (lengthBytes > 4) {
          // Длины из 5+ байт в MQTT не бывает: поток не наш - закрываем громко.
          this.failFrame(client, new Error("mqtt length prefix longer than 4 bytes"));
          return;
        }
      } while (byte & 128);
      const end = i + len;
      if (end > buf.length) { client.buf = buf.slice(pos); return; }
      this.handle(client, buf[pos], buf.slice(i, end));
      pos = end;
    }
    client.buf = buf.slice(pos);
  }

  handle(client, first, body) {
    const type = first >> 4;
    const view = new DataView(body.buffer, body.byteOffset, body.byteLength);
    if (type === 1) { // CONNECT
      let p = 0;
      const pnamelen = view.getUint16(p); p += 2 + pnamelen; // "MQTT"
      const level = body[p]; p += 1;
      if (level !== 3 && level !== 4) {
        // MQTT 5.0 мост не разбирает (у v5 другой формат CONNACK и свойства
        // в PUBLISH). Отвечаем ПРАВИЛЬНЫМ для v5 отказом 0x84 и закрываем:
        // так клиент сразу видит причину, а не висит без ответа.
        try {
          client.send(new Uint8Array([0x20, 0x03, 0x00, 0x84, 0x00]));
        } catch (_) {}
        this.stats.v5_refused += 1;
        this.stats.last_error = "MQTT 5.0 CONNECT refused (bridge speaks 3.1.1)";
        this.drop(client, true);
        try { client.ws.close(1000, "mqtt v5 unsupported"); } catch (_) {}
        return;
      }
      const flags = body[p]; p += 1;
      p += 2; // keepalive
      const idlen = view.getUint16(p); p += 2 + idlen; // clientId
      if (flags & 4) { // will
        const wtopicLen = view.getUint16(p); const wtopic = new TextDecoder().decode(body.slice(p + 2, p + 2 + wtopicLen)); p += 2 + wtopicLen;
        const wpayLen = view.getUint16(p); const wpay = body.slice(p + 2, p + 2 + wpayLen); p += 2 + wpayLen;
        client.will = { topic: wtopic, payload: wpay, retain: (flags & 32) !== 0 };
      }
      client.send(new Uint8Array([0x20, 0x02, 0x00, 0x00])); // CONNACK ok
      this.stats.connacks += 1;
    } else if (type === 3) { // PUBLISH
      const qos = (first >> 1) & 3;
      const retain = (first & 1) !== 0;
      const tlen = view.getUint16(0);
      const topic = new TextDecoder().decode(body.slice(2, 2 + tlen));
      let p = 2 + tlen;
      if (qos > 0) {
        const pid = [body[p], body[p + 1]];
        p += 2;
        if (qos === 1) client.send(new Uint8Array([0x40, 0x02, pid[0], pid[1]]));
      }
      const payload = body.slice(p);
      if (payload.length > MQTT_MAX_PUBLISH_BYTES) return;
      this.stats.publishes_in += 1;
      this.publish(client, topic, payload, retain);
    } else if (type === 8) { // SUBSCRIBE
      const pid = [body[0], body[1]];
      let p = 2;
      const granted = [];
      while (p < body.length) {
        const flen = view.getUint16(p); p += 2;
        const filter = new TextDecoder().decode(body.slice(p, p + flen)); p += flen;
        p += 1; // requested qos
        if (client.subs.length >= MQTT_MAX_SUBS ||
            new TextEncoder().encode(filter).length > MQTT_MAX_FILTER_BYTES) {
          granted.push(0x80); // SUBACK: фильтр не принят (лимит attachment)
          continue;
        }
        client.subs.push(filter);
        granted.push(0);
        // Retained хранится в SQLite KV и переживает любую спячку DO.
        const kv = this.state.storage.kv;
        for (const topic of this.retainedTopics()) {
          if (topicMatch(filter, topic)) {
            const payload = kv.get(MQTT_RETAINED_PREFIX + topic);
            if (payload) client.send(buildPublish(topic, payload, true));
          }
        }
      }
      const out = [0x90, ...encLen(2 + granted.length), pid[0], pid[1], ...granted];
      client.send(new Uint8Array(out));
      this.stats.subscribes += 1;
    } else if (type === 12) { // PINGREQ
      client.send(new Uint8Array([0xd0, 0x00]));
    } else if (type === 14) { // DISCONNECT
      this.drop(client, true);
      try { client.ws.close(1000, "bye"); } catch (_) {}
    }
  }

  publish(from, topic, payload, retain) {
    if (retain) {
      const kv = this.state.storage.kv;
      const index = this.retainedTopics();
      const at = index.indexOf(topic);
      if (payload.length === 0) {
        if (at !== -1) {
          index.splice(at, 1);
          kv.delete(MQTT_RETAINED_PREFIX + topic);
          kv.put(MQTT_RETAINED_INDEX, index);
        }
      } else if (new TextEncoder().encode(topic).length <= MQTT_MAX_RETAINED_TOPIC_BYTES) {
        kv.put(MQTT_RETAINED_PREFIX + topic, payload);
        if (at === -1) {
          index.push(topic);
          if (index.length > 512) kv.delete(MQTT_RETAINED_PREFIX + index.shift());
          kv.put(MQTT_RETAINED_INDEX, index);
        }
      } else {
        // Без предела на длину темы индекс перестал бы помещаться в SQLite KV.
        this.stats.last_error = "retained topic too long";
        console.warn("MQTT bridge: retained topic exceeds limit");
      }
    }
    for (const ws of this.mqttSockets()) {
      if (from && ws === from.ws) continue; // себе эхо не шлем
      const subs = ws.deserializeAttachment()?.subs || [];
      for (const filter of subs) {
        if (topicMatch(filter, topic)) {
          try { ws.send(buildPublish(topic, payload, false));
            this.stats.publishes_out += 1;
          } catch (_) { /* получатель успел закрыться */ }
          break;
        }
      }
    }
  }
}

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
  // charset обязателен: в ответах есть русский текст, и без пометки клиент
  // показывает его нечитаемым (владелец, 2026-10-30: ответ health).
  "Content-Type": "application/json; charset=utf-8",
};

/** Полка — ровно 64 шестнадцатеричных знака (отпечаток никнейма). */
const SHELF_PATTERN = /^[0-9a-f]{64}$/;
/** Сундук с запасом: реальный занимает около килобайта. */
const MAX_VAULT_CHARS = 8192;

/** Код короткой ссылки: приложение шлёт 10 знаков, допускаем с запасом. */
const SHORT_CODE_PATTERN = /^[A-Za-z0-9]{6,32}$/;
/** Длинная ссылка, которую прячем за кодом: длиннее не бывает. */
const MAX_SHORT_TARGET_CHARS = 1024;
/** Слаг приглашения - как в приложении (GroupInviteLinks.isValidSlug). */
const SLUG_PATTERN = /^[A-Za-z0-9]{8,32}$/;
/** Идентификаторы группы, владельца, записи: UUID или pk_<hex>. */
const ID_PATTERN = /^[A-Za-z0-9_-]{1,96}$/;
/** Ссылка на контакт: apu://a/<узел base64url>[/<никнейм>] (util/ApuLink.kt). */
const CONTACT_LINK_PATTERN = /^apu:\/\/a\/[A-Za-z0-9_-]{16,64}(\/[A-Za-z0-9_]{1,32})?$/;
const GROUP_LINK_PREFIX = "p2pmessenger://group?";
/** Задача 78: «открыть место в APU» из расшаренного сообщения. */
const OPEN_LINK_PREFIX = "p2pmessenger://open?";

// ---- приборка расхода (раунд 214) ------------------------------------------

/** Счётчики вызовов: в памяти изолята (приблизительно; переживают запросы, не переживают перезапуск). */
const STATS = { since: new Date().toISOString(), total: 0, routes: {} };

function noteRoute(name) {
  try {
    STATS.total++;
    STATS.routes[name] = (STATS.routes[name] || 0) + 1;
  } catch (_) {}
}

/** Схлопнуть персональные пути, чтобы в статистике не было тысячи ключей. */
function routeName(path) {
  if (path.startsWith("/s/")) return "/s/<код>";
  if (path.startsWith("/short/")) return "/short/<код>";
  if (path.startsWith("/vault/")) return "/vault/*";
  if (path.startsWith("/addrbook/")) return "/addrbook/*";
  return path === "" ? "/" : path;
}

/** Статистика расхода: кто и сколько ест (для владельца). */
function handleStats() {
  return json({
    ok: true,
    since: STATS.since,
    total: STATS.total,
    routes: STATS.routes,
    note: "счётчики в памяти изолята - приблизительные, обнуляются при перезапуске воркера",
  });
}

// Edge-кэш посадочных страниц: закэшированный ответ НЕ считается вызовом
// воркера. Кэшируем только 200; 404 («ссылки нет») не кэшируем - приглашение
// могло появиться только что.
const LANDINGS = caches.default;

async function cachedLanding(request, ctx, build) {
  const hit = await LANDINGS.match(request);
  if (hit) {
    noteRoute("кэш edge: из кэша");
    return hit;
  }
  const res = await build();
  if (res && res.status === 200) {
    const headers = new Headers(res.headers);
    headers.set("Cache-Control", "public, max-age=0, s-maxage=300");
    const put = new Response(res.body, { status: 200, headers });
    const serve = put.clone();
    ctx.waitUntil(LANDINGS.put(request, put));
    noteRoute("кэш edge: положено");
    return serve;
  }
  return res;
}

export default {
  async fetch(request, env, ctx) {
    // Предполётный запрос отвечаем первым: он приходит методом OPTIONS на
    // любой путь, включая /vault/*, и до разбора маршрутов доходить не должен.
    if (request.method === "OPTIONS") {
      return new Response(null, { headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    const path = url.pathname;

    // MQTT-мост: важен только заголовок Upgrade (rumqttc сам выбирает путь).
    // Обычные запросы (приглашения, ссылки, обновление) не задеваем.
    // Здоровье MQTT-моста: обычный HTTPS-запрос (не WebSocket). Нужен, чтобы
    // телефон мог ДО подключения проверить, что мост жив и развёрнут (без
    // ожидания 20 с на ConnAck), а владелец - открыть в браузере на телефоне.
    if (path === "/mqtt/health") {
      try {
        if (!env.MQTT_BRIDGE) return json({ ok: false, error: "MQTT_BRIDGE binding is not configured" }, 501);
        const healthStub = env.MQTT_BRIDGE.idFromName("mqtt-bridge");
        return await env.MQTT_BRIDGE.get(healthStub).fetch(request);
      } catch (e) {
        return json({ ok: false, error: "mqtt health failed", detail: String(e).slice(0, 200) }, 502);
      }
    }

    if ((request.headers.get("Upgrade") || "").toLowerCase() === "websocket") {
      try {
      if (!env.MQTT_BRIDGE) {
        return json({ error: "MQTT_BRIDGE binding is not configured" }, 501);
      }
      // р226: /mirror/<полка> - комнаты живого зеркала устройств одной
      // личности. Отдельные инстансы того же DO (имя "mirror:<полка>"),
      // MQTT-брокер ("mqtt-bridge") не задет. Полка - секретный путь,
      // содержимое кадров вдобавок запечатано на устройстве.
      if (path.startsWith("/mirror/")) {
        const shelf = path.slice(8).toLowerCase().replace(/[^a-f0-9]/g, "");
        if (shelf.length < 16 || shelf.length > 32) return json({ error: "bad shelf" }, 400);
        const mirrorStub = env.MQTT_BRIDGE.idFromName("mirror:" + shelf);
        return env.MQTT_BRIDGE.get(mirrorStub).fetch(request);
      }
      const stub = env.MQTT_BRIDGE.idFromName("mqtt-bridge");
      return env.MQTT_BRIDGE.get(stub).fetch(request);
      } catch (e) {
        return json({ error: "mqtt upgrade failed", detail: String(e).slice(0, 160) }, 502);
      }
    }

    noteRoute(routeName(path) + (request.method === "GET" ? "" : " POST"));

    try {
      if (path === "/i" && request.method === "GET") {
        return cachedLanding(request, ctx, () => handleInviteLanding(url));
      } else if (path.startsWith("/s/") && request.method === "GET") {
        return cachedLanding(request, ctx, () => handleShortLanding(path.slice(3), env));
      } else if (path === "/short" && request.method === "POST") {
        return await handleShortCreate(request, env);
      } else if (path.startsWith("/short/") && request.method === "GET") {
        return await handleShortResolve(path.slice(7), env);
      } else if (path === "/.well-known/assetlinks.json" && request.method === "GET") {
        return handleAssetLinks();
      } else if (path === "/vault/put" && request.method === "POST") {
        return await handleVaultPut(request, env);
      } else if (path === "/gif/search" && request.method === "GET") {
        return await handleGifSearch(url, env);
      } else if (path === "/addrbook/put" && request.method === "POST") {
        return await handleAddrBookPut(request, env);
      } else if (path === "/addrbook/get" && request.method === "GET") {
        return await handleAddrBookGet(url, env);
      } else if (path === "/vault/get" && request.method === "GET") {
        return await handleVaultGet(url, env);
      } else if (path === "/register" && request.method === "POST") {
        return await handleRegister(request, env);
      } else if (path === "/lookup" && request.method === "GET") {
        return await handleLookup(url, env);
      } else if (path === "/version" && request.method === "GET") {
        return await handleVersion(env);
      } else if (path === "/update/latest" && request.method === "GET") {
        return await handleUpdateLatest(request, env);
      } else if (path === "/update/apk" && request.method === "GET") {
        return await handleUpdateApk();
      } else if (path === "/support" && request.method === "GET") {
        return await handleSupport(env);
      } else if (path.startsWith("/psync/") && request.method === "PUT") {
        return await handlePsyncPut(path.slice(7), request, env);
      } else if (path.startsWith("/psync/") && request.method === "GET") {
        return await handlePsyncGet(path.slice(7), url, request, env);
      } else if (path === "/health") {
        return json({ status: "ok" });
      } else if (path === "/stats" && request.method === "GET") {
        return handleStats();
      } else {
        noteRoute("404 " + routeName(path));
        return json({ error: "not found", path }, 404);
      }
    } catch (e) {
      return json({ error: e.message }, 500);
    }
  },
};

// ---- раунд 219: способы поддержки разработчика ------------------------------
// Личные реквизиты НЕ в коде и НЕ в репозитории: владелец сам кладёт их в KV
// (ключ SUPPORT_WAYS, JSON {"ways":[{"title","details","copy"}]}) через
// dashboard/wrangler, когда решит их опубликовать. Ключа нет - черновой
// ответ: приложение показывает «список ещё настраивается».
async function handleSupport(env) {
  try {
    if (env.APU_VAULT) {
      const raw = await env.APU_VAULT.get("support_ways");
      if (raw) {
        const parsed = JSON.parse(raw);
        if (parsed && Array.isArray(parsed.ways)) {
          return json({ ok: true, ways: parsed.ways });
        }
      }
    }
  } catch (e) {
    // битый JSON в KV - не 500: это публичный маршрут, отдаём черновик
  }
  return json({ ok: true, draft: true, ways: [] });
}

// ---- раунд 225: одноразовая релейная передача копии профиля -----------------
// «Профили находят себя сами»: полка адресуется отпечатком НИКА (оба
// устройства знают ник), код забора выводится из ПАРОЛЯ копии на телефоне -
// в релей вводится только шифробайты. Копия стерётся сразу после забора
// (fetch-once) и в любом случае через сутки (KV TTL) - не хранилище, а
// передача. Тело - base64 шифрованного .apubak, идёт насквозь сырым текстом.
const MAX_PSYNC_B64 = 24_000_000;

function psyncKey(slot) {
  const clean = String(slot || "").toLowerCase().replace(/[^a-f0-9]/g, "");
  return clean.length >= 16 && clean.length <= 64 ? "ps2:" + clean : null;
}

// Раунд 257: копия хранится ОДНИМ ключом (конверт JSON) вместо четырёх -
// каждая выкладка и каждый забор = одна запись KV, а не четыре. Дневной
// лимит записей бесплатного плана KV теперь почти невозможно исчерпать.
// Старые клиенты не меняются: их протокол (тело + заголовки) тот же, а
// чтение ниже понимает и старый четырёхключевой макет.
async function handlePsyncPut(slot, request, env) {
  const key = psyncKey(slot);
  if (!key) return json({ error: "bad slot" }, 400);
  if (!env.APU_VAULT) return json({ error: "KV binding is not configured" }, 501);
  const blob = await request.text();
  if (!blob || blob.length < 64) return json({ error: "empty blob" }, 400);
  if (blob.length > MAX_PSYNC_B64) return json({ error: "too large" }, 413);
  const check = (request.headers.get("X-Apu-Check") || "").toLowerCase().replace(/[^a-f0-9]/g, "");
  if (check.length !== 64) return json({ error: "bad check" }, 400);
  const dev = (request.headers.get("X-Apu-Device") || "").replace(/[^A-Za-z0-9_-]/g, "").slice(0, 64);
  const envelope = JSON.stringify({
    v: 2,
    blob: blob,
    check: check,
    dev: dev,
    time: Date.now(),
    size: blob.length,
  });
  await env.APU_VAULT.put(key, envelope, { expirationTtl: 86400 });
  // Страховка от старого макета: прежние 4 ключа больше не пишем, а старые
  // хвосты того же слота стираем (одна запись вместо четырёх новых).
  await env.APU_VAULT.delete(key + ":c").catch(() => {});
  return json({ success: true, size: blob.length });
}

// Читает конверт v2 либо старый четырёхключевой макет. Возвращает
// { blob, check, dev, time, size } или null, если полка пуста.
async function psyncRead(key, env) {
  const raw = await env.APU_VAULT.get(key);
  if (raw) {
    const trimmed = raw.trimStart();
    if (trimmed.startsWith("{")) {
      try {
        const e = JSON.parse(raw);
        if (e && e.blob && e.check) {
          return { blob: e.blob, check: e.check, dev: e.dev || "", time: e.time || 0, size: e.size || e.blob.length };
        }
      } catch (e) { /* ниже - старый макет */ }
    } else {
      // Старый макет: в основном ключе лежал сам blob.
      const check = (await env.APU_VAULT.get(key + ":c")) || "";
      const dev = (await env.APU_VAULT.get(key + ":d")) || "";
      let time = 0;
      let size = raw.length;
      try {
        const m = JSON.parse((await env.APU_VAULT.get(key + ":m")) || "{}");
        time = m.time || 0;
        size = m.size || raw.length;
      } catch (e) { /* метка не обязательна */ }
      return { blob: raw, check: check, dev: dev, time: time, size: size };
    }
  }
  // Совсем старый макет без основного blob-ключа невозможен (blob писался
  // всегда), но на всякий случай пробуем метку.
  const meta = await env.APU_VAULT.get(key + ":m");
  if (!meta) return null;
  const blob = await env.APU_VAULT.get(key);
  if (!blob) return null;
  const check = (await env.APU_VAULT.get(key + ":c")) || "";
  const dev = (await env.APU_VAULT.get(key + ":d")) || "";
  let time = 0;
  let size = blob.length;
  try {
    const m = JSON.parse(meta);
    time = m.time || 0;
    size = m.size || blob.length;
  } catch (e) { /* метка битая - не важна */ }
  return { blob: blob, check: check, dev: dev, time: time, size: size };
}

async function psyncDelete(key, env) {
  await env.APU_VAULT.delete(key);
  await env.APU_VAULT.delete(key + ":c").catch(() => {});
  await env.APU_VAULT.delete(key + ":d").catch(() => {});
  await env.APU_VAULT.delete(key + ":m").catch(() => {});
}

async function handlePsyncGet(slot, url, request, env) {
  const key = psyncKey(slot);
  if (!key) return json({ error: "bad slot" }, 400);
  if (!env.APU_VAULT) return json({ error: "KV binding is not configured" }, 501);
  const entry = await psyncRead(key, env);
  if (url.searchParams.get("meta") === "1") {
    if (!entry) return json({ error: "not found" }, 404);
    return new Response(
      JSON.stringify({ exists: true, time: entry.time, size: entry.size, dev: entry.dev }),
      { headers: { "Content-Type": "application/json; charset=utf-8" } },
    );
  }
  const code = (request.headers.get("X-Apu-Code") || "").trim();
  if (!code) return json({ error: "code required" }, 401);
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(code));
  const check = [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
  if (!entry || !entry.check || entry.check !== check) return json({ error: "wrong code" }, 403);
  // Одноразовость: стереть сразу после забора.
  await psyncDelete(key, env);
  return new Response(entry.blob, {
    headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store" },
  });
}

// ---- хранилище личности -----------------------------------------------------

// ── Каталог GIF (v11.74.14): поиск через Tenor, ключ СПРЯТАН на сервере ──
// Телефон спрашивает наш /gif/search, сервер ходит к Tenor со своим ключом
// (binding TENOR_KEY; не задан - честно отвечаем «не настроен»). Выбранная
// гифка скачивается телефоном с CDN Tenor и дальше едёт через НАШ файловый
// рой, зашифрованная: каталог - единственная внешняя точка.
async function handleGifSearch(url, env) {
  try {
    // Каталог умеет двух поставщиков: GIPHY_KEY (проще получить) и
    // TENOR_KEY (если уж заведён). Нет ни одного - честно говорим.
    const giphyKey = (env && env.GIPHY_KEY) || "";
    const tenorKey = (env && env.TENOR_KEY) || "";
    if (!giphyKey && !tenorKey) {
      return json({ error: "Каталог GIF не настроен на сервере (нет ключа Giphy/Tenor)" }, 503);
    }
    if (giphyKey) return await gifSearchGiphy(url, giphyKey);
    return await gifSearchTenor(url, tenorKey);
  } catch (e) {
    return json({ error: "gif: " + (e && e.message ? e.message : String(e)) }, 502);
  }
}

// Giphy v1: search?api_key&q&limit&offset; «ещё» = offset (число).
async function gifSearchGiphy(url, key) {
  try {
    const q = (url.searchParams.get("q") || "").trim().slice(0, 64);
    const pos = parseInt((url.searchParams.get("pos") || "0"), 10) || 0;
    const params = new URLSearchParams({
      api_key: key,
      limit: "24",
      offset: String(pos),
      rating: "pg-13",
    });
    let endpoint = "trending";
    if (q) {
      endpoint = "search";
      params.set("q", q);
    }
    const resp = await fetch(
      "https://api.giphy.com/v1/gifs/" + endpoint + "?" + params.toString()
    );
    if (!resp.ok) {
      return json({ error: "Каталог GIF ответил ошибкой (" + resp.status + ")" }, 502);
    }
    const data = await resp.json();
    const results = (data.data || [])
      .map((r) => {
        const im = r.images || {};
        const preview = (im.preview_gif && im.preview_gif.url) ||
          (im.fixed_width_small && im.fixed_width_small.url) || "";
        const gif = (im.downsized_medium && im.downsized_medium.url) ||
          (im.downsized && im.downsized.url) ||
          (im.original && im.original.url) || "";
        return { id: String(r.id || ""), preview: preview, gif: gif };
      })
      .filter((x) => x.id && x.preview && x.gif);
    const next = ((data.pagination && data.pagination.offset) || 0) + results.length;
    return json({ results: results, next: String(next) }, 200);
  } catch (e) {
    return json({ error: "gif: " + (e && e.message ? e.message : String(e)) }, 502);
  }
}

// Tenor v2: featured/search + pos-курсор.
async function gifSearchTenor(url, key) {
  try {
    const q = (url.searchParams.get("q") || "").trim().slice(0, 64);
    const pos = (url.searchParams.get("pos") || "").slice(0, 64);
    const params = new URLSearchParams({
      key: key,
      limit: "24",
      client_key: "apu_app",
      media_filter: "tinygif,gif",
    });
    let endpoint = "featured";
    if (q) {
      endpoint = "search";
      params.set("q", q);
    } else {
      params.set("random", "false");
    }
    if (pos) params.set("pos", pos);
    const resp = await fetch(
      "https://tenor.googleapis.com/v2/" + endpoint + "?" + params.toString()
    );
    if (!resp.ok) {
      return json({ error: "Каталог GIF ответил ошибкой (" + resp.status + ")" }, 502);
    }
    const data = await resp.json();
    const results = (data.results || [])
      .map((r) => {
        const f = r.media_formats || {};
        return {
          id: String(r.id || ""),
          preview: String(f.tinygif && f.tinygif.url ? f.tinygif.url : ""),
          gif: String(
            f.gif && f.gif.url ? f.gif.url : (f.tinygif && f.tinygif.url) || ""
          ),
        };
      })
      .filter((x) => x.id && x.preview && x.gif);
    return json({ results: results, next: String(data.next || "") }, 200);
  } catch (e) {
    return json({ error: "gif: " + (e && e.message ? e.message : String(e)) }, 502);
  }
}

// ── Резервные копии азбуки адресов (v11.74.8) ────────────────────────────
// Телефон сам (раз в сутки и по кнопке) кладёт ЗАШИФРОВАННУЮ азбуку:
// ключ шифрования выведен из приватного ключа узла, сервер видит только
// непрозрачные байты. Полка = "addrbook|<node_id>".
const MAX_ADDRBOOK_CHARS = 200000;

async function handleAddrBookPut(request, env) {
  try {
    const body = await request.json();
    const shelf = String(body.shelf || "");
    const book = String(body.book || "");
    if (!shelf.startsWith("addrbook|") || shelf.length > 160) {
      return json({ error: "bad shelf" }, 400);
    }
    if (!book || book.length > MAX_ADDRBOOK_CHARS) {
      return json({ error: "bad book" }, 400);
    }
    await env.APU_VAULT.put(shelf, book);
    return json({ success: true }, 200);
  } catch (e) {
    return json({ error: "addrbook put: " + (e && e.message ? e.message : String(e)) }, 502);
  }
}

async function handleAddrBookGet(url, env) {
  try {
    const shelf = url.searchParams.get("shelf") || "";
    if (!shelf.startsWith("addrbook|") || shelf.length > 160) {
      return json({ error: "bad shelf" }, 400);
    }
    const book = await env.APU_VAULT.get(shelf);
    if (!book) return json({ error: "not found" }, 404);
    return json({ book }, 200);
  } catch (e) {
    return json({ error: "addrbook get: " + (e && e.message ? e.message : String(e)) }, 502);
  }
}

async function handleVaultPut(request, env) {
  let body;
  try {
    body = await request.json();
  } catch (_) {
    return json({ error: "bad json" }, 400);
  }

  const shelf = String(body.shelf || "");
  const vault = String(body.vault || "");

  if (!SHELF_PATTERN.test(shelf)) {
    return json({ error: "bad shelf" }, 400);
  }
  if (!vault || vault.length > MAX_VAULT_CHARS) {
    return json({ error: "bad vault" }, 400);
  }

  // Перезапись — штатный случай: человек сменил пароль, и на полку ложится
  // тот же ключ под новым замком. Срок жизни НЕ ставим: личность не должна
  // протухать, пока человек ею не пользуется.
  await env.APU_VAULT.put(shelf, vault);
  return json({ success: true });
}

async function handleVaultGet(url, env) {
  const shelf = url.searchParams.get("shelf") || "";
  if (!SHELF_PATTERN.test(shelf)) {
    return json({ error: "bad shelf" }, 400);
  }

  const vault = await env.APU_VAULT.get(shelf);
  if (!vault) {
    // Пустая полка и неверный пароль для звонящего выглядят одинаково: так
    // перебором нельзя узнать, какие никнеймы заняты.
    return json({ error: "not found" }, 404);
  }
  return json({ vault });
}

// ---- страница приглашения ---------------------------------------------------

/**
 * Открывает ДЛИННУЮ ссылку на канал или пост (старый вид, /i?slug=...).
 *
 * Если APU установлен, Android перехватит этот адрес и до сюда дело не дойдёт -
 * откроется приложение сразу на нужной записи. Сюда попадают те, у кого APU
 * ещё нет: показываем кнопку установки, а под ней ту же ссылку, чтобы после
 * установки открыть её повторно и попасть в канал.
 */
function handleInviteLanding(url) {
  const slug = url.searchParams.get("slug") || "";
  if (!/^[A-Za-z0-9_-]{8,32}$/.test(slug)) {
    return plainText("Ссылка неполная", 400);
  }
  // Ссылка сохраняется целиком: в ней параметры канала и поста. Параметры
  // приходят снаружи, поэтому в страницу они попадают только экранированными.
  return landingPage(GROUP_LINK_PREFIX + url.searchParams.toString());
}

/**
 * Открывает КОРОТКУЮ ссылку /s/<код>: достаёт спрятанную за кодом ссылку и
 * показывает ту же страницу, что и для длинной. Сам адрес страницы ничего не
 * выдаёт - идентификаторы есть только внутри страницы, в кнопке «Открыть».
 */
async function handleShortLanding(code, env) {
  if (!SHORT_CODE_PATTERN.test(code)) {
    return plainText("Ссылка неполная", 400);
  }
  const target = await env.REGISTRY.get("short:" + code);
  if (!target) {
    return plainText("Такой ссылки нет. Попросите отправителя прислать её заново.", 404);
  }
  return landingPage(target);
}

/** Слова на странице зависят от того, куда ведёт ссылка. */
function describeTarget(deepLink) {
  if (deepLink.startsWith(GROUP_LINK_PREFIX)) {
    const params = new URLSearchParams(deepLink.slice(GROUP_LINK_PREFIX.length));
    if (params.get("p")) {
      return { title: "Запись в APU", hint: "Чтобы открыть её, нужен мессенджер APU." };
    }
    if (params.get("c") === "1") {
      return { title: "Канал в APU", hint: "Чтобы подписаться, нужен мессенджер APU." };
    }
    return { title: "Группа в APU", hint: "Чтобы войти, нужен мессенджер APU." };
  }
  if (deepLink.startsWith(OPEN_LINK_PREFIX)) {
    const kind = new URLSearchParams(deepLink.slice(OPEN_LINK_PREFIX.length)).get("k");
    const titles = { chat: "Чат в APU", group: "Группа в APU", channel: "Канал в APU" };
    return { title: titles[kind] || "Открыть в APU", hint: "Чтобы открыть это место, нужен мессенджер APU." };
  }
  return { title: "Контакт в APU", hint: "Чтобы добавить контакт, нужен мессенджер APU." };
}

/**
 * Страница «открыть в APU или установить». Длинная ссылка едет только в
 * кнопке и в скрипте перехода - на виду её больше нет, чтобы открывший
 * страницу в браузере не видел идентификаторов канала и владельца.
 */
function landingPage(deepLink) {
  const words = describeTarget(deepLink);
  const safeLink = escapeHtml(deepLink);
  const page = `<!doctype html>
<html lang="ru"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex">
<title>Открыть в APU</title>
<style>
 body{font-family:system-ui,sans-serif;margin:0;padding:32px 20px;
      background:#eef3ea;color:#1E2430;text-align:center}
 h1{font-size:22px;margin:0 0 8px}
 p{color:#5A6472;line-height:1.5}
 a.btn{display:block;margin:18px auto;max-width:320px;padding:14px 20px;
       border-radius:14px;background:#8a6d1f;color:#fff;text-decoration:none;
       font-weight:600}
</style></head><body>
<h1>${escapeHtml(words.title)}</h1>
<p>${escapeHtml(words.hint)}</p>
<a class="btn" href="${safeLink}">Открыть в APU</a>
<a class="btn" href="https://github.com/vzhem/APUMIR/releases/latest/download/app-release.apk">Установить APU</a>
<p>После установки вернитесь сюда и нажмите «Открыть в APU».</p>
<script>
 // Если приложение уже стоит, уводим сразу - без лишнего нажатия.
 setTimeout(function(){ location.href = ${JSON.stringify(deepLink)}; }, 400);
</script>
</body></html>`;
  return new Response(page, {
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Robots-Tag": "noindex",
    },
  });
}

function plainText(text, status) {
  return new Response(text, {
    status,
    headers: { "Content-Type": "text/plain; charset=utf-8" },
  });
}

// ---- короткие ссылки ----------------------------------------------------------

/** Алфавит кода - как у слагов приглашений в приложении: без 0, O, 1, I, l. */
const SHORT_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
const SHORT_CODE_LENGTH = 10;
/** Параметры ссылки на контакт старого вида p2pmessenger://add?... */
const CONTACT_QUERY_KEYS = new Set(["node_id", "name", "u", "r", "public_key"]);
const CONTACT_QUERY_VALUE = /^[A-Za-z0-9_.%+~-]{1,700}$/;

/**
 * Проверка длинной ссылки, которую прячем за кодом. Принимаем только то, что
 * строит само приложение: приглашение в группу, канал или к записи и ссылку
 * на контакт. Всё остальное (чужие адреса, http, лишние параметры) - отказ:
 * сервис не должен становиться перенаправлялкой куда попало.
 */
function normalizeShortTarget(raw) {
  const target = String(raw || "").trim();
  if (!target || target.length > MAX_SHORT_TARGET_CHARS) return null;

  if (target.startsWith(GROUP_LINK_PREFIX)) {
    const query = target.slice(GROUP_LINK_PREFIX.length);
    if (!/^[A-Za-z0-9_=&-]+$/.test(query)) return null;
    const seen = new Set();
    for (const [key, value] of new URLSearchParams(query)) {
      if (seen.has(key)) return null;
      seen.add(key);
      if (key === "slug") {
        if (!SLUG_PATTERN.test(value)) return null;
      } else if (key === "g" || key === "o" || key === "p") {
        if (!ID_PATTERN.test(value)) return null;
      } else if (key === "c" || key === "a") {
        if (value !== "1") return null;
      } else {
        return null;
      }
    }
    return seen.has("slug") ? target : null;
  }

  if (CONTACT_LINK_PATTERN.test(target)) return target;

  // Задача 78: «открыть место в APU» — личный чат, тема группы или пост
  // канала из расшаренного наружу сообщения. Только свои ключи, только
  // идентификаторы в формате приложения.
  if (target.startsWith(OPEN_LINK_PREFIX)) {
    const query = target.slice(OPEN_LINK_PREFIX.length);
    if (!/^[A-Za-z0-9_=&%.-]+$/.test(query)) return null;
    const seen = new Set();
    let hasKind = false;
    let hasId = false;
    for (const [key, value] of new URLSearchParams(query)) {
      if (seen.has(key)) return null;
      seen.add(key);
      if (key === "k") {
        if (value !== "chat" && value !== "group" && value !== "channel") return null;
        hasKind = true;
      } else if (key === "id" || key === "t" || key === "m") {
        if (!ID_PATTERN.test(value)) return null;
        if (key === "id") hasId = true;
      } else {
        return null;
      }
    }
    return hasKind && hasId ? target : null;
  }

  if (target.startsWith("p2pmessenger://add?")) {
    const query = target.slice("p2pmessenger://add?".length);
    let hasNode = false;
    for (const pair of query.split("&")) {
      const eq = pair.indexOf("=");
      if (eq <= 0) return null;
      const key = pair.slice(0, eq);
      const value = pair.slice(eq + 1);
      if (!CONTACT_QUERY_KEYS.has(key) || !CONTACT_QUERY_VALUE.test(value)) return null;
      if (key === "node_id") hasNode = true;
    }
    return hasNode ? target : null;
  }

  return null;
}

/** Код - начало SHA-256 самой ссылки в алфавите без похожих знаков. */
async function shortCodeFor(target, length) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(target));
  const bytes = new Uint8Array(digest);
  let code = "";
  for (let i = 0; i < length && i < bytes.length; i++) {
    code += SHORT_ALPHABET[bytes[i] % SHORT_ALPHABET.length];
  }
  return code;
}

/**
 * POST /short  {"target": "<длинная ссылка>"}  ->  {"code": "...", "url": "..."}
 *
 * Одна и та же ссылка всегда получает один и тот же код. Сначала читаем:
 * та же ссылка уже записана - код отдаём без повторной записи в KV
 * (задача 81: суточный лимит KV-записей на бесплатном тарифе - общий).
 */
async function handleShortCreate(request, env) {
  let body;
  try {
    body = await request.json();
  } catch (_) {
    return json({ error: "bad json" }, 400);
  }
  const target = normalizeShortTarget(body.target);
  if (!target) {
    return json({ error: "bad target" }, 400);
  }
  const code = await shortCodeFor(target, SHORT_CODE_LENGTH);
  const key = "short:" + code;
  // Задача 81: повторное создание той же ссылки не должно жечь суточные
  // KV-записи. Читаем сначала: запись уже на месте - отдаём код сразу.
  // KV в итоге согласован: редкий промах чтения по только что записанной
  // другим телефоном ссылке просто приведёт к обычной записи ниже.
  try {
    if ((await env.REGISTRY.get(key)) === target) {
      const host = new URL(request.url).host;
      return json({ code, url: "https://" + host + "/s/" + code });
    }
  } catch (_) { /* чтение не получилось - пишем как раньше */ }
  try {
    await env.REGISTRY.put(key, target);
  } catch (e) {
    // KV пускает одну запись в секунду на ключ: если ту же ссылку в этот миг
    // записал другой телефон, значение уже на месте - проверяем и отдаём код.
    const existing = await env.REGISTRY.get(key);
    if (existing !== target) {
      return json({ error: "busy" }, 503);
    }
  }
  const host = new URL(request.url).host;
  return json({ code, url: "https://" + host + "/s/" + code });
}

/** GET /short/<код>  ->  {"code": "...", "target": "<длинная ссылка>"} либо 404. */
async function handleShortResolve(code, env) {
  if (!SHORT_CODE_PATTERN.test(code)) {
    return json({ error: "bad code" }, 400);
  }
  const target = await env.REGISTRY.get("short:" + code);
  if (!target) {
    return json({ error: "not found" }, 404);
  }
  return json({ code, target });
}

/** Спецсимволы HTML - в сущности, чтобы чужой параметр не стал разметкой. */
function escapeHtml(text) {
  return String(text)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

// ---- App Links ---------------------------------------------------------------

/**
 * SHA-256 сертификатов, которыми подписан релизный APK. Это открытые величины:
 * тот же отпечаток Android показывает в сведениях о приложении, и он есть в
 * каждом установленном APK.
 *
 * 1) Прежний ключ: android-app/app/p2p-release.jks, alias `p2p`.
 *    Проверить: keytool -list -v -keystore android-app\app\p2p-release.jks -alias p2p
 * 2) После смены ключа (docs/SIGNING_KEY_ROTATION.md) сюда ДОБАВЛЯЕТСЯ
 *    отпечаток нового ключа вторым элементом; старый остаётся - телефоны с
 *    обновлённым приложением помнят оба.
 */
const RELEASE_CERT_SHA256S = [
  "F8:43:CB:E7:03:32:BA:B6:7A:96:71:EB:DE:32:FE:E5:41:E8:4C:D9:04:D3:A5:08:E5:62:63:46:A1:A4:A5:F7",
  "99:15:B4:06:7C:3A:8B:B6:20:5E:B8:1B:05:AC:14:E8:EB:AC:58:06:15:43:40:20:4E:E1:A6:FF:39:CE:F0:9B",
];

/**
 * Ответ на проверку Android при установке APU: «ссылки этого хоста можно
 * отдавать com.vladimir.messenger без вопросов». Без этого файла Android 12+
 * открывает нашу https-ссылку в браузере, а не в приложении.
 */
function handleAssetLinks() {
  const statements = [
    {
      relation: ["delegate_permission/common.handle_all_urls"],
      target: {
        namespace: "android_app",
        package_name: "com.vladimir.messenger",
        sha256_cert_fingerprints: RELEASE_CERT_SHA256S,
      },
    },
  ];
  return new Response(JSON.stringify(statements), {
    headers: {
      // Ровно application/json: с другим типом Android файл не принимает.
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "public, max-age=3600",
    },
  });
}

// ---- реестр узлов -----------------------------------------------------------

export async function handleRegister(request, env) {
  const body = await request.json();
  const { node_id, public_key, display_name } = body;
  if (!node_id || !public_key) {
    return json({ error: "node_id and public_key required" }, 400);
  }
  const key = "registry:" + node_id;
  const name = display_name || "Unknown";
  // Запись в реестре — это личность узла: приложение берёт public_key из
  // /lookup как ключ контакта. Пока node_id не связан с ключом
  // криптографически (docs/IDENTITY_SIGNING_MIGRATION.md), не даём подменить
  // чужой ключ: иначе любой, кто знает node_id, перехватит контакт.
  // Ограничения: первая регистрация чужого node_id остаётся открытой, KV
  // согласуется не мгновенно. Законной смены ключа сегодня нет: ядро держит
  // node_id == public_key (CryptoManager: `let node_id = public_key.clone()`),
  // поэтому у честного клиента ключ под тем же node_id меняется только при
  // новой личности — тогда и node_id был бы новым.
  try {
    const existing = JSON.parse((await env.REGISTRY.get(key)) || "null");
    if (existing && existing.public_key !== public_key) {
      return json({ error: "public_key mismatch", node_id }, 409);
    }
    // Задача 81: неизменённая запись реестра не жжёт суточные KV-записи:
    // те же ключ и имя и запись свежая (TTL 30 дней) - запись пропускаем,
    // обновляем только раз в 25 дней, чтобы срок не истёк между заходами.
    if (existing && existing.public_key === public_key && existing.display_name === name &&
        Date.now() - (existing.registered_at || 0) < 25 * 24 * 60 * 60 * 1000) {
      return json({ success: true, node_id });
    }
  } catch (_) { /* записи нет или битая - пишем ниже */ }
  const value = JSON.stringify({
    node_id,
    public_key,
    display_name: name,
    registered_at: Date.now(),
  });
  await env.REGISTRY.put(key, value, { expirationTtl: 2592000 });
  return json({ success: true, node_id });
}

async function handleLookup(url, env) {
  const node_id = url.searchParams.get("node_id");
  if (!node_id) {
    return json({ error: "node_id required" }, 400);
  }
  const value = await env.REGISTRY.get("registry:" + node_id);
  if (!value) {
    return json({ error: "not found", node_id }, 404);
  }
  return new Response(value, { headers: CORS_HEADERS });
}

async function handleVersion(env) {
  const version = (await env.REGISTRY.get("meta:latest_version")) || "v11.60.0";
  return json({
    version,
    min_version: "v11.60.0",
    // Ссылка на настоящий репозиторий: раньше здесь стояла заготовка
    // "your-username/p2p-messenger", и обновление по ней не скачалось бы.
    update_url:
      "https://github.com/vzhem/APUMIR/releases/download/" + version + "/app-release.apk",
  });
}

// ---- обновление приложения (белый список мобильных сетей) -------------------
//
// На «жёстком» мобильном интернете сеть пускает только хосты из белого
// списка: наш домен там есть (приглашения и короткие ссылки живут здесь),
// а GitHub - нет. Телефон спрашивает обновление здесь, а worker сам ходит
// на GitHub (у Cloudflare своих ограничений нет) и отдаёт сведения и APK
// потоком СО СВОЕГО домена. Открытого прокси нет: репозиторий и имя файла
// зашиты намертво, через worker нельзя скачать ничего постороннего.

const RELEASE_REPO = "vzhem/APUMIR";
const RELEASE_ASSET = "app-release.apk";

/** SHA-256 официального APK из GitHub Releases API, если опубликован. */
function releaseApkSha256(release) {
  const assets = release && Array.isArray(release.assets) ? release.assets : [];
  const asset = assets.find((item) =>
    item && typeof item.name === "string" && item.name.toLowerCase() === RELEASE_ASSET.toLowerCase()
  );
  const digest = asset && typeof asset.digest === "string" ? asset.digest : "";
  const match = digest.match(/^sha256:([a-f0-9]{64})$/i);
  return match ? match[1].toLowerCase() : "";
}

/** Ответ сервиса для телефона: адрес APK всегда от текущего домена. */
function latestResponse(payload, extraHeaders = {}) {
  return new Response(JSON.stringify(payload), {
    status: 200,
    headers: { ...CORS_HEADERS, "Cache-Control": "public, max-age=300", ...extraHeaders },
  });
}

/** Последний известный релиз из KV (может быть устаревшим или отсутствовать). */
async function readLatestCache(env) {
  try {
    if (!env || !env.APU_VAULT) return null;
    const raw = await env.APU_VAULT.get("upd:latest");
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === "object" ? parsed : null;
  } catch (e) {
    return null;
  }
}

/**
 * Запомнить релиз в KV. Адрес APK НЕ храним: он собирается из домена запроса,
 * а домен уже менялся (1985vzhem -> apuchat). Ранее сохранённый apk_url потом
 * отдавался как есть, и телефон шёл качать APK по мёртвому адресу (владелец,
 * 2026-10-30: ответ сервиса с apk_url прежнего домена).
 */
async function writeLatestCache(env, payload) {
  try {
    if (!env || !env.APU_VAULT || !payload || !payload.tag_name) return;
    const stored = { ...payload };
    delete stored.apk_url;
    await env.APU_VAULT.put("upd:latest", JSON.stringify(stored));
  } catch (e) { /* кэш не критичен */ }
}

/**
 * Тег последнего релиза без GitHub API.
 *
 * Владелец 2026-10-30: сервис отдавал телефону версию недельной давности.
 * Причина — лимит GitHub API на общие адреса Cloudflare (403); до этой правки
 * такой отказ означал «отдать что лежит в кэше», и кэш мог держать старый тег
 * сколько угодно. Страница /releases/latest отвечает редиректом на настоящий
 * тег и под лимит API не попадает — ею и обновляем кэш.
 */
async function latestTagFromRedirect() {
  try {
    const res = await fetch("https://github.com/" + RELEASE_REPO + "/releases/latest", {
      redirect: "manual",
      headers: { "User-Agent": "APU-Relay-Worker" },
    });
    const location = res.headers.get("location") || "";
    const match = location.match(/\/releases\/tag\/([^\/?#]+)/);
    return match ? decodeURIComponent(match[1]) : "";
  } catch (e) {
    return "";
  }
}

async function handleUpdateLatest(request, env) {
  const apkUrl = new URL("/update/apk", request.url).toString();
  let upstream = null;
  let apiError = "";
  try {
    upstream = await fetch("https://api.github.com/repos/" + RELEASE_REPO + "/releases/latest", {
      headers: { "Accept": "application/vnd.github.v3+json", "User-Agent": "APU-Relay-Worker" },
    });
  } catch (e) {
    apiError = "github unreachable: " + e.message;
  }
  if (upstream && upstream.ok) {
    const data = await upstream.json();
    const payload = {
      tag_name: typeof data.tag_name === "string" ? data.tag_name : "",
      notes: typeof data.body === "string" ? data.body.slice(0, 4096) : "",
      published_at: typeof data.published_at === "string" ? data.published_at : "",
      apk_sha256: releaseApkSha256(data),
      metadata_stale: false,
      // APK телефон тоже берёт здесь же: /update/apk отдаёт файл последнего
      // релиза с этого домена (в жёсткой сети другой путь всё равно не пройдёт).
      apk_url: apkUrl,
    };
    // р225: успешный ответ складываем в KV без срока - когда GitHub начнёт
    // лимитить запросы с адресов Cloudflare (403), телефоны всё равно увидят
    // последний известный релиз, а не ошибку.
    await writeLatestCache(env, payload);
    return latestResponse(payload);
  }
  if (!apiError) apiError = "github " + (upstream ? upstream.status : "error");

  // API не ответил (лимит или сбой): настоящий тег берём редиректом страницы
  // релизов и кэш обновляем, чтобы версия не «застревала» на прежней.
  const tag = await latestTagFromRedirect();
  if (tag) {
    const cached = await readLatestCache(env);
    const same = cached && cached.tag_name === tag;
    const payload = {
      tag_name: tag,
      notes: same && typeof cached.notes === "string" ? cached.notes : "",
      published_at: same && typeof cached.published_at === "string" ? cached.published_at : "",
      apk_sha256: same && typeof cached.apk_sha256 === "string" ? cached.apk_sha256 : "",
      metadata_stale: false,
      apk_url: apkUrl,
    };
    await writeLatestCache(env, payload);
    return latestResponse(payload, { "X-Apu-Cache": "redirect" });
  }
  return await serveLatestCache(request, env, apiError);
}

/**
 * Адрес APK всегда собирается от домена текущего запроса.
 *
 * В кэше его может не быть вовсе, а в старых записях лежит адрес прежнего
 * домена. Телефон качает APK по этому полю, поэтому мёртвый адрес в ответе =
 * «обновление не скачивается» без единой ошибки на экране.
 */
function withCurrentApkUrl(cached, request) {
  let payload;
  try {
    payload = JSON.parse(cached);
  } catch (e) {
    return cached;
  }
  if (!payload || typeof payload !== "object") return cached;
  payload.apk_url = new URL("/update/apk", request.url).toString();
  payload.metadata_stale = true;
  return JSON.stringify(payload);
}

/** GitHub лимитит/недоступен: отдать последний известный релиз из KV. */
async function serveLatestCache(request, env, reason) {
  try {
    if (env && env.APU_VAULT) {
      const cached = await env.APU_VAULT.get("upd:latest");
      if (cached) {
        return new Response(withCurrentApkUrl(cached, request), {
          status: 200,
          headers: { ...CORS_HEADERS, "Cache-Control": "public, max-age=60", "X-Apu-Cache": "stale" },
        });
      }
    }
  } catch (e) { /* нет кэша - честная ошибка */ }
  return json({ error: reason }, 502);
}



async function handleUpdateApk() {
  let upstream;
  try {
    upstream = await fetch(
      "https://github.com/" + RELEASE_REPO + "/releases/latest/download/" + RELEASE_ASSET,
      { redirect: "follow", headers: { "User-Agent": "APU-Relay-Worker" } }
    );
  } catch (e) {
    return json({ error: "github unreachable: " + e.message }, 502);
  }
  if (!upstream.ok || !upstream.body) {
    return json({ error: "github " + upstream.status }, 502);
  }
  const headers = new Headers();
  headers.set("Content-Type", "application/vnd.android.package-archive");
  headers.set("Content-Disposition", 'attachment; filename="' + RELEASE_ASSET + '"');
  const length = upstream.headers.get("content-length");
  if (length) headers.set("Content-Length", length);
  headers.set("Cache-Control", "no-store");
  return new Response(upstream.body, { status: 200, headers: headers });
}

// ---- общее ------------------------------------------------------------------

/** Короткая причина для ответа и журнала: без стека и без внутренних путей. */
function short(error) {
  return String((error && error.message) || error || "").slice(0, 160);
}

function json(payload, status = 200) {
  return new Response(JSON.stringify(payload), { status, headers: CORS_HEADERS });
}
