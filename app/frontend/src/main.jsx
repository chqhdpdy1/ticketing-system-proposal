import React from 'react';
import { createRoot } from 'react-dom/client';
import Admin from './admin/Admin';
import Cinema from './storefront/Cinema';
import PublicSite from './storefront/PublicSite';
import './style.css';
import './storefront/cinema.css';
import './storefront/commerce.css';
import './storefront/shop.css';
import './admin/admin.css';

const [, section, segment, target] = location.pathname.split('/');
const page = section === 'platform' ? <Admin platform />
    : section === 'admin' && segment === 'preview' ? <PublicSite previewId={target} />
    : section === 'admin' ? <Admin />
    : section === 's' ? <PublicSite slug={segment} /> : <Cinema />;
createRoot(document.getElementById('root')).render(page);
