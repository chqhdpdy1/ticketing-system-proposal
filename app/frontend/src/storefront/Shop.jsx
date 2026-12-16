import PaymentFlow from './PaymentFlow';
import React, { useEffect, useRef, useState } from 'react';
import { request } from '../api';
import { AccountMenu, MyAccount, useShopper } from './Account';
import Checkout from './Checkout';
import { Icon, ItemPhoto, money } from './Display';

const banners = import.meta.glob('./banners/*.js', { eager: true, import: 'default' });

function Brand({ name }) {
    return <>
        <svg width="36" height="39" viewBox="0 0 36 39" fill="none" aria-hidden="true">
            <path d="M10 14V9a8 8 0 0 1 16 0v5" stroke="currentColor" strokeWidth="3.3"/>
            <path fill="currentColor" d="M4 10h28l3 23a4 4 0 0 1-4 5H5a4 4 0 0 1-4-5z"/>
            <path d="M11 22q1.3 7 7 7t7-7" stroke="white" strokeWidth="2.6" strokeLinecap="round"/>
        </svg>
        <span>{name}</span>
    </>;
}

function useSaved(slug, username) {
    const key = 'market.saved.' + slug + '.' + (username || '-');
    const [state, setState] = useState(null);
    useEffect(() => {
        let ids = [];
        try {
            const value = JSON.parse(localStorage.getItem(key));
            if (Array.isArray(value)) ids = value;
        } catch { /* In private browsing, keep selections for this page only. */ }
        setState({ key, ids });
    }, [key]);
    const saved = state?.key === key ? state.ids : [];
    function toggle(id) {
        const ids = saved.includes(id) ? saved.filter(x => x !== id) : [...saved, id];
        try { localStorage.setItem(key, JSON.stringify(ids)); } catch { /* Storage may be disabled. */ }
        setState({ key, ids });
    }
    return { saved, toggle };
}

function ProductCard({ item, open, favorite, toggle, preview }) {
    const soldOut = item.availableQty < 1;
    const status = !item.open ? '판매 기간 아님' : soldOut ? '품절' : '';
    return <article className="market-product">
        <div className="market-picture">
            <button disabled={preview} className="market-detail" onClick={open} aria-label={item.name + ' 상세 보기'}>
                <ItemPhoto src={item.imageUrl} alt={item.name} loading="lazy"
                    fallback={<span className="market-no-photo"><Icon name="bag" size={43}/></span>}/>
                {status ? <span className="market-unavailable">{status}</span> : item.availableQty <= 5 &&
                    <span className="market-low">마지막 {item.availableQty}개</span>}
            </button>
            {!preview && <button className="market-heart" aria-label={item.name + ' 찜'} aria-pressed={favorite} onClick={toggle}>
                <Icon name="heart" size={20}/>
            </button>}
        </div>
        <div className="market-product-info">
            <small>{item.eventTitle}</small>
            <h3>{preview ? item.name : <button onClick={open}>{item.name}</button>}</h3>
            <strong>{money(item.unitPrice)}</strong>
            {!preview && <button type="button" className="market-buy" disabled={!!status} onClick={open}
                aria-label={status || '구매하기'} title={status || '구매하기'}>
                <Icon name="bag" size={19}/><span>{status || '구매하기'}</span>
            </button>}
        </div>
    </article>;
}

function Campaign({ site, browse }) {
    const campaign = banners['./banners/' + site.slug + '.js'];
    return <section className={'market-banner' + (campaign ? '' : ' market-basic')}>
        {campaign && <img src={campaign.image} alt="" fetchPriority="high"/>}
        <div>
            {campaign && <strong>{campaign.label}</strong>}
            <h1>{campaign?.title ?? site.name}</h1>
            {site.description && <p>{site.description}</p>}
            <button type="button" onClick={browse}>상품 둘러보기 <Icon name="right" size={16}/></button>
        </div>
    </section>;
}

