import React, { useEffect, useState } from 'react';
import { request, sales } from '../api';
import ProductManagement from './ProductManagement';
import CustomerManagement from './CustomerManagement';
import ScheduleManagement from './ScheduleManagement';
import Activity from './Activity';
import PlatformManagement, { Members } from './PlatformManagement';
import SiteSettings, { publicationLabels } from './SiteSettings';
import './admin.css';


export default function Admin({ platform = false }) {
    const [session, setSession] = useState(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');

    useEffect(() => {
        document.title = platform ? '선착순 판매 플랫폼 · 전체 관리' : '선착순 판매 플랫폼 · 사이트 관리';
        sales.me().then(setSession).catch(failure => setError(failure.message));
    }, [platform]);
    const authorized = platform ? session?.platformAdmin : session?.admin;
    const title = platform ? '전체 플랫폼 관리' : '사이트 관리';

    async function changeSession(action) {
        setBusy(true);
        setError('');
        try {
            await action();
            const current = await sales.me();
            setSession(current);
        } catch (failure) {
            setError(failure.message);
        } finally {
            setBusy(false);
        }
    }

    return <div className="site admin">
        <header className="top">
            <div className="wrap bar">
                <span className="brand">판매 플랫폼 관리</span>
                <nav aria-label="관리자 메뉴">
                    <a href="/">공개 사이트 보기</a>
                    {platform ? <a href="/admin">사이트 관리</a>
                        : session?.platformAdmin && <a href="/platform">전체 플랫폼 관리</a>}
                </nav>
                {session?.username && <button className="quiet account" disabled={busy}
                    onClick={() => changeSession(() => sales.logout(session))}>{session.username} · 로그아웃</button>}
            </div>
        </header>
        <main className="wrap page admin-content">
            <h1>{title}</h1>
            {error && <p className="error" role="alert">{error}</p>}
            {session?.username && !authorized && <p className="error" role="alert">{title} 권한이 있는 계정으로 로그인하세요.</p>}
            {authorized ? (platform ? <PlatformManagement csrf={session} /> : <Operations csrf={session} />) : session &&
                <form className="panel admin-login" onSubmit={event => {
                    event.preventDefault();
                    const data = new FormData(event.currentTarget);
                    changeSession(() => sales.login(data.get('username'), data.get('password'), session));
                }}>
                    <label>아이디<input name="username" autoComplete="username" required /></label>
                    <label>비밀번호<input name="password" type="password" autoComplete="current-password" required /></label>
                    <button className="primary" disabled={busy}>로그인</button>
                </form>}
            {!session && !error && <p role="status">로그인 상태를 확인하는 중입니다.</p>}
        </main>
    </div>;
}

const tabs = [
    ['products', '상품·재고'], ['customers', '고객'], ['schedule', '상영 일정'],
    ['orders', '주문·발급'], ['audit', '변경 이력'], ['settings', '사이트 설정'], ['members', '운영자']
];

function Operations({ csrf }) {
    const [sites, setSites] = useState(null);
    const [siteId, setSiteId] = useState('');
    const [tab, setTab] = useState('products');
    const [error, setError] = useState('');
    useEffect(() => {
        request('/api/admin/sites').then(list => {
            setSites(list);
            const slug = new URLSearchParams(location.search).get('site');
            setSiteId(list.find(site => site.slug === slug)?.id ?? list[0]?.id ?? '');
        }).catch(failure => setError(failure.message));
    }, []);
    if (error) return <p className="error" role="alert">{error}</p>;
    if (!sites) return <p role="status">관리 사이트를 불러오는 중입니다.</p>;
    if (!sites.length) return <p>관리 권한이 부여된 사이트가 없습니다.</p>;
    const site = sites.find(entry => entry.id === siteId);
    const tools = { siteId, csrf, templateKey: site.templateKey };
    return <>
        <div className="admin-toolbar">
            {csrf.installedSite ? <strong>{site.name}</strong> : <label>관리 사이트 <select value={siteId} onChange={event => {
                setSiteId(event.target.value); setTab('products');
            }}>{sites.map(entry => <option key={entry.id} value={entry.id}>{entry.name}</option>)}</select></label>}
            <p className="muted">공개 상태 · {publicationLabels[site.publicationState]}</p>
            <nav aria-label="사이트 운영 메뉴">
                {tabs.filter(([key]) => (key !== 'schedule' || site.templateKey === 'cinema')
                    && (key !== 'members' || csrf.siteOwner)).map(([key, label]) =>
                    <button type="button" key={key} aria-pressed={tab === key} onClick={() => setTab(key)}>{label}</button>)}
            </nav>
        </div>
        <div key={siteId + tab}>
            {tab === 'products' && <ProductManagement {...tools} />}
            {tab === 'customers' && <CustomerManagement {...tools} />}
            {tab === 'schedule' && <ScheduleManagement {...tools} />}
            {(tab === 'orders' || tab === 'audit') && <Activity {...tools} mode={tab} />}
            {tab === 'members' && <Members site={site} csrf={csrf} local />}
            {tab === 'settings' && <SiteSettings site={site} csrf={csrf} saved={updated =>
                setSites(previous => previous.map(entry => entry.id === siteId ? updated : entry))} />}
        </div>
    </>;
}
