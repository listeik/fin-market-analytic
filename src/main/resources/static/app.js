const WATCHLIST_STORAGE_KEY = 'flowboard.watchlist.v1';
const SELECTED_STORAGE_KEY = 'flowboard.selected.v1';
const state = {
    stocks: [],
    selected: null,
    snapshot: null,
    socket: null,
    resizeTimer: null,
    watchlist: new Set(),
    snapshots: new Map()
};
const $ = (id) => document.getElementById(id);
const price = new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 6 });
const integer = new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 0 });

document.addEventListener('DOMContentLoaded', init);

async function init() {
    bindEvents();
    connectSocket();
    try {
        const [status, stocks] = await Promise.all([api('/api/status'), api('/api/stocks')]);
        state.stocks = stocks;
        state.watchlist = loadWatchlist(stocks);
        renderStatus(status);
        renderStocks(stocks);
        renderWatchlist();
        const rememberedTicker = safeStorageGet(SELECTED_STORAGE_KEY);
        const initial = stocks.find(stock => stock.ticker === rememberedTicker)
            || stocks.find(stock => state.watchlist.has(stock.ticker))
            || stocks.find(stock => stock.ticker === 'SBER')
            || stocks[0];
        if (initial) await selectStock(initial.ticker);
        void subscribeToWatchlist(initial?.ticker);
    } catch (error) {
        showError(error.message);
    }
}

function bindEvents() {
    $('stock-search').addEventListener('input', event => {
        const query = event.target.value.trim().toUpperCase();
        renderStocks(state.stocks.filter(stock =>
            stock.ticker.includes(query) || stock.name.toUpperCase().includes(query)
        ));
    });
    document.addEventListener('keydown', event => {
        if (event.key === '/' && document.activeElement !== $('stock-search')) {
            event.preventDefault();
            $('stock-search').focus();
        }
    });
    window.addEventListener('resize', () => {
        clearTimeout(state.resizeTimer);
        state.resizeTimer = setTimeout(() => state.snapshot && drawChart(state.snapshot.candles), 120);
    });
}

function connectSocket() {
    const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
    const socket = new WebSocket(`${scheme}://${location.host}/ws/market`);
    state.socket = socket;
    socket.onmessage = event => {
        const message = JSON.parse(event.data);
        if (message.type === 'snapshot') {
            const ticker = message.data.instrument.ticker;
            state.snapshots.set(ticker, message.data);
            if (state.watchlist.has(ticker)) renderWatchlist();
            if (ticker === state.selected) renderSnapshot(message.data);
        }
    };
    socket.onclose = () => setTimeout(connectSocket, 1800);
}

async function selectStock(ticker) {
    state.selected = ticker;
    safeStorageSet(SELECTED_STORAGE_KEY, ticker);
    renderStocks(currentFilteredStocks());
    renderWatchlist();
    setLoadingInstrument(ticker);
    try {
        const snapshot = await api(`/api/market/${encodeURIComponent(ticker)}/subscribe`, { method: 'POST' });
        renderSnapshot(snapshot);
    } catch (error) {
        showError(error.message);
    }
}

function currentFilteredStocks() {
    const query = $('stock-search').value.trim().toUpperCase();
    return state.stocks.filter(stock => !query || stock.ticker.includes(query) || stock.name.toUpperCase().includes(query));
}

function renderStatus(status) {
    const live = status.mode === 'LIVE';
    $('source-mode').textContent = live ? 'T‑Invest API' : 'Демо-режим';
    $('source-copy').textContent = live
        ? `${status.availableStocks} российских акций доступно через API.`
        : 'Синтетический поток. Добавьте INVEST_TOKEN для реального рынка.';
    $('source-dot').classList.toggle('live', live);
    $('footer-mode').textContent = `Источник: ${live ? 'T‑Invest API' : 'локальная симуляция'}`;
    $('book-caption').textContent = `Глубина ${status.orderBookDepth} · объём в лотах`;
}

