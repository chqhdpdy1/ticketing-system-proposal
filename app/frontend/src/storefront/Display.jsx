import React, { useState } from 'react';

export const money = value => new Intl.NumberFormat('ko-KR').format(value) + '원';
export const dateLabel = day => new Intl.DateTimeFormat('ko-KR', { month: 'long', day: 'numeric', weekday: 'short', timeZone: 'Asia/Seoul' }).format(new Date(day + 'T12:00:00+09:00'));
export const koreanDay = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Seoul' }).format(new Date());
export const canBuy = item => item?.open && item.available > 0;
export const stateLabel = item => canBuy(item) ? null : item?.open ? '매진' : '상영 종료';

export function Artwork({ movie, className = '' }) {
    const [failed, setFailed] = useState(null);
    const src = movie?.posterUrl;
    const custom = !!src && failed !== src;
    const style = custom ? { '--poster-image': 'url("' + src + '")' } : undefined;
    return <div aria-hidden="true" className={'art ' + (custom ? 'uploaded-art' : 'art-' + (movie?.artwork ?? 0)) + ' ' + className}
        style={style}>
        {custom && <img src={src} alt="" onError={() => setFailed(src)}/>}
    </div>;
}

export function ItemPhoto({ src, fallback = null, ...props }) {
    const [failed, setFailed] = useState(null);
    return src && failed !== src ? <img src={src} {...props} onError={() => setFailed(src)}/> : fallback;
}

export function Dates({ days, day, select, disabled }) {
    return <div className="dates" aria-label="상영 날짜">
        {days.map(value => <button type="button" key={value} aria-pressed={day === value} disabled={disabled}
            className={day === value ? 'chosen' : ''} onClick={() => select(value)}>
            {value === koreanDay() ? '오늘 · ' : ''}{dateLabel(value)}
        </button>)}
    </div>;
}

const paths = {
    heart: 'M20.7 5.8a5.5 5.5 0 0 0-7.8 0l-.9.9-.9-.9a5.5 5.5 0 0 0-7.8 7.8L12 22l8.7-8.4a5.5 5.5 0 0 0 0-7.8Z',
    search: 'M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 1 1 15 0ZM16 16l5 5',
    ticket: 'M3 5h18v5a2 2 0 0 0 0 4v5H3v-5a2 2 0 0 0 0-4z M15 5v2m0 4v2m0 4v2',
    user: 'M20 21v-1a6 6 0 0 0-6-6h-4a6 6 0 0 0-6 6v1 M16 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z',
    bag: 'M5 8h14l2 13H3z M8 10V7a4 4 0 1 1 8 0v3',
    card: 'M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2Z M2 10h20M6 15h4',
    bank: 'M2 9h20L12 3z M5 12v6m5-6v6m4-6v6m5-6v6 M2 21h20',
    time: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0 M12 7v5l3 2',
    check: 'M4 12l5 5 11-11',
    left: 'm15 5-7 7 7 7',
    right: 'm9 5 7 7-7 7',
    calendar: 'M3 5h18v16H3z M7 3v4m10-4v4 M3 10h18 M7 14h1m4 0h1m4 0h1M7 17h1m4 0h1'
};

export function Icon({ name, size = 19 }) {
    return <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor"
        strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={paths[name]} /></svg>;
}

export const METHODS = {
    CARD: '신용카드', NAVER_PAY: '네이버페이', KAKAO_PAY: '카카오페이',
    TOSS_PAY: '토스페이', ALIPAY: '알리페이', BANK_TRANSFER: '계좌이체'
};
