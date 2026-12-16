import PaymentFlow from './PaymentFlow';
import React, { useEffect, useState } from 'react';
import { request } from '../api';
import Cinema from './Cinema';
import GoodsStorefront from './Shop';
import { AccountMenu, Login, MyAccount, useShopper } from './Account';


export default function PublicSite({ slug, previewId }) {
    const [catalog, setCatalog] = useState(null);
    const [error, setError] = useState(null);

    useEffect(() => {
        const path = previewId ? '/api/admin/sites/' + encodeURIComponent(previewId) + '/preview'
            : '/api/sites/' + encodeURIComponent(slug) + '/catalog';
        let active = true;
        request(path).then(value => {
            if (!active) return;
            document.title = value.site.name + (previewId ? ' · 초안 미리보기' : '');
            setCatalog(value);
        }).catch(failure => { if (active) setError(failure); });
        return () => { active = false; };
    }, [slug, previewId]);

    if (catalog?.movies) return previewId ? <Cinema previewCatalog={catalog} /> : <Cinema publishedCatalog={catalog} />;

    if (!previewId && error?.status === 404) return <ClosedStorefront slug={slug} />;
    if (error) return <main className="site goods"><p className="wrap page error" role="alert">{error.message}</p></main>;
    if (!catalog) return <main className="site"><p className="wrap page" role="status">사이트를 불러오는 중입니다.</p></main>;
    return <GoodsStorefront initialCatalog={catalog} preview={Boolean(previewId)} />;
}

// Published catalog data is intentionally unavailable during a sale suspension.
// Only the authenticated member endpoint supplies prior purchases.
function ClosedStorefront({ slug }) {
    const shopper = useShopper(slug, '/s/' + slug, false);
    const { me, login, commerce, error } = shopper;
    return <div className="site goods">
        <header className="top"><div className="wrap bar">
            <strong>현재 판매가 중지되었습니다.</strong>
            {me?.username && <AccountMenu shopper={shopper}/>}
        </div></header>
        {error && <p className="wrap error" role="alert">{error}</p>}
        {me?.username ? <PaymentFlow shopper={shopper}><MyAccount shopper={shopper} closed siteName="내 계정"/></PaymentFlow> :
            <main className="wrap page admin-login">
                <p className="muted">기존 구매 내역은 로그인 후 확인할 수 있습니다.</p>
                <Login login={login} commerce={commerce} loginOnly/>
            </main>}
    </div>;
}
