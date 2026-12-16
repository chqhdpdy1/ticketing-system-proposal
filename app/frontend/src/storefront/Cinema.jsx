import PaymentFlow from './PaymentFlow';
import React, { useEffect, useState } from 'react';
import { request } from '../api';
import Checkout from './Checkout';
import { AccountMenu, MyAccount, useShopper } from './Account';
import { Artwork, Dates, Icon, canBuy, koreanDay, stateLabel } from './Display';

function Brand({ name }) {
    return <><svg className="brand-mark" width="32" height="32" aria-hidden="true" viewBox="0 0 36 36">
        <path fill="currentColor" d="M18 0c2 13 5 16 18 18-13 2-16 5-18 18C16 23 13 20 0 18 13 16 16 13 18 0Z"/>
        <path fill="currentColor" d="M30 0q1 5 6 6-5 1-6 6-1-5-6-6 5-1 6-6Z"/>
    </svg>{name}</>;
}

function Rating({ value }) {
    const grade = /전체|ALL/.test(value) ? 'ALL' : value.replace('세', '').replace(' 관람가', '');
    return <span className={'rating age-' + grade} aria-label={value + ' 관람가'}>{grade}</span>;
}

function MovieInfo({ movie }) {
    return <p className="movie-info"><Rating value={movie.rating}/>{movie.genre}<span/>{movie.minutes}분</p>;
}

function Featured({ movies, openMovie, preview, sessions, name, description }) {
    const [index, setIndex] = useState(0);
    const movie = movies[index] ?? movies[0];
    if (!movie) return <section className="hero"><div className="wrap hero-copy"><h1>{name}</h1><p>{description}</p></div></section>;
    const canBook = sessions.some(s => s.slug === movie.slug && canBuy(s));
    return <section className="hero" aria-label="추천 상영작">
        <Artwork movie={movie} className="hero-art" key={movie.slug}/>
        <div className="wrap hero-copy">
            <p className="eyebrow"><span/>NOW SHOWING</p>
            <h1 aria-live="polite">{movie.title}</h1>
            <MovieInfo movie={movie}/>
            <p className="synopsis">{movie.synopsis ?? movie.description}</p>
            {!preview && <div className="hero-buttons">
                <button className="primary" disabled={!canBook} onClick={() => openMovie(movie, true)}>
                    <Icon name="ticket" />{canBook ? '예매하기' : '예매 마감'}
                </button>
                <button className="hero-detail" onClick={() => openMovie(movie)}>상세 정보<Icon name="right" size={16}/></button>
            </div>}
            {movies.length > 1 && <div className="slides">
                <button aria-label="이전 영화" onClick={() => setIndex((index + movies.length - 1) % movies.length)}><Icon name="left" /></button>
                <span>{String(index + 1).padStart(2,'0')}<i/> {String(movies.length).padStart(2,'0')}</span>
                <button aria-label="다음 영화" onClick={() => setIndex((index + 1) % movies.length)}><Icon name="right" /></button>
            </div>}
        </div>
    </section>;
}

function MovieChart({ movies, sessions, preview, home, openMovie }) {
    return <section id="catalog" className="wrap section chart">
        <div className="section-head"><h2>무비차트</h2><span>인기순</span></div>
        <div className="movie-grid">{movies.map((movie, rank) => {
            const shows = sessions.filter(s => s.slug === movie.slug);
            const canBook = shows.some(canBuy);
            const Link = preview ? 'div' : 'a';
            return <article className="movie-card" key={movie.slug}>
                <Link href={preview ? undefined : home + '/' + movie.slug}
                    onClick={preview ? undefined : event => { event.preventDefault(); openMovie(movie); }}>
                    <div className="poster">
                        <Artwork movie={movie} />
                        <span className="rank">{rank + 1}</span>
                        <Rating value={movie.rating} />
                    </div>
                    <h3>{movie.title}</h3>
                    <p>{movie.genre} · {movie.minutes}분</p>
                </Link>
                {!preview && <button type="button" disabled={!canBook} onClick={() => openMovie(movie, true)}>
                    {canBook ? '예매하기' : shows.some(s => s.open) ? '매진' : '상영 종료'}
                </button>}
            </article>;
        })}</div>
        {!movies.length && <p className="muted">등록된 상영작이 없습니다.</p>}
    </section>;
}

function Schedule({ movies, sessions, days, day, setDay, openMovie, preview }) {
    const shows = sessions.filter(s => s.day === day);
    return <section className="wrap page schedule" id="schedule">
        <div className="section-head"><h2>상영시간표</h2></div>
        <Dates days={days} day={day} select={setDay} />
        {movies.map(movie => {
            const times = shows.filter(s => s.slug === movie.slug);
            if (!times.length) return null;
            return <article key={movie.slug} className="schedule-row">
                <Artwork movie={movie}/>
                <div><h3>{movie.title}</h3><MovieInfo movie={movie}/></div>
                <div className="slots">{times.map(show => <button type="button" key={show.eventId}
                    disabled={preview || !canBuy(show)} onClick={() => openMovie(movie, true, show)}>
                    <strong>{show.time}</strong><small>{show.auditorium} · {stateLabel(show) ?? show.available + '석'}</small>
                </button>)}</div>
            </article>;
        })}
        {!shows.length && <p className="muted">예정된 상영이 없습니다.</p>}
    </section>;
}

