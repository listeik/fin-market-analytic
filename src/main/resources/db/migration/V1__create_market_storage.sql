CREATE TABLE instruments (
    uid             VARCHAR(64) PRIMARY KEY,
    ticker          VARCHAR(32) NOT NULL,
    name            TEXT NOT NULL,
    figi            VARCHAR(64) NOT NULL,
    lot             INTEGER NOT NULL CHECK (lot > 0),
    currency        VARCHAR(16) NOT NULL,
    class_code      VARCHAR(32) NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX instruments_ticker_class_code_idx
    ON instruments (ticker, class_code);

CREATE TABLE candles (
    instrument_uid  VARCHAR(64) NOT NULL REFERENCES instruments (uid),
    interval_code   VARCHAR(16) NOT NULL,
    candle_time     TIMESTAMPTZ NOT NULL,
    open_price      NUMERIC(28, 9) NOT NULL,
    high_price      NUMERIC(28, 9) NOT NULL,
    low_price       NUMERIC(28, 9) NOT NULL,
    close_price     NUMERIC(28, 9) NOT NULL,
    volume_lots     BIGINT NOT NULL,
    buy_volume_lots BIGINT NOT NULL,
    sell_volume_lots BIGINT NOT NULL,
    received_at     TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (instrument_uid, interval_code, candle_time)
);

CREATE INDEX candles_time_idx ON candles (candle_time DESC);

CREATE TABLE trades (
    id              BIGSERIAL PRIMARY KEY,
    instrument_uid  VARCHAR(64) NOT NULL REFERENCES instruments (uid),
    trade_time      TIMESTAMPTZ NOT NULL,
    received_at     TIMESTAMPTZ NOT NULL,
    price           NUMERIC(28, 9) NOT NULL,
    quantity_lots   BIGINT NOT NULL,
    quantity_shares BIGINT NOT NULL,
    side            VARCHAR(8) NOT NULL CHECK (side IN ('BUY', 'SELL'))
);

CREATE INDEX trades_instrument_time_idx
    ON trades (instrument_uid, trade_time DESC);

CREATE TABLE order_book_snapshots (
    id              BIGSERIAL PRIMARY KEY,
    instrument_uid  VARCHAR(64) NOT NULL REFERENCES instruments (uid),
    book_time       TIMESTAMPTZ NOT NULL,
    received_at     TIMESTAMPTZ NOT NULL,
    depth           INTEGER NOT NULL,
    consistent      BOOLEAN NOT NULL,
    bids            JSONB NOT NULL,
    asks            JSONB NOT NULL
);

CREATE INDEX order_book_instrument_time_idx
    ON order_book_snapshots (instrument_uid, book_time DESC);

CREATE TABLE market_metrics (
    id               BIGSERIAL PRIMARY KEY,
    instrument_uid   VARCHAR(64) NOT NULL REFERENCES instruments (uid),
    measured_at      TIMESTAMPTZ NOT NULL,
    last_price       NUMERIC(28, 9),
    best_bid         NUMERIC(28, 9),
    best_ask         NUMERIC(28, 9),
    spread           NUMERIC(28, 9),
    microprice       NUMERIC(28, 9),
    imbalance        DOUBLE PRECISION NOT NULL,
    bid_volume_lots  BIGINT NOT NULL,
    ask_volume_lots  BIGINT NOT NULL,
    buy_volume_lots  BIGINT NOT NULL,
    sell_volume_lots BIGINT NOT NULL,
    cvd_lots         BIGINT NOT NULL
);

CREATE INDEX market_metrics_instrument_time_idx
    ON market_metrics (instrument_uid, measured_at DESC);
