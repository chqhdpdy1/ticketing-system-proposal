import React, { useEffect, useId, useRef, useState } from 'react';
import { sales, siteSales, request } from '../api';

const money = value => new Intl.NumberFormat('ko-KR').format(value) + '원';
const dateLabel = day => new Intl.DateTimeFormat('ko-KR', { month: 'long', day: 'numeric', weekday: 'short', timeZone: 'Asia/Seoul' }).format(new Date(day + 'T12:00:00+09:00'));
const koreanDay = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Seoul' }).format(new Date());
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
const canBuy = item => item?.open && item.available > 0;
const stateLabel = item => canBuy(item) ? null : item?.open ? '품절' : '판매 종료';

function useRoute(home, salesEnabled) {
    function read() {
        return { slug: location.pathname.slice(home.length + 1).split('/')[0],
            checkout: salesEnabled && location.search === '?checkout' };
    }
    const [route, update] = useState(read);
    useEffect(() => {
        const restore = () => update(read());
        window.addEventListener('popstate', restore);
        return () => window.removeEventListener('popstate', restore);
    }, [home, salesEnabled]);
    function go(path) {
        history.pushState(null, '', path);
        update(read());
        window.scrollTo(0, 0);
    }
    return [route, go];
}

function Artwork({ index, className = '' }) {
    return <div aria-hidden="true" className={'art art-' + index + ' ' + className} />;
}

