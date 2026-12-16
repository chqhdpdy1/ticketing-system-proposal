import React, { useEffect, useId, useRef } from 'react';

const paths = {
    overview: 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
    schedule: 'M3 5h18v16H3z M8 3v4 M16 3v4 M3 10h18 M7 14h1m4 0h1m4 0h1 M7 17h1m4 0h1',
    products: 'M12 2 3 7v10l9 5 9-5V7z M3 7l9 5 9-5 M7.5 4.5l9 5M12 12v10',
    customers: 'M14 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0 M2 21v-2a4 4 0 0 1 4-4h8a4 4 0 0 1 4 4v2 M17 5a3.5 3.5 0 0 1 0 6.5 M19 15a4 4 0 0 1 3 4v2',
    orders: 'M6 3h12v18l-3-2-3 2-3-2-3 2z M9 8h6m-6 4h6m-6 4h3',
    audit: 'M3 12a9 9 0 1 0 2-5 M3 4v5h5M12 7v5l3 2',
    members: 'M12 2 4 5v6q0 7 8 11 8-4 8-11V5z M8 12l3 3 5-6',
    settings: 'M3 6h4m4 0h10M7 4h4v4H7z M3 12h11m4 0h3m-7-2h4v4h-4z M3 18h4m4 0h10m-14-2h4v4H7z',
    ticket: 'M3 6h18v4a2 2 0 0 0 0 4v4H3v-4a2 2 0 0 0 0-4z M14 6v2m0 3v2m0 3v2',
    money: 'M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2Z M2 10h20 M6 15h4',
    shop: 'M4 11v10h16V11 M3 11l2-8h14l2 8 M3 11q2.25 4 4.5 0 2.25 4 4.5 0 2.25 4 4.5 0 2.25 4 4.5 0 M10 21v-5h4v5',
    movie: 'M3 4h18v15H3z M3 9h18 M6 4l3 5m4-5 3 5 M9 22h6',
    external: 'M11 5H4v15h15v-7 M14 4h6v6 M20 4l-9 9',
    plus: 'M5 12h14 M12 5v14', close:'m6 6 12 12M18 6 6 18',
    left: 'm15 6-6 6 6 6', right:'m9 6 6 6-6 6', check:'m4 12 5 5L20 6',
    logout:'M10 4H4v16h6 M10 12h11m-5-5 5 5-5 5',
    refresh:'M21 10a9 9 0 0 0-16-4L3 9 M3 4v5h5 M3 14a9 9 0 0 0 16 4l2-3 M21 20v-5h-5',
    search: 'M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0 M15 15l6 6',
    menu:'M3 6h18M3 12h18M3 18h18',
    eye:'M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z M15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
    edit:'m15 5 4 4M4 20l5-1L21 7l-4-4L5 15z',
    stock:'M3 12h18M3 5h18v14H3z M10 8.5h4 M10 15.5h4',
    user:'M16 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0M4 21v-1a6 6 0 0 1 6-6h4a6 6 0 0 1 6 6v1'
};

export function Glyph({ name, size = 18 }) {
    return <svg width={size} height={size} viewBox="0 0 24 24" aria-hidden="true" fill="none"
        stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round">
        <path d={paths[name]} />
    </svg>;
}
const format = new Intl.DateTimeFormat('sv-SE', {
    timeZone:'Asia/Seoul', year:'numeric', month:'2-digit', day:'2-digit',
    hour:'2-digit', minute:'2-digit', hourCycle:'h23'
});
export const stamp = value => value ? format.format(new Date(value)).replaceAll('-', '.') : '—';
export const money = amount => Number(amount).toLocaleString('ko-KR') + '원';
export const orderLabels = { PAID:'결제 완료', FAILED:'결제 실패', EXPIRED:'만료', CANCELLED:'취소', PENDING:'결제 대기' };

export function Pill({ tone = 'gray', children }) {
    return <span className={'ops-pill ' + tone}>{children}</span>;
}
export function OrderStatus({ status }) {
    return <Pill tone={status === 'PAID' ? 'green' : status === 'FAILED' ? 'red' : status === 'PENDING' ? 'amber' : 'gray'}>
        {orderLabels[status] ?? status}
    </Pill>;
}

export function Dialog({ title, close, busy, children }) {
    const heading = useId();
    const ref = useRef(null);
    useEffect(() => {
        const dialog = ref.current;
        dialog.showModal();
        return () => dialog.close();
    }, []);
    return <dialog className="ops-dialog" ref={ref} aria-labelledby={heading}
        onCancel={event => { event.preventDefault(); if (!busy) close(); }}>
        <div className="ops-row dialog-title">
            <h2 id={heading}>{title}</h2>
            <button type="button" className="plain" disabled={busy} aria-label="닫기" onClick={close}><Glyph name="close"/></button>
        </div>
        {children}
    </dialog>;
}
export function FormButtons({ close, busy, disabled, label, children }) {
    return <div className="ops-form-buttons">
        {children}
        <button type="button" onClick={close} disabled={busy}>취소</button>
        <button type="submit" className="primary" disabled={busy || disabled}>{busy ? '저장 중…' : label}</button>
    </div>;
}
export function Empty({ icon, title, children }) {
    return <div className="ops-empty">
        <span><Glyph name={icon} size={25}/></span>
        <h3>{title}</h3>
        {children}
    </div>;
}
export function Search({ value, change, placeholder }) {
    return <label className="ops-search">
        <Glyph name="search" size={17}/>
        <input type="search" aria-label={placeholder} value={value} onChange={e => change(e.target.value)} placeholder={placeholder}/>
    </label>;
}
export function Pager({ page, change, more, count }) {
    if (!page && !more) return null;
    return <div className="ops-pager">
        <button type="button" disabled={!page} onClick={() => change(page - 1)}><Glyph name="left" size={15}/>이전</button>
        <span>{page + 1}{count && ' / ' + count}쪽</span>
        <button type="button" disabled={!more} onClick={() => change(page + 1)}>다음<Glyph name="right" size={15}/></button>
    </div>;
}
