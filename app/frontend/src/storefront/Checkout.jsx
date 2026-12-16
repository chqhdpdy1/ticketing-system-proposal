import React, { useEffect, useRef, useState } from 'react';
import { requestKey } from '../api';
import { Login } from './Account';
import { Artwork, Dates, Icon, ItemPhoto, canBuy, dateLabel, money, stateLabel } from './Display';

const pause = ms => new Promise(resolve => setTimeout(resolve, ms));

export default function Checkout({ product, shows = [], day, setDay, refresh, back, shopper, selection }) {
    const { me, login, commerce, setLocked, go, home } = shopper;
    const initialShow = new URLSearchParams(location.search).get('show');
    const [show, setShow] = useState(() => shows.find(s => s.eventId === initialShow && canBuy(s)) ?? null);
    const [seats, setSeats] = useState([]);
    const [seat, setSeat] = useState(null);
    const item = selection ?? seat;
    const [quantity, setQuantity] = useState(1);
    const [stage, setStage] = useState('select');
    const waiting = useRef(null);
    const [notice, setNotice] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const keys = useRef({});
    const eventId = selection?.eventId ?? show?.eventId;
    const itemId = item?.id;
    const amount = (item?.unitPrice ?? 0) * quantity;
    const quantityLimit = selection && !selection.open ? 0 : Math.min(item?.availableQty ?? 0, item?.maxPerOrder ?? 0);
    const currentShows = shows.filter(session => session.day === day);
    const days = [...new Set(shows.map(session => session.day))];

    useEffect(() => {
        if (!initialShow || !show || initialShow !== show.eventId) return;
        let active = true;
        setBusy(true);
        commerce.items(initialShow)
            .then(data => { if (active) setSeats(data.items); })
            .catch(failure => { if (active) setError(failure.message); })
            .finally(() => { if (active) setBusy(false); });
        return () => { active = false; };
    }, [commerce, initialShow]);
    useEffect(() => () => { waiting.current = null; }, []);
    async function run(work) {
        setBusy(true); setError('');
        try { await work(); }
        catch (failure) { setError(failure.message); }
        finally { setBusy(false); setNotice(''); }
    }
    useEffect(() => {
        setLocked(busy || stage === 'login');
        return () => setLocked(false);
    }, [busy, stage, setLocked]);

    async function admission(session, attempt) {
        setNotice('대기열 입장 중');
        let queue;
        try {
            queue = await commerce.queue(eventId, session);
        } catch (failure) {
            if (failure.code !== 'QUEUE_UNAVAILABLE') throw failure;
            // A just-published event may still be awaiting its first admission tick.
            await pause(1100);
            if (waiting.current !== attempt) return;
            queue = await commerce.queue(eventId, session);
        }
        while (waiting.current === attempt && queue.status === 'WAITING') {
            setNotice('대기 순번 ' + queue.position + '번');
            await pause(1000);
            if (waiting.current !== attempt) return;
            queue = await commerce.queueStatus(eventId);
        }
        return queue.leaseToken;
    }

    async function reserve(session) {
        const attempt = {};
        waiting.current = attempt;
        try {
            const lease = await admission(session, attempt);
            if (waiting.current !== attempt) return;
            if (!lease) throw new Error('입장 시간이 지나 다시 시도해야 합니다.');
            setNotice('선점 중');
            keys.current.hold ??= requestKey();
            const acquired = await commerce.hold(eventId, itemId, quantity, session, lease, keys.current.hold);
            if (waiting.current === attempt) go(home + '?hold=' + acquired.holdId);
        } catch (failure) {
            if (waiting.current !== attempt) return;
            if (failure.code === 'EVENT_CLOSED') {
                keys.current = {};
                setSeat(null);
                setShow(null);
                setSeats([]);
                await refresh().catch(() => {});
                throw new Error(selection ? '판매가 종료된 상품입니다.' : '예매가 마감되었습니다. 다른 상영 시간을 선택해 주세요.');
            }
            if (failure.code === 'OUT_OF_STOCK') {
                keys.current = {};
                setSeat(null);
                setQuantity(1);
                if (!selection) setSeats((await commerce.items(eventId)).items);
                await refresh();
            }
            throw failure;
        } finally { waiting.current = null; }
    }
    function proceed() {
        if (!me?.username) { setStage('login'); return; }
        run(() => reserve(me));
    }

    const progress = notice && <div className="queue-progress">
        <span role="status">{notice}</span>
        {notice.startsWith('대기 순번') && <button className="quiet" onClick={() => {
            waiting.current = null;
            setNotice('대기 중단 중…');
        }}>대기 중단</button>}
    </div>;
    const title = selection ? selection.name : product.title;
    const schedule = show && dateLabel(show.day) + ' ' + show.time + ' · ' + show.auditorium;
    const photo = selection && <ItemPhoto className="market-order-photo" src={selection.imageUrl} alt={selection.name}
        fallback={stage === 'select' ? <Icon name="bag" size={70}/> : null}/>;
    function selectQuantity(n) {
        setQuantity(n);
        keys.current = {};
    }
    if (selection && stage === 'select') return <main className="wrap page market-item">
        <button className="back" disabled={busy} onClick={back}><Icon name="left" size={16}/>상품 목록</button>
        <div className="market-detail-grid">
            <div className="market-showcase">{photo}</div>
            <section className="market-offer">
                <p>{selection.eventTitle}</p>
                <h1>{title}</h1>
                <strong>{money(item?.unitPrice ?? selection.unitPrice)}</strong>
                {selection.description && <p className="market-description">{selection.description}</p>}
                <div className="market-quantity">
                    {quantityLimit > 0 ? <>
                        <div><b>수량</b><small>주문당 최대 {quantityLimit.toLocaleString()}개</small></div>
                        <div className="market-stepper">
                            <button aria-label="수량 줄이기" disabled={busy || quantity <= 1} onClick={() => selectQuantity(quantity-1)}>−</button>
                            <input type="number" min="1" max={quantityLimit} value={quantity || ''} aria-label="수량" disabled={busy}
                                onChange={e => selectQuantity(Number(e.target.value))}/>
                            <button aria-label="수량 늘리기" disabled={busy || quantity >= quantityLimit} onClick={() => selectQuantity(quantity+1)}>+</button>
                        </div>
                    </> : <b>{selection.open ? '품절된 상품입니다.' : '현재 판매 기간이 아닙니다.'}</b>}
                </div>
                {quantityLimit > 0 && <div className="market-amount">
                    <span>총 결제 금액</span><strong>{money(amount)}</strong>
                </div>}
                <button className="primary" disabled={busy || !Number.isInteger(quantity) || quantity < 1 || quantity > quantityLimit}
                    onClick={proceed}><Icon name="bag" size={19}/>결제로 이동</button>
                {progress}
                {error && <p className="error" role="alert">{error}</p>}
            </section>
        </div>
    </main>;

    return <main className="wrap page checkout">
        <button className="back quiet" disabled={busy} onClick={back}><Icon name="left" size={16}/>{selection ? '판매 목록' : '영화 상세'}</button>
        <h1>{selection ? '상품 구매' : '영화 예매'}</h1>
        <div className="checkout-grid"><div className="panel">
        {stage === 'select' && <>
            <h2>상영 시간과 좌석</h2>
            <Dates days={days} day={day} disabled={busy} select={value => { setDay(value); setShow(null); setSeat(null); setSeats([]); keys.current = {}; }} />
            <div className="slots">{currentShows.map(session => <button className={show?.eventId === session.eventId ? 'chosen' : ''}
                key={session.eventId} disabled={busy || !canBuy(session)} onClick={() => run(async () => {
                    setShow(session); setSeat(null); setSeats([]); keys.current = {};
                    setSeats((await commerce.items(session.eventId)).items);
                })}><strong>{session.time}</strong><small>{session.auditorium} · {stateLabel(session) ?? session.available + '석'}</small></button>)}</div>
            {!currentShows.length && <p className="muted">선택한 날짜에는 상영 일정이 없습니다.</p>}
            {show && seats.length > 0 && <>
                <div className="screen">SCREEN</div><div className="seats" aria-label="좌석">
                    {seats.map(seat => <button type="button" key={seat.id} disabled={seat.availableQty < 1 || busy}
                        className={item?.id === seat.id ? 'chosen' : ''} aria-pressed={item?.id === seat.id}
                        onClick={() => { setSeat(seat); keys.current = {}; }}>{seat.name}</button>)}
                </div>
                <div className="seat-guide"><span>선택 가능</span><span>선택 좌석</span><span>선택 불가</span></div>
            </>}
            <button className="primary" disabled={!item || busy}
                onClick={proceed}>결제로 이동</button>
        </>}
        {stage === 'login' && <Login commerce={commerce} close={() => setStage('select')} login={async (username, password) => {
            const session = await login(username, password);
            setStage('select');
            await run(() => reserve(session));
        }} />}

        {progress}
        {error && <p className="error" role="alert">{error}</p>}
        </div>
        <aside className="summary">{selection ? photo : <Artwork movie={product} />}<div>
            <h2>{title}</h2>
            <p className="muted">{selection ? selection.eventTitle : schedule ?? '상영 시간 선택'}</p>
            {item && <p>{selection ? quantity + '개' : item.name + ' · 1매'}</p>}
            <div className="total"><span>결제 금액</span><strong>{money(amount)}</strong></div>
        </div></aside></div>
    </main>;
}