export default function Cinema({ previewCatalog = null, publishedCatalog = null }) {
    const providedCatalog = previewCatalog ?? publishedCatalog;
    const siteSlug = providedCatalog?.site.slug ?? 'cinema';
    const home = publishedCatalog ? '/s/' + siteSlug : '/cinema';
    const salesEnabled = !previewCatalog;
    const commerce = siteSales(siteSlug);
    const [route, go] = useRoute(home, salesEnabled);
    const [catalog, setCatalog] = useState(providedCatalog);
    const [day, setDay] = useState(koreanDay);
    const [me, setMe] = useState(null);
    const [error, setError] = useState('');
    const [accountMode, setAccountMode] = useState(null);
    const accountDialog = useRef(null);

    useEffect(() => {
        const dialog = accountDialog.current;
        if (accountMode && !dialog.open) {
            dialog.showModal();
            dialog.querySelector('input[name="username"]').focus();
        }
        if (!accountMode && dialog.open) dialog.close();
    }, [accountMode]);

    async function refresh() {
        const data = await request('/api/sites/' + encodeURIComponent(siteSlug) + '/catalog');
        setCatalog(data);
    }
    useEffect(() => {
        if (!salesEnabled) return;
        sales.me().then(setMe).catch(() => {});
    }, [salesEnabled]);
    const siteName = catalog?.site?.name ?? '스텔라 시네마';
    useEffect(() => { document.title = siteName + (previewCatalog ? ' · 초안 미리보기' : ' · 영화 예매'); }, [siteName, previewCatalog]);
    useEffect(() => {
        if (!salesEnabled) return;
        refresh().catch(failure => setError(failure.message));
    }, [route.slug, route.checkout, salesEnabled, siteSlug]);
    const sessions = catalog?.sessions ?? [];
    const days = [...new Set(sessions.map(show => show.day))].filter(value => value >= koreanDay());
    const activeDay = days.includes(day) ? day : days[0] ?? day;
    const items = catalog?.movies ?? [];
    const visible = items.filter(movie => sessions.some(show => show.slug === movie.slug && show.day === activeDay));
    const selected = previewCatalog ? undefined : items.find(item => item.slug === route.slug);
    const shows = selected ? sessions.filter(show => show.slug === selected.slug && show.day >= koreanDay()) : [];
    const selectedShows = shows.filter(show => show.day === activeDay);
    const availability = summarize(selectedShows);
    const path = selected ? home + '/' + selected.slug : home;
    const login = async (username, password) => {
        const current = me ?? await sales.me();
        await sales.login(username, password, current);
        const loggedIn = await sales.me();
        setMe(loggedIn);
        setAccountMode(null);
        return loggedIn;
    };
    function navigate(event, url) {
        event.preventDefault();
        go(url);
    }
    return <div className="site cinema">
        <header className="top">
            <div className="wrap bar">
                {previewCatalog ? <span className="brand">{siteName}</span>
                    : <a className="brand" href={home} onClick={event => navigate(event, home)}>{siteName}</a>}
                {previewCatalog ? <nav aria-label="미리보기"><a href={'/admin?site=' + siteSlug}>사이트 관리로 돌아가기</a></nav> : <nav aria-label="현재 사이트">
                    <a href={home} onClick={event => navigate(event, home)}>상영작</a>
                </nav>}
                {salesEnabled && <div className="account account-actions">
                    {me?.username ? <button className="quiet" type="button" disabled={route.checkout}
                        onClick={() => sales.logout(me).then(sales.me).then(setMe).catch(failure => setError(failure.message))}>
                        {me.username} · 로그아웃
                    </button> : <>
                        <button className="quiet" type="button" onClick={() => setAccountMode('login')}>로그인</button>
                        <button className="primary" type="button" onClick={() => setAccountMode('register')}>회원가입</button>
                    </>}
                </div>}
            </div>
        </header>
        {previewCatalog && <p className="preview-banner">초안 미리보기 · 예매할 수 없습니다.</p>}
        {error && <p className="wrap error" role="alert">{error}</p>}
        {!catalog && !error && <p className="wrap page" role="status">목록을 불러오는 중입니다.</p>}
        {catalog && (previewCatalog || !route.slug) && <>
            <section className="hero">
                {visible[0] && <Artwork index={visible[0].artwork} className="hero-art" />}
                <div className="wrap hero-copy">
                    <p className="eyebrow">NOW SHOWING</p>
                    <h1>지금 상영 중</h1>
                    <p>{catalog.site.description}</p>
                    <a className="primary" href="#catalog">상영작 보기</a>
                </div>
            </section>
            <section id="catalog" className="wrap section">
                <div className="section-head"><h2>상영작</h2><span>인기순</span></div>
                <Dates days={days} day={activeDay} select={setDay} />
                <div className="cards">{visible.map(item => {
                    const status = summarize(sessions.filter(show => show.slug === item.slug && show.day === activeDay));
                    const Card = previewCatalog ? 'article' : 'a';
                    return <Card className="card" href={previewCatalog ? undefined : home + '/' + item.slug} key={item.slug}
                        onClick={previewCatalog ? undefined : event => navigate(event, home + '/' + item.slug)}>
                        <Artwork index={item.artwork} /><div className="card-body">
                            <h3>{item.title}</h3>
                            <p>{item.genre + ' · ' + item.minutes + '분'}</p>
                            <div className="card-foot"><strong>{salesEnabled ? stateLabel(status) ?? '예매 가능' : '상영 일정'}</strong>
                                {!previewCatalog && <span>상세 보기 →</span>}</div>
                        </div>
                    </Card>;
                })}</div>
                {visible.length === 0 && <p className="muted">표시할 항목이 없습니다.</p>}
            </section>
        </>}
        {!previewCatalog && catalog && route.slug && !selected && <section className="wrap page"><h1>항목을 찾을 수 없습니다</h1><a href={home}>목록으로 돌아가기</a></section>}
        {selected && !route.checkout && <section className="wrap page">
            <a className="back" href={home} onClick={event => navigate(event, home)}>← 상영작 목록</a>
            <div className="detail">
                <Artwork index={selected.artwork} />
                <div className="detail-copy">
                    <p className="eyebrow">{selected.genre}</p>
                    <h1>{selected.title}</h1>
                    <p className="muted">{selected.minutes + '분 · ' + selected.rating + ' 관람가'}</p>
                    <h2>줄거리</h2>
                    <p>{selected.synopsis ?? selected.description}</p>
                    <Dates days={days} day={activeDay} select={setDay} />
                    <button className="primary" disabled={!salesEnabled || !canBuy(availability)} onClick={() => go(path + '?checkout')}>
                        {salesEnabled ? stateLabel(availability) ?? '예매하기' : '예매 준비 중'}
                    </button>
                </div>
            </div>
        </section>}
        {selected && route.checkout && <Checkout key={selected.slug} product={selected} shows={shows}
            commerce={commerce} day={activeDay} setDay={setDay} me={me} login={login} refresh={refresh} back={() => go(path)} />}
        <dialog className="account-dialog" ref={accountDialog} aria-labelledby="storefront-account-title"
            onCancel={event => { event.preventDefault(); setAccountMode(null); }}>
            {accountMode && <Login login={login} commerce={commerce} initialMode={accountMode} headingId="storefront-account-title"
                close={() => setAccountMode(null)} />}
        </dialog>
        <footer><div className="wrap">{siteName} {salesEnabled && <span>· 결제 및 발급 시연</span>}</div></footer>
    </div>;
}

