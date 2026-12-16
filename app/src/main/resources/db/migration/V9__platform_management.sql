ALTER TABLE site ADD COLUMN template_key text NOT NULL DEFAULT 'cinema'
    CHECK (template_key IN ('cinema', 'goods'));
ALTER TABLE site ADD COLUMN publication_state text NOT NULL DEFAULT 'DRAFT'
    CHECK (publication_state IN ('DRAFT', 'PUBLISHED', 'UNPUBLISHED'));
ALTER TABLE site ADD COLUMN created_at timestamptz NOT NULL DEFAULT clock_timestamp();
UPDATE site SET publication_state='PUBLISHED' WHERE slug='cinema';
UPDATE site SET template_key='goods' WHERE slug='goods';

ALTER TABLE site_membership ADD COLUMN account_id uuid REFERENCES app_account(id);
UPDATE site_membership m SET account_id=a.id FROM app_account a WHERE a.username=m.username;
ALTER TABLE site_membership ALTER COLUMN account_id SET NOT NULL;
ALTER TABLE site_membership DROP CONSTRAINT site_membership_pkey;
ALTER TABLE site_membership DROP COLUMN username;
ALTER TABLE site_membership ADD PRIMARY KEY (site_id, account_id);
CREATE INDEX site_membership_account ON site_membership(account_id);

CREATE TABLE platform_administrator (
    account_id uuid PRIMARY KEY REFERENCES app_account(id)
);
INSERT INTO platform_administrator
SELECT id FROM app_account WHERE username='admin' AND role='ADMIN';
