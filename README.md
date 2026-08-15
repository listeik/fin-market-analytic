# Flowboard — аналитика российских акций

Spring Boot MVP аналитической системы для российских акций. Приложение получает рыночные данные через официальный Java SDK T‑Invest, сохраняет историю и показатели в PostgreSQL, показывает их в браузере и **не выставляет торговые поручения**.

Без токена система запускается с синтетическими данными, поэтому интерфейс и расчёты можно проверить бесплатно. С переменной `INVEST_TOKEN` источник автоматически меняется на реальный T‑Invest API.

## Запуск в Docker

Для демо-режима достаточно одной команды:

```powershell
docker compose up --build -d
```

Compose поднимет два контейнера: Spring Boot и PostgreSQL. Дождитесь состояния `healthy` у обоих сервисов и откройте [http://localhost:8080](http://localhost:8080):

```powershell
docker compose ps
docker compose logs -f market-analytics
```

Для реального T‑Invest скопируйте шаблон настроек, внесите read-only токен в локальный `.env` и пересоздайте контейнер:

```powershell
Copy-Item .env.example .env
# Отредактируйте INVEST_TOKEN в .env
docker compose up --build -d
```

Обычная остановка не удаляет накопленную историю:

```powershell
docker compose down
```

PostgreSQL хранит файлы в именованном volume `flowboard_market-analytics-postgres-data`. Команда `docker compose down -v` удалит этот volume вместе со всеми накопленными рыночными данными — не используйте её без необходимости.

Для просмотра данных через DBeaver PostgreSQL опубликован только на локальном интерфейсе `127.0.0.1:5532`. Параметры подключения берутся из `.env`: база `market_analytics`, пользователь `market_analytics` и значение `POSTGRES_PASSWORD`.

Собранный контейнер запускается от непривилегированного пользователя, имеет read-only filesystem и отдельный временный `/tmp`. Maven и исходники остаются только на build-стадии; итоговый image содержит JRE и приложение.

## Что уже работает

- поиск российских акций основной секции MOEX (`TQBR`);
- исторические свечи и минутные обновления;
- биржевой стакан, последние сделки и последняя цена через stream API;
- spread, объём bid/ask, дисбаланс стакана, microprice и CVD;
- обновления браузера через WebSocket;
- отдельный watchlist: добавление акций из общего каталога, текущая цена и сохранение списка в браузере;
- PostgreSQL с автоматическими миграциями Flyway;
- асинхронная пакетная запись без блокировки T‑Invest stream;
- постоянное хранение инструментов, свечей, сделок, снимков стакана и рассчитанных метрик;
- адаптивный dashboard без npm, CDN и платных графических библиотек;
- ограниченные буферы в памяти: 180 свечей и 80 последних сделок на инструмент;
- демо-режим, не требующий аккаунта или токена.

## Требования

- JDK 21 или новее;
- Maven 3.9+;
- Docker Desktop для запуска приложения вместе с PostgreSQL;
- для реального режима — read-only токен T‑Invest API.

Проверить окружение:

```powershell
java -version
mvn -version
```

## Быстрый запуск без токена

```powershell
docker compose up -d postgres
mvn spring-boot:run
```

Откройте [http://localhost:8080](http://localhost:8080). В левом нижнем углу будет явно указан режим `Демо`.

## Запуск с реальным T‑Invest API

Создайте токен **только для чтения** в кабинете T‑Invest и передайте его серверу через переменную среды. Не вставляйте токен во frontend и не коммитьте его в Git.

PowerShell:

```powershell
$env:INVEST_TOKEN="t.ВАШ_READ_ONLY_ТОКЕН"
mvn spring-boot:run
```

Необязательные настройки:

```powershell
$env:T_INVEST_WATCHLIST="SBER,GAZP,LKOH,YDEX,ROSN"
$env:T_INVEST_ORDER_BOOK_DEPTH="10"
$env:T_INVEST_MAX_SUBSCRIPTIONS="10"
$env:POSTGRES_PASSWORD="локальный-сложный-пароль"
$env:STORAGE_METRICS_SAMPLE_INTERVAL="5s"
$env:STORAGE_ORDER_BOOK_SAMPLE_INTERVAL="30s"
```

Для удаления токена из текущей PowerShell-сессии:

```powershell
Remove-Item Env:INVEST_TOKEN
```

## API приложения

| Метод | URL | Назначение |
|---|---|---|
| `GET` | `/api/status` | режим источника и состояние конфигурации |
| `GET` | `/api/stocks?query=SBER` | поиск доступных акций |
| `POST` | `/api/market/SBER/subscribe` | начать подписку на инструмент |
| `GET` | `/api/market/SBER` | текущий snapshot с метриками |
| WebSocket | `/ws/market` | поток полных snapshot для dashboard |
| `GET` | `/actuator/health` | healthcheck Spring Boot |

Состояние очереди сохранения доступно внутри `GET /api/status` в поле `storage`: `queuedWrites`, `droppedWrites`, `lastSuccessfulFlush` и `lastError`.

## Данные в PostgreSQL

Flyway автоматически создаёт таблицы:

| Таблица | Что хранится |
|---|---|
| `instruments` | UID, FIGI, тикер, лотность и другие параметры акций |
| `candles` | минутные и пятиминутные OHLCV-свечи, buy/sell volume |
| `trades` | все полученные обезличенные сделки |
| `order_book_snapshots` | периодические снимки bid/ask в JSONB |
| `market_metrics` | last price, spread, imbalance, microprice, объёмы и CVD |

Посмотреть количество накопленных записей:

```powershell
docker compose exec postgres psql -U market_analytics -d market_analytics -c `
  "SELECT 'candles' AS name, count(*) FROM candles UNION ALL SELECT 'trades', count(*) FROM trades UNION ALL SELECT 'market_metrics', count(*) FROM market_metrics;"
```

Свечи обновляются через UPSERT и не дублируются. Сделки сохраняются полностью. Метрики по умолчанию сохраняются раз в 5 секунд, а полный стакан — раз в 30 секунд; интервалы задаются через `.env`.

## Как считаются показатели

- `spread = bestAsk − bestBid`;
- `imbalance = (bidVolume − askVolume) / (bidVolume + askVolume)` по показанной глубине стакана;
- `microprice = (bestAsk × topBidVolume + bestBid × topAskVolume) / (topBidVolume + topAskVolume)`;
- `CVD = накопленный buyVolume − sellVolume` по сделкам, полученным после запуска приложения.

В API T‑Invest объёмы стакана и сделок приходят в лотах. Dashboard показывает лоты, а backend также рассчитывает число бумаг как `лоты × размер лота`.

## Структура

```text
Browser dashboard
    ↕ REST + WebSocket
Spring MarketService
    ├─ MarketStore + MarketAnalytics
    ├─ MarketPersistence → PostgreSQL
    └─ MarketFeedGateway
         ├─ DemoMarketFeedGateway
         └─ LiveTInvestGateway → T‑Invest gRPC API
```

Ключевые классы:

- `LiveTInvestGateway` — загрузка инструментов, истории и потоковые подписки;
- `MarketStore` — потокобезопасное состояние и ограниченные буферы;
- `MarketAnalytics` — формулы аналитических показателей;
- `MarketPersistence` — асинхронная пакетная запись рыночных событий и метрик;
- `MarketWebSocketHandler` — доставка snapshot в браузер.

## Сборка и тесты

```powershell
mvn test
mvn package
java -jar target/market-analytics-0.1.0-SNAPSHOT.jar
```

## Важные ограничения

- Это аналитический MVP, а не торговый терминал и не инвестиционная рекомендация.
- При первой подписке после запуска оперативный snapshot восстанавливается из PostgreSQL: до 180 последних свечей выбранного интервала, до 80 последних сделок, последний стакан и последние метрики. Затем данные продолжают обновляться из T‑Invest; полная долговременная история остаётся в PostgreSQL volume.
- При закрытом рынке поток новых сделок может отсутствовать; исторические свечи всё равно загружаются при подписке.
- Перед публичным запуском или продажей сервиса отдельно проверьте условия T‑Invest API и права на распространение биржевых данных. Текущая конфигурация рассчитана на личное использование.

Документация: [T‑Invest API](https://developer.tbank.ru/invest/), [официальный Java SDK](https://opensource.tbank.ru/invest/invest-java).