function renderStocks(stocks) {
    const root = $('stock-list');
    root.replaceChildren(...stocks.map(stock => {
        const row = document.createElement('div');
        row.className = 'stock-row';
        const button = document.createElement('button');
        button.className = `stock-button${stock.ticker === state.selected ? ' active' : ''}`;
        button.type = 'button';
        button.innerHTML = `
            <span class="ticker-icon">${escapeHtml(stock.ticker.slice(0, 2))}</span>
            <span><strong>${escapeHtml(stock.ticker)}</strong><small>${escapeHtml(stock.name)}</small></span>
            <span class="lot">×${stock.lot}</span>`;
        button.addEventListener('click', () => selectStock(stock.ticker));
        const toggle = document.createElement('button');
        const watched = state.watchlist.has(stock.ticker);
        toggle.className = `watch-toggle${watched ? ' active' : ''}`;
        toggle.type = 'button';
        toggle.textContent = watched ? '★' : '+';
        toggle.title = watched ? 'Убрать из отслеживаемых' : 'Добавить в отслеживаемые';
        toggle.setAttribute('aria-label', `${watched ? 'Убрать' : 'Добавить'} ${stock.ticker} ${watched ? 'из' : 'в'} отслеживаемых`);
        toggle.setAttribute('aria-pressed', String(watched));
        toggle.addEventListener('click', () => toggleWatchlist(stock.ticker));
        row.append(button, toggle);
        return row;
    }));
}

function renderWatchlist() {
    const root = $('watchlist');
    const stocks = [...state.watchlist]
        .map(ticker => state.stocks.find(stock => stock.ticker === ticker))
        .filter(Boolean);
    $('watchlist-count').textContent = stocks.length;
    if (!stocks.length) {
        root.innerHTML = '<div class="watchlist-empty">Список пока пуст. Добавьте интересующие акции из колонки слева.</div>';
        return;
    }
    root.replaceChildren(...stocks.map(stock => {
        const row = document.createElement('div');
        row.className = 'watch-item';
        const select = document.createElement('button');
        const snapshot = state.snapshots.get(stock.ticker);
        select.className = `watch-select${stock.ticker === state.selected ? ' active' : ''}`;
        select.type = 'button';
        select.innerHTML = `<span class="watch-copy"><strong>${escapeHtml(stock.ticker)}</strong><small>${escapeHtml(stock.name)}</small></span>
            <span class="watch-price">${snapshot ? escapeHtml(money(snapshot.lastPrice, stock.currency)) : '—'}</span>`;
        select.addEventListener('click', () => selectStock(stock.ticker));
        const remove = document.createElement('button');
        remove.className = 'watch-remove';
        remove.type = 'button';
        remove.textContent = '×';
        remove.title = 'Убрать из отслеживаемых';
        remove.setAttribute('aria-label', `Убрать ${stock.ticker} из отслеживаемых`);
        remove.addEventListener('click', () => toggleWatchlist(stock.ticker));
        row.append(select, remove);
        return row;
    }));
}

async function toggleWatchlist(ticker) {
    if (state.watchlist.has(ticker)) {
        state.watchlist.delete(ticker);
    } else {
        state.watchlist.add(ticker);
    }
    persistWatchlist();
    renderStocks(currentFilteredStocks());
    renderWatchlist();
    if (state.watchlist.has(ticker)) await subscribeForWatchlist(ticker);
}

async function subscribeToWatchlist(excludedTicker) {
    for (const ticker of state.watchlist) {
        if (ticker !== excludedTicker) await subscribeForWatchlist(ticker, false);
    }
}

async function subscribeForWatchlist(ticker, notifyOnError = true) {
    try {
        const snapshot = await api(`/api/market/${encodeURIComponent(ticker)}/subscribe`, { method: 'POST' });
        state.snapshots.set(ticker, snapshot);
        renderWatchlist();
    } catch (error) {
        if (notifyOnError) showError(error.message);
    }
}

