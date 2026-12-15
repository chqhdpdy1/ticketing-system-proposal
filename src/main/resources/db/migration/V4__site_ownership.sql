CREATE TABLE site (
    id uuid PRIMARY KEY,
    slug text NOT NULL UNIQUE,
    name text NOT NULL
);
INSERT INTO site VALUES
    ('00000000-0000-0000-0000-000000000001','cinema','스텔라 시네마'),
    ('00000000-0000-0000-0000-000000000002','goods','수량형 시연 데이터');
ALTER TABLE sales_event ADD COLUMN site_id uuid REFERENCES site;
UPDATE sales_event e SET site_id = s.id FROM site s WHERE s.slug = e.domain_key;
ALTER TABLE sales_event ALTER COLUMN site_id SET NOT NULL;
CREATE INDEX sales_event_site ON sales_event(site_id, close_at);
CREATE TABLE site_membership (
    site_id uuid NOT NULL REFERENCES site,
    username text NOT NULL,
    PRIMARY KEY (site_id, username)
);
INSERT INTO site_membership VALUES ('00000000-0000-0000-0000-000000000001','admin');
CREATE TABLE admin_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    site_id uuid NOT NULL REFERENCES site,
    actor text NOT NULL,
    action text NOT NULL,
    target_id uuid NOT NULL,
    details text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX admin_audit_site ON admin_audit(site_id,id DESC);
