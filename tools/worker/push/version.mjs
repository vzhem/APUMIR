// Версия воркера отдельным модулем: точка входа Worker обязана экспортировать
// только обработчики (`fetch`, класс Durable Object), а `export const` в ней
// workerd отвергает — «Incorrect type for map entry». Тесты и `/health` читают
// одну и ту же константу отсюда.
//
// 2 — раздельные корзины `reg:` / `wake:` (2026-11-22).
// 3 — optional metadata-only wake queue and FCM stage logs.
export const BUILD_VERSION = 3;