function loadWatchlist(stocks) {
    const stored = safeStorageGet(WATCHLIST_STORAGE_KEY);
    let tickers;
    try {
        tickers = stored === null ? ['SBER'] : JSON.parse(stored);
    } catch (_) {
        tickers = ['SBER'];
    }
    const available = new Set(stocks.map(stock => stock.ticker));
    return new Set(Array.isArray(tickers) ? tickers.filter(ticker => available.has(ticker)) : ['SBER']);
}

function persistWatchlist() {
    safeStorageSet(WATCHLIST_STORAGE_KEY, JSON.stringify([...state.watchlist]));
}

function safeStorageGet(key) {
    try { return localStorage.getItem(key); } catch (_) { return null; }
}

function safeStorageSet(key, value) {
    try { localStorage.setItem(key, value); } catch (_) { /* storage may be disabled */ }
}

function setLoadingInstrument(ticker) {
    const stock = state.stocks.find(item => item.ticker === ticker);
    $('ticker').textContent = ticker;
    $('company-name').textContent = stock?.name || '';
    $('last-price').textContent = '…';
    $('connection-label').textContent = 'ПОДПИСКА';
    $('market-status').classList.remove('live');
}

function renderSnapshot(snapshot) {
    state.snapshot = snapshot;
    const stock = snapshot.instrument;
    state.snapshots.set(stock.ticker, snapshot);
    if (state.watchlist.has(stock.ticker)) renderWatchlist();
    const metrics = snapshot.metrics;
    $('ticker').textContent = stock.ticker;
    $('company-name').textContent = stock.name;
    $('class-code').textContent = stock.classCode;
    $('last-price').textContent = money(snapshot.lastPrice, stock.currency);
    $('updated-at').textContent = snapshot.updatedAt ? `Обновлено ${formatTime(snapshot.updatedAt)}` : 'Нет данных';
    $('connection-label').textContent = snapshot.connected ? 'ПОТОК АКТИВЕН' : 'ОЖИДАЕМ РЫНОК';
    $('market-status').classList.toggle('live', snapshot.connected);

    $('best-bid').textContent = number(metrics.bestBid);
    $('best-ask').textContent = number(metrics.bestAsk);
    $('spread-caption').textContent = `Спред ${number(metrics.spread)} ₽`;
    $('microprice').textContent = money(metrics.microprice, stock.currency);
    const imbalance = Number(metrics.imbalance || 0);
    $('imbalance').textContent = `${imbalance >= 0 ? '+' : ''}${(imbalance * 100).toFixed(1)}%`;
    $('imbalance').style.color = imbalance > .03 ? 'var(--green)' : imbalance < -.03 ? 'var(--red)' : 'var(--text)';
    $('balance-fill').style.width = `${Math.max(3, Math.min(97, 50 + imbalance * 50))}%`;
    $('balance-caption').textContent = imbalance > .08 ? 'Преобладает спрос' : imbalance < -.08 ? 'Преобладает предложение' : 'Спрос и предложение близки';
    $('cvd').textContent = signed(metrics.cvdLots);
    $('cvd').style.color = metrics.cvdLots > 0 ? 'var(--green)' : metrics.cvdLots < 0 ? 'var(--red)' : 'var(--text)';
    $('buy-volume').textContent = integer.format(metrics.buyVolumeLots);
    $('sell-volume').textContent = integer.format(metrics.sellVolumeLots);

    renderFlow(metrics);
    renderBook(snapshot.orderBook);
    renderTrades(snapshot.trades);
    drawChart(snapshot.candles);
}

function renderFlow(metrics) {
    const buy = Number(metrics.buyVolumeLots || 0);
    const sell = Number(metrics.sellVolumeLots || 0);
    const total = buy + sell;
    const buyShare = total ? buy / total * 100 : 50;
    $('flow-buy').textContent = integer.format(buy);
    $('flow-sell').textContent = integer.format(sell);
    $('flow-buy-bar').style.width = `${buyShare}%`;
    $('flow-sell-bar').style.width = `${100 - buyShare}%`;
    $('flow-comment').textContent = !total ? 'Пока нет совершённых сделок.'
        : buyShare > 56 ? `Агрессивные покупки составляют ${buyShare.toFixed(0)}% объёма.`
        : buyShare < 44 ? `Агрессивные продажи составляют ${(100 - buyShare).toFixed(0)}% объёма.`
        : 'Поток покупок и продаж близок к равновесию.';
}

