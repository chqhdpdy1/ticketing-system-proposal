import React, { useEffect, useState } from 'react';
import { request, sales } from '../api';
import ProductManagement from './ProductManagement';
import CustomerManagement from './CustomerManagement';
import ScheduleManagement from './ScheduleManagement';
import Activity from './Activity';
import PlatformManagement, { Members } from './PlatformManagement';
import SiteSettings, { publicationLabels } from './SiteSettings';
import { Glyph, Pill } from './Controls';
import Overview from './Overview';

const tabs = [
    ['overview', '운영 현황'], ['schedule', '상영 일정'], ['products', '상품·재고'],
    ['orders', '주문·발급'], ['customers', '고객 관리'],
    ['settings', '사이트 설정'], ['members', '운영자 관리'], ['audit', '변경 이력']
];

function Logo() {
    return <span className="ops-logo"><span><Glyph name="ticket" size={25}/></span>Ticketing</span>;
}

export default function Admin({ platform = false }) {
    const [session, setSession] = useState(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const [visible, setVisible] = useState(false);
    const authorized = platform ? session?.platformAdmin : session?.admin;
    const title = platform ? '플랫폼 관리자' : '사이트 운영자';

    useEffect(() => {
        sales.me().then(setSession).catch(failure => setError(failure.message));
    }, []);
    useEffect(() => {
        if (!authorized || platform) document.title = title + ' · Ticketing';
    }, [title, authorized, platform]);

    async function changeSession(action) {
        setBusy(true);
        setError('');
        try {
            await action();
            setSession(await sales.me());
            setVisible(false);
        } catch (failure) {
            setError(failure.message);
        } finally {
            setBusy(false);
        }
    }
    const logout = () => changeSession(() => sales.logout(session));
    if (authorized) return <div className="site admin">
        {platform ? <main className="wrap page platform-content">
            <div className="ops-row"><Logo/><a href="/admin">사이트 관리</a><button onClick={logout}>로그아웃</button></div>
            <PlatformManagement csrf={session}/>
        </main> : <Operations csrf={session} logout={logout} busy={busy} sessionError={error}/>}
    </div>;

    return <main className="site admin ops-auth">
        <div className="ops-login">
            <Logo/>
            <h1>{title} 로그인</h1>
            {session?.installedSite && <p className="ops-login-host"><Glyph name="shop" size={16}/>{session.installedSite}</p>}
            {session?.username && <p role="alert">{session.username} 계정에는 관리 권한이 없습니다. 운영자 계정으로 로그인하세요.</p>}
            {error && <p role="alert">{error}</p>}
            {session && <form onSubmit={event => {
                event.preventDefault();
                const data = new FormData(event.currentTarget);
                changeSession(() => sales.login(data.get('username'), data.get('password'), session));
            }}>
                <label>아이디<input name="username" placeholder="운영자 아이디" autoComplete="username" autoCapitalize="none" required /></label>
                <label>비밀번호<span className="password-input">
                    <input name="password" type={visible ? 'text' : 'password'} placeholder="비밀번호" autoComplete="current-password" required />
                    <button className="plain" type="button" aria-label={visible ? '비밀번호 숨기기' : '비밀번호 표시'} aria-pressed={visible}
                        onClick={() => setVisible(v => !v)}><Glyph name="eye"/></button>
                </span></label>
                <button className="primary" disabled={busy}>{busy ? '확인 중…' : '로그인'}</button>
            </form>}
            {!session && !error && <p role="status">로그인 상태를 확인하고 있습니다.</p>}
            <div className="ops-login-tail"><a href="/"><Glyph name="left" size={15}/>사이트로 돌아가기</a>
                {session?.username && <button className="plain" onClick={logout} disabled={busy}>로그아웃</button>}
            </div>
        </div>
    </main>;
}

function Operations({ csrf, logout, busy, sessionError }) {
    const [sites, setSites] = useState(null);
    const [siteId, setSiteId] = useState('');
    const [route, setRoute] = useState(() => location.hash.slice(1));
    const [error, setError] = useState('');
    const [mobile, setMobile] = useState(false);
    const [revision, setRevision] = useState(0);
    useEffect(() => {
        const read = () => {
            setRoute(location.hash.slice(1));
            setMobile(false);
            window.scrollTo(0, 0);
        };
        window.addEventListener('hashchange', read);
        return () => window.removeEventListener('hashchange', read);
    }, []);
    useEffect(() => {
        let active = true;
        setError('');
        request('/api/admin/sites').then(list => {
            if (!active) return;
            setSites(list);
            const slug = new URLSearchParams(location.search).get('site');
            setSiteId(previous => list.some(s => s.id === previous) ? previous
                : list.find(s => s.slug === slug)?.id ?? list[0]?.id ?? '');
        }).catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [revision]);

    const site = sites?.find(entry => entry.id === siteId);
    const cinema = site?.templateKey === 'cinema';
    const nav = tabs.filter(([key]) => (key !== 'schedule' || cinema) && (key !== 'members' || csrf.siteOwner))
        .map(([key, label]) => [key, key === 'products' && cinema ? '좌석·재고' : label]);
    const [tab, title] = nav.find(([key]) => key === route) ?? nav[0];
    useEffect(() => {
        if (site) document.title = title + ' · ' + site.name;
    }, [title, site]);
    function go(key) {
        setMobile(false);
        location.hash = key;
    }
    if (!site) return <div className="ops-wait">
        <p>{error || (!sites ? '운영 정보를 불러오고 있습니다.' : '배정된 사이트가 없습니다.')}</p>
        <button onClick={logout}>로그아웃</button>
    </div>;
    const tools = { siteId, csrf, templateKey: site.templateKey, go };
    const published = site.publicationState === 'PUBLISHED';
    const navButton = ([key, label]) => <button key={key} type="button" data-tab={key}
        aria-current={tab === key ? 'page' : undefined} onClick={() => go(key)}><Glyph name={key}/>{label}</button>;
    return <div className={'ops-frame' + (mobile ? ' menu-visible' : '')}>
        {mobile && <button className="ops-scrim" aria-label="메뉴 닫기" onClick={() => setMobile(false)}/>}
        <aside className="ops-rail" onKeyDown={event => { if (event.key === 'Escape') setMobile(false); }}>
            <div className="ops-row"><Logo/><button className="plain mobile-trigger" aria-label="닫기" onClick={() => setMobile(false)}><Glyph name="close"/></button></div>
            {csrf.installedSite ? <div className="ops-identity">
                <span><Glyph name={cinema ? 'movie' : 'shop'} size={21}/></span>
                <div><strong>{site.name}</strong><small>{cinema ? '좌석형' : '수량형'} · {site.slug}</small></div>
            </div> : <label>관리 사이트<select value={siteId} onChange={event => {setSiteId(event.target.value); go('overview');}}>
                {sites.map(entry => <option key={entry.id} value={entry.id}>{entry.name}</option>)}
            </select></label>}
            <nav aria-label="사이트 운영 메뉴">
                <span>판매 관리</span>
                {nav.filter(([key]) => !['settings','members','audit'].includes(key)).map(navButton)}
                <span>관리 설정</span>
                {nav.filter(([key]) => ['settings','members','audit'].includes(key)).map(navButton)}
                {csrf.platformAdmin && <a href="/platform">전체 플랫폼 관리</a>}
            </nav>
            <div className="ops-user">
                <span className="ops-avatar"><Glyph name="user"/></span><div><b>{csrf.username}</b><small>{csrf.siteOwner ? '대표 운영자' : '사이트 운영자'}</small></div>
                <button type="button" className="plain" disabled={busy} onClick={logout} title="로그아웃" aria-label="로그아웃"><Glyph name="logout"/></button>
            </div>
        </aside>
        <div className="ops-body">
            <header className="ops-top">
                <div className="ops-cluster">
                    <button type="button" className="plain mobile-trigger" aria-label="운영 메뉴 열기" aria-expanded={mobile}
                        onClick={() => setMobile(true)}><Glyph name="menu" size={21}/></button>
                    <b>{site.name}</b><Pill tone={published ? 'green' : 'amber'}>{publicationLabels[site.publicationState]}</Pill>
                </div>
                <a className="ops-go" href={published ? '/s/' + site.slug : '/admin/preview/' + site.id} target="_blank" rel="noopener">
                    {published ? '사이트 보기' : '초안 미리보기'}<Glyph name="external" size={16}/>
                </a>
            </header>
            <main className="ops-main">
                <div className="ops-row ops-heading">
                    <h1>{title}</h1>
                    <button type="button" onClick={() => setRevision(value => value + 1)}><Glyph name="refresh" size={16}/>새로고침</button>
                </div>
                {(sessionError || error) && <p role="alert">{sessionError || error}</p>}
                <div key={siteId + tab + revision} className="ops-view">
                    {tab === 'overview' && <Overview site={site} go={go}/>}
                    {tab === 'products' && <ProductManagement {...tools} />}
                    {tab === 'customers' && <CustomerManagement {...tools} />}
                    {tab === 'schedule' && <ScheduleManagement {...tools} />}
                    {(tab === 'orders' || tab === 'audit') && <Activity {...tools} mode={tab} />}
                    {tab === 'members' && <Members site={site} csrf={csrf} local />}
                    {tab === 'settings' && <SiteSettings site={site} csrf={csrf} saved={updated =>
                        setSites(previous => previous.map(entry => entry.id === siteId ? updated : entry))} />}
                </div>
            </main>
        </div>
    </div>;
}
