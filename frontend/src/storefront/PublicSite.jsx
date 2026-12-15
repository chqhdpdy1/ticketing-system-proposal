import React, { useEffect, useState } from 'react';
import { request, siteSales } from '../api';
import Cinema, { Checkout, Login } from './Cinema';

const money = new Intl.NumberFormat('ko-KR', { style: 'currency', currency: 'KRW' });

export default function PublicSite({ slug, previewId }) {
    const [catalog, setCatalog] = useState(null);
    const [error, setError] = useState('');

    useEffect(() => {
        const path = previewId ? '/api/admin/sites/' + encodeURIComponent(previewId) + '/preview'
            : '/api/sites/' + encodeURIComponent(slug) + '/catalog';
        let active = true;
        request(path).then(value => {
            if (!active) return;
            document.title = value.site.name + (previewId ? ' · 초안 미리보기' : '');
            setCatalog(value);
        }).catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [slug, previewId]);

    if (catalog?.movies) return previewId ? <Cinema previewCatalog={catalog} /> : <Cinema publishedCatalog={catalog} />;

    return <GoodsStorefront initialCatalog={catalog} error={error} preview={Boolean(previewId)} />;
}

function GoodsStorefront({ initialCatalog, error, preview }) {
    const [updatedCatalog, setUpdatedCatalog] = useState(null);
    const [selection, setSelection] = useState(null);
    const [me, setMe] = useState(null);
    const [accountMode, setAccountMode] = useState('');
    const [accountError, setAccountError] = useState('');
    const catalog = updatedCatalog ?? initialCatalog;
    const site = catalog?.site;
    const commerce = siteSales(site?.slug);
    useEffect(() => {
        if (preview) return;
        commerce.me().then(setMe).catch(failure => setAccountError(failure.message));
    }, [preview]);

    async function login(username, password) {
        await commerce.login(username, password, me ?? await commerce.me());
        const loggedIn = await commerce.me();
        setMe(loggedIn);
        setAccountMode('');
        return loggedIn;
    }

    async function refresh() {
        setUpdatedCatalog(await request('/api/sites/' + encodeURIComponent(site.slug) + '/catalog'));
    }

    return <div className="site goods">
        <header className="top">
            <div className="wrap bar">
                {site && <span className="brand">{site.name}</span>}
                {preview && <nav aria-label="미리보기">
                    <a href={'/admin' + (site ? '?site=' + encodeURIComponent(site.slug) : '')}>
                        사이트 관리로 돌아가기
                    </a>
                </nav>}
                {site && !preview && <div className="account account-actions">
                    {me?.username ? <button className="quiet" type="button" disabled={!!selection}
                        onClick={() => commerce.logout(me).then(commerce.me).then(setMe).catch(failure => setAccountError(failure.message))}>
                        {me.username} · 로그아웃
                    </button> : <>
                        <button className="quiet" type="button" disabled={!!selection} onClick={() => setAccountMode('login')}>로그인</button>
                        <button className="primary" type="button" disabled={!!selection} onClick={() => setAccountMode('register')}>회원가입</button>
                    </>}
                </div>}
            </div>
        </header>
        {preview && <p className="preview-banner">초안 미리보기 · 구매할 수 없습니다.</p>}
        {accountError && <p className="wrap error" role="alert">{accountError}</p>}
        {accountMode && <section className="wrap page"><div className="panel">
            <Login key={accountMode} login={login} commerce={commerce} initialMode={accountMode} close={() => setAccountMode('')} />
        </div></section>}
        {selection && <Checkout key={selection.id} selection={selection} commerce={commerce} me={me} login={login}
            refresh={refresh} back={() => setSelection(null)} />}
        {error && <main className="wrap page"><p className="error" role="alert">{error}</p></main>}
        {!error && !catalog && <main className="wrap page"><p role="status">사이트를 불러오는 중입니다.</p></main>}
        {site && !selection && !accountMode && <main className="wrap page">
            <h1>{site.name}</h1>
            {site.description && <p className="muted">{site.description}</p>}
            <section className="section" aria-labelledby="site-listing">
                <div className="section-head"><h2 id="site-listing">판매 목록</h2></div>
                {catalog.items.length ? <div className="cards">{catalog.items.map(item =>
                    <article className="card" key={item.id}><div className="card-body">
                        <p className="muted">{item.eventTitle}</p>
                        <h3>{item.name}</h3>
                        {item.description && <p>{item.description}</p>}
                        <p><strong>{money.format(item.unitPrice)}</strong></p>
                        {!preview && <button className="primary" type="button" disabled={!item.open || item.availableQty < 1}
                            onClick={() => setSelection(item)}>{!item.open ? '판매 기간 아님' : item.availableQty < 1 ? '품절' : '구매하기'}</button>}
                    </div></article>)}</div> : <p className="muted">표시할 상품이 없습니다.</p>}
            </section>
        </main>}
    </div>;
}