function renderBook(book) {
    const root = $('order-book');
    const bids = book?.bids || [];
    const asks = book?.asks || [];
    $('book-quality').textContent = book?.consistent ? 'consistent' : 'нет данных';
    $('book-quality').classList.toggle('good', Boolean(book?.consistent));
    if (!bids.length && !asks.length) {
        root.innerHTML = '<div class="empty">Ожидаем стакан…</div>';
        return;
    }
    const length = Math.max(bids.length, asks.length);
    const max = Math.max(1, ...bids.map(x => x.quantityLots), ...asks.map(x => x.quantityLots));
    root.replaceChildren(...Array.from({ length }, (_, index) => {
        const bid = bids[index];
        const ask = asks[index];
        const row = document.createElement('div');
        row.className = 'book-row';
        row.style.setProperty('--bid-width', `${(bid?.quantityLots || 0) / max * 48}%`);
        row.style.setProperty('--ask-width', `${(ask?.quantityLots || 0) / max * 48}%`);
        row.innerHTML = `<span class="bid">${bid ? integer.format(bid.quantityLots) : ''}</span>
            <span class="price">${bid && ask ? `${number(bid.price)} · ${number(ask.price)}` : number(bid?.price || ask?.price)}</span>
            <span class="ask">${ask ? integer.format(ask.quantityLots) : ''}</span>`;
        row.style.cssText += `;--bid:${(bid?.quantityLots || 0) / max * 48}%;--ask:${(ask?.quantityLots || 0) / max * 48}%`;
        return row;
    }));
    [...root.children].forEach(row => {
        const bidWidth = row.style.getPropertyValue('--bid');
        const askWidth = row.style.getPropertyValue('--ask');
        row.style.setProperty('--bid-width', bidWidth);
        row.style.setProperty('--ask-width', askWidth);
    });
    ensureBookStyles();
}

function ensureBookStyles() {
    if ($('dynamic-book-style')) return;
    const style = document.createElement('style');
    style.id = 'dynamic-book-style';
    style.textContent = '.book-row::before{width:var(--bid-width)}.book-row::after{width:var(--ask-width)}';
    document.head.append(style);
}

function renderTrades(trades) {
    const root = $('trade-tape');
    if (!trades?.length) {
        root.innerHTML = '<div class="empty">Ожидаем сделки…</div>';
        return;
    }
    root.replaceChildren(...trades.slice(0, 6).map(trade => {
        const row = document.createElement('div');
        const buy = trade.side === 'BUY';
        row.className = 'tape-row';
        row.innerHTML = `<span>${formatTime(trade.time)}</span><span>${number(trade.price)}</span>
            <span>${integer.format(trade.quantityLots)}</span>
            <span class="side-badge ${buy ? 'buy' : 'sell'}">${buy ? 'BUY' : 'SELL'}</span>`;
        return row;
    }));
}

