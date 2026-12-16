import React, { useEffect, useState } from 'react';
import { when } from './Account';
import { Artwork, Icon, ItemPhoto, METHODS, money } from './Display';

function Countdown({ expiresAt }) {
    const [now, setNow] = useState(Date.now);
    useEffect(() => {
        const tick = setInterval(() => setNow(Date.now()), 1000);
        return () => clearInterval(tick);
    }, []);
    const left = Math.max(0, Math.ceil((Date.parse(expiresAt) - now) / 1000));
    return <span className="countdown"><Icon name="time" size={16} />남은 시간 {Math.floor(left/60)}:{String(left%60).padStart(2, '0')}</span>;
}

function PaymentMethods({ selected, change, busy, hold, confirm }) {
    const badges = { CARD: <Icon name="card" size={23}/>, NAVER_PAY: 'N', KAKAO_PAY: 'pay',
        TOSS_PAY: 't', ALIPAY: '支', BANK_TRANSFER: <Icon name="bank" size={23}/> };
    return <>
        <div className="payment-title"><h2 id="method-label">결제수단 선택</h2><Countdown expiresAt={hold.expiresAt} /></div>
        <div role="radiogroup" className="methods" aria-labelledby="method-label">
            {Object.entries(METHODS).map(([id, label]) =>
                <label className="method" key={id}>
                    <input type="radio" name="method" value={id} disabled={busy} checked={selected === id} onChange={() => change(id)} />
                    <span className={'payment-symbol ' + id} aria-hidden="true">{badges[id]}</span>
                    <span>{label}</span>
                    {selected === id && <i><Icon name="check" size={13} /></i>}
                </label>)}
        </div>
        <p className="demo-note">시연용 결제입니다. 실제로 청구되거나 외부 결제 앱이 열리지 않습니다.</p>
        <button className="primary payment-submit" disabled={busy} onClick={confirm}>
            {busy ? '결제 처리 중…' : money(hold.amount) + ' 결제하기'}
        </button>
    </>;
}

function Summary({ sale, cinema }) {
    return <>
        {cinema ? <Artwork movie={sale}/> :
            <ItemPhoto className="market-order-photo" src={sale.imageUrl} alt={sale.title}/>}
        <div>
            <h2>{sale.title} <span>· {sale.quantity}{cinema ? '매' : '개'}</span></h2>
            {cinema ? <p>{when(sale.startsAt)} · {sale.auditorium} · {sale.seatCode}</p> : <p>{sale.eventTitle}</p>}
            {sale.status === 'PAID' ? <p className="muted">{METHODS[sale.paymentMethod]} · {money(sale.amount)}</p>
                : <div className="total"><span>결제 금액</span><strong>{money(sale.amount)}</strong></div>}
        </div>
    </>;
}

function Receipt({ shopper, sale, cinema }) {
    return <main className="wrap page confirmation">
        <div className="confirmation-mark"><Icon name="check" size={32} /></div>
        <h1>결제 완료</h1>
        <div className="paid-product"><Summary sale={sale} cinema={cinema}/></div>
        <div className="confirmation-actions">
            <button className="primary" onClick={() => shopper.account('tickets', true)}>
                <Icon name={cinema ? 'ticket' : 'bag'}/>{cinema ? '내 티켓함' : '내 구매함'}
            </button>
            <button className="quiet" onClick={() => shopper.go(shopper.home, true)}>{cinema ? '상영작 보기' : '계속 쇼핑하기'}</button>
        </div>
    </main>;
}

function Payment({ shopper, hold, cinema, refresh }) {
    const { me, commerce, setLocked, go, home } = shopper;
    const [method, setMethod] = useState('CARD');
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    useEffect(() => {
        setLocked(true);
        return () => setLocked(false);
    }, [setLocked]);

    async function finish(cancel) {
        setBusy(true);
        setError('');
        try {
            if (cancel) {
                await commerce.release(hold.holdId, me);
                go(home, true);
            } else {
                const order = await commerce.order(hold.holdId, me, 'order-' + hold.holdId);
                const paid = await commerce.pay(order.orderId, method, me, 'pay-' + order.orderId + '-' + method);
                if (paid.status !== 'PAID') throw new Error('결제를 완료할 수 없습니다. 선점 상태를 확인해 주세요.');
                go(home + '?receipt=' + order.orderId, true);
            }
            refresh?.().catch(() => {});
        } catch (failure) {
            setError(failure.message);
        } finally { setBusy(false); }
    }

    return <main className="wrap page checkout">
        <button className="back quiet" disabled={busy} onClick={() => finish(true)}><Icon name="left" size={16}/>선점 취소</button>
        <h1>결제</h1>
        <div className="checkout-grid">
            <div className="panel">
                <PaymentMethods selected={method} change={setMethod} hold={hold} busy={busy} confirm={() => finish(false)}/>
                {error && <p className="error" role="alert">{error}</p>}
            </div>
            <aside className="summary"><Summary sale={hold} cinema={cinema}/></aside>
        </div>
    </main>;
}

