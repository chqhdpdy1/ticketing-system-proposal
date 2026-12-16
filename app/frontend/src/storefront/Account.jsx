import React, { useEffect, useId, useMemo, useRef, useState } from 'react';
import { siteSales, sales } from '../api';
import { Artwork, Icon, ItemPhoto, METHODS, money } from './Display';

function readLocation() {
    const query = new URLSearchParams(location.search);
    const account = query.get('account');
    return {
        slug: location.pathname.split('/').at(-1),
        hold: query.get('hold'),
        receipt: query.get('receipt'),
        checkout: query.has('checkout'),
        schedule: query.has('schedule'),
        item: query.get('item'),
        account: ['profile', 'tickets', 'orders'].includes(account) ? account : null
    };
}

export function useShopper(slug, home, preview) {
    const commerce = useMemo(() => siteSales(slug), [slug]);
    const [route, setRoute] = useState(readLocation);
    const [me, setMe] = useState(null);
    const [error, setError] = useState('');
    const [mode, setMode] = useState(null);
    const [locked, setLocked] = useState(false);

    useEffect(() => {
        const restore = () => setRoute(readLocation());
        window.addEventListener('popstate', restore);
        return () => window.removeEventListener('popstate', restore);
    }, []);
    useEffect(() => {
        if (preview || !slug) return;
        let active = true;
        commerce.me().then(value => { if (active) setMe(value); })
            .catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [commerce, preview, slug]);

    function go(url, replace = false) {
        if (replace) history.replaceState(null, '', url);
        else history.pushState(null, '', url);
        setRoute(readLocation());
        window.scrollTo(0, 0);
    }
    function account(page, replace) {
        go(home + '?account=' + page, replace);
    }
    async function login(username, password) {
        await commerce.login(username, password, await commerce.me());
        const session = await commerce.me();
        setMe(session);
        setError('');
        setMode(null);
        return session;
    }
    async function logout() {
        try {
            await commerce.logout(me);
            setMe(null);
            setError('');
            go(home, true);
            setMe(await commerce.me());
        } catch (failure) { setError(failure.message); }
    }
    return { commerce, route, home, me, setMe, mode, setMode, login, logout, locked, setLocked, account, go, error };
}

export function AccountMenu({ shopper }) {
    const { me, commerce, login, logout, mode, setMode, account, locked } = shopper;
    const dialog = useRef(null);
    useEffect(() => {
        if (mode) {
            dialog.current.showModal();
            dialog.current.querySelector('[name=username]').focus();
        } else dialog.current.close();
    }, [mode]);

    return <div className="account account-actions">
        {me?.username ? <>
            <button className="account-link" disabled={locked} onClick={() => account('profile')}><Icon name="user" />내 정보</button>
            <button className="logout" disabled={locked} onClick={logout}>로그아웃</button>
        </> : <>
            <button className="account-link" disabled={locked} onClick={() => setMode('login')}>로그인</button>
            <button className="signup" disabled={locked} onClick={() => setMode('register')}>회원가입</button>
        </>}
        <dialog className="account-dialog" ref={dialog} aria-labelledby="storefront-account-title"
            onCancel={() => setMode(null)}>
            {mode && <Login login={login} commerce={commerce} initialMode={mode} headingId="storefront-account-title"
                close={() => setMode(null)} />}
        </dialog>
    </div>;
}

export function Login({ login, commerce, close, initialMode = 'login', headingId, loginOnly = false }) {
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
        {!loginOnly && <div className="account-switch">
            <span>{register ? '이미 계정이 있나요?' : '아직 계정이 없나요?'}</span>
            <button type="button" disabled={busy} onClick={() => changeMode(!register)}>
                {register ? '로그인' : '회원가입'}
            </button>
        </div>}
    </form>;
}

const fullDay = value => value ? new Date(value).toLocaleDateString('ko-KR',
    { timeZone: 'Asia/Seoul', year: 'numeric', month: 'long', day: 'numeric' }) : '날짜 미기록';
export const when = value => value ? new Date(value).toLocaleString('ko-KR', {
    timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
}) : '날짜 미기록';
const paidLabel = { PAID: '결제 완료', CANCELLED: '취소', PENDING: '결제 대기', FAILED: '결제 실패', EXPIRED: '만료' };
const labels = cinema => ({
    profile: '내 정보', tickets: cinema ? '내 티켓함' : '내 구매함', orders: cinema ? '예매·결제 내역' : '결제 내역'
});

export function MyAccount({ shopper, cinema: cinemaSite, siteName, closed = false }) {
    const { account, commerce, me, setMe, home, go, route, setMode } = shopper;
    const [data, setData] = useState(null);
    const [error, setError] = useState('');
    const [reload, setReload] = useState(0);
    const cinema = cinemaSite ?? (data?.templateKey === 'cinema');
    const sections = labels(cinema);
    const tab = route.account ?? 'profile';
    const icon = cinema ? 'ticket' : 'bag';

    useEffect(() => {
        if (!me?.username) return;
        let active = true;
        let timer;
        let attempts = 0;
        async function load() {
            try {
                const response = await commerce.account();
                if (!active) return;
                if (response.username !== me.username) {
                    setData(null);
                    setMe(await commerce.me());
                    return;
                }
                setError('');
                setData(response);
                if (response.orders.some(o => o.status === 'PAID' && o.fulfillmentStatus === 'PENDING') && ++attempts < 12)
                    timer = setTimeout(load, 1800);
            } catch (failure) {
                if (!active) return;
                if (failure.status === 401) {
                    setData(null);
                    setMe({ username: '' });
                } else setError(failure.message);
            }
        }
        load();
        return () => { active = false; clearTimeout(timer); };
    }, [commerce, me, reload, setMe, tab]);

    const orders = data?.orders ?? [];
    const purchases = orders.filter(order => order.status === 'PAID');
    const rows = tab === 'tickets' ? purchases : orders;
    const showList = () => go(home);

    return <main className="wrap page my-account">
        {!closed && <button className="back" onClick={showList}><Icon name="left" size={16} />{cinema ? '상영작 목록' : '판매 목록'}</button>}
        <h1>{sections[tab]}</h1>
        {!me ? <p role="status">계정을 확인하고 있습니다.</p> : !me.username ?
            <div className="empty"><p>로그인 후 이용할 수 있어요.</p><button className="primary" onClick={() => setMode('login')}>로그인</button></div>
            : <>
            <nav className="account-nav" aria-label="내 정보 메뉴">
                {Object.entries(sections).map(([key, label]) => <button key={key} aria-current={key === tab ? 'page' : undefined}
                    onClick={() => account(key)}>{label}</button>)}
            </nav>
            {error && <p className="error" role="alert">{error} <button className="quiet" onClick={() => setReload(n => n+1)}>다시 시도</button></p>}
            {!data ? !error && <p role="status">내역을 불러오고 있습니다.</p> : tab === 'profile' ?
                <section className="profile-overview">
                    <div className="profile-card">
                        <div className="user-emblem"><Icon name="user" size={30}/></div>
                        <div><p className="muted">{siteName} · {data.role === 'ADMIN' ? '관리자' : '회원'}</p>
                            <h2>{data.username}</h2>
                            <p>가입일　{fullDay(data.joinedAt)}</p></div>
                    </div>
                    <div className="account-links">
                        <button onClick={() => account('tickets')}><Icon name={icon}/><span>{sections.tickets}</span>
                            <b>{purchases.reduce((sum, o) => sum + o.quantity, 0)}{cinema ? '매' : '개'}</b><Icon name="right" size={16}/></button>
                        <button onClick={() => account('orders')}><Icon name="card"/><span>{sections.orders}</span>
                            <b>{orders.length}건</b><Icon name="right" size={16}/></button>
                    </div>
                </section>
                : !rows.length ? <div className="empty"><Icon name={icon} size={40} />
                    <p>{tab === 'orders' ? '아직 결제 내역이 없습니다.' : cinema ? '아직 예매한 티켓이 없습니다.' : '아직 구매한 상품이 없습니다.'}</p>
                    {!closed && <button className="primary" onClick={showList}>{cinema ? '상영작 보기' : '상품 보기'}</button>}</div>
                : <section className="purchase-list" aria-label={sections[tab]}>
                    {rows.map(order => tab === 'tickets'
                        ? <Purchase key={order.orderId} order={order} cinema={cinema} refresh={() => setReload(n => n + 1)} />
                        : <OrderRow key={order.orderId} order={order} cinema={cinema} />)}
                </section>}
        </>}
    </main>;
}

function Purchase({ order, cinema, refresh }) {
    const issued = order.fulfillmentStatus === 'ISSUED';
    const failed = order.fulfillmentStatus === 'FAILED';
    const past = cinema && order.startsAt && new Date(order.startsAt).getTime() <= Date.now();
    return <article className="owned">
        {cinema ? <Artwork movie={order} /> : <ItemPhoto className="parcel" src={order.imageUrl} alt=""
            fallback={<div className="parcel"><Icon name="bag" size={38} /></div>}/>}
        <div className="owned-main">
            <span className="issue-label">{failed ? '발급 확인 필요' : !issued ? '발급 중' : past ? '지난 상영' : cinema ? '예매 완료' : '구매 완료'}</span>
            <h2>{order.title} <span>{order.quantity}{cinema ? '매' : '개'}</span></h2>
            {cinema && <p>{when(order.startsAt)} · {order.auditorium} · <strong>{order.seatCode}</strong></p>}
            <p className="muted">{!cinema && when(order.paidAt ?? order.issuedAt ?? order.orderedAt) + ' · '}{money(order.amount)}</p>
        </div>
        <div className="issue">
            {issued && order.code ? <details><summary>{cinema ? '티켓 번호 보기' : '수령증 보기'}</summary><code>{order.code}</code></details>
                : failed ? <p>발급 상태를 운영자에게 문의해 주세요.</p> : <button className="quiet" onClick={refresh}>발급 상태 확인</button>}
        </div>
    </article>;
}

function OrderRow({ order, cinema }) {
    return <article className="order-row">
        {!cinema && <ItemPhoto className="market-receipt" src={order.imageUrl} alt=""/>}
        <div>
            <p className="muted">{when(order.paidAt ?? order.issuedAt ?? order.orderedAt)}</p>
            <h2>{order.title} <span>{order.quantity}{cinema ? '매' : '개'}</span></h2>
            {cinema && <p>{when(order.startsAt)} · {order.auditorium} · {order.seatCode}</p>}
        </div>
        <div className="order-price">
            <span className={order.status === 'PAID' ? 'issue-label' : 'muted'}>{paidLabel[order.status] ?? order.status}</span>
            <strong>{money(order.amount)}</strong>
            <p>{METHODS[order.paymentMethod] ?? (order.status === 'PAID' ? '시연 결제' : '미결제')}</p>
        </div>
    </article>;
}
