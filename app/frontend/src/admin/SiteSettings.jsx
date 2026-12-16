import React, { useState } from 'react';
import { Glyph, Pill } from './Controls';
import { request } from '../api';

export const publicationLabels = { PUBLISHED: '공개', DRAFT: '초안', UNPUBLISHED: '공개 중지' };

export default function SiteSettings({ site, csrf, saved }) {
    const path = '/api/admin/sites/' + site.id;
    const [name, setName] = useState(site.name);
    const [description, setDescription] = useState(site.description);
    const [message, setMessage] = useState('');
    const [error, setError] = useState('');
    const [latest, setLatest] = useState(null);
    const [busy, setBusy] = useState(false);
    const dirty = name !== site.name || description !== site.description;
    const published = site.publicationState === 'PUBLISHED';

    async function apply(action) {
        setBusy(true);
        setMessage('');
        setError('');
        setLatest(null);
        try {
            const save = action === 'config';
            const current = await request(path + '/' + action, {
                method: save ? 'PATCH' : 'POST', csrf,
                body: save ? { name, description, version: site.version } : { version: site.version }
            });
            saved(current);
            setName(current.name);
            setDescription(current.description);
            setMessage(save ? '초안을 저장했습니다.' : action === 'publish' ? '사이트를 게시했습니다.' : '사이트 공개를 중지했습니다.');
        } catch (failure) {
            setError(failure.message);
            if (failure.status === 409) {
                try { setLatest(await request(path + '/config')); }
                catch (reloadFailure) { setError(reloadFailure.message); }
            }
        } finally { setBusy(false); }
    }

    const locked = busy || dirty || !!latest;
    return <>
        {message && <p role="status">{message}</p>}
        {error && <p role="alert">{error}</p>}
        {latest && <div className="ops-box">
            <p><strong>서버의 최신 설정</strong> · {publicationLabels[latest.publicationState]}</p>
            <p>{latest.name} · {latest.description || '홈 소개 없음'}</p>
            <button type="button" onClick={() => {
                saved(latest);
                setLatest(null);
                setError('');
                setMessage('최신 버전을 불러왔습니다. 입력 내용을 확인한 뒤 다시 저장하세요.');
            }}>최신 버전으로 계속 편집</button>
        </div>}
        <div className="ops-settings">
            <section className="ops-box">
                <div className="ops-row"><h2>기본 정보</h2><Pill>{site.templateKey === 'cinema' ? '좌석형' : '수량형'}</Pill></div>
                <form onSubmit={event => {event.preventDefault(); apply('config');}}>
                    <label>사이트 이름<input value={name} onChange={event => setName(event.target.value)} maxLength={80} disabled={busy} required /></label>
                    <label>홈 소개<textarea value={description} onChange={event => setDescription(event.target.value)}
                        maxLength={300} rows={4} disabled={busy} /></label>
                    <div className="ops-row">
                        <span className="muted">식별자 · {site.slug}</span>
                        <button className="primary" disabled={busy || !dirty || !!latest}>초안 저장</button>
                    </div>
                </form>
            </section>
            <section className="ops-box">
                <div className="ops-row"><h2>사이트 공개</h2>
                    <Pill tone={published ? 'green' : 'amber'}>{publicationLabels[site.publicationState]}</Pill>
                </div>
                <p>{dirty ? '변경한 기본 정보를 먼저 초안으로 저장하세요.' : published
                    ? '저장한 초안을 게시하면 방문자에게 변경된 정보가 표시됩니다.'
                    : '저장한 초안을 미리 확인하세요. 게시하면 방문자가 사이트에서 구매할 수 있습니다.'}</p>
                <a className="ops-go" href={'/admin/preview/' + site.id} target="_blank" rel="noopener">
                    저장된 초안 미리보기<Glyph name="external" size={15}/>
                </a>
                <hr/>
                <div className="ops-row">
                    <button type="button" className="primary" disabled={locked} onClick={() => apply('publish')}>
                        {published ? '새 초안 게시' : '게시'}
                    </button>
                    {published && <button className="danger" type="button" disabled={locked} onClick={() => {
                        if (window.confirm('사이트 공개와 신규 구매 접수를 중지할까요?')) apply('unpublish');
                    }}>공개 중지</button>}
                </div>
            </section>
        </div>
    </>;
}