// A hold belongs to a signed-in buyer. Never infer payment state from the public catalog.
export default function PaymentFlow({ shopper, refresh, children, preview }) {
    const { me, commerce, route, go, home } = shopper;
    const [result, setResult] = useState(null);
    const [revision, setRevision] = useState(0);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const reload = () => setRevision(value => value + 1);
    useEffect(() => {
        if (preview || !me?.username) return;
        let active = true;
        let timer;
        setError('');
        const load = route.receipt ? commerce.account : commerce.holds;
        load().then(data => {
            if (!active) return;
            if (data.username !== me.username) throw new Error('계정이 변경되었습니다. 새로고침해 주세요.');
            setResult({ route, me, data });
            const expiry = data.holds?.[0]?.expiresAt;
            if (expiry) timer = setTimeout(reload, Math.max(1000, Date.parse(expiry) - Date.now() + 100));
        }).catch(failure => {
            if (active) setResult({ route, me, failure });
        });
        return () => { active = false; clearTimeout(timer); };
    }, [commerce, route, me, preview, revision]);

    if (preview) return children;
    const current = result?.route === route && result.me === me ? result : null;
    const data = current?.data;
    const cinema = data?.templateKey === 'cinema';
    const holds = data?.holds ?? [];

    async function release(hold) {
        setBusy(true);
        try {
            await commerce.release(hold.holdId, me);
            reload();
            await refresh?.();
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }

    if (route.receipt || route.hold) {
        if (!me || (me.username && !current)) return <main className="wrap page" role="status">결제 정보를 확인하고 있습니다.</main>;
        const order = data?.orders?.find(o => o.orderId === route.receipt && o.status === 'PAID');
        if (order) return <Receipt shopper={shopper} sale={order} cinema={cinema}/>;
        const hold = holds.find(h => h.holdId === route.hold);
        if (hold) return <Payment key={hold.holdId} shopper={shopper} hold={hold} cinema={cinema} refresh={refresh}/>;
        return <main className="wrap page">
            <p role="alert">{!me.username ? '로그인 후 확인해 주세요.' : current.failure?.message ??
                (route.receipt ? '해당 결제 내역을 찾을 수 없습니다.' : '선점이 종료되었습니다. 결제 내역을 확인하거나 다시 선택해 주세요.')}</p>
            {current?.failure && <button className="quiet" onClick={reload}>다시 시도</button>}
            <button className="primary" onClick={() => go(home, true)}>홈으로</button>
        </main>;
    }
    return <>
        {holds.map(hold => <section key={hold.holdId} className="wrap pending-sale" aria-label="결제 대기">
            <div><strong>{hold.title} · {hold.quantity}{cinema ? '매' : '개'}</strong>
                {cinema && <small>{when(hold.startsAt)} · {hold.auditorium} · {hold.seatCode}</small>}
                <Countdown expiresAt={hold.expiresAt}/>
            </div>
            <button className="primary" disabled={shopper.locked || busy} onClick={() => go(home + '?hold=' + hold.holdId)}>결제 계속하기</button>
            <button className="quiet" disabled={shopper.locked || busy} onClick={() => release(hold)}>선점 취소</button>
        </section>)}
        {error && <p className="wrap error" role="alert">{error}</p>}
        {current?.failure && current.failure.status !== 404 && <div className="wrap queue-progress" role="alert">
            진행 중인 결제를 확인하지 못했습니다. <button className="quiet" onClick={reload}>다시 시도</button>
        </div>}
        {children}
    </>;
}
