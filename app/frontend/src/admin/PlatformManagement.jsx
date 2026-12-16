import React, { useEffect, useState } from 'react';
import { request } from '../api';
import { Glyph, Pill } from './Controls';
import { publicationLabels } from './SiteSettings';

const templateLabels = { cinema: '좌석형', goods: '수량형' };
const sitesPath = '/api/platform/sites';
const account = username => request('/api/platform/accounts?' + new URLSearchParams({ username }));

export default function PlatformManagement({ csrf }) {
    const [sites, setSites] = useState(null);
    const [activeId, setActiveId] = useState('');
    const [creating, setCreating] = useState(false);
    const [error, setError] = useState('');
    useEffect(() => {
        request(sitesPath).then(setSites).catch(failure => setError(failure.message));
    }, []);
    const active = sites?.find(site => site.id === activeId);

    return <div className="platform-content">
        <section className="panel">
            <div className="platform-heading">
                <h2>사이트 목록</h2>
                <button type="button" className="primary" disabled={!sites} onClick={() => setCreating(value => !value)}
                    aria-expanded={creating} aria-controls="platform-create">
                    {creating ? '생성 취소' : '새 사이트 만들기'}
                </button>
            </div>
            {error && <p className="error" role="alert">{error}</p>}
            {!sites && !error && <p role="status">사이트를 불러오는 중입니다.</p>}
            {sites && <ul className="platform-sites">
                {sites.map(site => <li key={site.id}>
                    <div><strong>{site.name}</strong><p className="muted">{site.slug} · {templateLabels[site.templateKey]} · {publicationLabels[site.publicationState]}</p></div>
                    <button type="button" className="quiet" aria-pressed={activeId === site.id}
                        onClick={() => setActiveId(activeId === site.id ? '' : site.id)}>운영자 관리</button>
                </li>)}
            </ul>}
        </section>
        <div id="platform-create">{creating && <CreateSite csrf={csrf} onCreated={site => {
            setSites(previous => [...(previous ?? []), site]);
            setActiveId(site.id);
            setCreating(false);
        }} />}</div>
        {active && <Members key={active.id} site={active} csrf={csrf} />}
    </div>;
}

function CreateSite({ csrf, onCreated }) {
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    async function submit(event) {
        event.preventDefault();
        const form = new FormData(event.currentTarget);
        setBusy(true);
        setError('');
        try {
            const manager = await account(form.get('manager'));
            const site = await request('/api/admin/sites', {
                method: 'POST', csrf,
                body: { name: form.get('name'), slug: form.get('slug'), templateKey: form.get('template'),
                    initialManagerId: manager.id }
            });
            onCreated(site);
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }
    return <form className="panel platform-form" onSubmit={submit}>
        <h2>새 사이트 만들기</h2>
        <p className="muted">새 사이트는 비공개 초안으로 생성됩니다.</p>
        <label>사이트 이름<input name="name" maxLength={80} required /></label>
        <label>사이트 주소<input name="slug" maxLength={63} autoCapitalize="none" spellCheck={false}
            placeholder="spring-festival" required /></label>
        <label>템플릿<select name="template">
            <option value="cinema">좌석형</option>
            <option value="goods">수량형</option>
        </select></label>
        <label>최초 운영자 아이디<input name="manager" defaultValue={csrf.username} maxLength={32} required /></label>
        {error && <p className="error" role="alert">{error}</p>}
        <button className="primary" disabled={busy}>{busy ? '생성 중…' : '초안 만들기'}</button>
    </form>;
}

export function Members({ site, csrf, local = false }) {
    const [members, setMembers] = useState(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const adminSite = '/api/admin/sites/' + site.id;
    const readPath = local ? adminSite + '/members' : sitesPath + '/' + site.id + '/members';
    const writePath = '/api/admin/sites/' + site.id + '/members/';

    useEffect(() => {
        request(readPath).then(setMembers).catch(failure => setError(failure.message));
    }, [readPath]);

    async function change(action) {
        setError('');
        setBusy(true);
        try {
            await action();
            setMembers(await request(readPath));
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }

    return <section className="ops-box ops-members">
        <div className="ops-row">
            <h2>{site.name} 운영자 <span className="ops-count">{members?.length}</span></h2>
            {local && <span className="muted">이 사이트에 가입한 계정에 운영 권한을 부여할 수 있습니다.</span>}
        </div>
        {error && <p className="error" role="alert">{error}</p>}
        {!members && !error && <p role="status">운영자를 불러오는 중입니다.</p>}
        {members?.length === 0 && <p className="muted">배정된 운영자가 없습니다.</p>}
        {members?.length > 0 && <ul className="platform-sites">
            {members.map(member => <li key={member.id}>
                <span className="ops-cluster"><span className="ops-avatar"><Glyph name="user"/></span><strong>{member.username}</strong>
                    {member.username === csrf.username && <Pill tone="blue">내 계정</Pill>}</span>
                <button className="danger" type="button" disabled={busy || members.length === 1 || (local && member.username === csrf.username)}
                    aria-label={member.username + ' 운영 권한 회수'}
                    onClick={() => {
                        if (window.confirm(member.username + ' 계정의 운영 권한을 회수할까요?')) {
                            change(() => request(writePath + member.id, { method: 'DELETE', csrf }));
                        }
                    }}>권한 회수</button>
            </li>)}
        </ul>}
        {members && <form className="platform-member-form" onSubmit={event => {
            event.preventDefault();
            const form = event.currentTarget;
            const username = new FormData(form).get('username');
            change(async () => {
                const manager = local
                    ? await request(adminSite + '/member-accounts?' + new URLSearchParams({ username }))
                    : await account(username);
                await request(writePath + manager.id, { method: 'PUT', csrf });
                form.reset();
            });
        }}>
            <label>추가할 운영자 아이디<input name="username" autoCapitalize="none" placeholder="가입한 아이디 입력" maxLength={32} required /></label>
            <button className="primary" disabled={busy}>운영자 배정</button>
        </form>}
    </section>;
}