function drawChart(candles) {
    const canvas = $('price-chart');
    const empty = $('chart-empty');
    if (!candles?.length) {
        empty.hidden = false;
        return;
    }
    empty.hidden = true;
    const visible = candles.slice(-90);
    const rect = canvas.getBoundingClientRect();
    const ratio = Math.min(window.devicePixelRatio || 1, 2);
    canvas.width = Math.max(1, Math.floor(rect.width * ratio));
    canvas.height = Math.max(1, Math.floor(rect.height * ratio));
    const ctx = canvas.getContext('2d');
    ctx.scale(ratio, ratio);
    const width = rect.width;
    const height = rect.height;
    const pad = { left: 8, right: 62, top: 12, bottom: 50 };
    const priceHeight = height - pad.top - pad.bottom - 58;
    const values = visible.flatMap(c => [Number(c.low), Number(c.high)]);
    let min = Math.min(...values), max = Math.max(...values);
    const range = Math.max(max - min, max * .001, .001);
    min -= range * .08; max += range * .08;
    const plotWidth = width - pad.left - pad.right;
    const step = plotWidth / visible.length;
    const candleWidth = Math.max(2, Math.min(8, step * .62));
    const y = value => pad.top + (max - value) / (max - min) * priceHeight;

    ctx.clearRect(0, 0, width, height);
    ctx.lineWidth = 1;
    ctx.font = '9px ui-sans-serif, system-ui';
    for (let i = 0; i <= 4; i++) {
        const yy = pad.top + priceHeight / 4 * i;
        ctx.strokeStyle = 'rgba(181,232,215,.07)';
        ctx.beginPath(); ctx.moveTo(pad.left, yy); ctx.lineTo(width - pad.right, yy); ctx.stroke();
        ctx.fillStyle = '#5a746b';
        ctx.textAlign = 'left';
        ctx.fillText(price.format(max - (max - min) / 4 * i), width - pad.right + 8, yy + 3);
    }

    visible.forEach((candle, index) => {
        const x = pad.left + step * index + step / 2;
        const open = Number(candle.open), close = Number(candle.close);
        const up = close >= open;
        ctx.strokeStyle = up ? '#47e3a1' : '#ff6b7a';
        ctx.fillStyle = up ? '#47e3a1' : '#ff6b7a';
        ctx.beginPath(); ctx.moveTo(x, y(Number(candle.high))); ctx.lineTo(x, y(Number(candle.low))); ctx.stroke();
        const top = Math.min(y(open), y(close));
        ctx.fillRect(x - candleWidth / 2, top, candleWidth, Math.max(1, Math.abs(y(open) - y(close))));
    });

    const volumeTop = pad.top + priceHeight + 15;
    const volumeHeight = 42;
    const maxVolume = Math.max(1, ...visible.map(c => Number(c.volumeLots || 0)));
    visible.forEach((candle, index) => {
        const x = pad.left + step * index + step / 2;
        const bar = Number(candle.volumeLots || 0) / maxVolume * volumeHeight;
        ctx.fillStyle = Number(candle.close) >= Number(candle.open) ? 'rgba(71,227,161,.33)' : 'rgba(255,107,122,.33)';
        ctx.fillRect(x - candleWidth / 2, volumeTop + volumeHeight - bar, candleWidth, bar);
    });

    ctx.fillStyle = '#5a746b';
    ctx.textAlign = 'center';
    [0, Math.floor((visible.length - 1) / 2), visible.length - 1].forEach(index => {
        const x = pad.left + step * index + step / 2;
        ctx.fillText(formatShortTime(visible[index].time), x, height - 7);
    });
}

async function api(url, options) {
    const response = await fetch(url, options);
    if (!response.ok) {
        let message = `HTTP ${response.status}`;
        try { message = (await response.json()).message || message; } catch (_) { /* response is not JSON */ }
        throw new Error(message);
    }
    return response.json();
}

function money(value, currency) {
    if (value === null || value === undefined) return '—';
    return `${price.format(Number(value))} ${currency?.toLowerCase() === 'rub' ? '₽' : currency || ''}`;
}
function number(value) { return value === null || value === undefined ? '—' : price.format(Number(value)); }
function signed(value) { return `${value > 0 ? '+' : ''}${integer.format(value || 0)}`; }
function formatTime(value) { return new Date(value).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit', second: '2-digit' }); }
function formatShortTime(value) { return new Date(value).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' }); }
function escapeHtml(value) { return value.replace(/[&<>'"]/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', "'": '&#39;', '"': '&quot;' })[char]); }
function showError(message) {
    const toast = $('toast');
    toast.textContent = message;
    toast.classList.add('show');
    setTimeout(() => toast.classList.remove('show'), 5000);
}