export default function GoodsStorefront({ initialCatalog, preview }) {
    const [catalog, setCatalog] = useState(initialCatalog);
    const { site, items, events } = catalog;
    const home = '/s/' + site.slug;
    const shopper = useShopper(site.slug, home, preview);
    const { route, go, error, locked } = shopper;
    const selection = !preview && items.find(item => item.id === route.item);
    const [query, setQuery] = useState('');
    const [category, setCategory] = useState('');
    const [order, setOrder] = useState('default');
    const [available, setAvailable] = useState(false);
    const [favorites, setFavorites] = useState(false);
    const { saved, toggle } = useSaved(site.slug, shopper.me?.username);
    const list = useRef(null);
    const listing = preview || (!route.account && !route.hold && !route.receipt && !selection);
    const groups = events.filter(event => items.some(item => item.eventId === event.id));
    const group = groups.find(event => event.id === category);
    const savedCount = items.filter(item => saved.includes(item.id)).length;
    const search = query.trim().toLowerCase();
    const visible = items.filter(item =>
        (!group || item.eventId === group.id) &&
        (!favorites || saved.includes(item.id)) &&
        (!available || (item.open && item.availableQty > 0)) &&
        (!search || [item.name,item.description,item.eventTitle].join(' ').toLowerCase().includes(search)));
    if (order === 'low') visible.sort((a,b) => a.unitPrice - b.unitPrice);
    if (order === 'high') visible.sort((a,b) => b.unitPrice - a.unitPrice);
    if (order === 'stock') visible.sort((a,b) => a.availableQty - b.availableQty);
    const title = favorites ? '찜한 상품' : search ? '검색 결과' : group?.title || '전체 상품';
    const inStore = !group && !search && !favorites;
    function browse() {
        list.current?.scrollIntoView({block:'start', behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth'});
    }
    function filterBy(id = '', liked = false) {
        setCategory(id); setFavorites(liked); setQuery(''); setAvailable(false); setOrder('default');
        if (!preview) go(home);
        else window.scrollTo(0,0);
    }
    async function refresh() {
        setCatalog(await request('/api/sites/' + encodeURIComponent(site.slug) + '/catalog'));
    }
    return <div className="site goods market">
        <header className="market-header">
            <div className="wrap market-bar">
                <button className="market-brand" type="button" onClick={() => filterBy()} disabled={locked}>
                    <Brand name={site.name}/>
                </button>
                <nav aria-label="상품 분류">
                    <button aria-current={listing && !group && !favorites ? 'page' : undefined} disabled={locked}
                        onClick={() => filterBy()}>전체 상품</button>
                    {groups.length > 1 && groups.map(row => <button key={row.id} disabled={locked}
                        aria-current={listing && category === row.id ? 'page' : undefined} onClick={() => filterBy(row.id)}>{row.title}</button>)}
                </nav>
                <div className="market-tools">
                    {listing && <form role="search" className="market-search" onSubmit={e => {e.preventDefault(); browse();}}>
                        <input type="search" value={query} placeholder="상품 검색" aria-label="상품 검색" onChange={e => {
                            setQuery(e.target.value); setFavorites(false); setCategory('');
                        }}/>
                        <button aria-label="검색"><Icon name="search" size={19}/></button>
                    </form>}
                    {preview ? <a href={'/admin?site=' + encodeURIComponent(site.slug)}>사이트 관리로 돌아가기</a> : <>
                        <button type="button" className="market-likes" disabled={locked} aria-label="찜한 상품"
                            aria-pressed={listing && favorites} onClick={() => filterBy('', !(listing && favorites))}>
                            <Icon name="heart" size={23}/>{!!savedCount && <span>{savedCount}</span>}
                        </button>
                        <AccountMenu shopper={shopper}/>
                    </>}
                </div>
            </div>
        </header>
        {preview && <p className="preview-banner">초안 미리보기 · 구매할 수 없습니다.</p>}
        {error && <p className="wrap error" role="alert">{error}</p>}
        <PaymentFlow shopper={shopper} refresh={refresh} preview={preview}>
        {!preview && route.account ? <MyAccount shopper={shopper} siteName={site.name}/> :
        selection ? <Checkout key={selection.id} selection={selection} shopper={shopper}
            refresh={refresh} back={() => go(home)}/> :
        <main className="wrap market-main">
            {inStore && items.length > 0 && <Campaign site={site} browse={browse}/>}
            <section className="market-list" ref={list} aria-labelledby="site-listing">
                <div className="market-list-top">
                    <h2 id="site-listing">{title} <span aria-live="polite">{visible.length}</span></h2>
                    <div>
                        <label><input checked={available} type="checkbox" onChange={event => setAvailable(event.target.checked)}/>구매 가능만</label>
                        <select aria-label="상품 정렬" value={order} onChange={e => setOrder(e.target.value)}>
                            <option value="default">기본순</option><option value="low">낮은 가격순</option>
                            <option value="high">높은 가격순</option><option value="stock">잔여 수량순</option>
                        </select>
                    </div>
                </div>
                {visible.length ? <div className="market-grid">{visible.map(item =>
                    <ProductCard key={item.id} item={item} favorite={saved.includes(item.id)} toggle={() => toggle(item.id)}
                        preview={preview} open={() => go(home + '?item=' + item.id)}/>)}</div> :
                    <div className="market-empty">
                        <Icon name={favorites ? 'heart' : 'bag'} size={40}/>
                        <p>{!items.length ? '아직 등록된 상품이 없습니다.' : favorites && !savedCount
                            ? '상품의 하트를 눌러 이 브라우저에 저장해 보세요.' : '조건에 맞는 상품이 없습니다.'}</p>
                        {!!items.length && <button className="quiet" onClick={() => filterBy()}>전체 상품 보기</button>}
                    </div>}
            </section>
        </main>}
        </PaymentFlow>
        <footer><div className="wrap"><strong>{site.name}</strong><span>{site.description}</span></div></footer>
    </div>;
}