function summarize(shows) {
    return {
        open: shows.some(show => show.open),
        available: shows.filter(show => show.open).reduce((sum, show) => sum + show.available, 0)
    };
}

function Dates({ days, day, select }) {
    return <div className="dates" aria-label="상영 날짜">
        {days.map(value => <button type="button" key={value} aria-pressed={day === value}
            className={day === value ? 'chosen' : ''} onClick={() => select(value)}>
            {dateLabel(value)}{value === koreanDay() && <small>오늘</small>}
        </button>)}
    </div>;
}

export function Login({ login, commerce, close, initialMode = 'login', headingId }) {
    const [error, setError] = useState('');
    const [fieldError, setFieldError] = useState(null);
    const [notice, setNotice] = useState('');
    const [busy, setBusy] = useState(false);
    const [register, setRegister] = useState(initialMode === 'register');
    const [visible, setVisible] = useState(false);
    const [username, setUsername] = useState('');
    const hintId = useId();
    const usernameInput = useRef(null);
    const passwordInput = useRef(null);

    function clearErrors() {
        setError('');
        setFieldError(null);
    }

    function changeMode(next) {
        setRegister(next);
        setVisible(false);
        clearErrors();
        setNotice('');
        usernameInput.current.focus();
    }

    return <form className="account-form" onSubmit={async event => {
        event.preventDefault();
        const data = new FormData(event.currentTarget);
        const password = data.get('password');
        clearErrors();
        setNotice('');
        const passwordTooLong = register && new TextEncoder().encode(password).length > 72;
        if (register && (!password.trim() || passwordTooLong)) {
            setFieldError('password');
            setError(passwordTooLong ? '비밀번호가 너무 길어요. 조금 더 짧게 입력해 주세요.'
                : '공백만으로는 비밀번호를 만들 수 없어요.');
            passwordInput.current.focus();
            return;
        }
        if (register && password !== data.get('confirmation')) {
            setFieldError('confirmation');
            setError('비밀번호가 일치하지 않습니다.');
            event.currentTarget.elements.confirmation.focus();
            return;
        }
        setBusy(true);
        let created = false;
        try {
            if (register) {
                await commerce.register(username, password, await sales.me());
                created = true;
            }
            await login(username, password);
        }
        catch (failure) {
            if (created) {
                changeMode(false);
                setNotice('가입이 완료되었습니다. 비밀번호를 입력해 로그인해 주세요.');
            } else {
                if (failure.code === 'USERNAME_TAKEN') {
                    setFieldError('username');
                    usernameInput.current.focus();
                }
                setError(failure.message);
            }
        }
        finally { setBusy(false); }
    }}>
        <div className="account-form-header">
            <h2 id={headingId}>{register ? '회원가입' : '로그인'}</h2>
            {close && <button type="button" className="account-close" aria-label="닫기" onClick={close}>×</button>}
        </div>
        <div className="account-fields">
            <label>아이디
                <input ref={usernameInput} name="username" value={username} onChange={event => { setUsername(event.target.value); clearErrors(); }}
                    autoComplete="username" autoCapitalize="none" spellCheck={false} required
                    pattern={register ? '[a-z][a-z0-9_]{2,31}' : undefined}
                    aria-invalid={fieldError === 'username'} aria-describedby={register ? hintId + '-username' : undefined} />
                {register && <small id={hintId + '-username'}>3~32자로 입력해 주세요. 첫 글자는 영문 소문자, 나머지는 소문자·숫자·밑줄(_)을 쓸 수 있어요.</small>}
            </label>
            <label key={register ? 'new-password' : 'current-password'}>비밀번호
                <input ref={passwordInput} name="password" type={visible ? 'text' : 'password'}
                    autoComplete={register ? 'new-password' : 'current-password'} onChange={clearErrors}
                    minLength={register ? 8 : undefined} required aria-invalid={fieldError === 'password'}
                    aria-describedby={register ? hintId + '-password' : undefined} />
                {register && <small id={hintId + '-password'}>비밀번호는 8자 이상으로 만들어 주세요.</small>}
            </label>
            {register && <label>비밀번호 확인
                <input name="confirmation" type={visible ? 'text' : 'password'} autoComplete="new-password"
                    onChange={clearErrors} required aria-invalid={fieldError === 'confirmation'} />
            </label>}
            <label className="account-visibility"><input type="checkbox" checked={visible}
                onChange={event => setVisible(event.target.checked)} />비밀번호 표시</label>
        </div>
        {notice && <p className="muted" role="status">{notice}</p>}
        {error && <p className="account-error" role="alert">{error}</p>}
        <button className="primary account-submit" disabled={busy}>
            {busy ? '처리 중…' : register ? '가입하고 로그인' : '로그인'}
        </button>
        <div className="account-switch">
            <span>{register ? '이미 계정이 있나요?' : '아직 계정이 없나요?'}</span>
            <button type="button" disabled={busy} onClick={() => changeMode(!register)}>
                {register ? '로그인' : '회원가입'}
            </button>
        </div>
    </form>;
}

