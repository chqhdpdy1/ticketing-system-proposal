-- A replaceable photo per item. Hot inventory and order queries never fetch the binary.
CREATE TABLE product_photo (
    item_id uuid PRIMARY KEY REFERENCES sale_item(id) ON DELETE CASCADE,
    photo_id uuid NOT NULL UNIQUE,
    content_type text NOT NULL CHECK (content_type IN ('image/jpeg','image/png')),
    image_bytes bytea NOT NULL CHECK (octet_length(image_bytes) BETWEEN 1 AND 6291456)
);