export default function Cinema({ previewCatalog = null, publishedCatalog = null }) {
    const preview = !!previewCatalog;
    const [catalog, setCatalog] = useState(previewCatalog ?? publishedCatalog);
    const slug = catalog?.site.slug ?? 'cinema';
    const home = publishedCatalog ? '/s/' + slug : '/cinema';
    const shopper = useShopper(slug, home, preview);
    const { route, go, locked } = shopper;
    const [day, setDay] = useState(null);
    const [error, setError] = useState('');
    const site = catalog?.site;
    const name = site?.name ?? '스텔라 시네마';

    useEffect(() => { document.title = name + (preview ? ' · 초안 미리보기' : ' · 영화 예매'); }, [name, preview]);
    async function refresh() {
        setCatalog(await request('/api/sites/' + encodeURIComponent(slug) + '/catalog'));
        setError('');
    }
    useEffect(() => {
        if (!preview && !route.account && !route.hold && !route.receipt) refresh().catch(failure => setError(failure.message));
    }, [route, preview, slug]);
    const movies = catalog?.movies ?? [];
    const sessions = catalog?.sessions ?? [];
    const listing = preview || location.pathname === home || location.pathname === home + '/';
    const selected = !listing && movies.find(movie => movie.slug === route.slug);
    const today = koreanDay();
    const relevant = sessions.filter(s => (!selected || s.slug === selected.slug) && s.day >= today);
    const days = [...new Set(relevant.map(show => show.day))];
    const firstDate = shows => (shows.find(canBuy) ?? shows.find(s => s.open) ?? shows[0])?.day;
    const requested = new URLSearchParams(location.search).get('show');
    const activeDay = days.includes(day) ? day : relevant.find(s => s.eventId === requested)?.day ?? firstDate(relevant);
    const selectedShows = relevant.filter(show => show.day === activeDay);
    const schedule = route.schedule && !preview;
    const path = selected && home + '/' + selected.slug;

    function openMovie(movie, checkout = false, show = null) {
        setDay(show?.day ?? firstDate(sessions.filter(s => s.slug === movie.slug && s.day >= today)));
        go(home + '/' + movie.slug + (checkout ? '?checkout' : '') + (show ? '&show=' + show.eventId : ''));
    }

    function renderPage() {
        if (!preview && route.account) return <MyAccount shopper={shopper} cinema siteName={name}/>;
        if (!catalog) return !error && <p className="wrap page" role="status">상영작을 불러오고 있습니다.</p>;
        if (listing) return <main>
            {!schedule && <>
                <Featured movies={movies} sessions={sessions} name={name} description={site.description} openMovie={openMovie} preview={preview} />
                <MovieChart movies={movies} sessions={sessions} home={home} openMovie={openMovie} preview={preview}/>
            </>}
            {(schedule || preview) && <Schedule movies={movies} sessions={sessions} days={days} day={activeDay}
                setDay={setDay} openMovie={openMovie} preview={preview}/>}
        </main>;
        if (!selected) return <section className="wrap page"><h1>영화를 찾을 수 없습니다.</h1><a href={home}>상영작 보기</a></section>;
        if (route.checkout) return <Checkout key={path} product={selected} shows={relevant} shopper={shopper}
            day={activeDay} setDay={setDay} refresh={refresh} back={() => go(path)} />;
        return <main className="wrap page">
            <button className="back" onClick={() => go(home)}><Icon name="left" size={16}/>상영작 목록</button>
            <div className="detail">
                <Artwork movie={selected}/>
                <div className="detail-copy">
                    <h1>{selected.title}</h1>
                    <MovieInfo movie={selected}/>
                    <h2>줄거리</h2>
                    <p>{selected.synopsis ?? selected.description}</p>
                    <h2>관람일 선택</h2>
                    <Dates days={days} day={activeDay} select={setDay} />
                    <button className="primary" disabled={!selectedShows.some(canBuy)} onClick={() => go(path + '?checkout')}>
                        <Icon name="ticket"/>{selectedShows.some(canBuy) ? '예매하기' : selectedShows.some(s => s.open) ? '매진' : '상영 종료'}
                    </button>
                </div>
            </div>
        </main>;
    }

    return <div className="site cinema">
        <header className="top">
            <div className="wrap bar">
                {preview || locked ? <span className="brand"><Brand name={name}/></span>
                    : <a className="brand" href={home} onClick={event => { event.preventDefault(); go(home); }}><Brand name={name}/></a>}
                {preview ? <nav><a href={'/admin?site=' + slug}>사이트 관리로 돌아가기</a></nav> : <>
                    <nav aria-label="영화관">
                        <button disabled={locked} aria-current={!schedule && !route.account ? 'page' : undefined} onClick={() => go(home)}>영화</button>
                        <button disabled={locked} aria-current={schedule ? 'page' : undefined} onClick={() => { setDay(null); go(home + '?schedule'); }}>상영시간표</button>
                    </nav>
                    <AccountMenu shopper={shopper}/>
                </>}
            </div>
        </header>
        {preview && <p className="preview-banner">초안 미리보기 · 예매할 수 없습니다.</p>}
        {(error || shopper.error) && <p className="wrap error" role="alert">{error || shopper.error}</p>}
        <PaymentFlow shopper={shopper} refresh={refresh} preview={preview}>{renderPage()}</PaymentFlow>
        <footer><div className="wrap"><strong>{name}</strong><span>{site?.description}</span></div></footer>
    </div>;
}