export function Checkout({ product, shows = [], day, setDay, me, login, refresh, back, commerce, selection }) {
    const [show, setShow] = useState(null);
    const [seats, setSeats] = useState([]);
    const [item, setItem] = useState(selection ?? null);
    const [quantity, setQuantity] = useState(1);
    const [stage, setStage] = useState('select');
    const [hold, setHold] = useState(null);
    const [payment, setPayment] = useState(null);
    const [result, setResult] = useState(null);
    const [notice, setNotice] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const keys = useRef({});
    const eventId = selection?.eventId ?? show?.eventId;
    const itemId = item?.id;
    const amount = (item?.unitPrice ?? 0) * quantity;
    const quantityLimit = Math.min(item?.availableQty ?? 0, item?.maxPerOrder ?? 0);
    const currentShows = shows.filter(session => session.day === day);
    const days = [...new Set(shows.map(session => session.day))];

    function key(name) { return keys.current[name] ??= crypto.randomUUID(); }
    async function run(work) {
        setBusy(true); setError('');
        try { await work(); }
        catch (failure) { setError(failure.message); }
        finally { setBusy(false); setNotice(''); }
    }
    useEffect(() => {
        if (!payment) return;
        let active = true;
        const poll = async () => {
            try {
                const value = await commerce.fulfillment(payment.orderId);
                if (active && value.code) { setResult(value); clearInterval(timer); }
            } catch (failure) { if (active) setError(failure.message); }
        };
        const timer = setInterval(poll, 1000);
        poll();
        return () => { active = false; clearInterval(timer); };
    }, [payment]);
    useEffect(() => {
        if (stage !== 'payment' || !hold) return;
        const timer = setTimeout(() => {
            setStage('select');
            setHold(null);
            setError('선점이 만료되었습니다. 다시 선택하세요.');
            keys.current = {};
            refresh().catch(() => {});
        }, Math.max(0, Date.parse(hold.expiresAt) - Date.now()) + 1000);
        return () => clearTimeout(timer);
    }, [hold, stage]);

    async function reserve(session) {
        setNotice('대기열 입장 중');
        let queue = await commerce.queue(eventId, session);
        for (let attempt = 0; queue.status === 'WAITING' && attempt < 45; attempt++) {
            setNotice('대기 순번 ' + queue.position + '번');
            await pause(1000);
            queue = await commerce.queueStatus(eventId);
        }
        if (!queue.leaseToken) throw new Error('입장 시간이 지나 다시 시도해야 합니다.');
        try {
            const acquired = await commerce.hold(eventId, itemId, quantity, session, queue.leaseToken, key('hold'));
            setHold(acquired);
            setStage('payment');
        } catch (failure) {
            if (failure.code === 'OUT_OF_STOCK' || failure.code === 'EVENT_CLOSED') {
                keys.current = {};
                setStage('select');
                const items = (await commerce.items(eventId)).items;
                setItem(selection ? items.find(entry => entry.id === selection.id) ?? null : null);
                setQuantity(1);
                setSeats(items);
                await refresh();
            }
            throw failure;
        }
    }
    function proceed() {
        if (!me?.username) { setStage('login'); return; }
        run(() => reserve(me));
    }
    async function pay() {
        try {
            const order = await commerce.order(hold.holdId, me, key('order'));
            const paid = await commerce.pay(order.orderId, 'APPROVED', me, key('pay'));
            if (paid.status !== 'PAID') throw Object.assign(new Error('선점 시간이 지나 결제를 완료할 수 없습니다.'), { code: 'HOLD_EXPIRED' });
            setPayment(paid);
            setStage('done');
            refresh().catch(() => {});
        } catch (failure) {
            if (failure.code === 'HOLD_EXPIRED' || failure.code === 'HOLD_INACTIVE') {
                keys.current = {};
                setHold(null);
                setStage('select');
            }
            throw failure;
        }
    }

    return <section className="wrap page checkout">
        <button className="back quiet" disabled={busy} onClick={() => {
            if (hold && !payment) run(async () => { await commerce.release(hold.holdId, me); back(); await refresh(); });
            else back();
        }}>{selection ? '← 판매 목록' : '← 영화 상세'}</button>
        <h1>{selection ? '상품 구매' : '영화 예매'}</h1>
        <div className="checkout-grid"><div className="panel">
        {stage === 'select' && <>
            {selection ? <>
                <h2>{selection.name}</h2>
                <p className="muted">{quantityLimit > 0 ? '구매 가능 수량 ' + quantityLimit + '개' : '구매할 수 있는 재고가 없습니다.'}</p>
                <label>수량<input type="number" min="1" max={quantityLimit} value={quantity || ''}
                    disabled={busy || quantityLimit < 1} onChange={event => {
                        setQuantity(Number(event.target.value)); keys.current = {};
                    }} /></label>
            </> : <>
            <h2>상영 시간과 좌석</h2>
            <Dates days={days} day={day} select={value => { setDay(value); setShow(null); setItem(null); setSeats([]); keys.current = {}; }} />
            <div className="slots">{currentShows.map(session => <button className={show?.eventId === session.eventId ? 'chosen' : ''}
                key={session.eventId} disabled={busy || !canBuy(session)} onClick={() => run(async () => {
                    setShow(session); setItem(null); setSeats([]); keys.current = {};
                    setSeats((await commerce.items(session.eventId)).items);
                })}><strong>{session.time}</strong><small>{session.auditorium} · {stateLabel(session) ?? session.available + '석'}</small></button>)}</div>
            {show && seats.length > 0 && <>
                <div className="screen">SCREEN</div><div className="seats" aria-label="좌석">
                    {seats.map(seat => <button type="button" key={seat.id} disabled={seat.availableQty < 1 || busy}
                        className={item?.id === seat.id ? 'chosen' : ''} aria-pressed={item?.id === seat.id}
                        onClick={() => { setItem(seat); keys.current = {}; }}>{seat.name}</button>)}
                </div>
            </>}
            </>}
            <button className="primary" disabled={!item || busy || (selection && (!Number.isInteger(quantity) || quantity < 1 || quantity > quantityLimit))}
                onClick={proceed}>결제로 이동</button>
        </>}
        {stage === 'login' && <Login commerce={commerce} close={() => setStage('select')} login={async (username, password) => {
            const session = await login(username, password);
            setStage('select');
            await run(() => reserve(session));
        }} />}
        {stage === 'payment' && <>
            <h2>결제</h2>
            <p className="muted">선점 만료 {new Date(hold.expiresAt).toLocaleTimeString('ko-KR')}</p>
            <button className="primary" disabled={busy} onClick={() => run(pay)}>시연 결제 · {money(hold.amount)}</button>
        </>}
        {stage === 'done' && <div className="confirmation" role="status">
            <h2>{result ? (selection ? '상품 수령증 발급 완료' : '영화 티켓 발급 완료') : '결제 완료 · 발급 중'}</h2>
            {result && <><p>{result.payload.quantity}개 · {money(result.payload.amount)}</p><code>{result.code}</code></>}
        </div>}
        {notice && <p className="muted" role="status">{notice}</p>}
        {error && <p className="error" role="alert">{error}</p>}
        </div>
        <aside className={selection ? 'panel' : 'summary'}>{!selection && <Artwork index={product.artwork} />}<div>
            <h2>{selection ? selection.eventTitle : product.title}</h2>
            {!selection && <p className="muted">{show ? dateLabel(day) + ' ' + show.time + ' · ' + show.auditorium : '상영 시간 선택'}</p>}
            {item && <p>{item.name} · {selection ? quantity + '개' : '1석'}</p>}
            <div className="total"><span>결제 금액</span><strong>{money(hold?.amount ?? amount)}</strong></div>
        </div></aside></div>
    </section>;
}
